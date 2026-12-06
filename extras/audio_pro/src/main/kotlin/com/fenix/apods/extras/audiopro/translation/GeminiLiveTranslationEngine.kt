package com.fenix.apods.extras.audiopro.translation

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.launch
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import okio.ByteString
import org.json.JSONArray
import org.json.JSONObject
import java.net.URLEncoder
import java.util.Base64
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

/**
 * OkHttp WebSocket client for Gemini Live API (`BidiGenerateContent`) simultaneous two-way audio
 * translation. Uses isolated per-direction sessions (`LISTEN_TO_AIRPODS` and
 * `SPEAK_TO_PHONE_SPEAKER`) so 24kHz PCM audio and transcripts always route deterministically.
 */
class GeminiLiveTranslationEngine(
    private val apiKeyProvider: suspend () -> String?,
    private val okHttpClient: OkHttpClient = defaultOkHttpClient(),
    private val modelName: String = DEFAULT_MODEL,
    private val scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.IO),
    private val clockEpochMs: () -> Long = System::currentTimeMillis
) : TranslationEngine {

    data class ParsedServerEvent(
        val setupComplete: Boolean = false,
        val audioChunks: List<Pair<ByteArray, Int>> = emptyList(),
        val inputTranscript: String? = null,
        val outputTranscript: String? = null,
        val turnComplete: Boolean = false,
        val interrupted: Boolean = false,
        val errorMessage: String? = null
    )

    private val _transcripts = MutableSharedFlow<TranscriptTurn>(extraBufferCapacity = 64)
    override val transcripts: Flow<TranscriptTurn> = _transcripts.asSharedFlow()

    private val _translatedAudio = MutableSharedFlow<TranslatedAudioChunk>(extraBufferCapacity = 64)
    override val translatedAudio: Flow<TranslatedAudioChunk> = _translatedAudio.asSharedFlow()

    private val _statuses = MutableSharedFlow<TranslationEngineStatus>(extraBufferCapacity = 32)
    override val statuses: Flow<TranslationEngineStatus> = _statuses.asSharedFlow()

    private val sessionLock = Any()
    private val turnIdSeq = AtomicInteger(1)

    @Volatile
    private var sessionActive: Boolean = false
    private var currentConfig: TranslationConfig? = null
    private var currentApiKey: String? = null
    @Volatile
    private var listenSocketSession: ChannelSocketSession? = null
    @Volatile
    private var speakSocketSession: ChannelSocketSession? = null

    override suspend fun startSession(config: TranslationConfig): Boolean {
        stopSession()
        val apiKey = try {
            apiKeyProvider()?.trim().orEmpty()
        } catch (ce: CancellationException) {
            throw ce
        } catch (t: Throwable) {
            _statuses.tryEmit(
                TranslationEngineStatus(
                    message = "Failed to read Gemini API key: ${t.message ?: "keystore error"}",
                    isError = true
                )
            )
            return false
        }
        if (apiKey.isEmpty()) {
            _statuses.tryEmit(
                TranslationEngineStatus(
                    message = "Gemini API key is missing — configure it in Settings",
                    isError = true
                )
            )
            return false
        }

        val listenSession: ChannelSocketSession
        val speakSession: ChannelSocketSession?
        synchronized(sessionLock) {
            sessionActive = true
            currentConfig = config
            currentApiKey = apiKey
            listenSession = ChannelSocketSession(TranslationChannel.LISTEN_TO_AIRPODS, config, apiKey)
            listenSocketSession = listenSession
            speakSession = if (config.twoWayEnabled) {
                ChannelSocketSession(TranslationChannel.SPEAK_TO_PHONE_SPEAKER, config, apiKey).also {
                    speakSocketSession = it
                }
            } else {
                speakSocketSession = null
                null
            }
        }

        _statuses.tryEmit(TranslationEngineStatus("Connecting to Gemini Live…"))
        listenSession.connect()
        speakSession?.connect()
        return true
    }

    override suspend fun feedListenPcm(pcm16kBytes: ByteArray) {
        if (!sessionActive || pcm16kBytes.isEmpty()) return
        listenSocketSession?.sendAudioChunk(pcm16kBytes)
    }

    override suspend fun feedSpeakPcm(pcm16kBytes: ByteArray) {
        if (!sessionActive || pcm16kBytes.isEmpty()) return
        var needsConnect = false
        val session = synchronized(sessionLock) {
            speakSocketSession ?: currentConfig?.takeIf { it.twoWayEnabled }?.let { cfg ->
                currentApiKey?.let { key ->
                    ChannelSocketSession(TranslationChannel.SPEAK_TO_PHONE_SPEAKER, cfg, key).also {
                        speakSocketSession = it
                        needsConnect = true
                    }
                }
            }
        }
        if (needsConnect) {
            session?.connect()
        }
        session?.sendAudioChunk(pcm16kBytes)
    }

    override suspend fun finishTurn(channel: TranslationChannel) {
        if (!sessionActive) return
        val session = when (channel) {
            TranslationChannel.LISTEN_TO_AIRPODS -> listenSocketSession
            TranslationChannel.SPEAK_TO_PHONE_SPEAKER -> speakSocketSession
        }
        session?.sendAudioStreamEnd()
    }

    override suspend fun stopSession() {
        val listen: ChannelSocketSession?
        val speak: ChannelSocketSession?
        synchronized(sessionLock) {
            sessionActive = false
            currentConfig = null
            currentApiKey = null
            listen = listenSocketSession
            speak = speakSocketSession
            listenSocketSession = null
            speakSocketSession = null
        }
        listen?.close()
        speak?.close()
    }

    private inner class ChannelSocketSession(
        private val channel: TranslationChannel,
        private val config: TranslationConfig,
        private val apiKey: String
    ) {
        private val lock = Any()
        private var webSocket: WebSocket? = null
        private var setupReady: Boolean = false
        private var closedByClient: Boolean = false
        private var reconnecting: Boolean = false
        private var reconnectAttempts: Int = 0
        private var reconnectJob: Job? = null
        private val pendingAudioChunks = ArrayDeque<ByteArray>()

        private var activeTurnId: String = nextTurnId()
        private val inputTextBuffer = StringBuilder()
        private val outputTextBuffer = StringBuilder()

        fun connect() {
            val previousSocket: WebSocket?
            synchronized(lock) {
                if (closedByClient || !sessionActive) return
                reconnecting = false
                setupReady = false
                inputTextBuffer.setLength(0)
                outputTextBuffer.setLength(0)
                activeTurnId = nextTurnId()
                previousSocket = webSocket
                val request = Request.Builder()
                    .url(buildWebSocketUrl(apiKey))
                    .build()
                val socket = okHttpClient.newWebSocket(request, SocketListener())
                webSocket = socket
            }
            runCatching { previousSocket?.cancel() }
        }

        fun sendAudioChunk(pcm16kBytes: ByteArray) {
            val targetSocket = synchronized(lock) {
                if (closedByClient || !sessionActive) return
                val ws = webSocket
                if (!setupReady || ws == null) {
                    if (pendingAudioChunks.size >= MAX_PENDING_AUDIO_CHUNKS) {
                        pendingAudioChunks.removeFirst()
                    }
                    pendingAudioChunks.addLast(pcm16kBytes.copyOf())
                    return
                }
                ws
            }
            val payload = buildRealtimeAudioPayloadJson(pcm16kBytes)
            runCatching { targetSocket.send(payload) }
        }

        fun sendAudioStreamEnd() {
            val ws = synchronized(lock) {
                if (closedByClient || !sessionActive || !setupReady) null else webSocket
            } ?: return
            runCatching { ws.send(buildAudioStreamEndJson()) }
        }

        fun close() {
            val ws: WebSocket?
            val job: Job?
            synchronized(lock) {
                closedByClient = true
                reconnecting = false
                setupReady = false
                pendingAudioChunks.clear()
                job = reconnectJob
                reconnectJob = null
                ws = webSocket
                webSocket = null
            }
            job?.cancel()
            runCatching { ws?.close(1000, "Session stopped") }
        }

        private fun flushPendingChunks(ws: WebSocket) {
            val buffered = synchronized(lock) {
                if (closedByClient || !setupReady) emptyList() else {
                    val items = pendingAudioChunks.toList()
                    pendingAudioChunks.clear()
                    items
                }
            }
            for (chunk in buffered) {
                runCatching { ws.send(buildRealtimeAudioPayloadJson(chunk)) }
            }
        }

        private fun scheduleReconnect(sourceSocket: WebSocket, reason: String) {
            synchronized(lock) {
                if (closedByClient || !sessionActive || reconnecting || webSocket !== sourceSocket) return
                if (reconnectAttempts >= RECONNECT_DELAYS_MS.size) {
                    _statuses.tryEmit(
                        TranslationEngineStatus(
                            message = "Gemini Live disconnected: $reason",
                            isError = true
                        )
                    )
                    return
                }
                reconnecting = true
                val delayMs = RECONNECT_DELAYS_MS[reconnectAttempts]
                reconnectAttempts++
                reconnectJob?.cancel()
                reconnectJob = scope.launch {
                    _statuses.tryEmit(
                        TranslationEngineStatus("Gemini Live reconnecting ($reason)…")
                    )
                    delay(delayMs)
                    connect()
                }
            }
        }

        private fun handleRawMessage(rawJson: String) {
            val event = try {
                parseServerEvent(rawJson)
            } catch (_: Throwable) {
                return
            }

            if (event.errorMessage != null) {
                _statuses.tryEmit(
                    TranslationEngineStatus(
                        message = "Gemini Live error: ${event.errorMessage}",
                        isError = true
                    )
                )
            }

            if (event.setupComplete) {
                val activeWs = synchronized(lock) {
                    if (closedByClient) null else {
                        setupReady = true
                        reconnectAttempts = 0
                        webSocket
                    }
                }
                if (channel == TranslationChannel.LISTEN_TO_AIRPODS) {
                    _statuses.tryEmit(TranslationEngineStatus("Gemini Live connected"))
                }
                if (activeWs != null) {
                    flushPendingChunks(activeWs)
                }
            }

            for ((pcmBytes, sampleRate) in event.audioChunks) {
                if (pcmBytes.isNotEmpty() && sessionActive) {
                    _translatedAudio.tryEmit(
                        TranslatedAudioChunk(
                            channel = channel,
                            pcm16Bytes = pcmBytes,
                            sampleRateHz = sampleRate
                        )
                    )
                }
            }

            var turnSnapshot: TranscriptTurn? = null
            synchronized(lock) {
                val inputDelta = event.inputTranscript
                val outputDelta = event.outputTranscript
                val hasInputDelta = !inputDelta.isNullOrEmpty()
                val hasOutputDelta = !outputDelta.isNullOrEmpty()
                if (!inputDelta.isNullOrEmpty()) {
                    appendSegment(inputTextBuffer, inputDelta)
                }
                if (!outputDelta.isNullOrEmpty()) {
                    appendSegment(outputTextBuffer, outputDelta)
                }
                val hasText = inputTextBuffer.isNotEmpty() || outputTextBuffer.isNotEmpty()
                if (hasText && (hasInputDelta || hasOutputDelta || event.turnComplete)) {
                    turnSnapshot = TranscriptTurn(
                        id = activeTurnId,
                        channel = channel,
                        sourceText = inputTextBuffer.toString().trim(),
                        translatedText = outputTextBuffer.toString().trim(),
                        timestampMs = clockEpochMs()
                    )
                }
                if (event.turnComplete || event.interrupted) {
                    inputTextBuffer.setLength(0)
                    outputTextBuffer.setLength(0)
                    activeTurnId = nextTurnId()
                }
            }
            turnSnapshot?.let { _transcripts.tryEmit(it) }
        }

        private fun appendSegment(builder: StringBuilder, incoming: String) {
            appendTranscriptDelta(builder, incoming)
        }

        private fun nextTurnId(): String = "${channel.name}_${turnIdSeq.getAndIncrement()}"

        private inner class SocketListener : WebSocketListener() {
            private fun isCurrentSocket(socket: WebSocket): Boolean =
                synchronized(lock) { webSocket === socket && !closedByClient && sessionActive }

            override fun onOpen(webSocket: WebSocket, response: Response) {
                if (!isCurrentSocket(webSocket)) {
                    runCatching { webSocket.close(1000, null) }
                    return
                }
                val setupJson = buildSetupPayloadJson(
                    modelName = modelName,
                    sourceLang = config.sourceLang,
                    targetLang = config.targetLang,
                    channel = channel
                )
                val sent = runCatching { webSocket.send(setupJson) }.getOrDefault(false)
                if (!sent) {
                    scheduleReconnect(webSocket, "setup write failed")
                }
            }

            override fun onMessage(webSocket: WebSocket, text: String) {
                if (isCurrentSocket(webSocket)) {
                    handleRawMessage(text)
                }
            }

            override fun onMessage(webSocket: WebSocket, bytes: ByteString) {
                if (isCurrentSocket(webSocket)) {
                    handleRawMessage(bytes.utf8())
                }
            }

            override fun onClosing(webSocket: WebSocket, code: Int, reason: String) {
                runCatching { webSocket.close(1000, null) }
                if (!isCurrentSocket(webSocket)) return
                if (code == 1007 || code == 1008) {
                    synchronized(lock) {
                        if (this@ChannelSocketSession.webSocket === webSocket) {
                            this@ChannelSocketSession.webSocket = null
                            setupReady = false
                        }
                    }
                    _statuses.tryEmit(
                        TranslationEngineStatus(
                            message = "Gemini Live rejected session ($code): ${reason.ifBlank { "check API key & model" }}",
                            isError = true
                        )
                    )
                    return
                }
                scheduleReconnect(webSocket, reason.ifBlank { "closed ($code)" })
            }

            override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                if (!isCurrentSocket(webSocket)) return
                val code = response?.code
                if (code == 401 || code == 403) {
                    synchronized(lock) {
                        if (this@ChannelSocketSession.webSocket === webSocket) {
                            this@ChannelSocketSession.webSocket = null
                            setupReady = false
                        }
                    }
                    _statuses.tryEmit(
                        TranslationEngineStatus(
                            message = "Gemini API key rejected (HTTP $code) — verify key in Settings",
                            isError = true
                        )
                    )
                    return
                }
                scheduleReconnect(webSocket, t.message ?: "connection failure")
            }
        }
    }

    companion object {
        const val DEFAULT_MODEL: String = "gemini-2.5-flash-native-audio-preview"
        private const val OUTPUT_PCM_RATE_HZ: Int = 24_000
        private const val INPUT_PCM_MIME: String = "audio/pcm;rate=16000"
        private const val MAX_PENDING_AUDIO_CHUNKS: Int = 12
        private val RECONNECT_DELAYS_MS = listOf(500L, 1_500L, 3_000L)

        private fun defaultOkHttpClient(): OkHttpClient = OkHttpClient.Builder()
            .connectTimeout(10, TimeUnit.SECONDS)
            .readTimeout(0, TimeUnit.MILLISECONDS)
            .pingInterval(20, TimeUnit.SECONDS)
            .build()

        fun buildWebSocketUrl(apiKey: String): String {
            val encodedKey = URLEncoder.encode(apiKey.trim(), "UTF-8")
            return "wss://generativelanguage.googleapis.com/ws/" +
                "google.ai.generativelanguage.v1beta.GenerativeService.BidiGenerateContent?key=$encodedKey"
        }

        fun buildSetupPayloadJson(
            modelName: String,
            sourceLang: String,
            targetLang: String,
            channel: TranslationChannel
        ): String {
            val resolvedModel = if (modelName.startsWith("models/")) modelName else "models/$modelName"
            val sourceLabel = languageDisplayName(sourceLang)
            val targetLabel = languageDisplayName(targetLang)
            val instruction = when (channel) {
                TranslationChannel.LISTEN_TO_AIRPODS ->
                    "You are a strict real-time voice interpreter. Listen to speech in $targetLabel " +
                        "(or any non-$sourceLabel language) and immediately translate and speak ONLY " +
                        "the natural $sourceLabel translation. Never answer questions, add commentary, " +
                        "or repeat the original language."
                TranslationChannel.SPEAK_TO_PHONE_SPEAKER ->
                    "You are a strict real-time voice interpreter. Listen to speech in $sourceLabel " +
                        "and immediately translate and speak ONLY the natural $targetLabel translation. " +
                        "Never answer questions, add commentary, or repeat the original language."
            }

            val setupObj = JSONObject().apply {
                put("model", resolvedModel)
                put(
                    "generationConfig",
                    JSONObject().put("responseModalities", JSONArray().put("AUDIO"))
                )
                put(
                    "systemInstruction",
                    JSONObject().put(
                        "parts",
                        JSONArray().put(JSONObject().put("text", instruction))
                    )
                )
                put("inputAudioTranscription", JSONObject())
                put("outputAudioTranscription", JSONObject())
            }
            return JSONObject().put("setup", setupObj).toString()
        }

        fun buildRealtimeAudioPayloadJson(pcm16kBytes: ByteArray): String {
            val encoded = Base64.getEncoder().encodeToString(pcm16kBytes)
            val audioObj = JSONObject().apply {
                put("mimeType", INPUT_PCM_MIME)
                put("data", encoded)
            }
            return JSONObject()
                .put("realtimeInput", JSONObject().put("audio", audioObj))
                .toString()
        }

        fun buildAudioStreamEndJson(): String =
            JSONObject()
                .put("realtimeInput", JSONObject().put("audioStreamEnd", true))
                .toString()

        fun parseServerEvent(rawJson: String): ParsedServerEvent {
            val root = JSONObject(rawJson)
            val setupComplete = root.has("setupComplete")
            val errorObj = root.optJSONObject("error")
            val errorMsg = errorObj?.optNonNullString("message")?.takeIf { it.isNotBlank() }

            val serverContent = root.optJSONObject("serverContent")
                ?: return ParsedServerEvent(setupComplete = setupComplete, errorMessage = errorMsg)

            val audioChunks = ArrayList<Pair<ByteArray, Int>>()
            val textFallbacks = StringBuilder()

            val modelTurn = serverContent.optJSONObject("modelTurn")
            val parts = modelTurn?.optJSONArray("parts")
            if (parts != null) {
                for (i in 0 until parts.length()) {
                    val part = parts.optJSONObject(i) ?: continue
                    val inlineData = part.optJSONObject("inlineData")
                    if (inlineData != null) {
                        val mime = inlineData.optNonNullString("mimeType").orEmpty()
                        val dataB64 = inlineData.optNonNullString("data").orEmpty()
                        if (mime.startsWith("audio/pcm", ignoreCase = true) && dataB64.isNotEmpty()) {
                            val decoded = runCatching { Base64.getDecoder().decode(dataB64) }.getOrNull()
                            if (decoded != null && decoded.isNotEmpty()) {
                                audioChunks.add(decoded to parseSampleRate(mime))
                            }
                        }
                    }
                    val textPart = part.optNonNullString("text").orEmpty()
                    if (textPart.isNotBlank()) {
                        if (textFallbacks.isNotEmpty()) textFallbacks.append(' ')
                        textFallbacks.append(textPart.trim())
                    }
                }
            }

            val inputTranscript = serverContent.optJSONObject("inputTranscription")
                ?.optNonNullString("text")
                ?.takeIf { it.isNotEmpty() }
            val outputTranscript = serverContent.optJSONObject("outputTranscription")
                ?.optNonNullString("text")
                ?.takeIf { it.isNotEmpty() }
                ?: textFallbacks.toString().takeIf { it.isNotBlank() }

            return ParsedServerEvent(
                setupComplete = setupComplete,
                audioChunks = audioChunks,
                inputTranscript = inputTranscript,
                outputTranscript = outputTranscript,
                turnComplete = serverContent.optBoolean("turnComplete", false) ||
                    serverContent.optBoolean("generationComplete", false),
                interrupted = serverContent.optBoolean("interrupted", false),
                errorMessage = errorMsg
            )
        }

        private fun JSONObject.optNonNullString(key: String): String? =
            if (!has(key) || isNull(key)) null else optString(key, "")

        private fun parseSampleRate(mimeType: String): Int {
            val match = RATE_REGEX.find(mimeType) ?: return OUTPUT_PCM_RATE_HZ
            return match.groupValues.getOrNull(1)?.toIntOrNull()?.takeIf { it in 8_000..96_000 }
                ?: OUTPUT_PCM_RATE_HZ
        }

        internal fun appendTranscriptDelta(builder: StringBuilder, incoming: String) {
            if (builder.isEmpty()) {
                builder.append(incoming.trimStart())
            } else {
                builder.append(incoming)
            }
        }

        private fun languageDisplayName(code: String): String =
            SUPPORTED_TRANSLATION_LANGUAGES.firstOrNull {
                it.code.equals(code, ignoreCase = true)
            }?.displayName ?: code

        private val RATE_REGEX = Regex("rate=(\\d+)")
    }
}
