package com.fenix.apods.extras.heartrate

import android.content.Context
import android.content.Intent
import android.provider.Settings
import androidx.activity.result.contract.ActivityResultContract
import androidx.core.net.toUri
import androidx.health.connect.client.HealthConnectClient
import androidx.health.connect.client.PermissionController
import androidx.health.connect.client.permission.HealthPermission
import androidx.health.connect.client.records.HeartRateRecord
import androidx.health.connect.client.records.metadata.Device
import androidx.health.connect.client.records.metadata.Metadata
import com.fenix.apods.extras.heartrate.db.HeartRateSampleRecord
import kotlinx.coroutines.CancellationException
import java.time.Instant
import java.time.ZoneId

sealed interface SyncResult {
    data class Success(val syncedCount: Int) : SyncResult
    data object Unavailable : SyncResult
    data object PermissionDenied : SyncResult
    data object NothingToSync : SyncResult
    data class Failed(val reason: String) : SyncResult
}

/** Bridge abstracting Android Health Connect calls so controller tests stay pure JVM. */
interface HealthConnectClientBridge {
    fun isAvailable(): Boolean
    suspend fun hasWritePermission(): Boolean
    suspend fun writeHeartRateSamples(samples: List<HeartRateSampleRecord>): Result<Int>
}

/**
 * Production Health Connect client integration writing [HeartRateRecord] batches safely.
 * Never throws or crashes the caller if Health Connect is missing, disabled, or revoked.
 */
class AndroidHealthConnectSync(
    private val context: Context
) : HealthConnectClientBridge {

    fun sdkStatus(): Int = try {
        HealthConnectClient.getSdkStatus(context)
    } catch (_: Throwable) {
        HealthConnectClient.SDK_UNAVAILABLE
    }

    override fun isAvailable(): Boolean = sdkStatus() == HealthConnectClient.SDK_AVAILABLE

    override suspend fun hasWritePermission(): Boolean {
        if (!isAvailable()) return false
        return try {
            val client = HealthConnectClient.getOrCreate(context)
            val granted = client.permissionController.getGrantedPermissions()
            WRITE_HEART_RATE_PERMISSION in granted
        } catch (ce: CancellationException) {
            throw ce
        } catch (_: Throwable) {
            false
        }
    }

    override suspend fun writeHeartRateSamples(samples: List<HeartRateSampleRecord>): Result<Int> {
        if (samples.isEmpty()) return Result.success(0)
        if (!isAvailable()) {
            return Result.failure(IllegalStateException("Health Connect is unavailable on this device"))
        }
        return try {
            val client = HealthConnectClient.getOrCreate(context)
            val granted = client.permissionController.getGrantedPermissions()
            if (WRITE_HEART_RATE_PERMISSION !in granted) {
                return Result.failure(SecurityException("Health Connect WRITE_HEART_RATE permission not granted"))
            }

            val zoneRules = ZoneId.systemDefault().rules
            val device = Device(
                type = Device.TYPE_UNKNOWN,
                manufacturer = "Apple",
                model = "AirPods Pro 3"
            )

            val records = buildList {
                val bySession = samples.groupBy { it.sessionId }
                for ((sessionId, sessionSamples) in bySession) {
                    val sorted = sessionSamples.sortedWith(
                        compareBy<HeartRateSampleRecord> { it.timestampEpochMs }
                            .thenBy { it.id }
                    )
                    sorted.chunked(MAX_SAMPLES_PER_RECORD).forEachIndexed { chunkIndex, chunk ->
                        val startInstant = Instant.ofEpochMilli(chunk.first().timestampEpochMs)
                        val rawEndInstant = Instant.ofEpochMilli(chunk.last().timestampEpochMs)
                        val endInstant = if (rawEndInstant.isAfter(startInstant)) {
                            rawEndInstant
                        } else {
                            startInstant.plusMillis(1L)
                        }

                        val hcSamples = chunk.map { sample ->
                            HeartRateRecord.Sample(
                                time = Instant.ofEpochMilli(sample.timestampEpochMs),
                                beatsPerMinute = sample.bpm.coerceIn(1, 300).toLong()
                            )
                        }

                        val metadata = Metadata.activelyRecorded(
                            device = device,
                            clientRecordId = "apods-hr-$sessionId-$chunkIndex-${chunk.first().id}"
                        )

                        add(
                            HeartRateRecord(
                                startTime = startInstant,
                                startZoneOffset = zoneRules.getOffset(startInstant),
                                endTime = endInstant,
                                endZoneOffset = zoneRules.getOffset(endInstant),
                                samples = hcSamples,
                                metadata = metadata
                            )
                        )
                    }
                }
            }

            for (batch in records.chunked(MAX_RECORDS_PER_INSERT)) {
                client.insertRecords(batch)
            }
            Result.success(samples.size)
        } catch (ce: CancellationException) {
            throw ce
        } catch (t: Throwable) {
            Result.failure(t)
        }
    }

    companion object {
        private const val MAX_SAMPLES_PER_RECORD = 500
        private const val MAX_RECORDS_PER_INSERT = 50
        private const val HEALTH_CONNECT_PROVIDER_PACKAGE = "com.google.android.apps.healthdata"

        val WRITE_HEART_RATE_PERMISSION: String =
            HealthPermission.getWritePermission(HeartRateRecord::class)

        fun createPermissionContract(): ActivityResultContract<Set<String>, Set<String>> =
            PermissionController.createRequestPermissionResultContract()

        fun createManageHealthConnectIntent(context: Context): Intent {
            val status = try {
                HealthConnectClient.getSdkStatus(context)
            } catch (_: Throwable) {
                HealthConnectClient.SDK_UNAVAILABLE
            }
            val fallback = Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS).apply {
                data = "package:${context.packageName}".toUri()
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            val preferred = when (status) {
                HealthConnectClient.SDK_AVAILABLE ->
                    Intent(HealthConnectClient.ACTION_HEALTH_CONNECT_SETTINGS).apply {
                        addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    }

                HealthConnectClient.SDK_UNAVAILABLE_PROVIDER_UPDATE_REQUIRED ->
                    Intent(Intent.ACTION_VIEW).apply {
                        data = "market://details?id=$HEALTH_CONNECT_PROVIDER_PACKAGE".toUri()
                        addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    }

                else -> return fallback
            }
            val canResolve = runCatching {
                context.packageManager.resolveActivity(preferred, 0) != null
            }.getOrDefault(false)
            return if (canResolve) preferred else fallback
        }
    }
}
