package com.fenix.apods.engine.transport

import com.fenix.apods.protocol.aacp.AacpEvent
import com.fenix.apods.protocol.aacp.AacpOpcodes
import com.fenix.apods.protocol.aacp.AacpPacketCodec
import com.fenix.apods.protocol.model.ControlCommand
import com.fenix.apods.protocol.model.ControlId
import com.fenix.apods.protocol.model.EarPlacement
import com.fenix.apods.protocol.model.ListeningMode
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.channels.ClosedReceiveChannelException
import kotlinx.coroutines.flow.take
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException
import java.util.Collections

@OptIn(ExperimentalCoroutinesApi::class)
class AacpCommandQueueAndFsmTest {

    @Test
    fun testHandshakeTransitionsToReadyOnlyAfterHardwareResponseAndFallsBackTo0x02() = runTest {
        val transport = FakeAacpTransport()
        val fsm = ConnectionStateMachine(
            scope = this,
            clockElapsedMs = { testScheduler.currentTime }
        )

        fsm.onBleNearby()
        assertEquals(ConnectionPhase.BLE_NEARBY, fsm.connectionPhase.value)

        fsm.startSession { transport }
        runCurrent()

        // Should stay HANDSHAKING after sending 0x03 setup sequence with no hardware response yet.
        assertEquals(ConnectionPhase.HANDSHAKING, fsm.connectionPhase.value)
        assertEquals(5, transport.writtenPackets.size)
        assertArrayEquals(AacpPacketCodec.encodeHandshake(0x03), transport.writtenPackets[0])
        assertArrayEquals(AacpPacketCodec.encodeSourceFeatureCapabilities(), transport.writtenPackets[1])
        assertArrayEquals(AacpPacketCodec.encodeRequestNotifications(), transport.writtenPackets[2])
        assertArrayEquals(AacpPacketCodec.encodeCountryCode(), transport.writtenPackets[3])
        assertArrayEquals(AacpPacketCodec.encodeMagicKeysRequest(), transport.writtenPackets[4])

        // Just before 1200ms timeout: still HANDSHAKING, no 0x02 fallback yet.
        advanceTimeBy(1199L)
        runCurrent()
        assertEquals(ConnectionPhase.HANDSHAKING, fsm.connectionPhase.value)
        assertEquals(5, transport.writtenPackets.size)

        // At 1200ms timeout: retries once with 0x02 handshake fallback, still NOT READY yet.
        advanceTimeBy(1L)
        runCurrent()
        assertEquals(ConnectionPhase.HANDSHAKING, fsm.connectionPhase.value)
        assertEquals(10, transport.writtenPackets.size)
        assertArrayEquals(AacpPacketCodec.encodeHandshake(0x02), transport.writtenPackets[5])

        // Hardware responds with BatteryInfo -> transitions to READY immediately.
        val batteryPacket = hex("040004000400010401550201")
        transport.emitRead(batteryPacket)
        runCurrent()

        assertEquals(ConnectionPhase.READY, fsm.connectionPhase.value)

        fsm.disconnect()
        runCurrent()
        assertEquals(ConnectionPhase.DISCONNECTED, fsm.connectionPhase.value)
    }

    @Test
    fun testCommandQueueSerializesRapidModeTapsWaitsForHardwareAckRetriesTwiceAndRollsBackOnTimeout() = runTest {
        val transport = FakeAacpTransport()
        val fsm = ConnectionStateMachine(
            scope = this,
            clockElapsedMs = { testScheduler.currentTime }
        )

        fsm.startSession { transport }
        runCurrent()
        transport.emitRead(hex("040004000400010401640201"))
        runCurrent()
        assertEquals(ConnectionPhase.READY, fsm.connectionPhase.value)
        transport.writtenPackets.clear()

        // Launch rapid sequence: ANC -> Transparency -> Adaptive
        val ancDeferred = async { fsm.setListeningMode(ListeningMode.ANC) }
        val transparencyDeferred = async { fsm.setListeningMode(ListeningMode.TRANSPARENCY) }
        val adaptiveDeferred = async { fsm.setListeningMode(ListeningMode.ADAPTIVE) }
        runCurrent()

        // Only ANC should have been written first; confirmedControls must NOT have mutated yet.
        assertEquals(1, transport.writtenPackets.size)
        assertArrayEquals(
            AacpPacketCodec.encodeControlCommand(ControlId.LISTENING_MODE, ListeningMode.ANC),
            transport.writtenPackets[0]
        )
        assertNull(fsm.confirmedControls.value[ControlId.LISTENING_MODE])
        assertFalse(ancDeferred.isCompleted)
        assertFalse(transparencyDeferred.isCompleted)
        assertFalse(adaptiveDeferred.isCompleted)

        // Acknowledge ANC from hardware -> confirmedControls updates to ANC, Transparency starts next.
        val ancEcho = AacpPacketCodec.encodeControlCommand(ControlId.LISTENING_MODE, ListeningMode.ANC)
        transport.emitRead(ancEcho)
        runCurrent()

        val ancResult = ancDeferred.await()
        assertTrue(ancResult is CommandResult.Confirmed)
        assertEquals(ListeningMode.ANC.wireByte, fsm.confirmedControls.value[ControlId.LISTENING_MODE]?.get(0))

        // Now Transparency should be sent (1 packet added).
        assertEquals(2, transport.writtenPackets.size)
        assertArrayEquals(
            AacpPacketCodec.encodeControlCommand(ControlId.LISTENING_MODE, ListeningMode.TRANSPARENCY),
            transport.writtenPackets[1]
        )

        // Acknowledge Transparency -> Adaptive starts (with SOURCE_FEATURE_CAPABILITIES preflight + Adaptive command).
        transport.emitRead(AacpPacketCodec.encodeControlCommand(ControlId.LISTENING_MODE, ListeningMode.TRANSPARENCY))
        runCurrent()

        val transparencyResult = transparencyDeferred.await()
        assertTrue(transparencyResult is CommandResult.Confirmed)
        assertEquals(ListeningMode.TRANSPARENCY.wireByte, fsm.confirmedControls.value[ControlId.LISTENING_MODE]?.get(0))

        // Adaptive initial send: preflight (0x4D) + LISTENING_MODE (0x04) = 2 packets -> total 4 so far.
        assertEquals(4, transport.writtenPackets.size)
        assertArrayEquals(AacpPacketCodec.encodeSourceFeatureCapabilities(), transport.writtenPackets[2])
        assertArrayEquals(
            AacpPacketCodec.encodeControlCommand(ControlId.LISTENING_MODE, ListeningMode.ADAPTIVE),
            transport.writtenPackets[3]
        )

        // Do NOT ACK Adaptive: 800ms -> retry 1 (2 more packets), 1600ms -> retry 2 (2 more packets), 2400ms -> TimedOut.
        advanceTimeBy(800L)
        runCurrent()
        assertEquals(6, transport.writtenPackets.size)
        assertFalse(adaptiveDeferred.isCompleted)

        advanceTimeBy(800L)
        runCurrent()
        assertEquals(8, transport.writtenPackets.size)
        assertFalse(adaptiveDeferred.isCompleted)

        advanceTimeBy(800L)
        runCurrent()
        val adaptiveResult = adaptiveDeferred.await()
        assertEquals(CommandResult.TimedOut, adaptiveResult)

        // Confirmed hardware truth remains TRANSPARENCY (never optimistically mutated to ADAPTIVE).
        assertEquals(ListeningMode.TRANSPARENCY.wireByte, fsm.confirmedControls.value[ControlId.LISTENING_MODE]?.get(0))

        fsm.disconnect()
        runCurrent()
    }

    @Test
    fun testOffModePreflightSendsAllowOffOptionAndAdaptivePreflightSendsFeatureFlags() = runTest {
        val transport = FakeAacpTransport()
        val fsm = ConnectionStateMachine(
            scope = this,
            clockElapsedMs = { testScheduler.currentTime }
        )

        fsm.startSession { transport }
        runCurrent()
        transport.emitRead(hex("040004000400010401640201"))
        runCurrent()
        transport.writtenPackets.clear()

        // ListeningMode.OFF should send ALLOW_OFF_OPTION=true before LISTENING_MODE=OFF, and repeat on retry.
        val offDeferred = async { fsm.setListeningMode(ListeningMode.OFF) }
        runCurrent()

        assertEquals(2, transport.writtenPackets.size)
        assertArrayEquals(
            AacpPacketCodec.encodeControlCommand(ControlId.ALLOW_OFF_OPTION, true),
            transport.writtenPackets[0]
        )
        assertArrayEquals(
            AacpPacketCodec.encodeControlCommand(ControlId.LISTENING_MODE, ListeningMode.OFF),
            transport.writtenPackets[1]
        )

        // Let first 800ms attempt time out -> verify retry re-sends ALLOW_OFF_OPTION preflight!
        advanceTimeBy(800L)
        runCurrent()
        assertEquals(4, transport.writtenPackets.size)
        assertArrayEquals(
            AacpPacketCodec.encodeControlCommand(ControlId.ALLOW_OFF_OPTION, true),
            transport.writtenPackets[2]
        )
        assertArrayEquals(
            AacpPacketCodec.encodeControlCommand(ControlId.LISTENING_MODE, ListeningMode.OFF),
            transport.writtenPackets[3]
        )

        // ACK OFF on retry 1.
        transport.emitRead(AacpPacketCodec.encodeControlCommand(ControlId.LISTENING_MODE, ListeningMode.OFF))
        runCurrent()
        assertTrue(offDeferred.await() is CommandResult.Confirmed)

        // ListeningMode.ADAPTIVE should send SOURCE_FEATURE_CAPABILITIES before LISTENING_MODE=ADAPTIVE.
        transport.writtenPackets.clear()
        val adaptiveDeferred = async { fsm.setListeningMode(ListeningMode.ADAPTIVE) }
        runCurrent()

        assertEquals(2, transport.writtenPackets.size)
        assertArrayEquals(AacpPacketCodec.encodeSourceFeatureCapabilities(), transport.writtenPackets[0])
        assertArrayEquals(
            AacpPacketCodec.encodeControlCommand(ControlId.LISTENING_MODE, ListeningMode.ADAPTIVE),
            transport.writtenPackets[1]
        )

        transport.emitRead(AacpPacketCodec.encodeControlCommand(ControlId.LISTENING_MODE, ListeningMode.ADAPTIVE))
        runCurrent()
        assertTrue(adaptiveDeferred.await() is CommandResult.Confirmed)

        fsm.disconnect()
        runCurrent()
    }

    @Test
    fun testReaderEofExitsCleanlyAndReconnectsWithExponentialBackoffMax3Times() = runTest {
        val createdTransports = mutableListOf<FakeAacpTransport>()
        val fsm = ConnectionStateMachine(
            scope = this,
            clockElapsedMs = { testScheduler.currentTime }
        )

        fsm.startSession {
            val attempt = createdTransports.size
            val transport = FakeAacpTransport(
                connectException = if (attempt > 0) IOException("ACL page timeout #$attempt") else null
            )
            createdTransports.add(transport)
            transport
        }
        runCurrent()

        // First transport connects and reaches READY.
        createdTransports[0].emitRead(hex("040004000400010401640201"))
        runCurrent()
        assertEquals(ConnectionPhase.READY, fsm.connectionPhase.value)

        // Queue a command that won't be ACKed before EOF -> must fail cleanly with TransportError.
        val pendingCmd = async { fsm.setListeningMode(ListeningMode.ANC) }
        runCurrent()

        // Emit EOF -> exits reader loop, closes transport, cancels command, enters RECONNECTING.
        createdTransports[0].emitEof()
        runCurrent()

        val cmdResult = pendingCmd.await()
        assertTrue(cmdResult is CommandResult.TransportError)
        assertEquals(1, createdTransports[0].closeCount)
        assertEquals(ConnectionPhase.RECONNECTING, fsm.connectionPhase.value)
        assertEquals(1, createdTransports.size)

        // Attempt 1 after 500ms backoff
        advanceTimeBy(499L)
        runCurrent()
        assertEquals(1, createdTransports.size)
        advanceTimeBy(1L)
        runCurrent()
        assertEquals(2, createdTransports.size)
        assertEquals(ConnectionPhase.RECONNECTING, fsm.connectionPhase.value)

        // Attempt 2 after 1000ms backoff
        advanceTimeBy(999L)
        runCurrent()
        assertEquals(2, createdTransports.size)
        advanceTimeBy(1L)
        runCurrent()
        assertEquals(3, createdTransports.size)
        assertEquals(ConnectionPhase.RECONNECTING, fsm.connectionPhase.value)

        // Attempt 3 after 2000ms backoff -> fails and settles to DISCONNECTED with no further retries.
        advanceTimeBy(1999L)
        runCurrent()
        assertEquals(3, createdTransports.size)
        advanceTimeBy(1L)
        runCurrent()
        assertEquals(4, createdTransports.size)
        assertEquals(ConnectionPhase.DISCONNECTED, fsm.connectionPhase.value)

        // Advancing further must not spawn additional attempts (and runTest verifies zero dangling coroutines).
        advanceTimeBy(10_000L)
        runCurrent()
        assertEquals(4, createdTransports.size)
        assertEquals(ConnectionPhase.DISCONNECTED, fsm.connectionPhase.value)
    }

    @Test
    fun testPacketRingBufferNeverExceeds256EntriesAndKeepsNewest() = runTest {
        val ring = PacketRingBuffer(capacity = 256)
        for (i in 0 until 1000) {
            ring.append(
                PacketLogEntry(
                    timestampElapsedMs = i.toLong(),
                    direction = if (i % 2 == 0) PacketDirection.TX else PacketDirection.RX,
                    opcodeHex = "0x09",
                    rawHex = i.toString()
                )
            )
        }

        val snapshot = ring.snapshot()
        assertEquals(256, snapshot.size)
        assertEquals(744L, snapshot.first().timestampElapsedMs)
        assertEquals("744", snapshot.first().rawHex)
        assertEquals(999L, snapshot.last().timestampElapsedMs)
        assertEquals("999", snapshot.last().rawHex)

        ring.clear()
        assertTrue(ring.snapshot().isEmpty())

        // Also verify ConnectionStateMachine diagnostics StateFlow stays capped at 256.
        val transport = FakeAacpTransport()
        val fsm = ConnectionStateMachine(
            scope = this,
            clockElapsedMs = { testScheduler.currentTime }
        )
        fsm.startSession { transport }
        runCurrent()
        transport.emitRead(hex("040004000400010401640201"))
        runCurrent()

        val packet = AacpPacketCodec.encodeControlCommand(ControlId.AUTO_ANC_STRENGTH, 50)
        repeat(300) {
            fsm.sendFireAndForget(packet)
        }
        assertEquals(256, fsm.diagnostics.value.size)

        fsm.disconnect()
        runCurrent()
    }

    @Test
    fun testInformationPacketReassemblesAcrossSplitReadsAndSingleReadFlushes() = runTest {
        val transport = FakeAacpTransport()
        val fsm = ConnectionStateMachine(
            scope = this,
            clockElapsedMs = { testScheduler.currentTime }
        )
        val receivedEvents = Collections.synchronizedList(mutableListOf<AacpEvent>())
        val collectJob = launch {
            fsm.events.take(2).toList(receivedEvents)
        }

        fsm.startSession { transport }
        runCurrent()

        // Split an INFORMATION (0x1D) packet across two reads -> must NOT flush mid-packet!
        val infoPacket = buildInformationPacket(
            name = "Alex's Pro 3",
            modelNumber = "A3063",
            version3 = "9.1.0"
        )
        val splitPoint = 24
        transport.emitRead(infoPacket.copyOfRange(0, splitPoint))
        advanceTimeBy(10L)
        runCurrent()
        assertEquals(ConnectionPhase.HANDSHAKING, fsm.connectionPhase.value)
        assertEquals(0, receivedEvents.size)

        // Deliver second half -> reassembled INFORMATION flushes cleanly and moves FSM to READY.
        transport.emitRead(infoPacket.copyOfRange(splitPoint, infoPacket.size))
        runCurrent()
        assertEquals(ConnectionPhase.READY, fsm.connectionPhase.value)
        assertEquals(1, receivedEvents.size)
        val infoEvent = receivedEvents[0] as AacpEvent.DeviceInfo
        assertEquals("Alex's Pro 3", infoEvent.metadata.name)
        assertEquals("A3063", infoEvent.metadata.modelNumber)
        assertEquals("9.1.0", infoEvent.metadata.version3)

        // Variable-length unknown opcode emitted alone in one read should flush after short idle.
        val customVarPacket = byteArrayOf(0x04, 0x00, 0x04, 0x00, 0x7E, 0x00, 0x01, 0x02)
        transport.emitRead(customVarPacket)
        advanceUntilIdle()
        assertEquals(2, receivedEvents.size)
        val unknownEvent = receivedEvents[1] as AacpEvent.Unknown
        assertEquals(0x7E.toByte(), unknownEvent.opcode)
        assertArrayEquals(customVarPacket, unknownEvent.raw)

        collectJob.join()
        fsm.disconnect()
        runCurrent()
    }

    @Test
    fun testExplicitDisconnectCancelsReconnectingImmediatelyWithZeroRetries() = runTest {
        val createdTransports = mutableListOf<FakeAacpTransport>()
        val fsm = ConnectionStateMachine(
            scope = this,
            clockElapsedMs = { testScheduler.currentTime }
        )

        fsm.startSession {
            FakeAacpTransport().also { createdTransports.add(it) }
        }
        runCurrent()
        createdTransports[0].emitRead(hex("040004000400010401640201"))
        runCurrent()
        assertEquals(ConnectionPhase.READY, fsm.connectionPhase.value)

        // Trigger EOF -> enters RECONNECTING (waiting 500ms), then call disconnect() explicitly.
        createdTransports[0].emitEof()
        runCurrent()
        assertEquals(ConnectionPhase.RECONNECTING, fsm.connectionPhase.value)

        fsm.disconnect()
        runCurrent()
        assertEquals(ConnectionPhase.DISCONNECTED, fsm.connectionPhase.value)

        advanceTimeBy(10_000L)
        runCurrent()
        assertEquals(1, createdTransports.size)
        assertEquals(ConnectionPhase.DISCONNECTED, fsm.connectionPhase.value)
        assertEquals(AacpOpcodes.CONTROL_COMMAND, 0x09.toByte())
    }

    @Test
    fun testCommandQueueIgnoresMismatchedEchoMatchesZeroValueAndRemainsReusableAfterCancelAll() = runTest {
        val written = mutableListOf<ByteArray>()
        val queue = AacpCommandQueue(
            scope = this,
            writePacket = { packet ->
                written.add(packet.copyOf())
                true
            }
        )

        // Zero payload [0x00] matches 4-byte padded hardware echo [0x00, 0x00, 0x00, 0x00]
        // while rejecting mismatched ControlId or non-matching values.
        val zeroDeferred = async {
            queue.sendVerified(ControlId.AUTO_ANC_STRENGTH, byteArrayOf(0x00))
        }
        runCurrent()
        assertEquals(1, written.size)

        // Wrong ControlId -> ignored
        queue.onControlEcho(ControlCommand(ControlId.LISTENING_MODE, byteArrayOf(0x00, 0x00, 0x00, 0x00)))
        // Wrong value -> ignored
        queue.onControlEcho(ControlCommand(ControlId.AUTO_ANC_STRENGTH, byteArrayOf(0x32, 0x00, 0x00, 0x00)))
        runCurrent()
        assertFalse(zeroDeferred.isCompleted)

        // Exact matching zero value -> confirmed
        queue.onControlEcho(ControlCommand(ControlId.AUTO_ANC_STRENGTH, byteArrayOf(0x00, 0x00, 0x00, 0x00)))
        runCurrent()
        val zeroResult = zeroDeferred.await() as CommandResult.Confirmed
        assertArrayEquals(byteArrayOf(0x00, 0x00, 0x00, 0x00), zeroResult.echoedValue)

        // Cancel in-flight + queued commands cleanly, then verify queue still works afterwards.
        val firstCancelled = async { queue.sendVerified(ControlId.LISTENING_MODE, byteArrayOf(0x02)) }
        val secondCancelled = async { queue.sendVerified(ControlId.LISTENING_MODE, byteArrayOf(0x03)) }
        runCurrent()
        queue.cancelAll("Link lost")
        runCurrent()

        assertEquals(CommandResult.TransportError("Link lost"), firstCancelled.await())
        assertEquals(CommandResult.TransportError("Link lost"), secondCancelled.await())

        val recovered = async { queue.sendVerified(ControlId.ALLOW_OFF_OPTION, byteArrayOf(0x01)) }
        runCurrent()
        queue.onControlEcho(ControlCommand(ControlId.ALLOW_OFF_OPTION, byteArrayOf(0x01, 0x00, 0x00, 0x00)))
        runCurrent()
        assertTrue(recovered.await() is CommandResult.Confirmed)
    }

    @Test
    fun testIoExceptionAndCoalescedBudRoleUpdatePrimarySide() = runTest {
        val createdTransports = mutableListOf<FakeAacpTransport>()
        val fsm = ConnectionStateMachine(
            scope = this,
            clockElapsedMs = { testScheduler.currentTime }
        )
        val events = Collections.synchronizedList(mutableListOf<AacpEvent>())
        val collectJob = launch {
            fsm.events.take(3).toList(events)
        }

        fsm.startSession {
            val attempt = createdTransports.size
            FakeAacpTransport(
                connectException = if (attempt > 0) IOException("Socket reset") else null
            ).also { createdTransports.add(it) }
        }
        runCurrent()

        // Coalesce BatteryInfo (fixed) + BudRole(primaryIsLeft = false) (variable) in one chunk!
        val battery = hex("040004000400010401640201")
        val budRoleRightPrimary = hex("0400040008000201")
        createdTransports[0].emitRead(battery + budRoleRightPrimary)
        advanceTimeBy(50L)
        runCurrent()

        // EarDetection after BudRole(primaryIsLeft=false): primary=IN_EAR(0x00), secondary=OUT_OF_EAR(0x01)
        // means right=IN_EAR, left=OUT_OF_EAR.
        createdTransports[0].emitRead(hex("0400040006000001"))
        runCurrent()

        collectJob.join()
        assertTrue(events[0] is AacpEvent.BatteryInfo)
        assertEquals(AacpEvent.BudRole(primaryIsLeft = false), events[1])
        assertEquals(
            AacpEvent.EarDetection(left = EarPlacement.OUT_OF_EAR, right = EarPlacement.IN_EAR),
            events[2]
        )

        // IOException during read triggers transport close + 3 reconnect attempts -> DISCONNECTED.
        createdTransports[0].emitError(IOException("L2CAP link supervision timeout"))
        advanceUntilIdle()
        assertEquals(1, createdTransports[0].closeCount)
        assertEquals(4, createdTransports.size)
        assertEquals(ConnectionPhase.DISCONNECTED, fsm.connectionPhase.value)
    }

    private class FakeAacpTransport(
        private val connectException: IOException? = null
    ) : AacpTransport {
        private sealed interface ReadAction {
            data class Chunk(val bytes: ByteArray) : ReadAction
            data object Eof : ReadAction
            data class Error(val cause: IOException) : ReadAction
        }

        private val inbound = Channel<ReadAction>(Channel.UNLIMITED)
        val writtenPackets: MutableList<ByteArray> = Collections.synchronizedList(mutableListOf())
        var closeCount: Int = 0
            private set

        @Volatile
        override var isConnected: Boolean = false
            private set

        fun emitRead(bytes: ByteArray) {
            inbound.trySend(ReadAction.Chunk(bytes.copyOf()))
        }

        fun emitEof() {
            inbound.trySend(ReadAction.Eof)
        }

        fun emitError(cause: IOException) {
            inbound.trySend(ReadAction.Error(cause))
        }

        override suspend fun connect() {
            connectException?.let { throw it }
            isConnected = true
        }

        override suspend fun read(buffer: ByteArray): Int {
            if (!isConnected) throw IOException("Transport not connected")
            val action = try {
                inbound.receive()
            } catch (_: ClosedReceiveChannelException) {
                throw IOException("Transport closed")
            }
            return when (action) {
                is ReadAction.Chunk -> {
                    val count = minOf(buffer.size, action.bytes.size)
                    action.bytes.copyInto(buffer, destinationOffset = 0, startIndex = 0, endIndex = count)
                    count
                }
                ReadAction.Eof -> -1
                is ReadAction.Error -> throw action.cause
            }
        }

        override suspend fun write(packet: ByteArray) {
            if (!isConnected) throw IOException("Transport not connected")
            writtenPackets.add(packet.copyOf())
        }

        override fun close() {
            isConnected = false
            closeCount++
            inbound.close(IOException("Transport closed"))
        }
    }

    private fun buildInformationPacket(
        name: String,
        modelNumber: String,
        version3: String
    ): ByteArray {
        val header = byteArrayOf(0x04, 0x00, 0x04, 0x00, 0x1D, 0x00, 0x01, 0x00)
        val strings = listOf(
            name,
            modelNumber,
            "Apple Inc.",
            "SERIAL123",
            "9A123",
            "9A123",
            "1.0.0",
            "174.1.0",
            "LEFT123",
            "RIGHT123",
            version3
        )
        val body = strings.fold(ByteArray(0)) { acc, s ->
            acc + s.toByteArray(Charsets.UTF_8) + byteArrayOf(0x00)
        }
        return header + body
    }

    private fun hex(s: String): ByteArray {
        val clean = s.replace(" ", "")
        return ByteArray(clean.length / 2) { idx ->
            clean.substring(idx * 2, idx * 2 + 2).toInt(16).toByte()
        }
    }
}
