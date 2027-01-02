package com.ansh.ai.platform.voice

import android.content.Context
import android.os.SystemClock
import android.util.Base64
import com.ansh.ai.data.models.GeminiVoice
import com.ansh.ai.data.models.SpeechLanguage
import com.ansh.ai.data.models.VoiceSnapshot
import com.ansh.ai.data.models.VoiceState
import com.ansh.ai.data.repository.AiModelResolver
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import okio.ByteString
import org.json.JSONArray
import org.json.JSONObject

/**
 * Coordinates the 6 independent low-latency voice components on Gemini Live (`BidiGenerateContent`):
 * - [AudioFocusController]: communication focus & headset/speaker routing
 * - [AudioCaptureEngine]: off-UI-thread 16 kHz capture + lightweight VAD
 * - [BargeInController]: sustained-speech interruption & immediate playback cut
 * - [SpeechRecognitionEngine]: streaming input transcript + VAD→STT latency
 * - [StreamingResponseEngine]: streaming output transcript + first-token/audio metrics
 * - [StreamingTtsEngine]: independent 24 kHz PCM16 streaming playback + Whisper gain
 *
 * Includes exponential-backoff session recovery (up to 3 retries) while preserving
 * recent conversation turns so disconnects don't wipe context. Zero secrets logged.
 */
class VoiceSessionManager(
    context: Context,
    private val geminiKeyProvider: () -> String?,
    private val geminiVoiceProvider: () -> GeminiVoice,
    private val whisperModeProvider: () -> Boolean = { false },
    private val systemPromptProvider: () -> String,
    private val onTurnTranscript: (userText: String, assistantText: String) -> Unit,
    private val onToolCall: (suspend (toolId: String, value: Int, query: String, hour: Int, minute: Int) -> Pair<Boolean, String>)? = null,
    private val onSessionStateChanged: ((active: Boolean, isMicSession: Boolean) -> Unit)? = null,
    private val onOverlayUpdate: ((visible: Boolean, active: Boolean, expanded: Boolean, status: String, title: String, body: String) -> Unit)? = null,
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    private val client: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(12, TimeUnit.SECONDS)
        .readTimeout(0, TimeUnit.MILLISECONDS)
        .writeTimeout(12, TimeUnit.SECONDS)
        .pingInterval(20, TimeUnit.SECONDS)
        .build()

    private val _snapshot = MutableStateFlow(VoiceSnapshot())
    val snapshot: StateFlow<VoiceSnapshot> = _snapshot.asStateFlow()

    private val focusController = AudioFocusController(
        context = context,
        onFocusLost = { permanent ->
            if (permanent) {
                stopSession()
                _snapshot.update { it.copy(statusDetail = "Audio focus taken by another app.") }
            } else {
                val startMs = SystemClock.elapsedRealtime()
                ttsEngine.cancelPlayback()
                val stopMs = (SystemClock.elapsedRealtime() - startMs).coerceAtLeast(1L)
                _snapshot.update {
                    it.copy(
                        state = if (streamMicWhenReady) VoiceState.LISTENING else VoiceState.INTERRUPTED,
                        statusDetail = "Paused briefly for system audio.",
                        metrics = it.metrics.copy(bargeInStopMs = stopMs),
                    )
                }
            }
        },
    )
    private val captureEngine = AudioCaptureEngine(scope)
    private val bargeInController = BargeInController()
    private val sttEngine = SpeechRecognitionEngine()
    private val responseEngine = StreamingResponseEngine()
    private val ttsEngine = StreamingTtsEngine(scope, whisperModeProvider)

    // Independent async server-frame pipeline so WS callback returns immediately without stalling audio.
    private val serverQueue = Channel<Triple<Long, WebSocket, String>>(capacity = 256)

    private val sessionSeq = AtomicLong(0L)
    private val setupComplete = AtomicBoolean(false)
    private val userStopped = AtomicBoolean(true)
    private val reconnectAttempts = AtomicInteger(0)

    // Rolling memory of recent spoken turns for seamless session-recovery continuity.
    private val recentTurns = ArrayDeque<Pair<String, String>>(MAX_CONTINUITY_TURNS)

    @Volatile private var activeWs: WebSocket? = null
    @Volatile private var liveModels: List<String> = AiModelResolver.geminiLiveCandidates()
    @Volatile private var activeModelIndex: Int = 0
    @Volatile private var useMinimalSetup: Boolean = false
    @Volatile private var pendingPromptText: String? = null
    @Volatile private var pendingPromptImage: ByteArray? = null
    @Volatile private var streamMicWhenReady: Boolean = true
    @Volatile private var activeLanguage: SpeechLanguage = SpeechLanguage.HINGLISH
    @Volatile private var sessionOpenMs: Long = 0L
    private var setupWatchdogJob: Job? = null

    init {
        scope.launch {
            for ((gen, ws, raw) in serverQueue) {
                if (sessionSeq.get() != gen) continue
                runCatching { handleServerMessage(gen, ws, raw) }
            }
        }
    }

    fun startLiveSession(
        language: SpeechLanguage,
        streamMic: Boolean = true,
        initialPrompt: String? = null,
    ) {
        val key = geminiKeyProvider()?.trim().orEmpty()
        if (key.isEmpty()) {
            _snapshot.update {
                it.copy(
                    state = VoiceState.ERROR,
                    isLiveConnected = false,
                    statusDetail = "Missing Gemini key",
                    errorMessage = "Gemini API key add karo (Settings → Keystore API keys) tab Gemini Live voice chalegi.",
                )
            }
            return
        }

        userStopped.set(false)
        reconnectAttempts.set(0)
        val voice = geminiVoiceProvider()
        activeLanguage = language
        streamMicWhenReady = streamMic
        pendingPromptText = initialPrompt?.trim()?.takeIf { it.isNotEmpty() }

        val existing = activeWs
        if (existing != null && setupComplete.get()) {
            val prompt = pendingPromptText
            if (prompt != null) {
                pendingPromptText = null
                responseEngine.markTurnStart()
                sendClientText(existing, prompt)
            } else if (streamMic && !captureEngine.isRunning()) {
                startMicCapture(sessionSeq.get(), existing)
            }
            return
        }

        activeModelIndex = 0
        useMinimalSetup = false
        val startSeq = sessionSeq.incrementAndGet()
        scope.launch {
            val discovered = AiModelResolver.discoverGeminiLiveModels(key)
            val fallback = AiModelResolver.geminiLiveCandidates()
            if (sessionSeq.get() != startSeq || userStopped.get()) return@launch
            liveModels = (discovered + fallback).distinct()
            openSessionAttempt(key, voice, language, isRecovery = false)
        }
    }

    fun isLiveReady(): Boolean = activeWs != null && setupComplete.get() && !userStopped.get()

    /**
     * Streams a downscaled JPEG frame (camera or screen share) directly into the single active
     * Gemini Live WebSocket so ANSH sees what the user sees with zero extra REST round-trip.
     */
    fun sendRealtimeImageFrame(jpegBytes: ByteArray): Boolean {
        if (jpegBytes.isEmpty() || jpegBytes.size > 450_000) return false
        val ws = activeWs ?: return false
        if (!setupComplete.get() || userStopped.get()) return false
        if (ws.queueSize() > 1_500_000L) return false
        val b64 = Base64.encodeToString(jpegBytes, Base64.NO_WRAP)
        val packet = JSONObject()
            .put(
                "realtimeInput",
                JSONObject().put(
                    "mediaChunks",
                    JSONArray().put(
                        JSONObject()
                            .put("mimeType", "image/jpeg")
                            .put("data", b64),
                    ),
                ),
            )
            .toString()
        return runCatching { ws.send(packet) }.getOrDefault(false)
    }

    /** Sends an image snapshot + prompt into the single Gemini Live voice session (never spawns a second voice). */
    fun sendPromptWithImage(prompt: String, jpegBytes: ByteArray, language: SpeechLanguage, streamMic: Boolean = true) {
        val clean = prompt.trim()
        val existing = activeWs
        if (existing != null && setupComplete.get() && !userStopped.get()) {
            streamMicWhenReady = streamMic
            if (streamMic && !captureEngine.isRunning()) {
                startMicCapture(sessionSeq.get(), existing)
            }
            if (!sendRealtimeImageFrame(jpegBytes)) {
                _snapshot.update { it.copy(errorMessage = "Camera image too large or connection busy — please retry.") }
                return
            }
            responseEngine.markTurnStart()
            _snapshot.update { it.copy(state = VoiceState.GENERATING_AUDIO, errorMessage = null, statusDetail = "Looking & speaking...") }
            sendClientText(existing, clean.ifBlank { "Describe what you see right now warmly and naturally in Hinglish." })
        } else {
            pendingPromptImage = jpegBytes
            startLiveSession(
                language = language,
                streamMic = streamMic,
                initialPrompt = clean.ifBlank { "Describe what you see right now warmly and naturally in Hinglish." },
            )
        }
    }

    fun speakViaLive(text: String, language: SpeechLanguage) {
        val clean = text.trim()
        if (clean.isEmpty()) return
        val existing = activeWs
        if (existing != null && setupComplete.get()) {
            responseEngine.markTurnStart()
            _snapshot.update { it.copy(state = VoiceState.GENERATING_AUDIO, errorMessage = null, statusDetail = "Speaking reply...") }
            sendClientText(existing, clean)
        } else {
            startLiveSession(language = language, streamMic = false, initialPrompt = clean)
        }
    }

    fun setMuted(isMuted: Boolean) {
        captureEngine.setMuted(isMuted)
        _snapshot.update {
            it.copy(
                isMuted = isMuted,
                rmsDb = if (isMuted) 0f else it.rmsDb,
            )
        }
    }

    fun applyWhisperVolume(enabled: Boolean) {
        ttsEngine.applyWhisperGain(enabled)
    }

    @Volatile private var suppressWakeOnStop = false

    fun stopSession(resumeWakeWord: Boolean = true) {
        suppressWakeOnStop = !resumeWakeWord
        userStopped.set(true)
        val deadGen = sessionSeq.incrementAndGet()
        setupWatchdogJob?.cancel()
        setupWatchdogJob = null
        setupComplete.set(false)
        pendingPromptText = null
        pendingPromptImage = null
        activeWs?.let { ws ->
            activeWs = null
            runCatching { ws.close(1000, "user_stop") }
        }
        captureEngine.stop()
        bargeInController.reset()
        ttsEngine.release()
        focusController.release()
        sttEngine.reset()
        responseEngine.reset()
        val shouldResumeWake = !suppressWakeOnStop
        suppressWakeOnStop = false
        onSessionStateChanged?.invoke(false, shouldResumeWake)
        onOverlayUpdate?.invoke(false, false, false, "idle", "", "")
        _snapshot.update {
            if (sessionSeq.get() == deadGen) {
                it.copy(
                    state = VoiceState.IDLE,
                    isLiveConnected = false,
                    rmsDb = 0f,
                    errorMessage = null,
                    statusDetail = "",
                )
            } else it
        }
    }

    fun release() {
        stopSession()
        serverQueue.close()
        scope.cancel()
        client.dispatcher.executorService.shutdown()
    }

    private fun openSessionAttempt(
        key: String,
        voice: GeminiVoice,
        language: SpeechLanguage,
        isRecovery: Boolean,
    ) {
        val gen = sessionSeq.incrementAndGet()
        setupWatchdogJob?.cancel()
        setupWatchdogJob = null
        setupComplete.set(false)
        activeWs?.let { ws ->
            activeWs = null
            runCatching { ws.close(1000, "reopen") }
        }
        captureEngine.stop()
        bargeInController.reset()

        val modelName = liveModels.getOrElse(activeModelIndex) { liveModels.first() }
        sessionOpenMs = SystemClock.elapsedRealtime()
        responseEngine.markTurnStart(sessionOpenMs)

        _snapshot.update {
            it.copy(
                state = if (streamMicWhenReady) VoiceState.LISTENING else VoiceState.GENERATING_AUDIO,
                isLiveConnected = false,
                activeEngine = "Gemini Live",
                activeVoice = voice.voiceName,
                partialTranscript = "",
                errorMessage = null,
                statusDetail = "",
                metrics = it.metrics.copy(
                    lastSttEngine = "Gemini Live",
                    lastTtsEngine = "Gemini Live (${voice.voiceName})",
                ),
            )
        }

        focusController.acquireAndRoute()
        ttsEngine.prepare { sessionSeq.get() == gen }

        // Watchdog: if a model stalls without setupComplete (or hangs), rotate cleanly.
        setupWatchdogJob = scope.launch {
            delay(SETUP_TIMEOUT_MS)
            if (sessionSeq.get() == gen && !setupComplete.get() && !userStopped.get()) {
                tryNextModelOrFail(gen, key, voice, language, "Model $modelName timed out.")
            }
        }

        val request = Request.Builder()
            .url("$LIVE_WS_BASE?key=$key")
            .build()

        val ws = client.newWebSocket(request, object : WebSocketListener() {
            override fun onOpen(webSocket: WebSocket, response: Response) {
                if (sessionSeq.get() != gen) {
                    webSocket.close(1000, "stale")
                    return
                }
                val setupPayload = buildSetupJson(modelName, voice, language, minimal = useMinimalSetup).toString()
                webSocket.send(setupPayload)
            }

            override fun onMessage(webSocket: WebSocket, text: String) {
                if (sessionSeq.get() != gen) return
                serverQueue.trySend(Triple(gen, webSocket, text))
            }

            // CRITICAL: Gemini Live BidiGenerateContent sends JSON frames as binary ByteStrings!
            override fun onMessage(webSocket: WebSocket, bytes: ByteString) {
                if (sessionSeq.get() != gen) return
                serverQueue.trySend(Triple(gen, webSocket, bytes.utf8()))
            }

            override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                if (sessionSeq.get() != gen || userStopped.get()) return
                val code = response?.code ?: 0
                if (code == 401 || code == 403) {
                    failSession(gen, "Gemini API key rejected (HTTP $code). Check Settings → Keystore API keys.", resumeWakeWord = false)
                    return
                }
                if (!setupComplete.get()) {
                    tryNextModelOrFail(gen, key, voice, language, response?.message ?: t.message ?: "Connection dropped.")
                    return
                }
                attemptRecoveryOrFail(gen, key, voice, language, response?.message ?: t.message ?: "Connection dropped.")
            }

            override fun onClosing(webSocket: WebSocket, code: Int, reason: String) {
                webSocket.close(code, null)
            }

            override fun onClosed(webSocket: WebSocket, code: Int, reason: String) {
                if (sessionSeq.get() != gen || userStopped.get()) return
                if (!setupComplete.get() && code != 1000) {
                    tryNextModelOrFail(gen, key, voice, language, reason.ifBlank { "Closed ($code)" })
                    return
                }
                if (code == 1000 || code == 1001) {
                    stopSession()
                } else {
                    attemptRecoveryOrFail(gen, key, voice, language, reason.ifBlank { "Session closed ($code)" })
                }
            }
        })
        activeWs = ws
    }

    private fun tryNextModelOrFail(
        gen: Long,
        key: String,
        voice: GeminiVoice,
        language: SpeechLanguage,
        reason: String,
    ) {
        if (sessionSeq.get() != gen || userStopped.get()) return
        // Only strip optional setup fields on explicit server rejection (1007/1008/invalid arg),
        // NEVER on network timeout — otherwise tools and live transcripts silently disappear!
        val schemaRejected = reason.contains("1007") ||
            reason.contains("1008") ||
            reason.contains("invalid", ignoreCase = true) ||
            reason.contains("unsupported", ignoreCase = true) ||
            reason.contains("unknown field", ignoreCase = true)
        if (schemaRejected && !useMinimalSetup) {
            useMinimalSetup = true
            scope.launch { openSessionAttempt(key, voice, language, isRecovery = false) }
            return
        }
        useMinimalSetup = false
        if (activeModelIndex + 1 < liveModels.size) {
            activeModelIndex += 1
            scope.launch { openSessionAttempt(key, voice, language, isRecovery = false) }
            return
        }
        failSession(gen, "Gemini Live unavailable: $reason")
    }

    private fun attemptRecoveryOrFail(
        gen: Long,
        key: String,
        voice: GeminiVoice,
        language: SpeechLanguage,
        reason: String,
    ) {
        if (userStopped.get() || sessionSeq.get() != gen) return
        val attempt = reconnectAttempts.incrementAndGet()
        if (attempt <= MAX_RECONNECTS) {
            val backoffMs = (600L * (1L shl (attempt - 1))).coerceAtMost(3_000L)
            _snapshot.update {
                it.copy(
                    state = if (streamMicWhenReady) VoiceState.LISTENING else VoiceState.GENERATING_AUDIO,
                    isLiveConnected = false,
                    statusDetail = "",
                    metrics = it.metrics.copy(reconnectCount = it.metrics.reconnectCount + 1),
                )
            }
            scope.launch {
                delay(backoffMs)
                if (!userStopped.get() && sessionSeq.get() == gen) {
                    openSessionAttempt(key, voice, language, isRecovery = true)
                }
            }
        } else {
            failSession(gen, "Gemini Live disconnected: $reason")
        }
    }

    private fun handleServerMessage(gen: Long, webSocket: WebSocket, raw: String) {
        val msg = runCatching { JSONObject(raw) }.getOrNull() ?: return

        msg.optJSONObject("error")?.let { errObj ->
            val errMsg = errObj.optString("message", "Gemini Live server error")
            if (!setupComplete.get()) {
                val key = geminiKeyProvider()?.trim().orEmpty()
                if (key.isNotEmpty()) {
                    tryNextModelOrFail(gen, key, geminiVoiceProvider(), activeLanguage, errMsg)
                    return
                }
            }
            failSession(gen, errMsg)
            return
        }

        if (msg.has("setupComplete") || msg.has("bidiGenerateContentSetupComplete")) {
            setupWatchdogJob?.cancel()
            setupWatchdogJob = null
            setupComplete.set(true)
            reconnectAttempts.set(0)
            onSessionStateChanged?.invoke(true, streamMicWhenReady)
            val connectMs = (SystemClock.elapsedRealtime() - sessionOpenMs).coerceAtLeast(1L)
            _snapshot.update {
                it.copy(
                    state = if (streamMicWhenReady) VoiceState.LISTENING else VoiceState.GENERATING_AUDIO,
                    isLiveConnected = true,
                    errorMessage = null,
                    statusDetail = if (recentTurns.isNotEmpty()) "Context restored" else "Listening...",
                    metrics = it.metrics.copy(sttMs = connectMs),
                )
            }
            pendingPromptImage?.let { img ->
                pendingPromptImage = null
                if (!sendRealtimeImageFrame(img)) {
                    pendingPromptText = null
                    _snapshot.update { it.copy(errorMessage = "Camera image failed to send — try snapping again.") }
                }
            }
            pendingPromptText?.let { prompt ->
                pendingPromptText = null
                responseEngine.markTurnStart()
                sendClientText(webSocket, prompt)
            }
            if (streamMicWhenReady) {
                startMicCapture(gen, webSocket)
            }
            return
        }

        msg.optJSONObject("toolCall")?.optJSONArray("functionCalls")?.let { calls ->
            val handler = onToolCall ?: return
            scope.launch {
                val responses = JSONArray()
                for (i in 0 until calls.length()) {
                    val fc = calls.optJSONObject(i) ?: continue
                    val callId = fc.optString("id")
                    val name = fc.optString("name")
                    val args = fc.optJSONObject("args") ?: JSONObject()
                    onOverlayUpdate?.invoke(true, true, true, "working", "ANSH · Working", name.replace('_', ' '))
                    val packedQuery = if (name == "whatsapp_message") {
                        val rawQ = args.optString("query", "")
                        if (rawQ.contains("||")) rawQ else {
                            val to = args.optString("recipient", args.optString("to", rawQ)).trim()
                            val msgText = args.optString("message", args.optString("text", "")).trim()
                            "$to||$msgText"
                        }
                    } else if (name == "pc_open_app") {
                        args.optString("query", args.optString("app", ""))
                    } else if (name == "pc_open_url") {
                        args.optString("query", args.optString("url", ""))
                    } else if (name == "pc_type") {
                        args.optString("query", args.optString("text", ""))
                    } else if (name == "pc_key") {
                        args.optString("query", args.optString("key", ""))
                    } else if (name == "pc_media" || name == "pc_power" || name == "pc_volume") {
                        args.optString("query", args.optString("action", ""))
                    } else {
                        args.optString("query", args.optString("app", ""))
                    }
                    val (ok, summary) = runCatching {
                        handler(
                            name,
                            args.optInt("value", args.optInt("minutes", 0)),
                            packedQuery,
                            args.optInt("hour", -1),
                            args.optInt("minute", 0),
                        )
                    }.getOrElse { false to (it.message ?: "Tool failed") }
                    responses.put(
                        JSONObject()
                            .put("id", callId)
                            .put("name", name)
                            .put("response", JSONObject().put("ok", ok).put("summary", summary)),
                    )
                }
                if (sessionSeq.get() == gen && responses.length() > 0) {
                    webSocket.send(
                        JSONObject().put("toolResponse", JSONObject().put("functionResponses", responses)).toString(),
                    )
                }
            }
            return
        }

        val serverContent = msg.optJSONObject("serverContent") ?: return

        if (serverContent.optBoolean("interrupted", false)) {
            triggerBargeInCut(gen, "Interrupted — listening")
            return
        }

        serverContent.optJSONObject("inputTranscription")?.optString("text")?.takeIf { it.isNotEmpty() }?.let { chunk ->
            val liveUser = sttEngine.appendChunk(chunk)
            _snapshot.update {
                it.copy(
                    partialTranscript = liveUser,
                    metrics = it.metrics.copy(vadToSttMs = sttEngine.lastVadToSttMs),
                )
            }
            onOverlayUpdate?.invoke(true, true, true, "listening", "ANSH · Listening", liveUser)
        }

        serverContent.optJSONObject("outputTranscription")?.optString("text")?.takeIf { it.isNotEmpty() }?.let { chunk ->
            val liveReply = responseEngine.appendOutputChunk(chunk)
            _snapshot.update {
                it.copy(
                    lastSpokenReply = liveReply,
                    metrics = it.metrics.copy(llmMs = responseEngine.lastLlmFirstTokenMs),
                )
            }
            onOverlayUpdate?.invoke(true, true, true, "speaking", "ANSH · Speaking", liveReply)
        }

        val parts = serverContent.optJSONObject("modelTurn")?.optJSONArray("parts")
        if (parts != null) {
            for (i in 0 until parts.length()) {
                val part = parts.optJSONObject(i) ?: continue
                val inline = part.optJSONObject("inlineData") ?: part.optJSONObject("inline_data")
                if (inline != null) {
                    val mime = inline.optString("mimeType", inline.optString("mime_type", ""))
                    val b64 = inline.optString("data", "")
                    if ((mime.startsWith("audio/pcm", ignoreCase = true) || mime.startsWith("audio/l16", ignoreCase = true)) && b64.isNotEmpty()) {
                        val pcm = runCatching { Base64.decode(b64, Base64.DEFAULT) }.getOrNull()
                        if (pcm != null && pcm.isNotEmpty()) {
                            val firstAudio = responseEngine.recordFirstAudioIfNeeded()
                            if (firstAudio != null) {
                                _snapshot.update {
                                    it.copy(
                                        state = VoiceState.SPEAKING,
                                        statusDetail = "Speaking...",
                                        metrics = it.metrics.copy(ttsStartMs = firstAudio, totalTurnMs = firstAudio),
                                    )
                                }
                            } else if (!ttsEngine.isPlaying()) {
                                _snapshot.update { it.copy(state = VoiceState.SPEAKING, statusDetail = "Speaking...") }
                            }
                            ttsEngine.enqueue(pcm)
                        }
                    }
                }
                part.optString("text").takeIf { it.isNotBlank() && responseEngine.isEmpty() }?.let { txt ->
                    val reply = responseEngine.appendOutputChunk(txt)
                    _snapshot.update { it.copy(lastSpokenReply = reply) }
                }
            }
        }

        if (serverContent.optBoolean("turnComplete", false)) {
            val userText = sttEngine.consumeTurn()
            val assistantText = responseEngine.consumeTurn()
            if (userText.isNotEmpty() || assistantText.isNotEmpty()) {
                synchronized(recentTurns) {
                    if (recentTurns.size >= MAX_CONTINUITY_TURNS) recentTurns.removeFirst()
                    recentTurns.addLast(userText to assistantText)
                }
                onTurnTranscript(userText, assistantText)
            }
            responseEngine.markTurnStart()
            if (!streamMicWhenReady) {
                if (ttsEngine.isPlaying()) {
                    scope.launch {
                        while (ttsEngine.isPlaying() && sessionSeq.get() == gen && isActive) {
                            delay(150L)
                        }
                        if (sessionSeq.get() == gen && !streamMicWhenReady) stopSession()
                    }
                } else {
                    stopSession()
                }
            } else {
                _snapshot.update {
                    if (sessionSeq.get() == gen) {
                        it.copy(
                            state = VoiceState.LISTENING,
                            rmsDb = 0f,
                            statusDetail = "Listening...",
                        )
                    } else it
                }
            }
        }
    }

    private fun triggerBargeInCut(gen: Long, detail: String) {
        val t0 = SystemClock.elapsedRealtime()
        ttsEngine.cancelPlayback()
        responseEngine.reset()
        val cutMs = (SystemClock.elapsedRealtime() - t0).coerceAtLeast(1L)
        _snapshot.update {
            if (sessionSeq.get() == gen) {
                it.copy(
                    state = if (streamMicWhenReady) VoiceState.LISTENING else VoiceState.INTERRUPTED,
                    statusDetail = detail,
                    errorMessage = null,
                    metrics = it.metrics.copy(
                        bargeInStopMs = cutMs,
                        bargeInCount = it.metrics.bargeInCount + 1,
                    ),
                )
            } else it
        }
    }

    private fun startMicCapture(gen: Long, webSocket: WebSocket) {
        captureEngine.start(
            sessionGuard = { sessionSeq.get() == gen && setupComplete.get() && !userStopped.get() },
            onMeter = { level -> _snapshot.update { it.copy(rmsDb = level) } },
            onError = { err -> failSession(gen, err) },
            onFrame = { frame ->
                val speaking = ttsEngine.isPlaying() || _snapshot.value.state == VoiceState.SPEAKING
                val headphones = focusController.isUsingExternalAudio()
                if (frame.isSpeech && (!speaking || headphones || frame.rms >= SPEAKER_ECHO_GATE_RMS)) {
                    sttEngine.onSpeechOnset(frame.timestampMs)
                }
                if (bargeInController.onCaptureFrame(frame, speaking, usingHeadphones = headphones)) {
                    triggerBargeInCut(gen, "Barge-in detected — listening")
                }
                // Speakerphone echo gate: never feed ANSH's own voice back to Gemini Live server VAD.
                if (speaking && !headphones && frame.rms < SPEAKER_ECHO_GATE_RMS) {
                    return@start true
                }
                val b64 = Base64.encodeToString(frame.bytes, Base64.NO_WRAP)
                val packet = JSONObject()
                    .put(
                        "realtimeInput",
                        JSONObject().put(
                            "mediaChunks",
                            JSONArray().put(
                                JSONObject()
                                    .put("mimeType", "audio/pcm;rate=${AudioCaptureEngine.SAMPLE_RATE}")
                                    .put("data", b64),
                            ),
                        ),
                    )
                    .toString()
                webSocket.send(packet)
            },
        )
    }

    private fun buildSetupJson(
        modelName: String,
        voice: GeminiVoice,
        language: SpeechLanguage,
        minimal: Boolean = false,
    ): JSONObject {
        val langHint = when (language) {
            SpeechLanguage.HINGLISH -> "Speak naturally in crisp Hinglish (Hindi + English mix) with warm, crystal-clear pronunciation."
            SpeechLanguage.HINDI -> "Speak clearly and naturally in Hindi matching the user's tone."
            SpeechLanguage.ENGLISH_IN -> "Speak clearly in natural Indian English."
            SpeechLanguage.ENGLISH_US -> "Speak clearly in natural English."
        }
        val continuityBlock = synchronized(recentTurns) {
            if (recentTurns.isEmpty()) "" else {
                "\nRecent conversation continuity (do not repeat, just keep context):\n" +
                    recentTurns.takeLast(6).joinToString("\n") { (u, a) ->
                        buildString {
                            if (u.isNotBlank()) append("User: ${u.take(180)}")
                            if (a.isNotBlank()) append(" | ANSH: ${a.take(180)}")
                        }
                    }
            }
        }
        val sysPrompt = systemPromptProvider().trim() + "\n" + langHint + continuityBlock
        val setup = JSONObject()
            .put("model", modelName)
            .put(
                "generationConfig",
                JSONObject()
                    .put("responseModalities", JSONArray().put("AUDIO"))
                    .put(
                        "speechConfig",
                        JSONObject().put(
                            "voiceConfig",
                            JSONObject().put(
                                "prebuiltVoiceConfig",
                                JSONObject().put("voiceName", voice.voiceName),
                            ),
                        ),
                    ),
            )
            .put(
                "systemInstruction",
                JSONObject().put("parts", JSONArray().put(JSONObject().put("text", sysPrompt))),
            )
        if (!minimal) {
            setup.put("tools", JSONArray().put(JSONObject().put("functionDeclarations", buildToolDeclarations())))
            setup.put("inputAudioTranscription", JSONObject())
            setup.put("outputAudioTranscription", JSONObject())
        }
        return JSONObject().put("setup", setup)
    }

    private fun buildToolDeclarations(): JSONArray = JSONArray().apply {
        fun decl(name: String, desc: String, params: JSONObject? = null) {
            val obj = JSONObject().put("name", name).put("description", desc)
            if (params != null) obj.put("parameters", params)
            put(obj)
        }
        decl("flashlight_on", "Turn the phone flashlight/torch ON.")
        decl("flashlight_off", "Turn the phone flashlight/torch OFF.")
        decl("volume_up", "Raise phone media volume.")
        decl("volume_down", "Lower phone media volume.")
        decl("mute", "Mute phone media volume.")
        decl("unmute", "Unmute phone media volume.")
        decl("media_play_pause", "Play or pause current music/media.")
        decl("media_next", "Skip to the next song/track.")
        decl("media_previous", "Go to the previous song/track.")
        decl("dnd_on", "Turn Do Not Disturb ON.")
        decl("dnd_off", "Turn Do Not Disturb OFF.")
        decl("ringer_normal", "Set ringer to normal.")
        decl("ringer_vibrate", "Set ringer to vibrate.")
        decl("ringer_silent", "Set ringer to silent.")
        decl("open_wifi_settings", "Open the Android Wi-Fi settings panel.")
        decl("open_bluetooth_settings", "Open Android Bluetooth settings.")
        decl("brightness", "Set screen brightness percentage (5-100).", JSONObject().put("type", "OBJECT").put("properties", JSONObject().put("value", JSONObject().put("type", "INTEGER"))).put("required", JSONArray().put("value")))
        decl("open_app", "Open an installed app by name.", JSONObject().put("type", "OBJECT").put("properties", JSONObject().put("query", JSONObject().put("type", "STRING"))).put("required", JSONArray().put("query")))
        decl("youtube_search", "Open YouTube and search directly for a video/song query.", JSONObject().put("type", "OBJECT").put("properties", JSONObject().put("query", JSONObject().put("type", "STRING"))).put("required", JSONArray().put("query")))
        decl("youtube_play", "Open YouTube, search for the requested song/video, AND automatically tap & play the best matching result.", JSONObject().put("type", "OBJECT").put("properties", JSONObject().put("query", JSONObject().put("type", "STRING"))).put("required", JSONArray().put("query")))
        decl("navigate_maps", "Start Google Maps navigation to a destination.", JSONObject().put("type", "OBJECT").put("properties", JSONObject().put("query", JSONObject().put("type", "STRING"))).put("required", JSONArray().put("query")))
        decl("play_music", "Play a song, artist, or playlist on Spotify or YouTube Music.", JSONObject().put("type", "OBJECT").put("properties", JSONObject().put("query", JSONObject().put("type", "STRING"))).put("required", JSONArray().put("query")))
        decl("media_now", "Check what song or media is currently playing on the phone.")
        decl("notifications_read", "Read and summarize recent unread notifications (WhatsApp, SMS, Instagram, etc.).")
        decl("screen_read", "List all visible buttons, inputs and text on the active Android screen (password fields excluded).")
        decl("screen_tap", "Tap ANY visible button or element on screen by label (e.g. Like, Share, Comment, Subscribe, Search, Skip, Send).", JSONObject().put("type", "OBJECT").put("properties", JSONObject().put("query", JSONObject().put("type", "STRING"))).put("required", JSONArray().put("query")))
        decl("screen_type", "Type text into the open search/input box on screen and press Enter/Search.", JSONObject().put("type", "OBJECT").put("properties", JSONObject().put("query", JSONObject().put("type", "STRING"))).put("required", JSONArray().put("query")))
        decl("screen_scroll", "Scroll the active screen down or up.", JSONObject().put("type", "OBJECT").put("properties", JSONObject().put("query", JSONObject().put("type", "STRING"))).put("required", JSONArray().put("query")))
        decl("screen_swipe", "Swipe on ANY app screen (up, down, left, right — great for Instagram Reels, YouTube Shorts, Stories, carousels).", JSONObject().put("type", "OBJECT").put("properties", JSONObject().put("query", JSONObject().put("type", "STRING"))).put("required", JSONArray().put("query")))
        decl("screen_tap_xy", "Tap normalized screen coordinates (query format '0.5,0.7') on ANY app including canvas/custom UI.", JSONObject().put("type", "OBJECT").put("properties", JSONObject().put("query", JSONObject().put("type", "STRING"))).put("required", JSONArray().put("query")))
        decl("screen_long_press", "Long-press normalized coordinates (query format '0.5,0.7') on ANY app.", JSONObject().put("type", "OBJECT").put("properties", JSONObject().put("query", JSONObject().put("type", "STRING"))).put("required", JSONArray().put("query")))
        decl("screen_open_notifications", "Open the Android notification shade.")
        decl("screen_open_quick_settings", "Open Android Quick Settings panel.")
        decl("screen_recents", "Open Android recent apps switcher.")
        decl("make_call", "Place a direct phone call to a contact name or phone number.", JSONObject().put("type", "OBJECT").put("properties", JSONObject().put("query", JSONObject().put("type", "STRING"))).put("required", JSONArray().put("query")))
        decl("phone_task", "Autonomously operate EVERY installed Android app step-by-step (Instagram, WhatsApp, Chrome, Amazon, Flipkart, Settings, payment apps navigation, etc.). Use whenever the user asks to DO something inside ANY app instead of only opening it.", JSONObject().put("type", "OBJECT").put("properties", JSONObject().put("query", JSONObject().put("type", "STRING"))).put("required", JSONArray().put("query")))
        decl("screen_back", "Press Android system Back button.")
        decl("screen_home", "Go to Android Home screen.")
        decl("see_screen", "Capture and visually analyze what is currently on the phone screen like Gemini.", JSONObject().put("type", "OBJECT").put("properties", JSONObject().put("query", JSONObject().put("type", "STRING"))))
        decl("web_search", "Search the live web directly without an API key.", JSONObject().put("type", "OBJECT").put("properties", JSONObject().put("query", JSONObject().put("type", "STRING"))).put("required", JSONArray().put("query")))
        decl("summarize_url", "Fetch and summarize a public HTTPS webpage link.", JSONObject().put("type", "OBJECT").put("properties", JSONObject().put("query", JSONObject().put("type", "STRING"))).put("required", JSONArray().put("query")))
        decl("device_status", "Read live phone battery %, charging, free storage, free RAM, and network type.")
        decl("clipboard_read", "Read the user's current clipboard text safely.")
        decl("open_camera", "Open ANSH Camera Vision screen so the user can point and ask.")
        decl("volume_set", "Set exact phone media volume percentage (0-100).", JSONObject().put("type", "OBJECT").put("properties", JSONObject().put("value", JSONObject().put("type", "INTEGER"))).put("required", JSONArray().put("value")))
        decl("brightness_auto", "Enable adaptive auto-brightness (or open Display settings if blocked).")
        decl("daily_briefing", "Build today's real daily briefing with tasks, reminders, calendar, weather & updates.")
        decl(
            "whatsapp_message",
            "Draft or send a WhatsApp message to a contact by name or phone number (uses notification reply if unread, else opens WhatsApp chat; confirm with user before sending sensitive messages).",
            JSONObject().put("type", "OBJECT").put(
                "properties",
                JSONObject()
                    .put("recipient", JSONObject().put("type", "STRING").put("description", "Contact name or phone number"))
                    .put("message", JSONObject().put("type", "STRING").put("description", "Message text to send")),
            ).put("required", JSONArray().put("recipient").put("message")),
        )
        decl("pc_status", "Check paired Windows PC online status, hostname, OS, RAM, battery and active window.")
        decl("pc_open_app", "Open an allowlisted app on the paired Windows PC (chrome, edge, vscode, notepad, explorer, calc, taskmgr, settings, spotify, discord, whatsapp, paint, cmd, powershell).", JSONObject().put("type", "OBJECT").put("properties", JSONObject().put("query", JSONObject().put("type", "STRING"))).put("required", JSONArray().put("query")))
        decl("pc_open_url", "Open a website URL or YouTube search on the paired Windows PC browser.", JSONObject().put("type", "OBJECT").put("properties", JSONObject().put("query", JSONObject().put("type", "STRING"))).put("required", JSONArray().put("query")))
        decl("pc_volume", "Control paired Windows PC volume (action in query: up, down, mute, set; value 0-100 for set).", JSONObject().put("type", "OBJECT").put("properties", JSONObject().put("query", JSONObject().put("type", "STRING")).put("value", JSONObject().put("type", "INTEGER"))).put("required", JSONArray().put("query")))
        decl("pc_media", "Control media playback on paired Windows PC (play_pause, next, previous, stop).", JSONObject().put("type", "OBJECT").put("properties", JSONObject().put("query", JSONObject().put("type", "STRING"))).put("required", JSONArray().put("query")))
        decl("pc_screenshot", "Capture the paired Windows PC screen and describe what is currently open on the PC.")
        decl("pc_type", "Type text into the currently focused window on the paired Windows PC.", JSONObject().put("type", "OBJECT").put("properties", JSONObject().put("query", JSONObject().put("type", "STRING"))).put("required", JSONArray().put("query")))
        decl("pc_key", "Press an allowlisted shortcut/key on the paired Windows PC (enter, space, escape, tab, alt_tab, ctrl_w, ctrl_t, win_d, f5, f11, arrow_up/down/left/right).", JSONObject().put("type", "OBJECT").put("properties", JSONObject().put("query", JSONObject().put("type", "STRING"))).put("required", JSONArray().put("query")))
        decl("pc_power", "Run a power action on the paired Windows PC (lock, sleep, restart, shutdown). Always ask confirmation before restart or shutdown.", JSONObject().put("type", "OBJECT").put("properties", JSONObject().put("query", JSONObject().put("type", "STRING"))).put("required", JSONArray().put("query")))
        decl("set_timer", "Start a countdown timer for N minutes.", JSONObject().put("type", "OBJECT").put("properties", JSONObject().put("value", JSONObject().put("type", "INTEGER"))).put("required", JSONArray().put("value")))
        decl("set_alarm", "Set an alarm for 24-hour hour (0-23) and minute (0-59).", JSONObject().put("type", "OBJECT").put("properties", JSONObject().put("hour", JSONObject().put("type", "INTEGER")).put("minute", JSONObject().put("type", "INTEGER"))).put("required", JSONArray().put("hour")))
    }

    private fun sendClientText(webSocket: WebSocket, text: String) {
        val payload = JSONObject().put(
            "clientContent",
            JSONObject()
                .put("turns", JSONArray().put(JSONObject().put("role", "user").put("parts", JSONArray().put(JSONObject().put("text", text)))))
                .put("turnComplete", true),
        ).toString()
        webSocket.send(payload)
    }

    private fun failSession(gen: Long, message: String, resumeWakeWord: Boolean = true) {
        if (sessionSeq.get() != gen) return
        stopSession(resumeWakeWord = resumeWakeWord)
        _snapshot.update {
            it.copy(
                state = VoiceState.ERROR,
                isLiveConnected = false,
                rmsDb = 0f,
                statusDetail = "Needs attention",
                errorMessage = message,
            )
        }
    }

    companion object {
        private const val LIVE_WS_BASE =
            "wss://generativelanguage.googleapis.com/ws/google.ai.generativelanguage.v1beta.GenerativeService.BidiGenerateContent"
        private const val SETUP_TIMEOUT_MS = 7_000L
        private const val MAX_RECONNECTS = 3
        private const val MAX_CONTINUITY_TURNS = 8
        private const val SPEAKER_ECHO_GATE_RMS = 2_000.0
    }
}
