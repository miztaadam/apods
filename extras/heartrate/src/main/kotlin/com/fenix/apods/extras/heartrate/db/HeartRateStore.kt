package com.fenix.apods.extras.heartrate.db

import android.content.Context
import androidx.room.Dao
import androidx.room.Database
import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Index
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.PrimaryKey
import androidx.room.Query
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.withTransaction
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map

/** Domain record representing a single optical heart-rate sample in BPM. */
data class HeartRateSampleRecord(
    val id: Long = 0L,
    val sessionId: Long,
    val bpm: Int,
    val timestampEpochMs: Long,
    val syncedToHealthConnect: Boolean = false
)

/** Aggregated summary for a recorded heart-rate monitoring session. */
data class HeartRateSessionSummary(
    val sessionId: Long,
    val startedAtEpochMs: Long,
    val endedAtEpochMs: Long?,
    val minBpm: Int,
    val avgBpm: Int,
    val maxBpm: Int,
    val sampleCount: Int
)

/** Persistence contract allowing pure-JVM fakes in unit tests and Room/SQLite in production. */
interface HeartRateRepository {
    suspend fun startSession(startedAtEpochMs: Long): Long
    suspend fun endSession(sessionId: Long, endedAtEpochMs: Long)
    suspend fun closeOrphanedSessions(fallbackEndedAtEpochMs: Long) = Unit
    suspend fun insertSample(sample: HeartRateSampleRecord): Long
    fun observeRecentSamples(limit: Int): Flow<List<HeartRateSampleRecord>>
    fun observeSessions(limit: Int): Flow<List<HeartRateSessionSummary>>
    fun observeUnsyncedCount(): Flow<Int>
    suspend fun getUnsyncedSamples(): List<HeartRateSampleRecord>
    suspend fun markSynced(ids: List<Long>)
}

@Entity(tableName = "heart_rate_sessions")
data class HeartRateSessionEntity(
    @PrimaryKey(autoGenerate = true)
    val sessionId: Long = 0L,
    val startedAtEpochMs: Long,
    val endedAtEpochMs: Long? = null
)

@Entity(
    tableName = "heart_rate_samples",
    foreignKeys = [
        ForeignKey(
            entity = HeartRateSessionEntity::class,
            parentColumns = ["sessionId"],
            childColumns = ["sessionId"],
            onDelete = ForeignKey.CASCADE
        )
    ],
    indices = [
        Index(value = ["sessionId"]),
        Index(value = ["timestampEpochMs"]),
        Index(value = ["syncedToHealthConnect"])
    ]
)
data class HeartRateSampleEntity(
    @PrimaryKey(autoGenerate = true)
    val id: Long = 0L,
    val sessionId: Long,
    val bpm: Int,
    val timestampEpochMs: Long,
    val syncedToHealthConnect: Boolean = false
)

@Dao
interface HeartRateDao {
    @Insert
    suspend fun insertSession(session: HeartRateSessionEntity): Long

    @Query("UPDATE heart_rate_sessions SET endedAtEpochMs = :endedAtEpochMs WHERE sessionId = :sessionId")
    suspend fun endSession(sessionId: Long, endedAtEpochMs: Long)

    @Query(
        """
        UPDATE heart_rate_sessions
        SET endedAtEpochMs = COALESCE(
            (SELECT MAX(timestampEpochMs) FROM heart_rate_samples WHERE sessionId = heart_rate_sessions.sessionId),
            startedAtEpochMs,
            :fallbackEndedAtEpochMs
        )
        WHERE endedAtEpochMs IS NULL
        """
    )
    suspend fun closeOrphanedSessions(fallbackEndedAtEpochMs: Long)

    @Insert(onConflict = OnConflictStrategy.ABORT)
    suspend fun insertSample(sample: HeartRateSampleEntity): Long

    @Query(
        """
        SELECT id, sessionId, bpm, timestampEpochMs, syncedToHealthConnect
        FROM heart_rate_samples
        ORDER BY timestampEpochMs DESC, id DESC
        LIMIT :limit
        """
    )
    fun observeRecentSamples(limit: Int): Flow<List<HeartRateSampleEntity>>

    @Query(
        """
        SELECT
            sess.sessionId AS sessionId,
            sess.startedAtEpochMs AS startedAtEpochMs,
            sess.endedAtEpochMs AS endedAtEpochMs,
            COALESCE(MIN(samp.bpm), 0) AS minBpm,
            CASE WHEN COUNT(samp.id) > 0 THEN (SUM(samp.bpm) / COUNT(samp.id)) ELSE 0 END AS avgBpm,
            COALESCE(MAX(samp.bpm), 0) AS maxBpm,
            COUNT(samp.id) AS sampleCount
        FROM heart_rate_sessions AS sess
        LEFT JOIN heart_rate_samples AS samp ON samp.sessionId = sess.sessionId
        GROUP BY sess.sessionId
        ORDER BY sess.startedAtEpochMs DESC, sess.sessionId DESC
        LIMIT :limit
        """
    )
    fun observeSessions(limit: Int): Flow<List<HeartRateSessionSummary>>

    @Query("SELECT COUNT(*) FROM heart_rate_samples WHERE syncedToHealthConnect = 0")
    fun observeUnsyncedCount(): Flow<Int>

    @Query(
        """
        SELECT id, sessionId, bpm, timestampEpochMs, syncedToHealthConnect
        FROM heart_rate_samples
        WHERE syncedToHealthConnect = 0
        ORDER BY timestampEpochMs ASC, id ASC
        """
    )
    suspend fun getUnsyncedSamples(): List<HeartRateSampleEntity>

    @Query("UPDATE heart_rate_samples SET syncedToHealthConnect = 1 WHERE id IN (:ids)")
    suspend fun markSyncedChunk(ids: List<Long>)
}

@Database(
    entities = [HeartRateSessionEntity::class, HeartRateSampleEntity::class],
    version = 1,
    exportSchema = false
)
abstract class HeartRateDatabase : RoomDatabase() {
    abstract fun heartRateDao(): HeartRateDao

    companion object {
        private const val DB_NAME = "apods_heart_rate.db"

        @Volatile
        private var instance: HeartRateDatabase? = null

        fun getInstance(context: Context): HeartRateDatabase =
            instance ?: synchronized(this) {
                instance ?: Room.databaseBuilder(
                    context.applicationContext,
                    HeartRateDatabase::class.java,
                    DB_NAME
                ).build().also { instance = it }
            }
    }
}

/** Room-backed [HeartRateRepository] wrapping [HeartRateDatabase] and [HeartRateDao]. */
class RoomHeartRateRepository(
    private val database: HeartRateDatabase
) : HeartRateRepository {

    private val dao: HeartRateDao = database.heartRateDao()

    override suspend fun startSession(startedAtEpochMs: Long): Long =
        dao.insertSession(HeartRateSessionEntity(startedAtEpochMs = startedAtEpochMs))

    override suspend fun endSession(sessionId: Long, endedAtEpochMs: Long) {
        dao.endSession(sessionId = sessionId, endedAtEpochMs = endedAtEpochMs)
    }

    override suspend fun closeOrphanedSessions(fallbackEndedAtEpochMs: Long) {
        dao.closeOrphanedSessions(fallbackEndedAtEpochMs = fallbackEndedAtEpochMs)
    }

    override suspend fun insertSample(sample: HeartRateSampleRecord): Long =
        dao.insertSample(
            HeartRateSampleEntity(
                id = sample.id,
                sessionId = sample.sessionId,
                bpm = sample.bpm,
                timestampEpochMs = sample.timestampEpochMs,
                syncedToHealthConnect = sample.syncedToHealthConnect
            )
        )

    override fun observeRecentSamples(limit: Int): Flow<List<HeartRateSampleRecord>> =
        dao.observeRecentSamples(limit).map { entities ->
            entities.map { entity -> entity.toRecord() }
        }

    override fun observeSessions(limit: Int): Flow<List<HeartRateSessionSummary>> =
        dao.observeSessions(limit)

    override fun observeUnsyncedCount(): Flow<Int> = dao.observeUnsyncedCount()

    override suspend fun getUnsyncedSamples(): List<HeartRateSampleRecord> =
        dao.getUnsyncedSamples().map { entity -> entity.toRecord() }

    override suspend fun markSynced(ids: List<Long>) {
        if (ids.isEmpty()) return
        database.withTransaction {
            for (chunk in ids.chunked(SQLITE_MAX_BIND_CHUNK)) {
                dao.markSyncedChunk(chunk)
            }
        }
    }

    private fun HeartRateSampleEntity.toRecord(): HeartRateSampleRecord =
        HeartRateSampleRecord(
            id = id,
            sessionId = sessionId,
            bpm = bpm,
            timestampEpochMs = timestampEpochMs,
            syncedToHealthConnect = syncedToHealthConnect
        )

    private companion object {
        const val SQLITE_MAX_BIND_CHUNK = 500
    }
}
