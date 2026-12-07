package com.fenix.apods.engine.store

import com.fenix.apods.engine.audio.EarDetectionAudioController
import com.fenix.apods.engine.audio.MediaPlaybackBridge
import com.fenix.apods.engine.audio.ProfileDriverTier
import com.fenix.apods.engine.transport.ConnectionPhase
import com.fenix.apods.protocol.aacp.AacpEvent
import com.fenix.apods.protocol.ble.BleAdResult
import com.fenix.apods.protocol.ble.BleContinuityParser
import com.fenix.apods.protocol.model.BatteryReading
import com.fenix.apods.protocol.model.ChargeStatus
import com.fenix.apods.protocol.model.ControlCommand
import com.fenix.apods.protocol.model.ControlId
import com.fenix.apods.protocol.model.CustomEq
import com.fenix.apods.protocol.model.DataSource
import com.fenix.apods.protocol.model.DeviceMetadata
import com.fenix.apods.protocol.model.EarPlacement
import com.fenix.apods.protocol.model.HeadphoneAccommodation
import com.fenix.apods.protocol.model.ListeningMode
import com.fenix.apods.protocol.model.PodComponent
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class ApodsStateReconcilerTest {

    @Test
    fun seededDynamicEndOfChargeShowsUntilTheEarbudsReport() {
        val reconciler = ApodsStateReconciler(clock = FakeMonotonicClock())

        // Restored from the last session: the earbuds last said the 80% hold was on.
        reconciler.seedLastKnownDynamicEndOfCharge(true)
        assertTrue(reconciler.snapshot.value.dynamicEndOfCharge)

        // A live report wins, and a late seed never overwrites it.
        reconciler.onAacpEvent(
            AacpEvent.ControlCommandReceived(ControlCommand(ControlId.DYNAMIC_END_OF_CHARGE, byteArrayOf(0x02)))
        )
        reconciler.seedLastKnownDynamicEndOfCharge(true)
        assertFalse(reconciler.snapshot.value.dynamicEndOfCharge)
    }

    private class FakeMonotonicClock(var elapsedMs: Long = 10_000L) : MonotonicClock {
        override fun elapsedRealtimeMs(): Long = elapsedMs
    }

    private fun aacpBatteries(left: Int, right: Int, case: BatteryReading): AacpEvent.BatteryInfo =
        AacpEvent.BatteryInfo(
            readings = listOf(
                BatteryReading(PodComponent.LEFT, left, ChargeStatus.DISCHARGING, DataSource.AACP, 1_000L),
                BatteryReading(PodComponent.RIGHT, right, ChargeStatus.DISCHARGING, DataSource.AACP, 1_000L),
                case
            ),
            primaryIsLeft = true
        )

    private fun caseReading(level: Int, status: ChargeStatus) =
        BatteryReading(PodComponent.CASE, level, status, DataSource.AACP, 1_000L)

    @Test
    fun caseUnavailableKeepsLastLiveLevelMarkedLastKnown() {
        val reconciler = ApodsStateReconciler(clock = FakeMonotonicClock())

        reconciler.onAacpEvent(aacpBatteries(80, 80, caseReading(85, ChargeStatus.DISCHARGING)))
        assertEquals(85, reconciler.snapshot.value.caseBattery?.level)
        assertFalse(reconciler.snapshot.value.caseBatteryIsLastKnown)

        // Buds out, case closed: AirPods Pro 3 send case level 0 with status 0x04 (unavailable).
        reconciler.onAacpEvent(aacpBatteries(79, 79, caseReading(0, ChargeStatus.DISCONNECTED)))
        assertEquals(85, reconciler.snapshot.value.caseBattery?.level)
        assertTrue(reconciler.snapshot.value.caseBatteryIsLastKnown)
        assertEquals(79, reconciler.snapshot.value.leftBattery?.level)

        // A live case reading clears the flag again.
        reconciler.onAacpEvent(aacpBatteries(79, 79, caseReading(84, ChargeStatus.CHARGING)))
        assertEquals(84, reconciler.snapshot.value.caseBattery?.level)
        assertFalse(reconciler.snapshot.value.caseBatteryIsLastKnown)
    }

    @Test
    fun budsAdvertCaseLevelIsLastKnownWhileBudsAreOutAndLidClosed() {
        val reconciler = ApodsStateReconciler(clock = FakeMonotonicClock())
        reconciler.setTargetDevice("AA:BB:CC:DD:EE:FF", "Alex's Pro 3")

        // Both buds in ears, lid closed: the buds still advertise the case level they last saw.
        val budsAd = BleAdResult(
            batteries = listOf(
                BatteryReading(PodComponent.LEFT, 77, ChargeStatus.DISCHARGING, DataSource.BLE_BUDS, 1_000L),
                BatteryReading(PodComponent.RIGHT, 77, ChargeStatus.DISCHARGING, DataSource.BLE_BUDS, 1_000L),
                BatteryReading(PodComponent.CASE, 85, ChargeStatus.DISCHARGING, DataSource.BLE_BUDS, 1_000L)
            ),
            leftInEar = true,
            rightInEar = true,
            lidOpen = false,
            primaryIsLeft = true,
            modelId = 0x2720,
            source = DataSource.BLE_BUDS
        )
        reconciler.onBleAdvertisement("AA:BB:CC:DD:EE:FF", budsAd, smoothedRssiDbm = -50)
        assertEquals(85, reconciler.snapshot.value.caseBattery?.level)
        assertTrue(reconciler.snapshot.value.caseBatteryIsLastKnown)

        // The case's own advert with the lid open is a live reading.
        val caseAd = BleAdResult(
            batteries = listOf(
                BatteryReading(PodComponent.CASE, 84, ChargeStatus.DISCHARGING, DataSource.BLE_CASE, 1_000L)
            ),
            leftInEar = null,
            rightInEar = null,
            lidOpen = true,
            primaryIsLeft = null,
            modelId = null,
            source = DataSource.BLE_CASE
        )
        reconciler.onBleAdvertisement("AA:BB:CC:DD:EE:FF", caseAd, smoothedRssiDbm = -50)
        assertEquals(84, reconciler.snapshot.value.caseBattery?.level)
        assertFalse(reconciler.snapshot.value.caseBatteryIsLastKnown)
    }

    @Test
    fun caseAdvertReadingBecomesLastKnownWhenCaseGoesQuietButBudsStayNearby() {
        val clock = FakeMonotonicClock(elapsedMs = 1_000L)
        val reconciler = ApodsStateReconciler(clock = clock, bleStaleTimeoutMs = 5_000L)
        reconciler.setTargetDevice("AA:BB:CC:DD:EE:FF", "Alex's Pro 3")

        val caseAd = BleAdResult(
            batteries = listOf(
                BatteryReading(PodComponent.CASE, 85, ChargeStatus.DISCHARGING, DataSource.BLE_CASE, 1_000L)
            ),
            leftInEar = null,
            rightInEar = null,
            lidOpen = false,
            primaryIsLeft = null,
            modelId = null,
            source = DataSource.BLE_CASE
        )
        reconciler.onBleAdvertisement("AA:BB:CC:DD:EE:FF", caseAd, smoothedRssiDbm = -50)
        assertFalse(reconciler.snapshot.value.caseBatteryIsLastKnown)

        // The case leaves range; the buds keep advertising without a case level.
        clock.elapsedMs = 7_000L
        val budsAd = BleAdResult(
            batteries = listOf(
                BatteryReading(PodComponent.LEFT, 76, ChargeStatus.DISCHARGING, DataSource.BLE_BUDS, 7_000L)
            ),
            leftInEar = true,
            rightInEar = true,
            lidOpen = false,
            primaryIsLeft = true,
            modelId = 0x2720,
            source = DataSource.BLE_BUDS
        )
        reconciler.onBleAdvertisement("AA:BB:CC:DD:EE:FF", budsAd, smoothedRssiDbm = -50)
        reconciler.onBleTick()

        assertEquals(85, reconciler.snapshot.value.caseBattery?.level)
        assertTrue(reconciler.snapshot.value.caseBatteryIsLastKnown)
    }

    @Test
    fun seededCaseReadingIsLastKnownUntilLiveReadingArrives() {
        val reconciler = ApodsStateReconciler(clock = FakeMonotonicClock())
        reconciler.seedLastKnownCaseBattery(caseReading(85, ChargeStatus.DISCHARGING))
        assertEquals(85, reconciler.snapshot.value.caseBattery?.level)
        assertTrue(reconciler.snapshot.value.caseBatteryIsLastKnown)

        // Unavailable case report keeps the seeded value, still last known.
        reconciler.onAacpEvent(aacpBatteries(79, 79, caseReading(0, ChargeStatus.DISCONNECTED)))
        assertEquals(85, reconciler.snapshot.value.caseBattery?.level)
        assertTrue(reconciler.snapshot.value.caseBatteryIsLastKnown)

        reconciler.onAacpEvent(aacpBatteries(79, 79, caseReading(70, ChargeStatus.DISCHARGING)))
        assertEquals(70, reconciler.snapshot.value.caseBattery?.level)
        assertFalse(reconciler.snapshot.value.caseBatteryIsLastKnown)

        // Seeding never overwrites a live reading.
        reconciler.seedLastKnownCaseBattery(caseReading(85, ChargeStatus.DISCHARGING))
        assertEquals(70, reconciler.snapshot.value.caseBattery?.level)
        assertFalse(reconciler.snapshot.value.caseBatteryIsLastKnown)
    }

    @Test
    fun testBleFreshnessUsesMonotonicElapsedRealtimeNotWallClock() {
        val clock = FakeMonotonicClock(elapsedMs = 1_000L)
        val reconciler = ApodsStateReconciler(
            clock = clock,
            bleStaleTimeoutMs = 5_000L,
            lidPopupCooldownMs = 8_000L
        )
        reconciler.setTargetDevice("AA:BB:CC:DD:EE:FF", "Alex's Pro 3")

        val ad = BleAdResult(
            batteries = listOf(
                BatteryReading(PodComponent.LEFT, 90, ChargeStatus.DISCHARGING, DataSource.BLE_BUDS, 1_000L),
                BatteryReading(PodComponent.CASE, 75, ChargeStatus.CHARGING, DataSource.BLE_BUDS, 1_000L)
            ),
            leftInEar = false,
            rightInEar = false,
            lidOpen = true,
            primaryIsLeft = true,
            modelId = 0x2720,
            source = DataSource.BLE_BUDS
        )

        reconciler.onBleAdvertisement("AA:BB:CC:DD:EE:FF", ad, smoothedRssiDbm = -52)
        assertEquals(ConnectionPhase.BLE_NEARBY, reconciler.snapshot.value.connectionPhase)
        assertTrue(reconciler.snapshot.value.lidOpen)
        assertEquals(1_000L, reconciler.snapshot.value.bleLastSeenElapsedMs)
        assertEquals(-52, reconciler.snapshot.value.bleRssiDbm)

        // Advance monotonic clock within stale timeout (5000ms boundary is still fresh).
        clock.elapsedMs = 6_000L
        reconciler.onBleTick()
        assertEquals(ConnectionPhase.BLE_NEARBY, reconciler.snapshot.value.connectionPhase)
        assertTrue(reconciler.snapshot.value.lidOpen)

        // Cross stale timeout (> 5000ms): lidOpen clears and BLE_NEARBY -> DISCONNECTED.
        clock.elapsedMs = 6_001L
        reconciler.onBleTick()
        assertEquals(ConnectionPhase.DISCONNECTED, reconciler.snapshot.value.connectionPhase)
        assertFalse(reconciler.snapshot.value.lidOpen)
        assertNull(reconciler.snapshot.value.bleRssiDbm)
        // Cached batteries are preserved even after BLE goes stale.
        assertEquals(90, reconciler.snapshot.value.leftBattery?.level)
        assertEquals(75, reconciler.snapshot.value.caseBattery?.level)
    }

    @Test
    fun testClosedCaseBleFFSentinelPreservesExistingBudBattery() {
        val clock = FakeMonotonicClock(elapsedMs = 1_000L)
        val reconciler = ApodsStateReconciler(clock = clock)

        // AACP previously reported Left=82% discharging and Right=80% discharging.
        reconciler.onConnectionPhaseChanged(ConnectionPhase.READY)
        reconciler.onAacpEvent(
            AacpEvent.BatteryInfo(
                listOf(
                    BatteryReading(PodComponent.LEFT, 82, ChargeStatus.DISCHARGING, DataSource.AACP, 1_000L),
                    BatteryReading(PodComponent.RIGHT, 80, ChargeStatus.DISCHARGING, DataSource.AACP, 1_000L)
                )
            )
        )
        assertEquals(82, reconciler.snapshot.value.leftBattery?.level)
        assertEquals(80, reconciler.snapshot.value.rightBattery?.level)

        // Disconnect AACP and parse an encrypted 0x06 closed-case BLE payload where Left is 0xFF sentinel,
        // Case is 65% charging, Right is 83% discharging, and pt[2] = 0x08 (lid closed).
        reconciler.onConnectionPhaseChanged(ConnectionPhase.DISCONNECTED)
        clock.elapsedMs = 9_000L
        val testEncKey = hex("102132435465768798A9BACBDCEDFE0F")
        val cipher = javax.crypto.Cipher.getInstance("AES/ECB/NoPadding")
        cipher.init(javax.crypto.Cipher.ENCRYPT_MODE, javax.crypto.spec.SecretKeySpec(testEncKey, "AES"))
        val caseAdBytes = byteArrayOf(0x07, 0x11, 0x06) +
            cipher.doFinal(hex("002008C1FF5300000000000000000000"))
        val parsedCase = BleContinuityParser.parseCaseAd(caseAdBytes, testEncKey, clock.elapsedRealtimeMs())
        assertNotNull(parsedCase)

        reconciler.onBleAdvertisement("AA:BB:CC:DD:EE:FF", parsedCase!!, smoothedRssiDbm = -64)

        val snap = reconciler.snapshot.value
        assertEquals(82, snap.leftBattery?.level)
        assertEquals(DataSource.AACP, snap.leftBattery?.source)
        assertEquals(65, snap.caseBattery?.level)
        assertEquals(ChargeStatus.CHARGING, snap.caseBattery?.status)
        assertEquals(DataSource.BLE_CASE, snap.caseBattery?.source)
        assertEquals(83, snap.rightBattery?.level)
        assertEquals(DataSource.BLE_CASE, snap.rightBattery?.source)
        assertFalse(snap.lidOpen)
    }

    @Test
    fun testAacpOverridesBleWhenReadyAndBleTakesOverOnDisconnect() {
        val clock = FakeMonotonicClock(elapsedMs = 2_000L)
        val reconciler = ApodsStateReconciler(clock = clock)

        // AACP READY reports Left=88%, Right=91%, Case missing (null), buds IN_EAR.
        reconciler.onConnectionPhaseChanged(ConnectionPhase.READY)
        reconciler.onAacpEvent(
            AacpEvent.BatteryInfo(
                listOf(
                    BatteryReading(PodComponent.LEFT, 88, ChargeStatus.DISCHARGING, DataSource.AACP, 2_000L),
                    BatteryReading(PodComponent.RIGHT, 91, ChargeStatus.DISCHARGING, DataSource.AACP, 2_000L)
                )
            )
        )
        reconciler.onAacpEvent(AacpEvent.EarDetection(EarPlacement.IN_EAR, EarPlacement.IN_EAR))

        // While READY, BLE ad arrives with coarse 50% Left, Case 60%, leftInEar=false.
        // AACP must remain authoritative for buds & placement, while BLE updates RSSI, lidOpen, and supplements missing Case.
        clock.elapsedMs = 3_000L
        reconciler.onBleAdvertisement(
            mac = "AA:BB:CC:DD:EE:FF",
            ad = BleAdResult(
                batteries = listOf(
                    BatteryReading(PodComponent.LEFT, 50, ChargeStatus.CHARGING, DataSource.BLE_BUDS, 3_000L),
                    BatteryReading(PodComponent.CASE, 60, ChargeStatus.CHARGING, DataSource.BLE_BUDS, 3_000L)
                ),
                leftInEar = false,
                rightInEar = true,
                lidOpen = true,
                primaryIsLeft = true,
                modelId = 0x2720,
                source = DataSource.BLE_BUDS
            ),
            smoothedRssiDbm = -48
        )

        val whileReady = reconciler.snapshot.value
        assertEquals(88, whileReady.leftBattery?.level)
        assertEquals(DataSource.AACP, whileReady.leftBattery?.source)
        assertEquals(EarPlacement.IN_EAR, whileReady.leftPlacement)
        assertEquals(60, whileReady.caseBattery?.level)
        assertEquals(-48, whileReady.bleRssiDbm)
        assertTrue(whileReady.lidOpen)

        // AACP disconnected-zero sentinel must NOT clobber cached valid battery levels.
        reconciler.onAacpEvent(
            AacpEvent.BatteryInfo(
                listOf(BatteryReading(PodComponent.LEFT, 0, ChargeStatus.DISCONNECTED, DataSource.AACP, 3_500L))
            )
        )
        assertEquals(88, reconciler.snapshot.value.leftBattery?.level)

        // Disconnect AACP -> subsequent BLE ad takes over battery & placement.
        reconciler.onConnectionPhaseChanged(ConnectionPhase.DISCONNECTED)
        clock.elapsedMs = 4_000L
        reconciler.onBleAdvertisement(
            mac = "AA:BB:CC:DD:EE:FF",
            ad = BleAdResult(
                batteries = listOf(
                    BatteryReading(PodComponent.LEFT, 84, ChargeStatus.DISCHARGING, DataSource.BLE_BUDS, 4_000L)
                ),
                leftInEar = false,
                rightInEar = false,
                lidOpen = false,
                primaryIsLeft = true,
                modelId = 0x2720,
                source = DataSource.BLE_BUDS
            ),
            smoothedRssiDbm = -55
        )

        val afterDisconnect = reconciler.snapshot.value
        assertEquals(ConnectionPhase.BLE_NEARBY, afterDisconnect.connectionPhase)
        assertEquals(84, afterDisconnect.leftBattery?.level)
        assertEquals(DataSource.BLE_BUDS, afterDisconnect.leftBattery?.source)
        assertEquals(EarPlacement.IN_CASE, afterDisconnect.leftPlacement)
    }

    @Test
    fun testLidOpenTransitionTriggersPopupAndAutoConnectWithCooldownAndRespectsHandoffSuppression() = runTest {
        val clock = FakeMonotonicClock(elapsedMs = 10_000L)
        val reconciler = ApodsStateReconciler(
            clock = clock,
            bleStaleTimeoutMs = 5_000L,
            lidPopupCooldownMs = 8_000L
        )
        reconciler.setTargetDevice("AA:BB:CC:DD:EE:FF", "Alex's Pro 3")

        val effects = mutableListOf<ReconcilerEffect>()
        val job = launch(UnconfinedTestDispatcher(testScheduler)) {
            reconciler.effects.collect { effects.add(it) }
        }

        val lidOpenAd = BleAdResult(
            batteries = emptyList(),
            leftInEar = false,
            rightInEar = false,
            lidOpen = true,
            primaryIsLeft = true,
            modelId = 0x2720,
            source = DataSource.BLE_BUDS
        )
        val lidClosedAd = lidOpenAd.copy(lidOpen = false)

        // 1. First rising edge (false -> true) triggers ShowCasePopup + TriggerAutoConnect.
        reconciler.onBleAdvertisement("AA:BB:CC:DD:EE:FF", lidOpenAd, -45)
        assertEquals(2, effects.size)
        assertTrue(effects[0] is ReconcilerEffect.ShowCasePopup)
        assertEquals(ReconcilerEffect.TriggerAutoConnect("AA:BB:CC:DD:EE:FF", "lid_open"), effects[1])

        // 2. Repeated lidOpen=true ad does NOT re-trigger.
        effects.clear()
        clock.elapsedMs = 10_500L
        reconciler.onBleAdvertisement("AA:BB:CC:DD:EE:FF", lidOpenAd, -46)
        assertTrue(effects.isEmpty())

        // 3. Lid closes then re-opens within 8000ms popup cooldown (> 2000ms autoConnectCooldownMs):
        // popup stays debounced, while auto-connect fires immediately!
        clock.elapsedMs = 12_000L
        reconciler.onBleAdvertisement("AA:BB:CC:DD:EE:FF", lidClosedAd, -47)
        clock.elapsedMs = 14_000L
        reconciler.onBleAdvertisement("AA:BB:CC:DD:EE:FF", lidOpenAd, -46)
        assertEquals(
            listOf(ReconcilerEffect.TriggerAutoConnect("AA:BB:CC:DD:EE:FF", "lid_open")),
            effects
        )
        effects.clear()

        // 4. Close lid, suppress handoff, advance past cooldown, re-open -> suppressed.
        clock.elapsedMs = 15_000L
        reconciler.onBleAdvertisement("AA:BB:CC:DD:EE:FF", lidClosedAd, -46)
        reconciler.setHandoffSuppressed(true)
        clock.elapsedMs = 19_000L
        reconciler.onBleAdvertisement("AA:BB:CC:DD:EE:FF", lidOpenAd, -45)
        assertTrue(effects.isEmpty())

        // 5. Clear handoff suppression and reset lid -> fresh rising edge triggers again.
        reconciler.setHandoffSuppressed(false)
        clock.elapsedMs = 19_500L
        reconciler.onBleAdvertisement("AA:BB:CC:DD:EE:FF", lidClosedAd, -45)
        clock.elapsedMs = 20_000L
        reconciler.onBleAdvertisement("AA:BB:CC:DD:EE:FF", lidOpenAd, -44)
        assertEquals(2, effects.size)
        assertTrue(effects[0] is ReconcilerEffect.ShowCasePopup)
        assertTrue(effects[1] is ReconcilerEffect.TriggerAutoConnect)

        // 6. Fresh IN_EAR while disconnected triggers auto-connect when not suppressed.
        effects.clear()
        reconciler.onConnectionPhaseChanged(ConnectionPhase.DISCONNECTED)
        clock.elapsedMs = 21_000L
        reconciler.onBleAdvertisement(
            "AA:BB:CC:DD:EE:FF",
            lidClosedAd.copy(leftInEar = true),
            -44
        )
        assertEquals(
            listOf(ReconcilerEffect.TriggerAutoConnect("AA:BB:CC:DD:EE:FF", "ear_detected")),
            effects
        )

        // 7. When READY or CONNECTING_AUDIO, lid-open rising edge does NOT trigger popup/auto-connect.
        effects.clear()
        reconciler.onBleAdvertisement("AA:BB:CC:DD:EE:FF", lidClosedAd, -44)
        reconciler.onConnectionPhaseChanged(ConnectionPhase.READY)
        clock.elapsedMs = 30_000L
        reconciler.onBleAdvertisement("AA:BB:CC:DD:EE:FF", lidOpenAd, -43)
        assertTrue(effects.isEmpty())

        job.cancel()
    }

    @Test
    fun testAacpControlEventsMetadataEqAndEffectEmission() = runTest {
        val clock = FakeMonotonicClock(elapsedMs = 1_000L)
        val reconciler = ApodsStateReconciler(clock = clock)
        val effects = mutableListOf<ReconcilerEffect>()
        val job = launch(UnconfinedTestDispatcher(testScheduler)) {
            reconciler.effects.collect { effects.add(it) }
        }

        reconciler.setPendingListeningMode(ListeningMode.ANC)
        reconciler.setProfileDriverTier(ProfileDriverTier.DIRECT_CDM)
        reconciler.setErrorBanner("Temporary error")
        assertEquals(ListeningMode.ANC, reconciler.snapshot.value.pendingListeningMode)
        assertEquals(ProfileDriverTier.DIRECT_CDM, reconciler.snapshot.value.profileDriverTier)

        reconciler.onAacpEvent(AacpEvent.ControlCommandReceived(ControlCommand(ControlId.LISTENING_MODE, byteArrayOf(0x02))))
        reconciler.onAacpEvent(AacpEvent.ControlCommandReceived(ControlCommand(ControlId.ALLOW_OFF_OPTION, byteArrayOf(0x02))))
        reconciler.onAacpEvent(AacpEvent.ControlCommandReceived(ControlCommand(ControlId.AUTO_ANC_STRENGTH, byteArrayOf(75))))
        reconciler.onAacpEvent(AacpEvent.ControlCommandReceived(ControlCommand(ControlId.CONVERSATION_DETECT_CONFIG, byteArrayOf(0x01))))
        reconciler.onAacpEvent(AacpEvent.ControlCommandReceived(ControlCommand(ControlId.ADAPTIVE_VOLUME_CONFIG, byteArrayOf(0x01))))
        reconciler.onAacpEvent(AacpEvent.ControlCommandReceived(ControlCommand(ControlId.ONE_BUD_ANC_MODE, byteArrayOf(0x01))))
        reconciler.onAacpEvent(AacpEvent.ControlCommandReceived(ControlCommand(ControlId.SLEEP_DETECTION_CONFIG, byteArrayOf(0x01))))
        reconciler.onAacpEvent(AacpEvent.ControlCommandReceived(ControlCommand(ControlId.PPE_TOGGLE_CONFIG, byteArrayOf(0x01))))
        reconciler.onAacpEvent(AacpEvent.ControlCommandReceived(ControlCommand(ControlId.PPE_CAP_LEVEL_CONFIG, byteArrayOf(85))))
        reconciler.onAacpEvent(AacpEvent.ControlCommandReceived(ControlCommand(ControlId.DYNAMIC_END_OF_CHARGE, byteArrayOf(0x01))))

        val eq = CustomEq(enabled = true, low = 60, mid = 50, high = 70)
        val acc = HeadphoneAccommodation(floatArrayOf(1f, 2f, 3f, 4f, 5f, 6f, 7f, 8f), mediaEnabled = true, phoneEnabled = false)
        val meta = DeviceMetadata(
            name = "My AirPods Pro 3",
            modelNumber = "A3063",
            manufacturer = "Apple Inc.",
            serialNumber = "SER1",
            firmwareVersion1 = "9A1",
            firmwareVersion2 = "9A1",
            hardwareRevision = "1.0",
            updaterId = "174.1",
            leftSerialNumber = "L1",
            rightSerialNumber = "R1",
            version3 = "9.1.0"
        )
        reconciler.onAacpEvent(AacpEvent.CustomEqReceived(eq))
        reconciler.onAacpEvent(AacpEvent.HeadphoneAccommodationReceived(acc))
        reconciler.onAacpEvent(AacpEvent.DeviceInfo(meta))
        reconciler.onAacpEvent(AacpEvent.EarDetection(EarPlacement.IN_EAR, EarPlacement.OUT_OF_EAR))
        reconciler.onAacpEvent(AacpEvent.ConversationAwareness(speakingLevel = 1))
        reconciler.onAacpEvent(AacpEvent.SleepDetectionUpdate(sleeping = true, raw = byteArrayOf(0x01)))
        reconciler.setErrorBanner(null)

        val snap = reconciler.snapshot.value
        assertEquals(ListeningMode.ANC, snap.listeningMode)
        assertNull(snap.pendingListeningMode)
        assertFalse(snap.allowOffMode)
        assertEquals(75, snap.adaptiveStrength)
        assertTrue(snap.conversationAwarenessEnabled)
        assertEquals(1, snap.conversationSpeakingLevel)
        assertTrue(snap.personalizedVolume)
        assertTrue(snap.oneBudAnc)
        assertTrue(snap.sleepDetectionEnabled)
        assertTrue(snap.ppeEnabled)
        assertEquals(85, snap.ppeCapLevel)
        assertTrue(snap.dynamicEndOfCharge)
        assertEquals(eq, snap.customEq)
        assertEquals(acc, snap.headphoneAccommodation)
        assertEquals(meta, snap.metadata)
        assertEquals("My AirPods Pro 3", snap.targetName)
        assertNull(snap.lastErrorBanner)

        assertEquals(
            listOf(
                ReconcilerEffect.EarPlacementChanged(EarPlacement.IN_EAR, EarPlacement.OUT_OF_EAR),
                ReconcilerEffect.ConversationLevelChanged(1),
                ReconcilerEffect.SleepDetected
            ),
            effects
        )

        job.cancel()
    }

    @Test
    fun testBleInEarThenAacpInEarThenOutOfEarPausesPlaybackAndReconnectResetsBaseline() = runTest {
        val clock = FakeMonotonicClock(elapsedMs = 1_000L)
        val reconciler = ApodsStateReconciler(clock = clock)
        var musicActive = true
        var pauseCount = 0
        var playCount = 0
        val bridge = object : MediaPlaybackBridge {
            override fun isMusicActive(): Boolean = musicActive
            override fun sendPause() {
                pauseCount++
                musicActive = false
            }

            override fun sendPlay() {
                playCount++
                musicActive = true
            }

            override fun getMusicVolume(): Int = 10
            override fun getMaxMusicVolume(): Int = 15
            override fun setMusicVolume(index: Int) = Unit
            override fun isInVoiceCall(): Boolean = false
            override fun routeCallToEarpiece() = Unit
            override fun routeCallToBluetooth() = Unit
        }
        val earController = EarDetectionAudioController(bridge, clock)

        val job = launch(UnconfinedTestDispatcher(testScheduler)) {
            reconciler.effects.collect { effect ->
                if (effect is ReconcilerEffect.EarPlacementChanged) {
                    earController.onEarPlacementChanged(
                        effect.left,
                        effect.right,
                        EarDetectionPolicy.PAUSE_ON_SINGLE_REMOVAL
                    )
                }
            }
        }

        // 1. BLE reports IN_EAR while disconnected BEFORE AACP connects.
        reconciler.onBleAdvertisement(
            mac = "AA:BB:CC:DD:EE:FF",
            ad = BleAdResult(
                batteries = emptyList(),
                leftInEar = true,
                rightInEar = true,
                lidOpen = true,
                primaryIsLeft = true,
                modelId = 0x2720,
                source = DataSource.BLE_BUDS
            ),
            smoothedRssiDbm = -45
        )
        assertEquals(EarPlacement.IN_EAR, reconciler.snapshot.value.leftPlacement)
        assertEquals(EarPlacement.IN_EAR, reconciler.snapshot.value.rightPlacement)

        // 2. AACP connects and reports initial (IN_EAR, IN_EAR) -> must still establish controller baseline!
        reconciler.onConnectionPhaseChanged(ConnectionPhase.READY)
        reconciler.onAacpEvent(AacpEvent.EarDetection(EarPlacement.IN_EAR, EarPlacement.IN_EAR))
        assertEquals(0, pauseCount)

        // 3. First ear removal must pause active playback.
        clock.elapsedMs = 2_000L
        reconciler.onAacpEvent(AacpEvent.EarDetection(EarPlacement.OUT_OF_EAR, EarPlacement.IN_EAR))
        assertEquals(1, pauseCount)

        // Put bud back in so snapshot/session ends with (IN_EAR, IN_EAR) before disconnect.
        clock.elapsedMs = 3_000L
        reconciler.onAacpEvent(AacpEvent.EarDetection(EarPlacement.IN_EAR, EarPlacement.IN_EAR))
        assertEquals(1, playCount)

        // 4. Disconnect (simulating ApodsEngine.observeStateMachine resetting earController on DISCONNECTED).
        reconciler.onConnectionPhaseChanged(ConnectionPhase.DISCONNECTED)
        earController.reset()

        // 5. Reconnect: AACP initial (IN_EAR, IN_EAR) matches stale snapshot, yet MUST re-establish baseline.
        reconciler.onConnectionPhaseChanged(ConnectionPhase.READY)
        reconciler.onAacpEvent(AacpEvent.EarDetection(EarPlacement.IN_EAR, EarPlacement.IN_EAR))
        musicActive = true

        // 6. Removal after reconnect must pause playback cleanly.
        clock.elapsedMs = 4_000L
        reconciler.onAacpEvent(AacpEvent.EarDetection(EarPlacement.OUT_OF_EAR, EarPlacement.IN_EAR))
        assertEquals(2, pauseCount)

        job.cancel()
    }

    @Test
    fun testDisconnectResetsConversationSpeakingLevelSoReconnectReDucks() = runTest {
        val clock = FakeMonotonicClock(elapsedMs = 1_000L)
        val reconciler = ApodsStateReconciler(clock = clock)
        val effects = mutableListOf<ReconcilerEffect>()
        val job = launch(UnconfinedTestDispatcher(testScheduler)) {
            reconciler.effects.collect { effects.add(it) }
        }

        reconciler.onConnectionPhaseChanged(ConnectionPhase.READY)
        reconciler.onAacpEvent(AacpEvent.ConversationAwareness(speakingLevel = 1))
        assertEquals(1, reconciler.snapshot.value.conversationSpeakingLevel)
        assertEquals(listOf(ReconcilerEffect.ConversationLevelChanged(1)), effects)

        // Disconnect while speaking must reset conversationSpeakingLevel back to idle (9).
        effects.clear()
        reconciler.onConnectionPhaseChanged(ConnectionPhase.DISCONNECTED)
        assertEquals(9, reconciler.snapshot.value.conversationSpeakingLevel)

        // Reconnect and speak again -> must emit ConversationLevelChanged(1) cleanly.
        reconciler.onConnectionPhaseChanged(ConnectionPhase.READY)
        reconciler.onAacpEvent(AacpEvent.ConversationAwareness(speakingLevel = 1))
        assertEquals(listOf(ReconcilerEffect.ConversationLevelChanged(1)), effects)

        job.cancel()
    }

    @Test
    fun testFreshInEarStillTriggersAutoConnectWhenLidOpenIsWithinCooldown() = runTest {
        val clock = FakeMonotonicClock(elapsedMs = 10_000L)
        val reconciler = ApodsStateReconciler(
            clock = clock,
            bleStaleTimeoutMs = 5_000L,
            lidPopupCooldownMs = 8_000L
        )
        reconciler.setTargetDevice("AA:BB:CC:DD:EE:FF", "Alex's Pro 3")

        val effects = mutableListOf<ReconcilerEffect>()
        val job = launch(UnconfinedTestDispatcher(testScheduler)) {
            reconciler.effects.collect { effects.add(it) }
        }

        val lidOpenAd = BleAdResult(
            batteries = emptyList(),
            leftInEar = false,
            rightInEar = false,
            lidOpen = true,
            primaryIsLeft = true,
            modelId = 0x2720,
            source = DataSource.BLE_BUDS
        )
        reconciler.onBleAdvertisement("AA:BB:CC:DD:EE:FF", lidOpenAd, -45)
        assertEquals(2, effects.size)

        // Close lid, then within 2s autoConnect cooldown re-open lid AND place left bud in ear simultaneously -> ear_detected still fires.
        effects.clear()
        clock.elapsedMs = 10_800L
        reconciler.onBleAdvertisement("AA:BB:CC:DD:EE:FF", lidOpenAd.copy(lidOpen = false), -45)

        clock.elapsedMs = 11_500L
        reconciler.onBleAdvertisement(
            "AA:BB:CC:DD:EE:FF",
            lidOpenAd.copy(lidOpen = true, leftInEar = true),
            -44
        )
        assertEquals(
            listOf(ReconcilerEffect.TriggerAutoConnect("AA:BB:CC:DD:EE:FF", "ear_detected")),
            effects
        )

        job.cancel()
    }

    @Test
    fun testLidOpenCounterIncrementDisconnectResetOpenRetryAndManualSuppress() = runTest {
        val clock = FakeMonotonicClock(elapsedMs = 10_000L)
        val reconciler = ApodsStateReconciler(
            clock = clock,
            bleStaleTimeoutMs = 5_000L,
            lidPopupCooldownMs = 8_000L,
            autoConnectCooldownMs = 2_000L,
            lidOpenRetryIntervalMs = 4_000L
        )
        reconciler.setTargetDevice("AA:BB:CC:DD:EE:FF", "Alex's Pro 3")

        val effects = mutableListOf<ReconcilerEffect>()
        val job = launch(UnconfinedTestDispatcher(testScheduler)) {
            reconciler.effects.collect { effects.add(it) }
        }

        val adCounter1 = BleAdResult(
            batteries = emptyList(),
            leftInEar = false,
            rightInEar = false,
            lidOpen = true,
            primaryIsLeft = true,
            modelId = 0x2027,
            source = DataSource.BLE_BUDS,
            lidOpenCounter = 1
        )

        // Initial open -> popup + auto-connect.
        reconciler.onBleAdvertisement("AA:BB:CC:DD:EE:FF", adCounter1, -45)
        assertEquals(2, effects.size)
        effects.clear()

        // Missed closed-case packet: current.lidOpen is still true, but lidOpenCounter increments 1 -> 2 after 2.5s!
        clock.elapsedMs = 12_500L
        reconciler.onBleAdvertisement("AA:BB:CC:DD:EE:FF", adCounter1.copy(lidOpenCounter = 2), -45)
        assertEquals(
            listOf(ReconcilerEffect.TriggerAutoConnect("AA:BB:CC:DD:EE:FF", "lid_open")),
            effects
        )
        effects.clear()

        // Open-lid retry after 4s while still disconnected (attempts 2 and 3), then capped at 3.
        clock.elapsedMs = 16_600L
        reconciler.onBleAdvertisement("AA:BB:CC:DD:EE:FF", adCounter1.copy(lidOpenCounter = 2), -45)
        assertEquals(
            listOf(ReconcilerEffect.TriggerAutoConnect("AA:BB:CC:DD:EE:FF", "lid_open")),
            effects
        )
        effects.clear()

        clock.elapsedMs = 20_700L
        reconciler.onBleAdvertisement("AA:BB:CC:DD:EE:FF", adCounter1.copy(lidOpenCounter = 2), -45)
        assertEquals(
            listOf(ReconcilerEffect.TriggerAutoConnect("AA:BB:CC:DD:EE:FF", "lid_open")),
            effects
        )
        effects.clear()

        // 4th attempt while lid stayed open without counter change or disconnect -> capped.
        clock.elapsedMs = 25_000L
        reconciler.onBleAdvertisement("AA:BB:CC:DD:EE:FF", adCounter1.copy(lidOpenCounter = 2), -45)
        assertTrue(effects.isEmpty())

        // Disconnect resets lidOpen = false and attempt counter -> reopening 2.1s later triggers cleanly!
        reconciler.onConnectionPhaseChanged(ConnectionPhase.DISCONNECTED)
        assertFalse(reconciler.snapshot.value.lidOpen)
        clock.elapsedMs = 27_200L
        reconciler.onBleAdvertisement("AA:BB:CC:DD:EE:FF", adCounter1.copy(lidOpenCounter = 2), -45)
        assertEquals(2, effects.size)
        assertTrue(effects[1] is ReconcilerEffect.TriggerAutoConnect)
        effects.clear()

        // Explicit manual disconnect suppresses auto-connect for 10s even if lid is open.
        reconciler.suppressAutoConnectFor(10_000L)
        reconciler.onConnectionPhaseChanged(ConnectionPhase.DISCONNECTED)
        clock.elapsedMs = 30_000L
        reconciler.onBleAdvertisement("AA:BB:CC:DD:EE:FF", adCounter1.copy(lidOpenCounter = 3), -44)
        assertTrue(effects.isEmpty())

        job.cancel()
    }

    @Test
    fun testPostDisconnectBleGuardBlocksStaleLidOpenButAllowsCounterIncrementAndFreshReopen() = runTest {
        val clock = FakeMonotonicClock(elapsedMs = 10_000L)
        val reconciler = ApodsStateReconciler(
            clock = clock,
            bleStaleTimeoutMs = 5_000L,
            lidPopupCooldownMs = 8_000L,
            autoConnectCooldownMs = 2_000L,
            postDisconnectBleGuardMs = 2_500L
        )
        reconciler.setTargetDevice("AA:BB:CC:DD:EE:FF", "Alex's Pro 3")

        val effects = mutableListOf<ReconcilerEffect>()
        val job = launch(UnconfinedTestDispatcher(testScheduler)) {
            reconciler.effects.collect { effects.add(it) }
        }

        val adCounter2 = BleAdResult(
            batteries = emptyList(),
            leftInEar = false,
            rightInEar = false,
            lidOpen = true,
            primaryIsLeft = true,
            modelId = 0x2027,
            source = DataSource.BLE_BUDS,
            lidOpenCounter = 2
        )

        // Connected via Classic ACL with lidOpen=true, counter=2.
        reconciler.onConnectionPhaseChanged(ConnectionPhase.READY)
        reconciler.onBleAdvertisement("AA:BB:CC:DD:EE:FF", adCounter2, -45)
        assertTrue(effects.isEmpty())

        // Lid closes -> ACL disconnects -> READY transitions to DISCONNECTED.
        clock.elapsedMs = 11_000L
        reconciler.onConnectionPhaseChanged(ConnectionPhase.DISCONNECTED)

        // 50ms later, lingering in-flight lidOpen=true packet with SAME counter arrives -> MUST NOT trigger!
        clock.elapsedMs = 11_050L
        reconciler.onBleAdvertisement("AA:BB:CC:DD:EE:FF", adCounter2, -46)
        assertTrue("Stale post-close BLE ad must not trigger PAGE_TIMEOUT storm", effects.isEmpty())

        // Genuine immediate reopen 400ms later increments lidOpenCounter 2 -> 3 -> bypasses guard!
        clock.elapsedMs = 11_400L
        reconciler.onBleAdvertisement("AA:BB:CC:DD:EE:FF", adCounter2.copy(lidOpenCounter = 3), -44)
        assertEquals(2, effects.size)
        assertTrue(effects[0] is ReconcilerEffect.ShowCasePopup)
        assertEquals(ReconcilerEffect.TriggerAutoConnect("AA:BB:CC:DD:EE:FF", "lid_open"), effects[1])
        effects.clear()

        // Second connect -> disconnect -> closed-case ad clears guard early so reopening triggers cleanly.
        reconciler.onConnectionPhaseChanged(ConnectionPhase.READY)
        clock.elapsedMs = 20_000L
        reconciler.onConnectionPhaseChanged(ConnectionPhase.DISCONNECTED)
        clock.elapsedMs = 20_100L
        reconciler.onBleAdvertisement("AA:BB:CC:DD:EE:FF", adCounter2.copy(lidOpen = false, lidOpenCounter = 3), -48)
        clock.elapsedMs = 20_400L
        reconciler.onBleAdvertisement("AA:BB:CC:DD:EE:FF", adCounter2.copy(lidOpen = true, lidOpenCounter = 3), -44)
        assertEquals(2, effects.size)
        assertTrue(effects[1] is ReconcilerEffect.TriggerAutoConnect)

        job.cancel()
    }

    private fun hex(s: String): ByteArray {
        val clean = s.replace(" ", "")
        return ByteArray(clean.length / 2) { idx ->
            clean.substring(idx * 2, idx * 2 + 2).toInt(16).toByte()
        }
    }
    private fun budsAdvert(inEar: Boolean, lidOpen: Boolean = false) = BleAdResult(
        batteries = emptyList(),
        leftInEar = inEar,
        rightInEar = inEar,
        lidOpen = lidOpen,
        primaryIsLeft = true,
        modelId = 0x2720,
        source = DataSource.BLE_BUDS
    )

    /** Connects with both buds worn, then drops the link the way a timeout or firmware reset does. */
    private fun dropWhileWorn(reconciler: ApodsStateReconciler, clock: FakeMonotonicClock) {
        reconciler.setTargetDevice(MAC, "Alex's Pro 3")
        reconciler.onConnectionPhaseChanged(ConnectionPhase.READY)
        reconciler.onAacpEvent(AacpEvent.EarDetection(EarPlacement.IN_EAR, EarPlacement.IN_EAR))
        clock.elapsedMs += 1_000L
        reconciler.onConnectionPhaseChanged(ConnectionPhase.DISCONNECTED)
    }

    private fun dropoutTriggers(effects: List<ReconcilerEffect>) =
        effects.filterIsInstance<ReconcilerEffect.TriggerAutoConnect>().filter { it.reason == "link_dropout" }

    @Test
    fun linkDropWhileWornReconnectsWhenBudsAdvertiseInEarAndStopsAfterTheWindow() = runTest {
        val clock = FakeMonotonicClock()
        val reconciler = ApodsStateReconciler(clock = clock)
        val effects = mutableListOf<ReconcilerEffect>()
        val job = launch(UnconfinedTestDispatcher(testScheduler)) { reconciler.effects.collect { effects.add(it) } }
        dropWhileWorn(reconciler, clock)
        val droppedAt = clock.elapsedMs

        clock.elapsedMs = droppedAt + 1_000L
        reconciler.onBleAdvertisement(MAC, budsAdvert(inEar = true), -40)
        assertEquals(listOf(ReconcilerEffect.TriggerAutoConnect(MAC, "link_dropout")), dropoutTriggers(effects))

        // Retries are spaced out while the buds keep advertising.
        clock.elapsedMs = droppedAt + 2_000L
        reconciler.onBleAdvertisement(MAC, budsAdvert(inEar = true), -40)
        assertEquals(1, dropoutTriggers(effects).size)
        clock.elapsedMs = droppedAt + 6_500L
        reconciler.onBleAdvertisement(MAC, budsAdvert(inEar = true), -40)
        assertEquals(2, dropoutTriggers(effects).size)

        // A failed attempt does not extend the window.
        reconciler.onConnectionPhaseChanged(ConnectionPhase.CONNECTING_AUDIO)
        reconciler.onConnectionPhaseChanged(ConnectionPhase.DISCONNECTED)
        clock.elapsedMs = droppedAt + 61_000L
        reconciler.onBleAdvertisement(MAC, budsAdvert(inEar = true), -40)
        assertEquals(2, dropoutTriggers(effects).size)
        job.cancel()
    }

    @Test
    fun linkDropDoesNotReconnectBudsThatAreOutOfTheEars() = runTest {
        val clock = FakeMonotonicClock()
        val reconciler = ApodsStateReconciler(clock = clock)
        val effects = mutableListOf<ReconcilerEffect>()
        val job = launch(UnconfinedTestDispatcher(testScheduler)) { reconciler.effects.collect { effects.add(it) } }
        dropWhileWorn(reconciler, clock)

        clock.elapsedMs += 5_000L
        reconciler.onBleAdvertisement(MAC, budsAdvert(inEar = false), -40)
        assertTrue(effects.filterIsInstance<ReconcilerEffect.TriggerAutoConnect>().isEmpty())
        job.cancel()
    }

    @Test
    fun manualDisconnectDoesNotStartADropoutReconnect() = runTest {
        val clock = FakeMonotonicClock()
        val reconciler = ApodsStateReconciler(clock = clock)
        val effects = mutableListOf<ReconcilerEffect>()
        val job = launch(UnconfinedTestDispatcher(testScheduler)) { reconciler.effects.collect { effects.add(it) } }
        reconciler.setTargetDevice(MAC, "Alex's Pro 3")
        reconciler.onConnectionPhaseChanged(ConnectionPhase.READY)
        reconciler.onAacpEvent(AacpEvent.EarDetection(EarPlacement.IN_EAR, EarPlacement.IN_EAR))
        reconciler.suppressAutoConnectFor(3_000L)
        reconciler.onConnectionPhaseChanged(ConnectionPhase.DISCONNECTED)

        // Even after the manual suppression expires, worn buds are left alone.
        clock.elapsedMs += 4_000L
        reconciler.onBleAdvertisement(MAC, budsAdvert(inEar = true), -40)
        assertTrue(dropoutTriggers(effects).isEmpty())
        job.cancel()
    }

    private companion object {
        const val MAC = "AA:BB:CC:DD:EE:FF"
    }
}
