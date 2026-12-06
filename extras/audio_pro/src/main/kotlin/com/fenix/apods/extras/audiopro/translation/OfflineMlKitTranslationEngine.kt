package com.fenix.apods.extras.audiopro.translation

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.media.AudioFormat
import android.os.Bundle
import android.os.ParcelFileDescriptor
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import androidx.core.content.ContextCompat
import com.fenix.apods.extras.audiopro.PcmResampler
import com.google.android.gms.tasks.Task
import com.google.mlkit.common.model.DownloadConditions
import com.google.mlkit.nl.translate.TranslateLanguage
import com.google.mlkit.nl.translate.Translation
import com.google.mlkit.nl.translate.Translator
import com.google.mlkit.nl.translate.TranslatorOptions
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.io.File
import java.io.FileOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.Locale
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

/**
 * Offline / zero-key translation backend combining:
 * 1) On-device [SpeechRecognizer] fed via `EXTRA_AUDIO_SOURCE` 16kHz PCM pipe (with foreground-only
 *    generic fallback and serialized utterance completion to avoid `ERROR_RECOGNIZER_BUSY`)
 * 2) Google ML Kit on-device `Translation` with on-demand language model download
 * 3) Android [TextToSpeech] synthesized to WAV PCM off the main thread and emitted as
 *    [TranslatedAudioChunk] for deterministic routing (`AirPods A2DP` vs `TYPE_BUILTIN_SPEAKER`).
 */
class OfflineMlKitTranslationEngine(
    private val context: Context,
    private val scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.IO),
    private val isAppForeground: () -> Boolean = { false },
    private val clockEpochMs: () -> Long = System::currentTimeMillis,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO
) : TranslationEngine {

    private val appContext = context.applicationContext

    private val _transcripts = MutableSharedFlow<TranscriptTurn>(extraBufferCapacity = 64)
    override val transcripts: Flow<TranscriptTurn> = _transcripts.asSharedFlow()

    private val _translatedAudio = MutableSharedFlow<TranslatedAudioChunk>(extraBufferCapacity = 64)
    override val translatedAudio: Flow<TranslatedAudioChunk> = _translatedAudio.asSharedFlow()

    private val _statuses = MutableSharedFlow<TranslationEngineStatus>(extraBufferCapacity = 32)
    override val statuses: Flow<TranslationEngineStatus> = _statuses.asSharedFlow()

    private val sessionMutex = Mutex()
    private val turnIdSeq = AtomicInteger(1)
    private val sessionGeneration = AtomicInteger(0)

    @Volatile
    private var active: Boolean = false
    @Volatile
    private var activeConfig: TranslationConfig? = null
    @Volatile
    private var listenTranslator: Translator? = null
    @Volatile
    private var speakTranslator: Translator? = null
    private var listenPipeSession: AudioPipeRecognizerSession? = null
    private var speakPipeSession: AudioPipeRecognizerSession? = null
    @Volatile
    private var ttsController: OfflineTtsSynthesizer? = null

    override suspend fun startSession(config: TranslationConfig): Boolean {
        stopSession()
        val sourceTag = resolveMlKitLanguage(config.sourceLang)
        val targetTag = resolveMlKitLanguage(config.targetLang)
        if (sourceTag == null || targetTag == null) {
            _statuses.tryEmit(
                TranslationEngineStatus(
                    message = "Offline ML Kit does not support ${config.sourceLang} -> ${config.targetLang}",
                    isError = true
                )
            )
            return false
        }

        val listenTx = Translation.getClient(
            TranslatorOptions.Builder()
                .setSourceLanguage(targetTag)
                .setTargetLanguage(sourceTag)
                .build()
        )
        val speakTx = if (config.twoWayEnabled) {
            Translation.getClient(
                TranslatorOptions.Builder()
                    .setSourceLanguage(sourceTag)
                    .setTargetLanguage(targetTag)
                    .build()
            )
        } else {
            null
        }

        val tts = OfflineTtsSynthesizer(
            context = appContext,
            ioDispatcher = ioDispatcher,
            onLanguageUnsupported = { locale, langResult ->
                val langLabel = locale.displayLanguage.ifBlank { locale.toLanguageTag() }
                val detail = if (langResult == TextToSpeech.LANG_MISSING_DATA) {
                    "TTS voice data missing for $langLabel — install voice data in System Settings"
                } else {
                    "Offline TTS does not support $langLabel"
                }
                _statuses.tryEmit(
                    TranslationEngineStatus(
                        message = detail,
                        isError = true
                    )
                )
            }
        )
        val gen = sessionMutex.withLock {
            val nextGen = sessionGeneration.incrementAndGet()
            active = true
            activeConfig = config
            listenTranslator = listenTx
            speakTranslator = speakTx
            ttsController = tts
            nextGen
        }

        _statuses.tryEmit(
            TranslationEngineStatus(
                message = "Preparing offline ML Kit models (${config.sourceLang} ↔ ${config.targetLang})…",
                isDownloadingModel = true
            )
        )

        return try {
            val conditions = DownloadConditions.Builder().build()
            listenTx.downloadModelIfNeeded(conditions).awaitTask()
            speakTx?.downloadModelIfNeeded(conditions)?.awaitTask()
            val ttsOk = tts.ensureInitialized()
            if (!active || sessionGeneration.get() != gen) {
                closeLocalResources(gen, listenTx, speakTx, tts)
                return false
            }
            if (!ttsOk) {
                _statuses.tryEmit(
                    TranslationEngineStatus(
                        message = "Offline Text-to-Speech engine unavailable on this device",
                        isError = true,
                        isDownloadingModel = false
                    )
                )
                closeLocalResources(gen, listenTx, speakTx, tts)
                return false
            }
            _statuses.tryEmit(
                TranslationEngineStatus(
                    message = "Offline ML Kit models ready (${config.sourceLang} ↔ ${config.targetLang})",
                    isDownloadingModel = false
                )
            )
            true
        } catch (ce: CancellationException) {
            withContext(NonCancellable) {
                closeLocalResources(gen, listenTx, speakTx, tts)
            }
            throw ce
        } catch (t: Throwable) {
            if (sessionGeneration.get() == gen) {
                _statuses.tryEmit(
                    TranslationEngineStatus(
                        message = "Offline model download failed: ${t.message ?: "check internet once to cache language pack"}",
                        isError = true,
                        isDownloadingModel = false
                    )
                )
            }
            closeLocalResources(gen, listenTx, speakTx, tts)
            false
        }
    }

    private suspend fun closeLocalResources(
        gen: Int,
        listenTx: Translator,
        speakTx: Translator?,
        tts: OfflineTtsSynthesizer
    ) {
        if (sessionGeneration.get() == gen) {
            stopSession()
        } else {
            withContext(ioDispatcher) {
                runCatching { listenTx.close() }
                runCatching { speakTx?.close() }
                runCatching { tts.shutdown() }
            }
        }
    }

    override suspend fun feedListenPcm(pcm16kBytes: ByteArray) {
        if (!active || pcm16kBytes.isEmpty()) return
        val cfg = activeConfig ?: return
        val session = getOrCreatePipeSession(TranslationChannel.LISTEN_TO_AIRPODS, cfg.targetLang)
        session?.feedPcm(pcm16kBytes)
    }

    override suspend fun feedSpeakPcm(pcm16kBytes: ByteArray) {
        if (!active || pcm16kBytes.isEmpty()) return
        val cfg = activeConfig ?: return
        if (!cfg.twoWayEnabled) return
        val session = getOrCreatePipeSession(TranslationChannel.SPEAK_TO_PHONE_SPEAKER, cfg.sourceLang)
        session?.feedPcm(pcm16kBytes)
    }

    override suspend fun finishTurn(channel: TranslationChannel) {
        if (!active) return
        val session = sessionMutex.withLock {
            when (channel) {
                TranslationChannel.LISTEN_TO_AIRPODS -> listenPipeSession
                TranslationChannel.SPEAK_TO_PHONE_SPEAKER -> speakPipeSession
            }
        }
        session?.endUtterance()
    }

    override suspend fun stopSession() {
        val listenTx: Translator?
        val speakTx: Translator?
        val listenPipe: AudioPipeRecognizerSession?
        val speakPipe: AudioPipeRecognizerSession?
        val tts: OfflineTtsSynthesizer?
        sessionMutex.withLock {
            sessionGeneration.incrementAndGet()
            active = false
            activeConfig = null
            listenTx = listenTranslator
            speakTx = speakTranslator
            listenTranslator = null
            speakTranslator = null
            listenPipe = listenPipeSession
            speakPipe = speakPipeSession
            listenPipeSession = null
            speakPipeSession = null
            tts = ttsController
            ttsController = null
        }
        listenPipe?.dispose()
        speakPipe?.dispose()
        withContext(ioDispatcher) {
            runCatching { listenTx?.close() }
            runCatching { speakTx?.close() }
            runCatching { tts?.shutdown() }
        }
    }

    private suspend fun getOrCreatePipeSession(
        channel: TranslationChannel,
        langCode: String
    ): AudioPipeRecognizerSession? {
        return sessionMutex.withLock {
            if (!active) return@withLock null
            when (channel) {
                TranslationChannel.LISTEN_TO_AIRPODS -> {
                    listenPipeSession ?: AudioPipeRecognizerSession(channel, langCode).also {
                        listenPipeSession = it
                    }
                }
                TranslationChannel.SPEAK_TO_PHONE_SPEAKER -> {
                    speakPipeSession ?: AudioPipeRecognizerSession(channel, langCode).also {
                        speakPipeSession = it
                    }
                }
            }
        }
    }

    private suspend fun translateAndSpeak(
        channel: TranslationChannel,
        recognizedText: String
    ) {
        val cleanText = recognizedText.trim()
        if (cleanText.isEmpty() || !active) return
        val cfg = activeConfig ?: return
        val translator = when (channel) {
            TranslationChannel.LISTEN_TO_AIRPODS -> listenTranslator
            TranslationChannel.SPEAK_TO_PHONE_SPEAKER -> speakTranslator
        } ?: return

        val translatedText = try {
            translator.translate(cleanText).awaitTask().trim()
        } catch (ce: CancellationException) {
            throw ce
        } catch (t: Throwable) {
            _statuses.tryEmit(
                TranslationEngineStatus(
                    message = "Offline translate error: ${t.message ?: "model unavailable"}",
                    isError = true
                )
            )
            return
        }

        if (translatedText.isEmpty() || !active) return

        val turnId = "${channel.name}_mlkit_${turnIdSeq.getAndIncrement()}"
        _transcripts.tryEmit(
            TranscriptTurn(
                id = turnId,
                channel = channel,
                sourceText = cleanText,
                translatedText = translatedText,
                timestampMs = clockEpochMs()
            )
        )

        val outputLangCode = when (channel) {
            TranslationChannel.LISTEN_TO_AIRPODS -> cfg.sourceLang
            TranslationChannel.SPEAK_TO_PHONE_SPEAKER -> cfg.targetLang
        }
        val synthesized = try {
            ttsController?.synthesizeToPcm(
                text = translatedText,
                locale = toLocale(outputLangCode)
            )
        } catch (ce: CancellationException) {
            throw ce
        } catch (t: Throwable) {
            _statuses.tryEmit(
                TranslationEngineStatus(
                    message = "Offline TTS error: ${t.message ?: "synthesis failed"}",
                    isError = true
                )
            )
            null
        }

        if (synthesized != null && synthesized.first.isNotEmpty() && active) {
            _translatedAudio.tryEmit(
                TranslatedAudioChunk(
                    channel = channel,
                    pcm16Bytes = synthesized.first,
                    sampleRateHz = synthesized.second
                )
            )
        }
    }

    private inner class AudioPipeRecognizerSession(
        private val channel: TranslationChannel,
        private val recognitionLangCode: String
    ) {
        private val utteranceMutex = Mutex()
        private val pipeStreamLock = Any()

        private var recognizer: SpeechRecognizer? = null
        private var readFd: ParcelFileDescriptor? = null
        private var writeStream: FileOutputStream? = null
        private var writeFd: ParcelFileDescriptor? = null
        private var silenceJob: Job? = null
        private var activeUtteranceDone: CompletableDeferred<Unit>? = null
        private var activeUtteranceGen: Int = 0
        private var sawSpeechEnergy: Boolean = false
        private var disposed: Boolean = false

        suspend fun feedPcm(pcm16kBytes: ByteArray) {
            utteranceMutex.withLock {
                if (disposed || !active) return
                val rms = PcmResampler.calculateRmsLevel(pcm16kBytes)
                val streamExists = synchronized(pipeStreamLock) { writeStream != null }
                if (!streamExists) {
                    if (rms < SPEECH_ACTIVATION_RMS) return
                    if (!openUtteranceLocked()) return
                }
                if (rms >= SPEECH_ACTIVATION_RMS) {
                    sawSpeechEnergy = true
                    resetSilenceTimerLocked()
                }
                withContext(ioDispatcher) {
                    synchronized(pipeStreamLock) {
                        val stream = writeStream ?: return@synchronized
                        try {
                            stream.write(pcm16kBytes)
                        } catch (_: Throwable) {
                            closePipeStreamsLocked()
                        }
                    }
                }
            }
        }

        suspend fun endUtterance() {
            utteranceMutex.withLock {
                endUtteranceLocked()
            }
        }

        suspend fun dispose() {
            val rec: SpeechRecognizer?
            val pendingDone: CompletableDeferred<Unit>?
            utteranceMutex.withLock {
                disposed = true
                silenceJob?.cancel()
                silenceJob = null
                withContext(ioDispatcher) {
                    synchronized(pipeStreamLock) {
                        closePipeStreamsLocked()
                    }
                }
                pendingDone = synchronized(pipeStreamLock) {
                    activeUtteranceDone.also { activeUtteranceDone = null }
                }
                rec = recognizer
                recognizer = null
            }
            pendingDone?.complete(Unit)
            if (rec != null) {
                withContext(Dispatchers.Main.immediate) {
                    runCatching { rec.cancel() }
                    runCatching { rec.destroy() }
                }
            }
        }

        private suspend fun openUtteranceLocked(): Boolean {
            // Serialize recognizer turns: wait for the prior stopListening() turn to deliver
            // onResults()/onError() before calling startListening() so ERROR_RECOGNIZER_BUSY cannot occur.
            val prevDone = synchronized(pipeStreamLock) { activeUtteranceDone }
            if (prevDone != null && !prevDone.isCompleted) {
                val finishedInTime = withTimeoutOrNull(UTTERANCE_FINISH_WAIT_MS) {
                    prevDone.await()
                    true
                } == true
                if (!finishedInTime) {
                    val recToCancel = recognizer
                    if (recToCancel != null) {
                        withContext(Dispatchers.Main.immediate) {
                            runCatching { recToCancel.cancel() }
                        }
                    }
                    prevDone.complete(Unit)
                }
            }
            if (disposed || !active) return false

            val canUseOnDevice = withContext(Dispatchers.Main.immediate) {
                runCatching { SpeechRecognizer.isOnDeviceRecognitionAvailable(appContext) }.getOrDefault(false)
            }
            val hasRecordAudio = ContextCompat.checkSelfPermission(
                appContext,
                Manifest.permission.RECORD_AUDIO
            ) == PackageManager.PERMISSION_GRANTED
            val canUseGenericFallback = !canUseOnDevice &&
                isAppForeground() &&
                hasRecordAudio &&
                withContext(Dispatchers.Main.immediate) {
                    runCatching { SpeechRecognizer.isRecognitionAvailable(appContext) }.getOrDefault(false)
                }

            if (!canUseOnDevice && !canUseGenericFallback) {
                _statuses.tryEmit(
                    TranslationEngineStatus(
                        message = if (isAppForeground()) {
                            "On-device SpeechRecognizer unavailable on this device"
                        } else {
                            "On-device SpeechRecognizer required when backgrounded without Mic permission"
                        },
                        isError = true
                    )
                )
                return false
            }

            val pipe = withContext(ioDispatcher) {
                try {
                    ParcelFileDescriptor.createPipe()
                } catch (t: Throwable) {
                    _statuses.tryEmit(
                        TranslationEngineStatus(
                            message = "Cannot open offline audio pipe: ${t.message ?: "pipe error"}",
                            isError = true
                        )
                    )
                    null
                }
            } ?: return false

            val readEnd = pipe[0]
            val writeEnd = pipe[1]
            val utteranceDone = CompletableDeferred<Unit>()
            val utteranceGen = synchronized(pipeStreamLock) {
                readFd = readEnd
                writeFd = writeEnd
                writeStream = ParcelFileDescriptor.AutoCloseOutputStream(writeEnd)
                activeUtteranceDone = utteranceDone
                ++activeUtteranceGen
            }
            sawSpeechEnergy = true

            val bcp47 = SUPPORTED_TRANSLATION_LANGUAGES.firstOrNull {
                it.code.equals(recognitionLangCode, ignoreCase = true)
            }?.bcp47Tag ?: recognitionLangCode

            val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
                putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
                putExtra(RecognizerIntent.EXTRA_LANGUAGE, bcp47)
                putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, false)
                putExtra(RecognizerIntent.EXTRA_AUDIO_SOURCE, readEnd)
                putExtra(RecognizerIntent.EXTRA_AUDIO_SOURCE_CHANNEL_COUNT, 1)
                putExtra(RecognizerIntent.EXTRA_AUDIO_SOURCE_ENCODING, AudioFormat.ENCODING_PCM_16BIT)
                putExtra(RecognizerIntent.EXTRA_AUDIO_SOURCE_SAMPLING_RATE, 16_000)
            }

            val started = try {
                withContext(Dispatchers.Main.immediate) {
                    try {
                        val rec = recognizer ?: createPreferredRecognizer(canUseOnDevice).also {
                            recognizer = it
                        }
                        rec.setRecognitionListener(UtteranceRecognitionListener(utteranceGen))
                        rec.startListening(intent)
                        true
                    } catch (ce: CancellationException) {
                        throw ce
                    } catch (t: Throwable) {
                        _statuses.tryEmit(
                            TranslationEngineStatus(
                                message = "Offline speech recognizer start failed: ${t.message ?: "service error"}",
                                isError = true
                            )
                        )
                        false
                    }
                }
            } catch (ce: CancellationException) {
                withContext(NonCancellable + ioDispatcher) {
                    synchronized(pipeStreamLock) {
                        if (activeUtteranceGen == utteranceGen) {
                            closePipeStreamsLocked()
                            activeUtteranceDone?.complete(Unit)
                            activeUtteranceDone = null
                        }
                    }
                }
                throw ce
            }
            if (!started) {
                withContext(ioDispatcher) {
                    synchronized(pipeStreamLock) {
                        if (activeUtteranceGen == utteranceGen) {
                            closePipeStreamsLocked()
                            activeUtteranceDone?.complete(Unit)
                            activeUtteranceDone = null
                        }
                    }
                }
                return false
            }
            resetSilenceTimerLocked()
            return true
        }

        private fun createPreferredRecognizer(useOnDevice: Boolean): SpeechRecognizer {
            return if (useOnDevice) {
                SpeechRecognizer.createOnDeviceSpeechRecognizer(appContext)
            } else {
                SpeechRecognizer.createSpeechRecognizer(appContext)
            }
        }

        private fun resetSilenceTimerLocked() {
            silenceJob?.cancel()
            silenceJob = scope.launch {
                delay(SILENCE_FINISH_DELAY_MS)
                utteranceMutex.withLock {
                    val hasOpenStream = synchronized(pipeStreamLock) { writeStream != null }
                    if (sawSpeechEnergy && hasOpenStream) {
                        endUtteranceLocked()
                    }
                }
            }
        }

        private suspend fun endUtteranceLocked() {
            silenceJob?.cancel()
            silenceJob = null
            sawSpeechEnergy = false
            withContext(ioDispatcher) {
                synchronized(pipeStreamLock) {
                    closePipeStreamsLocked()
                }
            }
            val rec = recognizer ?: return
            withContext(Dispatchers.Main.immediate) {
                runCatching { rec.stopListening() }
            }
        }

        private fun closePipeStreamsLocked() {
            runCatching { writeStream?.flush() }
            runCatching { writeStream?.close() }
            runCatching { writeFd?.close() }
            runCatching { readFd?.close() }
            writeStream = null
            writeFd = null
            readFd = null
        }

        private inner class UtteranceRecognitionListener(
            private val utteranceGen: Int
        ) : RecognitionListener {
            override fun onReadyForSpeech(params: Bundle?) = Unit
            override fun onBeginningOfSpeech() = Unit
            override fun onRmsChanged(rmsdB: Float) = Unit
            override fun onBufferReceived(buffer: ByteArray?) = Unit
            override fun onEndOfSpeech() = Unit
            override fun onPartialResults(partialResults: Bundle?) = Unit
            override fun onEvent(eventType: Int, params: Bundle?) = Unit

            override fun onError(error: Int) {
                scope.launch(ioDispatcher) {
                    val isCurrent = synchronized(pipeStreamLock) {
                        if (activeUtteranceGen != utteranceGen) {
                            false
                        } else {
                            closePipeStreamsLocked()
                            activeUtteranceDone?.complete(Unit)
                            activeUtteranceDone = null
                            true
                        }
                    }
                    if (isCurrent &&
                        error != SpeechRecognizer.ERROR_NO_MATCH &&
                        error != SpeechRecognizer.ERROR_SPEECH_TIMEOUT &&
                        active
                    ) {
                        _statuses.tryEmit(
                            TranslationEngineStatus(
                                message = "Offline speech recognizer error ($error)",
                                isError = true
                            )
                        )
                    }
                }
            }

            override fun onResults(results: Bundle?) {
                val recognized = results?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
                    ?.firstOrNull()
                    .orEmpty()
                scope.launch(ioDispatcher) {
                    synchronized(pipeStreamLock) {
                        if (activeUtteranceGen == utteranceGen) {
                            closePipeStreamsLocked()
                            activeUtteranceDone?.complete(Unit)
                            activeUtteranceDone = null
                        }
                    }
                    if (recognized.isNotBlank() && active) {
                        translateAndSpeak(channel, recognized)
                    }
                }
            }
        }
    }

    internal interface TtsEngineAdapter {
        fun setLanguage(locale: Locale): Int
        fun synthesizeToFile(text: String, params: Bundle, file: File, utteranceId: String): Int
        fun stop()
        fun shutdown()
    }

    internal class OfflineTtsSynthesizer(
        private val context: Context?,
        private val ioDispatcher: CoroutineDispatcher,
        private val mainDispatcher: CoroutineDispatcher = Dispatchers.Main.immediate,
        private val onLanguageUnsupported: (Locale, Int) -> Unit = { _, _ -> },
        private val cacheDirProvider: () -> File = { context!!.cacheDir },
        private val engineFactory: ((onInitStatus: (Int) -> Unit, listener: UtteranceProgressListener) -> TtsEngineAdapter)? = null
    ) {
        private val lock = Any()
        private val ttsMutex = Mutex()
        private var tts: TtsEngineAdapter? = null
        private var readyDeferred = CompletableDeferred<Boolean>()
        private val pendingUtterances = ConcurrentHashMap<String, CompletableDeferred<Boolean>>()

        suspend fun ensureInitialized(): Boolean {
            val deferred: CompletableDeferred<Boolean> = synchronized(lock) {
                if (tts != null) {
                    readyDeferred
                } else {
                    CompletableDeferred<Boolean>().also { created ->
                        readyDeferred = created
                        val listener = object : UtteranceProgressListener() {
                            override fun onStart(utteranceId: String?) = Unit
                            override fun onDone(utteranceId: String?) {
                                if (utteranceId != null) {
                                    pendingUtterances.remove(utteranceId)?.complete(true)
                                }
                            }

                            @Suppress("OVERRIDE_DEPRECATION")
                            override fun onError(utteranceId: String?) {
                                if (utteranceId != null) {
                                    pendingUtterances.remove(utteranceId)?.complete(false)
                                }
                            }

                            override fun onError(utteranceId: String?, errorCode: Int) {
                                if (utteranceId != null) {
                                    pendingUtterances.remove(utteranceId)?.complete(false)
                                }
                            }
                        }
                        tts = if (engineFactory != null) {
                            engineFactory.invoke({ status ->
                                created.complete(status == TextToSpeech.SUCCESS)
                            }, listener)
                        } else {
                            val androidTts = TextToSpeech(context!!) { status ->
                                created.complete(status == TextToSpeech.SUCCESS)
                            }.apply {
                                setOnUtteranceProgressListener(listener)
                            }
                            object : TtsEngineAdapter {
                                override fun setLanguage(locale: Locale): Int =
                                    androidTts.setLanguage(locale)

                                override fun synthesizeToFile(
                                    text: String,
                                    params: Bundle,
                                    file: File,
                                    utteranceId: String
                                ): Int = androidTts.synthesizeToFile(text, params, file, utteranceId)

                                override fun stop() {
                                    androidTts.stop()
                                }

                                override fun shutdown() {
                                    androidTts.shutdown()
                                }
                            }
                        }
                    }
                }
            }
            val initialized = withTimeoutOrNull(TTS_INIT_TIMEOUT_MS) { deferred.await() } == true
            if (!initialized) {
                val failedEngine = synchronized(lock) {
                    if (readyDeferred === deferred) {
                        val existing = tts
                        tts = null
                        readyDeferred.complete(false)
                        existing
                    } else {
                        null
                    }
                }
                runCatching { failedEngine?.stop() }
                runCatching { failedEngine?.shutdown() }
            }
            return initialized
        }

        suspend fun synthesizeToPcm(text: String, locale: Locale): Pair<ByteArray, Int>? = ttsMutex.withLock {
            if (!ensureInitialized()) return@withLock null
            val engine = synchronized(lock) { tts } ?: return@withLock null

            val langResult = withContext(mainDispatcher) {
                runCatching { engine.setLanguage(locale) }.getOrDefault(TextToSpeech.LANG_NOT_SUPPORTED)
            }
            if (!isTtsLanguageSupported(langResult)) {
                onLanguageUnsupported(locale, langResult)
                return@withLock null
            }

            val outFile = File(cacheDirProvider(), "apods_tts_${UUID.randomUUID()}.wav")
            val utteranceId = UUID.randomUUID().toString()
            val completion = CompletableDeferred<Boolean>()
            pendingUtterances[utteranceId] = completion

            return@withLock try {
                withContext(mainDispatcher) {
                    val res = engine.synthesizeToFile(text, Bundle(), outFile, utteranceId)
                    if (res != TextToSpeech.SUCCESS) {
                        pendingUtterances.remove(utteranceId)?.complete(false)
                    }
                }
                val ok = withTimeoutOrNull(TTS_SYNTH_TIMEOUT_MS) { completion.await() } == true
                if (!ok) return@withLock null
                withContext(ioDispatcher) {
                    if (!outFile.exists()) return@withContext null
                    extractPcmFromWavBytes(outFile.readBytes())
                }
            } finally {
                pendingUtterances.remove(utteranceId)
                withContext(NonCancellable + ioDispatcher) {
                    runCatching { outFile.delete() }
                }
            }
        }

        fun shutdown() {
            val engine: TtsEngineAdapter?
            val initDeferred: CompletableDeferred<Boolean>
            synchronized(lock) {
                engine = tts
                tts = null
                initDeferred = readyDeferred
            }
            initDeferred.complete(false)
            pendingUtterances.values.forEach { it.complete(false) }
            pendingUtterances.clear()
            runCatching { engine?.stop() }
            runCatching { engine?.shutdown() }
        }
    }

    companion object {
        private const val SPEECH_ACTIVATION_RMS: Float = 0.025f
        private const val SILENCE_FINISH_DELAY_MS: Long = 1_400L
        private const val UTTERANCE_FINISH_WAIT_MS: Long = 3_000L
        private const val TTS_INIT_TIMEOUT_MS: Long = 5_000L
        private const val TTS_SYNTH_TIMEOUT_MS: Long = 10_000L

        fun resolveMlKitLanguage(code: String): String? =
            TranslateLanguage.fromLanguageTag(code.trim().lowercase(Locale.US))

        internal fun isTtsLanguageSupported(langResult: Int): Boolean =
            langResult != TextToSpeech.LANG_MISSING_DATA &&
                langResult != TextToSpeech.LANG_NOT_SUPPORTED

        fun toLocale(code: String): Locale = when (code.trim().lowercase(Locale.US)) {
            "es" -> Locale.forLanguageTag("es-ES")
            "fr" -> Locale.FRANCE
            "de" -> Locale.GERMANY
            "it" -> Locale.ITALY
            "pt" -> Locale.forLanguageTag("pt-PT")
            "ja" -> Locale.JAPAN
            "ko" -> Locale.KOREA
            "zh" -> Locale.SIMPLIFIED_CHINESE
            "ar" -> Locale.forLanguageTag("ar-SA")
            "hi" -> Locale.forLanguageTag("hi-IN")
            "ru" -> Locale.forLanguageTag("ru-RU")
            else -> Locale.US
        }

        /**
         * Parses a RIFF/WAVE payload (handling arbitrary metadata chunks before `data`) and returns
         * `(pcm16Bytes, sampleRateHz)` or `null` if malformed.
         */
        fun extractPcmFromWavBytes(wavBytes: ByteArray): Pair<ByteArray, Int>? {
            if (wavBytes.size < 12) return null
            if (String(wavBytes, 0, 4, Charsets.US_ASCII) != "RIFF") return null
            if (String(wavBytes, 8, 4, Charsets.US_ASCII) != "WAVE") return null

            val buf = ByteBuffer.wrap(wavBytes).order(ByteOrder.LITTLE_ENDIAN)
            var offset = 12
            var sampleRate = 22_050
            while (offset + 8 <= wavBytes.size) {
                val chunkId = String(wavBytes, offset, 4, Charsets.US_ASCII)
                val chunkSize = buf.getInt(offset + 4)
                val chunkDataStart = offset + 8
                if (chunkSize < 0 || chunkSize > wavBytes.size - chunkDataStart) break

                when (chunkId) {
                    "fmt " -> {
                        if (chunkSize >= 8) {
                            val rate = buf.getInt(chunkDataStart + 4)
                            if (rate in 8_000..96_000) {
                                sampleRate = rate
                            }
                        }
                    }
                    "data" -> {
                        return wavBytes.copyOfRange(chunkDataStart, chunkDataStart + chunkSize) to sampleRate
                    }
                }
                val paddedSize = chunkSize + (chunkSize and 1)
                offset = chunkDataStart + paddedSize
            }
            return null
        }

        private suspend fun <T> Task<T>.awaitTask(): T = suspendCancellableCoroutine { cont ->
            addOnSuccessListener { result ->
                if (cont.isActive) cont.resume(result)
            }
            addOnFailureListener { exc ->
                if (cont.isActive) cont.resumeWithException(exc)
            }
            addOnCanceledListener {
                cont.cancel()
            }
        }
    }
}
