package com.fenix.apods.extras.audiopro

import android.app.Activity
import android.content.ClipData
import android.content.Context
import android.content.Intent
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import androidx.compose.runtime.Immutable
import androidx.core.content.FileProvider
import com.fenix.apods.engine.ApodsEngine
import com.fenix.apods.engine.MicStreamAcquireResult
import com.fenix.apods.engine.store.ApodsSnapshot
import com.fenix.apods.engine.transport.ConnectionPhase
import com.fenix.apods.protocol.aacp.AacpEvent
import com.fenix.apods.protocol.aacp.MicAccessUnit
import com.fenix.apods.protocol.aacp.MicrophoneFrameParser
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileInputStream
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.atomic.AtomicInteger

/** Transport abstraction decoupling [WavRecorder] from Android [ApodsEngine] for tests. */
interface RecorderTransport {
    val snapshot: StateFlow<ApodsSnapshot>
    val events: SharedFlow<AacpEvent>
    suspend fun sendPacket(raw: ByteArray): Boolean

    suspend fun acquireMicStream(owner: String): MicStreamAcquireResult =
        if (sendPacket(MicrophoneFrameParser.encodeStartStream())) {
            MicStreamAcquireResult.Acquired
        } else {
            MicStreamAcquireResult.TransportFailed
        }

    suspend fun releaseMicStream(owner: String, sendStopPacket: Boolean = true): Boolean =
        if (sendStopPacket) sendPacket(MicrophoneFrameParser.encodeStopStream()) else true

    fun currentMicStreamOwner(): String? = null
}

class EngineRecorderTransport(
    private val engine: ApodsEngine
) : RecorderTransport {
    override val snapshot: StateFlow<ApodsSnapshot> = engine.snapshot
    override val events: SharedFlow<AacpEvent> = engine.events
    override suspend fun sendPacket(raw: ByteArray): Boolean = engine.sendFireAndForget(raw)
    override suspend fun acquireMicStream(owner: String): MicStreamAcquireResult =
        engine.acquireMicStream(owner)

    override suspend fun releaseMicStream(owner: String, sendStopPacket: Boolean): Boolean =
        engine.releaseMicStream(owner, sendStopPacket)

    override fun currentMicStreamOwner(): String? = engine.currentMicStreamOwner()
}

@Immutable
data class SavedRecording(
    val id: String,
    val fileName: String,
    val filePath: String,
    val sizeBytes: Long,
    val durationMs: Long,
    val createdAtEpochMs: Long
)

@Immutable
data class WavRecorderUiState(
    val isAirPodsReady: Boolean = false,
    val isRecording: Boolean = false,
    val elapsedMs: Long = 0L,
    val currentLevel: Float = 0f,
    val waveformBars: List<Float> = emptyList(),
    val playingFileId: String? = null,
    val recordings: List<SavedRecording> = emptyList(),
    val statusMessage: String? = null
)

/** Storage and playback ports enabling pure-JVM testing of [WavRecorder]. */
interface RecordingSessionWriter {
    fun appendPcm(pcmBytes: ByteArray)
    fun finish(): SavedRecording?
    fun abort()
}

interface RecordingStorage {
    fun openSession(fileName: String, createdAtEpochMs: Long): RecordingSessionWriter
    fun listRecordings(): List<SavedRecording>
    fun deleteRecording(recording: SavedRecording): Boolean
}

interface WavAudioPlayer {
    suspend fun playWavFile(filePath: String)
    fun stop()
}

class AndroidRecordingStorage(context: Context) : RecordingStorage {
    private val recordingsDir = File(context.applicationContext.filesDir, RECORDINGS_DIR_NAME)

    override fun openSession(fileName: String, createdAtEpochMs: Long): RecordingSessionWriter {
        if (!recordingsDir.exists()) {
            recordingsDir.mkdirs()
        }
        val target = resolveUniqueTargetFile(recordingsDir, fileName)
        return WavFileSessionWriter(target, createdAtEpochMs)
    }

    private fun resolveUniqueTargetFile(dir: File, fileName: String): File {
        var candidate = File(dir, fileName)
        if (!candidate.exists()) return candidate
        val dotIdx = fileName.lastIndexOf('.')
        val base = if (dotIdx > 0) fileName.substring(0, dotIdx) else fileName
        val ext = if (dotIdx > 0) fileName.substring(dotIdx) else ""
        var suffix = 1
        while (candidate.exists()) {
            candidate = File(dir, "${base}_$suffix$ext")
            suffix++
        }
        return candidate
    }

    override fun listRecordings(): List<SavedRecording> {
        if (!recordingsDir.exists()) return emptyList()
        val files = recordingsDir.listFiles { file ->
            file.isFile && file.name.endsWith(".wav", ignoreCase = true)
        } ?: return emptyList()
        return files.sortedByDescending { it.lastModified() }.map { file ->
            val size = file.length()
            val pcmBytes = (size - WavRecorder.WAV_HEADER_SIZE).coerceAtLeast(0L)
            SavedRecording(
                id = file.absolutePath,
                fileName = file.name,
                filePath = file.absolutePath,
                sizeBytes = size,
                durationMs = WavRecorder.computeDurationMs(pcmBytes),
                createdAtEpochMs = file.lastModified()
            )
        }
    }

    override fun deleteRecording(recording: SavedRecording): Boolean {
        val file = File(recording.filePath)
        return !file.exists() || file.delete()
    }

    private class WavFileSessionWriter(
        private val file: File,
        private val createdAtEpochMs: Long
    ) : RecordingSessionWriter {
        private val raf = RandomAccessFile(file, "rw")
        private var dataBytes: Long = 0L
        private var closed: Boolean = false

        init {
            raf.setLength(0L)
            raf.write(WavRecorder.buildWavHeader(0))
        }

        override fun appendPcm(pcmBytes: ByteArray) {
            if (closed || pcmBytes.isEmpty()) return
            raf.write(pcmBytes)
            dataBytes += pcmBytes.size.toLong()
        }

        override fun finish(): SavedRecording? {
            if (closed) return null
            closed = true
            return try {
                val clampedBytes = dataBytes.coerceAtMost(WavRecorder.MAX_WAV_DATA_BYTES.toLong()).toInt()
                raf.seek(0L)
                raf.write(WavRecorder.buildWavHeader(clampedBytes))
                raf.close()
                if (dataBytes <= 0L) {
                    file.delete()
                    null
                } else {
                    SavedRecording(
                        id = file.absolutePath,
                        fileName = file.name,
                        filePath = file.absolutePath,
                        sizeBytes = file.length(),
                        durationMs = WavRecorder.computeDurationMs(dataBytes),
                        createdAtEpochMs = createdAtEpochMs
                    )
                }
            } catch (t: Throwable) {
                runCatching { raf.close() }
                throw t
            }
        }

        override fun abort() {
            if (closed) return
            closed = true
            runCatching { raf.close() }
            runCatching {
                if (dataBytes <= 0L) file.delete()
            }
        }
    }

    companion object {
        const val RECORDINGS_DIR_NAME: String = "apods_recordings"
    }
}

class AndroidWavAudioPlayer(
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO
) : WavAudioPlayer {
    private val playMutex = Mutex()
    private val trackLock = Any()
    private var activeTrack: AudioTrack? = null

    @Volatile
    private var stopped = false

    override suspend fun playWavFile(filePath: String) = withContext(ioDispatcher) {
        playMutex.withLock {
            stopped = false
            val file = File(filePath)
            val fileLength = file.length()
            if (!file.exists() || fileLength <= WavRecorder.WAV_HEADER_SIZE) return@withLock

            FileInputStream(file).use { fis ->
                val header = ByteArray(WavRecorder.WAV_HEADER_SIZE)
                if (readFully(fis, header) < WavRecorder.WAV_HEADER_SIZE) return@withLock
                val (sampleRate, dataLength) = parseWavHeaderMetadata(header, fileLength)
                if (dataLength <= 0L) return@withLock

                val minBuf = AudioTrack.getMinBufferSize(
                    sampleRate,
                    AudioFormat.CHANNEL_OUT_MONO,
                    AudioFormat.ENCODING_PCM_16BIT
                ).coerceAtLeast(4096)

                val track = AudioTrack.Builder()
                    .setAudioAttributes(
                        AudioAttributes.Builder()
                            .setUsage(AudioAttributes.USAGE_MEDIA)
                            .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                            .build()
                    )
                    .setAudioFormat(
                        AudioFormat.Builder()
                            .setSampleRate(sampleRate)
                            .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                            .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                            .build()
                    )
                    .setBufferSizeInBytes(minBuf)
                    .setTransferMode(AudioTrack.MODE_STREAM)
                    .build()

                if (track.state != AudioTrack.STATE_INITIALIZED) {
                    runCatching { track.release() }
                    throw IllegalStateException("AudioTrack failed to initialize")
                }

                val abortedBeforeStart = synchronized(trackLock) {
                    if (stopped || !coroutineContext.isActive) {
                        true
                    } else {
                        activeTrack = track
                        false
                    }
                }
                if (abortedBeforeStart) {
                    runCatching { track.release() }
                    return@withLock
                }

                try {
                    track.play()
                    val chunkBuf = ByteArray(minBuf)
                    var remaining = dataLength
                    var bytesWrittenTotal = 0L
                    while (!stopped && coroutineContext.isActive && remaining > 0L) {
                        val toRead = minOf(chunkBuf.size.toLong(), remaining).toInt()
                        val read = fis.read(chunkBuf, 0, toRead)
                        if (read <= 0) break
                        var chunkOffset = 0
                        while (!stopped && coroutineContext.isActive && chunkOffset < read) {
                            val written = track.write(
                                chunkBuf,
                                chunkOffset,
                                read - chunkOffset,
                                AudioTrack.WRITE_BLOCKING
                            )
                            if (written <= 0) break
                            chunkOffset += written
                            bytesWrittenTotal += written.toLong()
                        }
                        if (chunkOffset < read) break
                        remaining -= read.toLong()
                    }

                    if (!stopped && coroutineContext.isActive && bytesWrittenTotal > 0L) {
                        val totalFrames = bytesWrittenTotal / 2L
                        // In MODE_STREAM, stop() marks end-of-stream so buffered audio drains cleanly.
                        runCatching { track.stop() }
                        waitForPlaybackHeadDrain(track, totalFrames, sampleRate)
                    }
                } finally {
                    synchronized(trackLock) {
                        if (activeTrack === track) activeTrack = null
                    }
                    runCatching { track.stop() }
                    runCatching { track.release() }
                }
            }
        }
    }

    override fun stop() {
        stopped = true
        synchronized(trackLock) {
            activeTrack?.let { track ->
                runCatching { track.pause() }
                runCatching { track.flush() }
            }
        }
    }

    private suspend fun waitForPlaybackHeadDrain(
        track: AudioTrack,
        totalFrames: Long,
        sampleRateHz: Int
    ) {
        val currentHead = runCatching { track.playbackHeadPosition.toLong() and 0xFFFF_FFFFL }.getOrDefault(totalFrames)
        val remainingFrames = (totalFrames - currentHead).coerceAtLeast(0L)
        if (remainingFrames == 0L) return

        val boundedWaitMs = ((remainingFrames * 1_000L) / sampleRateHz.coerceAtLeast(8_000) + 350L)
            .coerceIn(150L, 4_000L)
        var elapsedMs = 0L
        while (!stopped && elapsedMs < boundedWaitMs) {
            val head = runCatching { track.playbackHeadPosition.toLong() and 0xFFFF_FFFFL }.getOrDefault(totalFrames)
            if (head >= totalFrames) break
            delay(DRAIN_POLL_INTERVAL_MS)
            elapsedMs += DRAIN_POLL_INTERVAL_MS
        }
    }

    private fun readFully(fis: FileInputStream, dest: ByteArray): Int {
        var total = 0
        while (total < dest.size) {
            val read = fis.read(dest, total, dest.size - total)
            if (read <= 0) break
            total += read
        }
        return total
    }

    private fun parseWavHeaderMetadata(header: ByteArray, fileLength: Long): Pair<Int, Long> {
        if (header.size < WavRecorder.WAV_HEADER_SIZE) {
            return WavRecorder.SAMPLE_RATE_HZ to 0L
        }
        val buf = ByteBuffer.wrap(header).order(ByteOrder.LITTLE_ENDIAN)
        val sampleRate = buf.getInt(24).takeIf { it in 8_000..192_000 } ?: WavRecorder.SAMPLE_RATE_HZ
        val maxData = (fileLength - WavRecorder.WAV_HEADER_SIZE).coerceAtLeast(0L)
        val headerDataSize = buf.getInt(40).toLong().coerceIn(0L, maxData)
        return sampleRate to headerDataSize
    }

    private companion object {
        const val DRAIN_POLL_INTERVAL_MS: Long = 15L
    }
}

/**
 * 64kHz AAC-ELD Hi-Res Mic Recorder streaming AirPods `MICROPHONE_STREAM` (`0x58`) frames without
 * activating HFP SCO, preserving full stereo A2DP playback while saving standard RIFF WAV files.
 */
class WavRecorder(
    private val transport: RecorderTransport,
    private val storage: RecordingStorage,
    private val player: WavAudioPlayer,
    private val decoderFactory: () -> EldFrameDecoder,
    private val scope: CoroutineScope,
    private val clockEpochMs: () -> Long = System::currentTimeMillis,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO
) {
    constructor(
        context: Context,
        engine: ApodsEngine,
        scope: CoroutineScope
    ) : this(
        transport = EngineRecorderTransport(engine),
        storage = AndroidRecordingStorage(context),
        player = AndroidWavAudioPlayer(),
        decoderFactory = { EldAudioDecoder() },
        scope = scope
    )

    private val stateMutex = Mutex()
    private val recordingSessionToken = AtomicInteger(0)
    private val playbackToken = AtomicInteger(0)
    private val micFrameQueue = Channel<Pair<Int, List<MicAccessUnit>>>(Channel.UNLIMITED)

    private var activeWriter: RecordingSessionWriter? = null
    private var activeDecoder: EldFrameDecoder? = null
    private var recordingStartedAtMs: Long = 0L
    private var timerJob: Job? = null
    private var playbackJob: Job? = null

    private val _uiState = MutableStateFlow(
        WavRecorderUiState(
            isAirPodsReady = transport.snapshot.value.connectionPhase == ConnectionPhase.READY
        )
    )
    val uiState: StateFlow<WavRecorderUiState> = _uiState.asStateFlow()

    init {
        observeConnection()
        observeMicEvents()
        observeMicQueue()
        scope.launch(ioDispatcher) {
            refreshRecordingsNow()
        }
    }

    suspend fun startRecording(): Boolean = stateMutex.withLock {
        if (_uiState.value.isRecording) return@withLock true

        if (transport.snapshot.value.connectionPhase != ConnectionPhase.READY) {
            _uiState.update {
                it.copy(
                    isAirPodsReady = false,
                    statusMessage = "Connect AirPods Pro 3 before starting 64 kHz recording"
                )
            }
            return@withLock false
        }

        val currentOwner = transport.currentMicStreamOwner()
        if (currentOwner != null && currentOwner != MIC_STREAM_OWNER) {
            _uiState.update {
                it.copy(statusMessage = formatMicBusyMessage(currentOwner))
            }
            return@withLock false
        }

        stopPlaybackLocked()

        val nowMs = clockEpochMs()
        val fileName = formatRecordingFileName(nowMs)
        val initResources = withContext(ioDispatcher) {
            val decoder = try {
                decoderFactory()
            } catch (ce: CancellationException) {
                throw ce
            } catch (t: Throwable) {
                return@withContext Result.failure<Pair<EldFrameDecoder, RecordingSessionWriter>>(
                    IllegalStateException("AAC-ELD decoder unavailable: ${t.message ?: "codec error"}", t)
                )
            }

            val writer = try {
                storage.openSession(fileName, nowMs)
            } catch (ce: CancellationException) {
                runCatching { decoder.close() }
                throw ce
            } catch (t: Throwable) {
                runCatching { decoder.close() }
                return@withContext Result.failure(
                    IllegalStateException("Cannot open recording file: ${t.message ?: "storage error"}", t)
                )
            }

            Result.success(decoder to writer)
        }

        val (decoder, writer) = initResources.getOrElse { err ->
            _uiState.update { it.copy(statusMessage = err.message ?: "Recorder setup failed") }
            return@withLock false
        }

        val acquireResult = try {
            transport.acquireMicStream(MIC_STREAM_OWNER)
        } catch (ce: CancellationException) {
            withContext(NonCancellable + ioDispatcher) {
                runCatching { writer.abort() }
                runCatching { decoder.close() }
            }
            throw ce
        } catch (t: Throwable) {
            withContext(ioDispatcher) {
                runCatching { writer.abort() }
                runCatching { decoder.close() }
            }
            _uiState.update {
                it.copy(statusMessage = "Failed to start mic stream: ${t.message ?: "transport error"}")
            }
            return@withLock false
        }

        when (acquireResult) {
            MicStreamAcquireResult.Acquired -> Unit
            is MicStreamAcquireResult.HeldByOther -> {
                withContext(ioDispatcher) {
                    runCatching { writer.abort() }
                    runCatching { decoder.close() }
                }
                _uiState.update {
                    it.copy(statusMessage = formatMicBusyMessage(acquireResult.activeOwner))
                }
                return@withLock false
            }
            MicStreamAcquireResult.TransportFailed -> {
                withContext(ioDispatcher) {
                    runCatching { writer.abort() }
                    runCatching { decoder.close() }
                }
                _uiState.update {
                    it.copy(statusMessage = "AirPods did not accept 64 kHz mic stream command")
                }
                return@withLock false
            }
        }

        recordingSessionToken.incrementAndGet()
        activeDecoder = decoder
        activeWriter = writer
        recordingStartedAtMs = nowMs
        startTimerJob()

        _uiState.update {
            it.copy(
                isRecording = true,
                elapsedMs = 0L,
                currentLevel = 0f,
                waveformBars = List(WAVEFORM_BAR_COUNT) { 0f },
                statusMessage = null
            )
        }
        true
    }

    suspend fun stopRecording(): SavedRecording? = stateMutex.withLock {
        stopRecordingLocked(sendStopPacket = true, reasonMessage = null)
    }

    fun togglePlayback(recording: SavedRecording) {
        scope.launch {
            stateMutex.withLock {
                if (_uiState.value.isRecording) return@withLock
                val alreadyPlaying = _uiState.value.playingFileId == recording.id
                stopPlaybackLocked()
                if (alreadyPlaying) return@withLock

                val token = playbackToken.incrementAndGet()
                _uiState.update { it.copy(playingFileId = recording.id, statusMessage = null) }
                playbackJob = scope.launch {
                    try {
                        player.playWavFile(recording.filePath)
                    } catch (ce: CancellationException) {
                        throw ce
                    } catch (t: Throwable) {
                        if (playbackToken.get() == token) {
                            _uiState.update {
                                it.copy(statusMessage = "Playback failed: ${t.message ?: "audio error"}")
                            }
                        }
                    } finally {
                        if (playbackToken.get() == token) {
                            _uiState.update { state ->
                                if (state.playingFileId == recording.id) state.copy(playingFileId = null) else state
                            }
                        }
                    }
                }
            }
        }
    }

    fun deleteRecording(recording: SavedRecording) {
        scope.launch {
            stateMutex.withLock {
                if (_uiState.value.playingFileId == recording.id) {
                    stopPlaybackLocked()
                }
                val (deleted, updatedList) = withContext(ioDispatcher) {
                    val ok = runCatching { storage.deleteRecording(recording) }.getOrDefault(false)
                    val list = runCatching { storage.listRecordings() }.getOrDefault(emptyList())
                    ok to list
                }
                _uiState.update {
                    it.copy(
                        recordings = updatedList,
                        statusMessage = if (deleted) null else "Could not delete ${recording.fileName}"
                    )
                }
            }
        }
    }

    fun refreshRecordings() {
        scope.launch(ioDispatcher) {
            refreshRecordingsNow()
        }
    }

    fun clearStatusMessage() {
        _uiState.update { it.copy(statusMessage = null) }
    }

    private fun refreshRecordingsNow() {
        val list = runCatching { storage.listRecordings() }.getOrDefault(emptyList())
        _uiState.update { it.copy(recordings = list) }
    }

    private fun observeConnection() {
        scope.launch {
            transport.snapshot
                .map { it.connectionPhase }
                .distinctUntilChanged()
                .collect { phase ->
                    val ready = phase == ConnectionPhase.READY
                    stateMutex.withLock {
                        if (!ready && _uiState.value.isRecording) {
                            stopRecordingLocked(
                                sendStopPacket = false,
                                reasonMessage = "AirPods disconnected — recording saved"
                            )
                        }
                        _uiState.update { it.copy(isAirPodsReady = ready) }
                    }
                }
        }
    }

    private fun observeMicEvents() {
        scope.launch {
            transport.events.collect { event ->
                if (event is AacpEvent.MicrophoneFrames && _uiState.value.isRecording) {
                    micFrameQueue.trySend(recordingSessionToken.get() to event.frames)
                }
            }
        }
    }

    private fun observeMicQueue() {
        scope.launch(ioDispatcher) {
            for ((token, frames) in micFrameQueue) {
                if (token != recordingSessionToken.get() || !_uiState.value.isRecording) continue
                handleMicrophoneFrames(token, frames)
            }
        }
    }

    private suspend fun handleMicrophoneFrames(token: Int, frames: List<MicAccessUnit>) {
        stateMutex.withLock {
            if (token != recordingSessionToken.get() || !_uiState.value.isRecording) return
            val decoder = activeDecoder ?: return
            val writer = activeWriter ?: return

            var latestRms = _uiState.value.currentLevel
            try {
                for (unit in frames) {
                    val pcmBytes = decoder.decodeToPcm64k(unit.aacEldBytes)
                    if (pcmBytes.isNotEmpty()) {
                        writer.appendPcm(pcmBytes)
                        latestRms = PcmResampler.calculateRmsLevel(pcmBytes)
                    }
                }
            } catch (ce: CancellationException) {
                throw ce
            } catch (t: Throwable) {
                stopRecordingLocked(
                    sendStopPacket = true,
                    reasonMessage = "Recording stopped cleanly after audio error: ${t.message ?: "decode failed"}"
                )
                return
            }

            _uiState.update { current ->
                val updatedBars = (current.waveformBars + latestRms).takeLast(WAVEFORM_BAR_COUNT)
                current.copy(
                    currentLevel = latestRms,
                    waveformBars = updatedBars,
                    elapsedMs = (clockEpochMs() - recordingStartedAtMs).coerceAtLeast(0L)
                )
            }
        }
    }

    private suspend fun stopRecordingLocked(
        sendStopPacket: Boolean,
        reasonMessage: String?
    ): SavedRecording? {
        if (!_uiState.value.isRecording) return null
        recordingSessionToken.incrementAndGet()
        timerJob?.cancel()
        timerJob = null

        val decoder = activeDecoder
        val writer = activeWriter
        activeDecoder = null
        activeWriter = null

        while (micFrameQueue.tryReceive().isSuccess) {
            // Discard unconsumed tail frames from ended session.
        }

        val shouldSendStop = sendStopPacket && transport.snapshot.value.connectionPhase == ConnectionPhase.READY
        runCatching {
            transport.releaseMicStream(
                owner = MIC_STREAM_OWNER,
                sendStopPacket = shouldSendStop
            )
        }

        val (saved, saveError, updatedList) = withContext(ioDispatcher) {
            runCatching { decoder?.close() }
            var err: String? = null
            val rec = try {
                writer?.finish()
            } catch (ce: CancellationException) {
                throw ce
            } catch (t: Throwable) {
                runCatching { writer?.abort() }
                err = "Failed to finalize WAV file: ${t.message ?: "I/O error"}"
                null
            }
            val list = runCatching { storage.listRecordings() }.getOrDefault(_uiState.value.recordings)
            Triple(rec, err, list)
        }

        val message = saveError ?: reasonMessage ?: if (saved == null) {
            "No audio frames received from AirPods microphone"
        } else {
            "Saved ${saved.fileName}"
        }

        _uiState.update {
            it.copy(
                isRecording = false,
                currentLevel = 0f,
                recordings = updatedList,
                statusMessage = message
            )
        }
        return saved
    }

    private fun stopPlaybackLocked() {
        playbackToken.incrementAndGet()
        playbackJob?.cancel()
        playbackJob = null
        runCatching { player.stop() }
        _uiState.update { it.copy(playingFileId = null) }
    }

    private fun startTimerJob() {
        timerJob?.cancel()
        timerJob = scope.launch {
            while (isActive) {
                delay(250L)
                _uiState.update { current ->
                    if (!current.isRecording) current else {
                        current.copy(elapsedMs = (clockEpochMs() - recordingStartedAtMs).coerceAtLeast(0L))
                    }
                }
            }
        }
    }

    private fun formatMicBusyMessage(activeOwner: String): String {
        val ownerLabel = when (activeOwner) {
            "live_translation" -> "Live Translation"
            else -> activeOwner
        }
        return "Stop $ownerLabel before starting Hi-Res Recorder"
    }

    companion object {
        const val MIC_STREAM_OWNER: String = "wav_recorder"
        const val SAMPLE_RATE_HZ: Int = 64_000
        const val CHANNELS: Int = 1
        const val BITS_PER_SAMPLE: Int = 16
        const val WAV_HEADER_SIZE: Int = 44
        const val MAX_WAV_DATA_BYTES: Int = Int.MAX_VALUE - 36
        private const val WAVEFORM_BAR_COUNT: Int = 32

        /**
         * Builds a standard 44-byte RIFF/WAVE header for uncompressed PCM audio.
         */
        fun buildWavHeader(
            dataBytes: Int,
            sampleRate: Int = SAMPLE_RATE_HZ,
            channels: Int = CHANNELS,
            bitsPerSample: Int = BITS_PER_SAMPLE
        ): ByteArray {
            val safeDataBytes = dataBytes.coerceIn(0, MAX_WAV_DATA_BYTES)
            val byteRate = sampleRate * channels * (bitsPerSample / 8)
            val blockAlign = channels * (bitsPerSample / 8)
            val chunkSize = 36 + safeDataBytes

            val buffer = ByteBuffer.allocate(WAV_HEADER_SIZE).order(ByteOrder.LITTLE_ENDIAN)
            buffer.put('R'.code.toByte())
            buffer.put('I'.code.toByte())
            buffer.put('F'.code.toByte())
            buffer.put('F'.code.toByte())
            buffer.putInt(chunkSize)
            buffer.put('W'.code.toByte())
            buffer.put('A'.code.toByte())
            buffer.put('V'.code.toByte())
            buffer.put('E'.code.toByte())
            buffer.put('f'.code.toByte())
            buffer.put('m'.code.toByte())
            buffer.put('t'.code.toByte())
            buffer.put(' '.code.toByte())
            buffer.putInt(16) // Subchunk1Size for PCM
            buffer.putShort(1.toShort()) // AudioFormat = 1 (PCM)
            buffer.putShort(channels.toShort())
            buffer.putInt(sampleRate)
            buffer.putInt(byteRate)
            buffer.putShort(blockAlign.toShort())
            buffer.putShort(bitsPerSample.toShort())
            buffer.put('d'.code.toByte())
            buffer.put('a'.code.toByte())
            buffer.put('t'.code.toByte())
            buffer.put('a'.code.toByte())
            buffer.putInt(safeDataBytes)
            return buffer.array()
        }

        fun computeDurationMs(
            pcmDataBytes: Long,
            sampleRate: Int = SAMPLE_RATE_HZ,
            channels: Int = CHANNELS,
            bitsPerSample: Int = BITS_PER_SAMPLE
        ): Long {
            val bytesPerSecond = sampleRate.toLong() * channels.toLong() * (bitsPerSample / 8).toLong()
            if (bytesPerSecond <= 0L || pcmDataBytes <= 0L) return 0L
            return (pcmDataBytes * 1_000L) / bytesPerSecond
        }

        fun formatRecordingFileName(epochMs: Long): String {
            val formatter = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US)
            return "apods_64khz_${formatter.format(Date(epochMs))}.wav"
        }

        fun createShareIntent(context: Context, recording: SavedRecording): Intent {
            val authority = "${context.packageName}.audiopro.fileprovider"
            val uri = FileProvider.getUriForFile(context, authority, File(recording.filePath))
            val sendIntent = Intent(Intent.ACTION_SEND).apply {
                type = "audio/wav"
                putExtra(Intent.EXTRA_STREAM, uri)
                putExtra(Intent.EXTRA_SUBJECT, recording.fileName)
                clipData = ClipData.newRawUri(recording.fileName, uri)
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            return Intent.createChooser(sendIntent, "Share 64 kHz WAV Recording").apply {
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                if (context !is Activity) {
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                }
            }
        }
    }
}
