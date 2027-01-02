package com.ansh.ai.viewmodel

import android.app.Activity
import android.app.Application
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.net.Uri
import android.os.Build
import android.provider.CalendarContract
import android.provider.OpenableColumns
import android.provider.Settings
import androidx.core.content.FileProvider
import androidx.fragment.app.FragmentActivity
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.ansh.ai.BuildConfig
import com.ansh.ai.data.auth.AuthRepository
import com.ansh.ai.data.auth.AuthUiState
import com.ansh.ai.data.models.ActiveNotificationItem
import com.ansh.ai.data.models.AgentMissionState
import com.ansh.ai.data.models.AgentStep
import com.ansh.ai.data.models.AnshTask
import com.ansh.ai.data.models.AnshThemeMode
import com.ansh.ai.data.models.AnshUiState
import com.ansh.ai.data.models.ApiTestResult
import com.ansh.ai.data.models.ArtifactItem
import com.ansh.ai.data.models.AuditLogEntry
import com.ansh.ai.data.models.CameraAnalysisState
import com.ansh.ai.data.models.CastDeviceItem
import com.ansh.ai.data.models.ChatMessage
import com.ansh.ai.data.models.ClipboardClip
import com.ansh.ai.data.models.ContactCandidate
import com.ansh.ai.data.models.DeepResearchState
import com.ansh.ai.data.models.DefaultWorkflows
import com.ansh.ai.data.models.DocIntelligenceState
import com.ansh.ai.data.models.FileAssistantState
import com.ansh.ai.data.models.GeminiVoice
import com.ansh.ai.data.models.MemoryEntry
import com.ansh.ai.data.models.MessageRole
import com.ansh.ai.data.models.NotificationDigestItem
import com.ansh.ai.data.models.NowPlayingState
import com.ansh.ai.data.models.OperatingState
import com.ansh.ai.data.models.PendingToolConfirmation
import com.ansh.ai.data.models.PersonalityMode
import com.ansh.ai.data.models.ScreenShareState
import com.ansh.ai.data.models.SpeechLanguage
import com.ansh.ai.data.models.SttProvider
import com.ansh.ai.data.models.TaskPriority
import com.ansh.ai.data.models.ToolActionRecord
import com.ansh.ai.data.models.ToolRisk
import com.ansh.ai.data.models.VisualHistoryEntry
import com.ansh.ai.data.models.VoiceShortcut
import com.ansh.ai.data.models.VoiceSnapshot
import com.ansh.ai.data.models.VoiceSpeed
import com.ansh.ai.data.models.VoiceState
import com.ansh.ai.data.models.VoiceStyle
import com.ansh.ai.data.models.WorkflowTemplate
import com.ansh.ai.data.models.WorkspaceState
import com.ansh.ai.data.preferences.AnshPreferences
import com.ansh.ai.data.repository.ChatRepository
import com.ansh.ai.data.repository.DailyBriefingBuilder
import com.ansh.ai.data.repository.DeviceStatusRepository
import com.ansh.ai.data.repository.DirectWebSearch
import com.ansh.ai.data.repository.DocumentBuilders
import com.ansh.ai.data.repository.DocumentIntelligence
import com.ansh.ai.data.repository.OperatingEngines
import com.ansh.ai.data.repository.ScheduleRepository
import com.ansh.ai.data.repository.SecretKeyRepository
import com.ansh.ai.integration.RustBridge
import com.ansh.ai.notifications.AnshNotificationManager
import com.ansh.ai.platform.VoiceEngine
import com.ansh.ai.platform.device.DeviceInfoProvider
import com.ansh.ai.platform.pc.PcCompanionClient
import com.ansh.ai.platform.pc.PcStatusSnapshot
import com.ansh.ai.platform.screen.ScreenShareService
import com.ansh.ai.platform.security.BiometricHelper
import com.ansh.ai.platform.tools.AnshToolRegistry
import com.ansh.ai.platform.tools.LocalToolRouter
import com.ansh.ai.platform.vision.VisionAnalyzer
import com.ansh.ai.platform.voice.AnshVoiceHub
import com.ansh.ai.platform.wake.AnshWakeWordService
import com.jarvis.phone.AnshNativeFacade
import java.io.ByteArrayOutputStream
import java.io.File
import java.lang.ref.WeakReference
import java.nio.charset.StandardCharsets
import java.util.UUID
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject

class AnshViewModel(application: Application) : AndroidViewModel(application) {
    private val appCtx = application.applicationContext
    private val prefs = AnshPreferences(appCtx)
    private val secretRepo = SecretKeyRepository(appCtx)
    private val statusRepo = DeviceStatusRepository(appCtx)
    private val scheduleRepo = ScheduleRepository(appCtx)
    private val chatRepo = ChatRepository(appCtx, prefs)
    private val docIntel = DocumentIntelligence(appCtx)
    private val authRepo = AuthRepository(appCtx)
    val authState: StateFlow<AuthUiState> = authRepo.state

    private val _uiState = MutableStateFlow(AnshUiState())
    val uiState: StateFlow<AnshUiState> = _uiState.asStateFlow()

    private val _workspaceState = MutableStateFlow(WorkspaceState())
    val workspaceState: StateFlow<WorkspaceState> = _workspaceState.asStateFlow()

    private val _operatingState = MutableStateFlow(OperatingState())
    val operatingState: StateFlow<OperatingState> = _operatingState.asStateFlow()

    private val _events = MutableSharedFlow<String>(extraBufferCapacity = 8)
    val events: SharedFlow<String> = _events.asSharedFlow()

    val navEvents: SharedFlow<String> = AnshVoiceHub.navEvents

    val screenShareState: StateFlow<ScreenShareState> = ScreenShareService.state

    private val _pcStatus = MutableStateFlow(PcStatusSnapshot())
    val pcStatus: StateFlow<PcStatusSnapshot> = _pcStatus.asStateFlow()

    private val _pcScreenBytes = MutableStateFlow<ByteArray?>(null)
    val pcScreenBytes: StateFlow<ByteArray?> = _pcScreenBytes.asStateFlow()

    private val _pcBusy = MutableStateFlow(false)
    val pcBusy: StateFlow<Boolean> = _pcBusy.asStateFlow()

    @Volatile private var activityRef: WeakReference<Activity>? = null

    fun attachActivity(activity: Activity) {
        activityRef = WeakReference(activity)
        AnshVoiceHub.attachActivity(activity)
    }

    private val voiceEngine = AnshVoiceHub.getOrCreate(appCtx)
    val voiceState: StateFlow<VoiceSnapshot> = voiceEngine.snapshot

    private var cachedDeviceSections: List<com.ansh.ai.data.models.DeviceInfoSection>? = null
    private var updatePollJob: Job? = null
    @Volatile private var autoInstallWhenReady: Boolean = false
    @Volatile private var startupUpdateCheckDone: Boolean = false

    init {
        AnshNotificationManager.initialize(appCtx)
        loadInitialState()
        viewModelScope.launch { authRepo.restoreSession() }
        // Keep Chat & tool history synced with shared AnshVoiceHub (Assist overlay + background voice).
        viewModelScope.launch {
            AnshVoiceHub.turns.collect { (uMsg, aMsg) ->
                val added = listOfNotNull(uMsg, aMsg)
                if (added.isNotEmpty()) {
                    _uiState.update { it.copy(messages = it.messages + added) }
                }
            }
        }
        viewModelScope.launch {
            AnshVoiceHub.toolEvents.collect { ev ->
                val def = AnshToolRegistry.catalog.firstOrNull { it.id == ev.toolId }
                val record = ToolActionRecord(
                    id = UUID.randomUUID().toString(),
                    toolId = ev.toolId,
                    summary = ev.summary,
                    ok = ev.ok,
                    risk = def?.risk ?: ToolRisk.LOW,
                    timestampMs = System.currentTimeMillis(),
                )
                _uiState.update { it.copy(toolHistory = (listOf(record) + it.toolHistory).take(40)) }
                recordAudit(ev.toolId, ev.summary, ev.ok)
            }
        }
        // Keep wake-word toggle immediately synced with live service state.
        viewModelScope.launch {
            AnshWakeWordService.running.collect { isRunning ->
                _uiState.update {
                    it.copy(
                        permissions = it.permissions.copy(
                            wakeWordRunning = isRunning || AnshNativeFacade.isWakeWordRunning(),
                        ),
                    )
                }
            }
        }
        // Auto-personalize greeting for any user signing in with Google.
        viewModelScope.launch {
            authRepo.state
                .map { it.user?.displayName?.trim().orEmpty() }
                .distinctUntilChanged()
                .collect { fullName ->
                    val first = fullName.substringBefore(' ').trim()
                    if (first.isNotEmpty() && prefs.userName == "Ansh") {
                        prefs.userName = first
                        _uiState.update { it.copy(userName = first) }
                    }
                }
        }
        // Dynamic Island live-voice updates are owned solely by AnshVoiceHub (no duplicate writers).
        // Auto-check signed updates once on cold launch (respects AppUpdates cache & rate limits).
        viewModelScope.launch(Dispatchers.IO) {
            delay(2_000L)
            if (!startupUpdateCheckDone) {
                startupUpdateCheckDone = true
                val snap = statusRepo.checkForUpdates(activityRef?.get(), force = false)
                _uiState.update { it.copy(update = snap) }
                if (snap.phase == "downloading") startUpdatePolling(activityRef?.get())
            }
        }
    }

    private fun loadInitialState() {
        // Fast synchronous scalar reads only (prevents cold-launch theme flash or main-thread jank).
        _uiState.value = AnshUiState(
            themeMode = prefs.themeMode,
            dynamicColor = prefs.dynamicColor,
            userName = prefs.userName,
            speechLanguage = prefs.speechLanguage,
            geminiVoice = prefs.geminiVoice,
            personalityMode = prefs.personalityMode,
            voiceStyle = prefs.voiceStyle,
            voiceSpeed = prefs.voiceSpeed,
            whisperMode = prefs.whisperMode,
            sttProvider = SttProvider.GEMINI_LIVE,
            speakReplies = prefs.speakReplies,
            notificationsEnabled = prefs.notificationsEnabled,
            biometricLockEnabled = prefs.biometricLockEnabled,
            tvHost = prefs.tvHost,
            pcHost = prefs.pcHost,
            pcMac = prefs.pcMac,
            pcPort = prefs.pcPort,
            pcPairedName = prefs.pcPairedName,
            pcPaired = PcCompanionClient.isPaired(appCtx),
            isHydrating = true,
        )
        // Hydrate Keystore checks, JSON stores, device info, routines & Rust bridge off main thread.
        viewModelScope.launch(Dispatchers.IO) {
            val messages = prefs.loadMessages()
            val memories = prefs.loadMemories()
            val artifacts = prefs.loadArtifacts()
            val tasks = prefs.loadTasks()
            val clips = prefs.loadClips()
            val shortcuts = prefs.loadVoiceShortcuts()
            val auditLog = prefs.loadAuditLog()
            val visualHistory = prefs.loadVisualHistory()
            val mode = prefs.personalityMode
            val indexedDocs = docIntel.listDocuments()
            val apps = AnshNativeFacade.getInstalledLaunchableApps(appCtx)
            val routines = scheduleRepo.loadRoutines()
            val reminders = scheduleRepo.loadReminders()
            val providers = secretRepo.loadStatuses()
            val permissions = statusRepo.readPermissions()
            val update = statusRepo.readUpdateSnapshot()
            val rustOk = RustBridge.isAvailable()
            val rustMicros = RustBridge.lastCallMicros()
            val (battery, charging) = statusRepo.readBattery()
            val deviceSections = cachedDeviceSections ?: DeviceInfoProvider.collectAll(appCtx).also {
                cachedDeviceSections = it
            }
            val nowPlaying = parseNowPlaying()
            val activeNotifs = parseActiveNotifications()
            _operatingState.update {
                it.copy(
                    personalityMode = mode,
                    voiceShortcuts = shortcuts,
                    auditLog = auditLog,
                    visualHistory = visualHistory,
                )
            }
            _workspaceState.update {
                it.copy(
                    tasks = tasks,
                    clips = clips,
                    apps = apps,
                    weatherCity = prefs.weatherCity,
                    includeNotificationsInBriefing = prefs.includeNotificationsInBriefing,
                    docIntel = DocIntelligenceState(
                        docs = indexedDocs,
                        activeDocId = indexedDocs.firstOrNull()?.id,
                    ),
                )
            }
            _uiState.update {
                it.copy(
                    isHydrating = false,
                    messages = messages,
                    memories = memories,
                    routines = routines,
                    reminders = reminders,
                    artifacts = artifacts,
                    providers = providers,
                    permissions = permissions,
                    update = update,
                    rustAvailable = rustOk,
                    rustLastMicros = rustMicros,
                    batteryPercent = battery,
                    isCharging = charging,
                    deviceSections = deviceSections,
                    nowPlaying = nowPlaying,
                    activeNotifications = activeNotifs,
                )
            }
        }
    }

    fun refreshSystemState(activity: Activity? = null) {
        viewModelScope.launch(Dispatchers.IO) {
            val (battery, charging) = statusRepo.readBattery()
            val permissions = statusRepo.readPermissions()
            val providers = secretRepo.loadStatuses()
            val routines = scheduleRepo.loadRoutines()
            val reminders = scheduleRepo.loadReminders()
            val update = statusRepo.readUpdateSnapshot(activity)
            val rustOk = RustBridge.isAvailable()
            val rustMicros = RustBridge.lastCallMicros()
            val deviceSections = DeviceInfoProvider.collectAll(appCtx)
            val nowPlaying = parseNowPlaying()
            val activeNotifs = parseActiveNotifications()
            _uiState.update {
                it.copy(
                    permissions = permissions,
                    providers = providers,
                    routines = routines,
                    reminders = reminders,
                    update = update,
                    rustAvailable = rustOk,
                    rustLastMicros = rustMicros,
                    batteryPercent = battery,
                    isCharging = charging,
                    deviceSections = deviceSections,
                    nowPlaying = nowPlaying,
                    activeNotifications = activeNotifs,
                )
            }
        }
    }

    fun setThemeMode(mode: AnshThemeMode) {
        prefs.themeMode = mode
        _uiState.update { it.copy(themeMode = mode) }
    }

    fun setDynamicColor(enabled: Boolean) {
        prefs.dynamicColor = enabled
        _uiState.update { it.copy(dynamicColor = enabled) }
    }

    fun setSpeechLanguage(language: SpeechLanguage) {
        prefs.speechLanguage = language
        _uiState.update { it.copy(speechLanguage = language) }
    }

    fun setGeminiVoice(voice: GeminiVoice) {
        prefs.geminiVoice = voice
        _uiState.update { it.copy(geminiVoice = voice) }
    }

    fun setVoiceStyle(style: VoiceStyle) {
        prefs.voiceStyle = style
        _uiState.update { it.copy(voiceStyle = style) }
    }

    fun setVoiceSpeed(speed: VoiceSpeed) {
        prefs.voiceSpeed = speed
        _uiState.update { it.copy(voiceSpeed = speed) }
    }

    fun setWhisperMode(enabled: Boolean) {
        prefs.whisperMode = enabled
        voiceEngine.applyWhisperVolume(enabled)
        _uiState.update { it.copy(whisperMode = enabled) }
        _events.tryEmit(if (enabled) "Whisper Mode ON (soft output)." else "Whisper Mode OFF.")
    }

    fun speakPlainText(text: String) {
        val clean = text.trim()
        if (clean.isEmpty()) return
        if (secretRepo.readForRequest("geminiKey") == null) {
            _events.tryEmit("Add a Gemini API key in Settings to read aloud with Gemini Live.")
            return
        }
        voiceEngine.speakViaLive(
            "Read this aloud naturally and clearly without extra commentary: ${clean.take(900)}",
            _uiState.value.speechLanguage,
        )
    }

    fun setSttProvider(provider: SttProvider) {
        prefs.sttProvider = SttProvider.GEMINI_LIVE
        _uiState.update { it.copy(sttProvider = SttProvider.GEMINI_LIVE) }
    }

    fun setSpeakReplies(enabled: Boolean) {
        prefs.speakReplies = enabled
        _uiState.update { it.copy(speakReplies = enabled) }
    }

    fun setNotificationsEnabled(enabled: Boolean) {
        prefs.notificationsEnabled = enabled
        _uiState.update { it.copy(notificationsEnabled = enabled) }
    }

    fun setBiometricLockEnabled(enabled: Boolean) {
        prefs.biometricLockEnabled = enabled
        _uiState.update { it.copy(biometricLockEnabled = enabled) }
    }

    fun ensureVoiceListening() {
        val snap = voiceState.value
        val active = snap.isLiveConnected ||
            snap.state == VoiceState.LISTENING ||
            snap.state == VoiceState.THINKING ||
            snap.state == VoiceState.GENERATING_AUDIO ||
            snap.state == VoiceState.SPEAKING
        if (!active) {
            if (AnshWakeWordService.running.value) AnshWakeWordService.stop(appCtx)
            voiceEngine.setMuted(false)
            voiceEngine.startLiveSession(_uiState.value.speechLanguage, streamMic = true)
        }
    }

    fun toggleVoiceListening() {
        val snap = voiceState.value
        val active = snap.isLiveConnected ||
            snap.state == VoiceState.LISTENING ||
            snap.state == VoiceState.THINKING ||
            snap.state == VoiceState.GENERATING_AUDIO ||
            snap.state == VoiceState.SPEAKING
        if (active) {
            voiceEngine.stopSession()
        } else {
            // Release wake-word recognizer so Gemini Live gets exclusive mic access.
            if (AnshWakeWordService.running.value) AnshWakeWordService.stop(appCtx)
            voiceEngine.setMuted(false)
            voiceEngine.startLiveSession(_uiState.value.speechLanguage, streamMic = true)
        }
    }

    fun interruptVoice() {
        voiceEngine.stopSession()
    }

    fun toggleMute() {
        voiceEngine.setMuted(!voiceState.value.isMuted)
    }

    fun testVoice() {
        val lang = _uiState.value.speechLanguage
        val sample = when (lang) {
            SpeechLanguage.HINDI -> "Namaste ${_uiState.value.userName}! Main ANSH hoon. Sirf ek short natural Hindi greeting bolo."
            SpeechLanguage.HINGLISH -> "Say a short, crisp Hinglish greeting as ANSH to ${_uiState.value.userName} confirming Gemini Live voice is crystal clear."
            SpeechLanguage.ENGLISH_IN, SpeechLanguage.ENGLISH_US -> "Say a short, warm greeting as ANSH to ${_uiState.value.userName} confirming Gemini Live voice is ready."
        }
        voiceEngine.speakViaLive(sample, lang)
    }

    fun sendMessage(text: String, fromVoice: Boolean = false) {
        val cleaned = text.trim()
        if (cleaned.isEmpty() || _uiState.value.isSendingChat) return

        val userMsg = ChatMessage(
            id = UUID.randomUUID().toString(),
            role = MessageRole.USER,
            content = cleaned,
            timestampMs = System.currentTimeMillis(),
        )
        val historySnapshot = _uiState.value.messages
        val memoriesSnapshot = _uiState.value.memories
        _uiState.update { it.copy(messages = it.messages + userMsg, isSendingChat = true) }
        viewModelScope.launch(Dispatchers.IO) { prefs.appendMessages(listOf(userMsg)) }

        viewModelScope.launch {
            // 1. Check user-defined custom Voice Shortcuts first ("developer mode", "study mode", etc.).
            val shortcut = matchVoiceShortcut(cleaned)
            if (shortcut != null) {
                val msg = runVoiceShortcut(shortcut)
                val shortcutReply = ChatMessage(
                    id = UUID.randomUUID().toString(),
                    role = MessageRole.ASSISTANT,
                    content = msg,
                    timestampMs = System.currentTimeMillis(),
                    providerLabel = "Voice Shortcut",
                )
                _uiState.update { it.copy(messages = it.messages + shortcutReply, isSendingChat = false) }
                viewModelScope.launch(Dispatchers.IO) { prefs.appendMessages(listOf(shortcutReply)) }
                return@launch
            }
            // 2. Fast local tool execution for direct phone commands (works offline too!).
            val matched = LocalToolRouter.match(cleaned)
            val reply = if (matched != null) {
                val def = AnshToolRegistry.catalog.firstOrNull { it.id == matched.toolId }
                val needsConfirm = def != null && def.risk == ToolRisk.HIGH &&
                    !(matched.toolId == "pc_power" && matched.query.equals("lock", ignoreCase = true))
                if (needsConfirm && def != null) {
                    _uiState.update {
                        it.copy(
                            pendingConfirmation = PendingToolConfirmation(
                                toolId = def.id,
                                title = def.title,
                                description = def.description,
                                risk = def.risk,
                                requiresBiometric = _uiState.value.biometricLockEnabled,
                                value = matched.value,
                                query = matched.query,
                                app = matched.app,
                            ),
                        )
                    }
                    ChatMessage(
                        id = UUID.randomUUID().toString(),
                        role = MessageRole.ASSISTANT,
                        content = "Confirm '${def.title}' before I run it.",
                        timestampMs = System.currentTimeMillis(),
                        providerLabel = "Safety Gate",
                    )
                } else {
                    val res = AnshToolRegistry.execute(
                        activity = activityRef?.get(),
                        context = appCtx,
                        toolId = matched.toolId,
                        value = matched.value,
                        query = matched.query,
                        app = matched.app,
                        hour = matched.hour,
                        minute = matched.minute,
                    )
                    val record = ToolActionRecord(
                        id = UUID.randomUUID().toString(),
                        toolId = matched.toolId,
                        summary = res.summary,
                        ok = res.ok,
                        risk = def?.risk ?: ToolRisk.LOW,
                        timestampMs = System.currentTimeMillis(),
                    )
                    _uiState.update { it.copy(toolHistory = (listOf(record) + it.toolHistory).take(40)) }
                    recordAudit(matched.toolId, res.summary, res.ok)
                    ChatMessage(
                        id = UUID.randomUUID().toString(),
                        role = MessageRole.ASSISTANT,
                        content = res.summary,
                        timestampMs = System.currentTimeMillis(),
                        providerLabel = "Phone Tool",
                        isError = !res.ok,
                    )
                }
            } else {
                chatRepo.sendMessage(
                    userText = cleaned,
                    historyOverride = historySnapshot,
                    memoriesOverride = memoriesSnapshot,
                )
            }
            _uiState.update { it.copy(messages = it.messages + reply, isSendingChat = false) }
            viewModelScope.launch(Dispatchers.IO) { prefs.appendMessages(listOf(reply)) }
            if (_uiState.value.speakReplies && !reply.isError && !voiceEngine.isLiveReady() && secretRepo.readForRequest("geminiKey") != null) {
                voiceEngine.speakViaLive(
                    "Read this reply naturally and briefly in your voice without adding extra commentary: ${reply.content.take(700)}",
                    _uiState.value.speechLanguage,
                )
            }
            if (_uiState.value.notificationsEnabled && !fromVoice && !reply.isError && matched == null) {
                AnshNotificationManager.postAssistantReply(
                    context = appCtx,
                    title = if (reply.providerLabel.isNotBlank()) "ANSH · ${reply.providerLabel}" else "ANSH",
                    message = reply.content,
                )
            }
        }
    }

    fun regenerateLastReply() {
        if (_uiState.value.isSendingChat) return
        val current = _uiState.value.messages
        val lastUserIdx = current.indexOfLast { it.role == MessageRole.USER }
        if (lastUserIdx < 0) {
            _events.tryEmit("No prompt found to regenerate.")
            return
        }
        val promptText = current[lastUserIdx].content
        val trimmed = current.take(lastUserIdx)
        _uiState.update { it.copy(messages = trimmed) }
        viewModelScope.launch(Dispatchers.IO) { prefs.saveMessages(trimmed) }
        sendMessage(promptText)
    }

    fun exportChatTranscript() {
        val msgs = _uiState.value.messages
        if (msgs.isEmpty()) {
            _events.tryEmit("Nothing to share yet.")
            return
        }
        val transcript = msgs.joinToString("\n\n") { m ->
            val who = if (m.role == MessageRole.USER) "You" else "ANSH"
            "$who:\n${m.content}"
        }
        shareText("ANSH Chat Transcript", transcript)
    }

    fun clearChatHistory() {
        _uiState.update { it.copy(messages = emptyList()) }
        viewModelScope.launch(Dispatchers.IO) { prefs.saveMessages(emptyList()) }
        _events.tryEmit("Conversation history cleared.")
    }

    fun saveApiKey(secretName: String, value: String) {
        val ok = secretRepo.save(secretName, value)
        _uiState.update { it.copy(providers = secretRepo.loadStatuses()) }
        _events.tryEmit(if (ok) "Key saved securely in Android Keystore." else "Key could not be saved.")
    }

    fun deleteApiKey(secretName: String) {
        val ok = secretRepo.delete(secretName)
        _uiState.update { it.copy(providers = secretRepo.loadStatuses()) }
        _events.tryEmit(if (ok) "Key removed from Keystore." else "Key removal failed.")
    }

    fun requestToolExecution(activity: Activity?, toolId: String, value: Int = 0, query: String = "", app: String = "") {
        val def = AnshToolRegistry.catalog.firstOrNull { it.id == toolId }
        if (def != null && (def.risk == ToolRisk.MEDIUM || def.risk == ToolRisk.HIGH)) {
            _uiState.update {
                it.copy(
                    pendingConfirmation = PendingToolConfirmation(
                        toolId = def.id,
                        title = def.title,
                        description = def.description,
                        risk = def.risk,
                        requiresBiometric = _uiState.value.biometricLockEnabled && def.risk == ToolRisk.HIGH,
                        value = value,
                        query = query,
                        app = app,
                    ),
                )
            }
            return
        }
        runToolNow(activity, toolId, def?.risk ?: ToolRisk.LOW, value, query, app)
    }

    fun dismissToolConfirmation() {
        _uiState.update { it.copy(pendingConfirmation = null) }
    }

    fun confirmPendingTool(activity: FragmentActivity?) {
        val pending = _uiState.value.pendingConfirmation ?: return
        _uiState.update { it.copy(pendingConfirmation = null) }
        if (pending.requiresBiometric && activity != null) {
            BiometricHelper.authenticate(
                activity = activity,
                title = "Confirm ${pending.title}",
                subtitle = pending.description,
                onSuccess = {
                    runToolNow(activity, pending.toolId, pending.risk, pending.value, pending.query, pending.app)
                },
                onFailure = { reason -> _events.tryEmit("Cancelled: $reason") },
            )
        } else {
            runToolNow(activity, pending.toolId, pending.risk, pending.value, pending.query, pending.app)
        }
    }

    private fun runToolNow(activity: Activity?, toolId: String, risk: ToolRisk, value: Int, query: String, app: String) {
        viewModelScope.launch {
            val res = AnshToolRegistry.execute(activity, appCtx, toolId, value, query, app)
            val record = ToolActionRecord(
                id = UUID.randomUUID().toString(),
                toolId = toolId,
                summary = res.summary,
                ok = res.ok,
                risk = risk,
                timestampMs = System.currentTimeMillis(),
            )
            _uiState.update { it.copy(toolHistory = (listOf(record) + it.toolHistory).take(40)) }
            _events.tryEmit(res.summary)
        }
    }

    fun testBiometric(activity: FragmentActivity?) {
        if (activity == null) return
        BiometricHelper.authenticate(
            activity = activity,
            title = "ANSH Security Check",
            subtitle = "Verify using fingerprint or device PIN",
            onSuccess = { _events.tryEmit("Biometric authentication succeeded.") },
            onFailure = { reason -> _events.tryEmit("Biometric check: $reason") },
        )
    }

    fun signInWithGoogle(activity: Activity?) {
        if (activity == null) return
        viewModelScope.launch { authRepo.signInWithGoogle(activity) }
    }

    fun restoreAuthSession() {
        viewModelScope.launch { authRepo.restoreSession() }
    }

    fun logout(activity: Activity?) {
        viewModelScope.launch {
            authRepo.logout(activity)
            _events.tryEmit("Signed out.")
        }
    }

    fun logoutAll(activity: Activity?) {
        viewModelScope.launch {
            val msg = authRepo.logoutAll(activity)
            _events.tryEmit(msg)
        }
    }

    fun analyzeCameraBitmap(bitmap: Bitmap, question: String, speakAnswer: Boolean = true) {
        _uiState.update { it.copy(cameraAnalysis = CameraAnalysisState(isAnalyzing = true)) }
        viewModelScope.launch {
            val key = secretRepo.readForRequest("geminiKey")
            val ocrText = runCatching { VisionAnalyzer.runOcrOnDevice(bitmap) }.getOrDefault("")
            if (speakAnswer && !key.isNullOrBlank()) {
                val jpeg = withContext(Dispatchers.Default) {
                    try {
                        val longest = maxOf(bitmap.width, bitmap.height).coerceAtLeast(1)
                        val scaled = if (longest > 768) {
                            val s = 768f / longest.toFloat()
                            Bitmap.createScaledBitmap(
                                bitmap,
                                (bitmap.width * s).toInt().coerceAtLeast(1),
                                (bitmap.height * s).toInt().coerceAtLeast(1),
                                true,
                            )
                        } else bitmap
                        try {
                            java.io.ByteArrayOutputStream().use { out ->
                                scaled.compress(Bitmap.CompressFormat.JPEG, 70, out)
                                out.toByteArray()
                            }
                        } finally {
                            if (scaled !== bitmap && !scaled.isRecycled) scaled.recycle()
                        }
                    } finally {
                        if (!bitmap.isRecycled) bitmap.recycle()
                    }
                }
                val prompt = buildString {
                    append(question.ifBlank { "Describe what you see right now in front of the camera warmly and naturally in Hinglish." })
                    if (ocrText.isNotBlank()) append("\nOn-device OCR text detected: ${ocrText.take(600)}")
                }
                voiceEngine.sendPromptWithImage(prompt, jpeg, _uiState.value.speechLanguage, streamMic = true)
                val entry = VisualHistoryEntry(
                    id = UUID.randomUUID().toString(),
                    question = question.take(160),
                    ocrSnippet = ocrText.take(300),
                    answerSnippet = "Sent to Gemini Live voice vision.",
                    timestampMs = System.currentTimeMillis(),
                )
                val nextVis = (listOf(entry) + _operatingState.value.visualHistory).take(40)
                _operatingState.update { it.copy(visualHistory = nextVis) }
                viewModelScope.launch(Dispatchers.IO) { prefs.saveVisualHistory(nextVis) }
                recordAudit("camera_vision_live", question.take(80), true)
                _uiState.update {
                    it.copy(
                        cameraAnalysis = CameraAnalysisState(
                            isAnalyzing = false,
                            lastOcrText = ocrText,
                            lastAnswer = "",
                            error = null,
                        ),
                    )
                }
                return@launch
            }
            val result = try {
                VisionAnalyzer.analyzeImage(
                    bitmap = bitmap,
                    question = "Look at this camera frame and respond warmly and naturally like Gemini (e.g. 'Haan, mujhe camera me ... dikh raha hai'). Question: $question",
                    geminiApiKey = key,
                    languageHint = _uiState.value.speechLanguage.label,
                )
            } finally {
                if (!bitmap.isRecycled) bitmap.recycle()
            }
            if (result.error == null && result.explanation.isNotBlank()) {
                val entry = VisualHistoryEntry(
                    id = UUID.randomUUID().toString(),
                    question = question.take(160),
                    ocrSnippet = result.ocrText.take(300),
                    answerSnippet = result.explanation.take(500),
                    timestampMs = System.currentTimeMillis(),
                )
                val nextVis = (listOf(entry) + _operatingState.value.visualHistory).take(40)
                _operatingState.update { it.copy(visualHistory = nextVis) }
                viewModelScope.launch(Dispatchers.IO) { prefs.saveVisualHistory(nextVis) }
                recordAudit("camera_vision", question.take(80), true)
            }
            _uiState.update {
                it.copy(
                    cameraAnalysis = CameraAnalysisState(
                        isAnalyzing = false,
                        lastOcrText = result.ocrText.ifBlank { ocrText },
                        lastAnswer = result.explanation,
                        error = result.error,
                    ),
                )
            }
        }
    }

    fun analyzeSharedScreen() {
        val svc = ScreenShareService.instance
        if (svc == null) {
            _events.tryEmit("Start screen sharing first.")
            return
        }
        val frame = svc.captureSingleFrame()
        if (frame == null) {
            _events.tryEmit("No frame available yet — switch to a screen and retry.")
            return
        }
        _events.tryEmit("Analyzing shared screen...")
        viewModelScope.launch {
            val key = secretRepo.readForRequest("geminiKey")
            val result = try {
                VisionAnalyzer.analyzeImage(
                    bitmap = frame,
                    question = "Summarize what is on this Android screen, highlight buttons/errors, and explain clearly.",
                    geminiApiKey = key,
                    languageHint = _uiState.value.speechLanguage.label,
                )
            } finally {
                if (!frame.isRecycled) frame.recycle()
            }
            ScreenShareService.updateAnalysis(result.ocrText, result.explanation, result.error)
            _events.tryEmit(result.error ?: "Screen analyzed.")
        }
    }

    fun stopScreenSharing() {
        ScreenShareService.stop(appCtx)
        refreshSystemState()
    }

    fun readAccessibleScreenSummary() {
        val raw = AnshNativeFacade.readAccessibleScreenSummary(maxNodes = 30)
        val obj = runCatching { JSONObject(raw) }.getOrNull()
        if (obj == null || !obj.optBoolean("ok", false)) {
            val msg = obj?.optString("summary")?.takeIf { it.isNotBlank() } ?: "Enable Accessibility service first."
            _uiState.update { it.copy(screenSummaryText = msg) }
            return
        }
        val app = obj.optString("app", "Unknown app")
        val items = obj.optJSONArray("items")
        val lines = buildString {
            append("App: $app\n")
            if (items != null) {
                for (i in 0 until items.length()) {
                    val item = items.optJSONObject(i) ?: continue
                    append("• ${item.optString("label")}")
                    if (item.optBoolean("clickable")) append(" [button]")
                    append("\n")
                }
            }
        }.trim()
        _uiState.update { it.copy(screenSummaryText = lines) }
    }

    fun addMemory(category: String, content: String, expiresInDays: Int = 0, isPrivate: Boolean = false) {
        val clean = content.trim()
        if (clean.isEmpty()) return
        val now = System.currentTimeMillis()
        val exp = if (expiresInDays > 0) now + expiresInDays * 86_400_000L else 0L
        val entry = MemoryEntry(
            id = UUID.randomUUID().toString(),
            category = category.trim().ifEmpty { "General" },
            content = clean,
            updatedAtMs = now,
            expiresAtMs = exp,
            isPrivate = isPrivate,
        )
        val next = listOf(entry) + _uiState.value.memories
        _uiState.update { it.copy(memories = next) }
        viewModelScope.launch(Dispatchers.IO) { prefs.saveMemories(next) }
        recordAudit("memory_add", if (isPrivate) "Saved private vault note" else "Saved ${entry.category} note", true)
        _events.tryEmit(if (isPrivate) "Saved to Private Memory Vault." else "Saved to memory.")
    }

    fun unlockPrivateVault(activity: FragmentActivity?) {
        if (_operatingState.value.privateVaultUnlocked) {
            _operatingState.update { it.copy(privateVaultUnlocked = false) }
            _events.tryEmit("Private Vault locked.")
            return
        }
        if (activity == null) {
            _events.tryEmit("Open ANSH to unlock Private Vault.")
            return
        }
        BiometricHelper.authenticate(
            activity = activity,
            title = "Unlock Private Memory Vault",
            subtitle = "Verify with fingerprint or device PIN",
            onSuccess = {
                _operatingState.update { it.copy(privateVaultUnlocked = true) }
                recordAudit("vault_unlock", "Unlocked Private Memory Vault", true)
                _events.tryEmit("Private Vault unlocked.")
            },
            onFailure = { reason -> _events.tryEmit("Vault locked: $reason") },
        )
    }

    // ── Personal AI Operating Assistant (Command Center) ──

    private fun recordAudit(action: String, detail: String, ok: Boolean) {
        val entry = AuditLogEntry(
            id = UUID.randomUUID().toString(),
            action = action,
            detail = detail.take(220),
            ok = ok,
            timestampMs = System.currentTimeMillis(),
        )
        val next = (listOf(entry) + _operatingState.value.auditLog).take(150)
        _operatingState.update { it.copy(auditLog = next) }
        viewModelScope.launch(Dispatchers.IO) { prefs.saveAuditLog(next) }
    }

    fun clearAuditLog() {
        _operatingState.update { it.copy(auditLog = emptyList()) }
        viewModelScope.launch(Dispatchers.IO) { prefs.saveAuditLog(emptyList()) }
        _events.tryEmit("Action audit log cleared.")
    }

    fun setPersonalityMode(mode: PersonalityMode) {
        prefs.personalityMode = mode
        _uiState.update { it.copy(personalityMode = mode) }
        _operatingState.update { it.copy(personalityMode = mode) }
        recordAudit("personality_mode", "Switched mode to ${mode.label}", true)
        _events.tryEmit("Mode: ${mode.label} — ${mode.tagline}")
    }

    fun addVoiceShortcut(phrase: String, actionType: String, target: String, description: String) {
        val clean = phrase.trim().lowercase()
        if (clean.isEmpty() || target.trim().isEmpty()) return
        val item = VoiceShortcut(
            id = UUID.randomUUID().toString(),
            phrase = clean,
            actionType = actionType,
            target = target.trim(),
            description = description.trim().ifBlank { target.trim() },
        )
        val next = listOf(item) + _operatingState.value.voiceShortcuts.filterNot { it.phrase.equals(clean, true) }
        _operatingState.update { it.copy(voiceShortcuts = next) }
        viewModelScope.launch(Dispatchers.IO) { prefs.saveVoiceShortcuts(next) }
        _events.tryEmit("Saved shortcut “$clean”.")
    }

    fun deleteVoiceShortcut(id: String) {
        val next = _operatingState.value.voiceShortcuts.filterNot { it.id == id }
        _operatingState.update { it.copy(voiceShortcuts = next) }
        viewModelScope.launch(Dispatchers.IO) { prefs.saveVoiceShortcuts(next) }
    }

    private fun matchVoiceShortcut(raw: String): VoiceShortcut? {
        val clean = raw.trim().lowercase()
            .replace(Regex("^(?:hey\\s+)?ansh[, ]+"), "")
            .replace(Regex("^(?:please\\s+)?(?:activate|enable|start|open|run|turn on|chalu)\\s+"), "")
            .replace(Regex("\\s+(?:activate karo|chalu karo|on karo|start karo|run karo|lagao|karo|please)$"), "")
            .trim()
        // Exact match only after stripping polite affixes so normal questions like
        // "developer mode kaise enable karein?" never hijack Chat!
        return _operatingState.value.voiceShortcuts.firstOrNull { sc ->
            clean == sc.phrase.lowercase()
        }
    }

    private suspend fun runVoiceShortcut(shortcut: VoiceShortcut): String {
        recordAudit("voice_shortcut", "${shortcut.phrase} → ${shortcut.actionType}:${shortcut.target}", true)
        return when (shortcut.actionType) {
            "mode" -> {
                val mode = runCatching { PersonalityMode.valueOf(shortcut.target.uppercase()) }
                    .getOrDefault(PersonalityMode.NORMAL)
                setPersonalityMode(mode)
                "Switched to ${mode.label} mode (${mode.tagline})."
            }
            "workflow" -> {
                val wf = DefaultWorkflows.templates.firstOrNull { it.id == shortcut.target }
                    ?: return "Workflow '${shortcut.target}' not found."
                runWorkflow(wf)
                "Running workflow: ${wf.name}."
            }
            "route" -> {
                AnshVoiceHub.emitNavigate(shortcut.target)
                "Opened ${shortcut.target}."
            }
            "tool" -> {
                val res = AnshToolRegistry.execute(activityRef?.get(), appCtx, shortcut.target)
                res.summary
            }
            else -> shortcut.target
        }
    }

    fun runAgentTeam(goal: String) {
        val clean = goal.trim()
        if (clean.isEmpty() || _operatingState.value.mission.isRunning) return
        val initialSteps = listOf(
            AgentStep("Planner", "running"),
            AgentStep("Researcher", "pending"),
            AgentStep("Specialist", "pending"),
            AgentStep("Reviewer", "pending"),
        )
        _operatingState.update {
            it.copy(mission = AgentMissionState(isRunning = true, goal = clean, steps = initialSteps))
        }
        viewModelScope.launch {
            val steps = initialSteps.toMutableList()
            fun updateStep(idx: Int, status: String, out: String = steps[idx].output) {
                steps[idx] = steps[idx].copy(status = status, output = out)
                _operatingState.update { it.copy(mission = it.mission.copy(steps = steps.toList())) }
            }

            // 1. Planner
            val plan = chatRepo.generateUtilityText(
                prompt = "Goal: $clean\nBreak this into 3 crisp research/execution sub-tasks.",
                systemHint = "You are the Planner agent. Be concrete and brief.",
            ).getOrElse { "1. Research key facts\n2. Draft solution\n3. Verify edge cases" }
            updateStep(0, "done", plan)
            updateStep(1, "running")

            // 2. Researcher (real live web search!)
            val hits = DirectWebSearch.search(clean, maxResults = 5)
            val researchBlock = if (hits.isNotEmpty()) {
                DirectWebSearch.formatForPrompt(hits)
            } else {
                "No live web sources returned; rely on reasoning and mark unverified facts honestly."
            }
            updateStep(1, "done", researchBlock.take(700))
            updateStep(2, "running")

            // 3. Specialist (Coder / Analyst / Writer based on goal)
            val specialistOut = chatRepo.generateUtilityText(
                prompt = "Goal: $clean\n\nPlan:\n$plan\n\nResearch:\n$researchBlock\n\nProduce the detailed deliverable (code, structured analysis, or action plan).",
                systemHint = "You are the Specialist agent in ANSH Mission Control. Active style: ${_operatingState.value.personalityMode.instruction}",
            ).getOrElse { err ->
                updateStep(2, "error", err.message ?: "Failed")
                _operatingState.update {
                    it.copy(mission = it.mission.copy(isRunning = false, error = err.message ?: "Agent team failed."))
                }
                recordAudit("agent_team", "Failed: $clean", false)
                return@launch
            }
            updateStep(2, "done", specialistOut.take(700))
            updateStep(3, "running")

            // 4. Reviewer
            val finalOut = chatRepo.generateUtilityText(
                prompt = "Review and polish this solution for '$clean'. Fix gaps, tighten bullets, and end with 3 concrete next steps.\n\nDraft:\n${specialistOut.take(4000)}",
                systemHint = "You are the Reviewer agent. Output the clean final answer only.",
            ).getOrElse { specialistOut }
            updateStep(3, "done", "Verified & finalized")
            _operatingState.update {
                it.copy(
                    mission = it.mission.copy(
                        isRunning = false,
                        steps = steps.toList(),
                        finalOutput = finalOut,
                        error = null,
                    ),
                )
            }
            recordAudit("agent_team", "Completed mission: ${clean.take(60)}", true)
        }
    }

    fun decomposeTask(bigTask: String, addToTaskManager: Boolean = false) {
        val clean = bigTask.trim()
        if (clean.isEmpty() || _operatingState.value.isDecomposing) return
        _operatingState.update { it.copy(isDecomposing = true, decomposedSteps = emptyList()) }
        viewModelScope.launch {
            val raw = chatRepo.generateUtilityText(
                prompt = "Break this big task into 5-7 short, actionable step-by-step subtasks (one per line, prefixed with '- '):\n$clean",
                systemHint = "Output ONLY bullet lines, no intro or outro.",
            ).getOrElse {
                "- Define scope & deadline for: $clean\n- Gather required info/tools\n- Execute core milestone\n- Review & test\n- Finalize & ship"
            }
            val parsed = raw.lines()
                .map { it.trim().removePrefix("-").removePrefix("•").removePrefix("*").replace(Regex("^\\d+[.)]\\s*"), "").trim() }
                .filter { it.length >= 4 }
                .take(8)
            _operatingState.update { it.copy(isDecomposing = false, decomposedSteps = parsed) }
            if (addToTaskManager && parsed.isNotEmpty()) {
                val now = System.currentTimeMillis()
                val added = parsed.map { line ->
                    AnshTask(
                        id = UUID.randomUUID().toString(),
                        title = line.take(120),
                        dueLabel = "From ${clean.take(22)}",
                        priority = TaskPriority.MEDIUM,
                        done = false,
                        createdAtMs = now,
                    )
                }
                val next = added + _workspaceState.value.tasks
                _workspaceState.update { it.copy(tasks = next) }
                viewModelScope.launch(Dispatchers.IO) { prefs.saveTasks(next) }
                recordAudit("task_decompose", "Added ${added.size} subtasks for $clean", true)
                _events.tryEmit("Added ${added.size} subtasks to Task Manager.")
            }
        }
    }

    fun analyzeGithubRepo(repoInput: String) {
        val clean = repoInput.trim()
        if (clean.isEmpty() || _operatingState.value.isRunningDev) return
        _operatingState.update { it.copy(isRunningDev = true, devLabel = "REPO INTELLIGENCE", devOutput = "") }
        viewModelScope.launch {
            val ctxRes = OperatingEngines.fetchGithubRepoContext(clean)
            ctxRes.fold(
                onSuccess = { repoCtx ->
                    val ai = chatRepo.generateUtilityText(
                        prompt = "Analyze this public GitHub repository. Explain: 1) Purpose, 2) Tech Stack & Architecture, 3) Key Folders/Files, 4) Quick-start / Risks.\n\n$repoCtx",
                        systemHint = "You are a senior software architect. Cite only facts from the provided metadata/README.",
                    ).getOrElse { repoCtx }
                    _operatingState.update { it.copy(isRunningDev = false, devOutput = ai) }
                    recordAudit("repo_analyze", clean, true)
                },
                onFailure = { err ->
                    _operatingState.update { it.copy(isRunningDev = false, devOutput = err.message ?: "Could not fetch repository.") }
                    recordAudit("repo_analyze", err.message ?: "Failed", false)
                },
            )
        }
    }

    fun runBugDetective(logs: String) {
        val clean = logs.trim()
        if (clean.isEmpty() || _operatingState.value.isRunningDev) return
        _operatingState.update { it.copy(isRunningDev = true, devLabel = "BUG DETECTIVE", devOutput = "") }
        viewModelScope.launch {
            val out = chatRepo.generateUtilityText(
                prompt = "Analyze this crash log / stack trace / error output. Give: 1) Exact Root Cause, 2) Probable File/Line, 3) Minimal Fix, 4) Verification Step.\n\n${clean.take(5500)}",
                systemHint = "Be surgical, practical, and never invent stack frames not present in the input.",
            ).getOrElse { err -> err.message ?: "Bug analysis failed." }
            _operatingState.update { it.copy(isRunningDev = false, devOutput = out) }
            recordAudit("bug_detective", "Analyzed ${clean.length} chars of logs", true)
        }
    }

    fun runCodeReview(code: String) {
        val clean = code.trim()
        if (clean.isEmpty() || _operatingState.value.isRunningDev) return
        _operatingState.update { it.copy(isRunningDev = true, devLabel = "CODE REVIEW AGENT", devOutput = "") }
        viewModelScope.launch {
            val out = chatRepo.generateUtilityText(
                prompt = "Perform a strict code review covering: 1) Bugs & Null/Race Risks, 2) Security Issues, 3) Performance, 4) Cleanest Improved Snippet.\n\n${clean.take(5500)}",
                systemHint = "Be concise, high-signal, and honest about severity.",
            ).getOrElse { err -> err.message ?: "Code review failed." }
            _operatingState.update { it.copy(isRunningDev = false, devOutput = out) }
            recordAudit("code_review", "Reviewed ${clean.length} chars of code", true)
        }
    }

    fun runApiTest(method: String, url: String, body: String) {
        val cleanUrl = url.trim()
        if (cleanUrl.isEmpty() || _operatingState.value.apiTest.isRunning) return
        _operatingState.update { it.copy(apiTest = ApiTestResult(isRunning = true)) }
        viewModelScope.launch {
            val res = OperatingEngines.runApiTest(method, cleanUrl, body)
            res.fold(
                onSuccess = { resp ->
                    val explanation = chatRepo.generateUtilityText(
                        prompt = "Briefly explain this HTTP ${resp.statusCode} (${resp.latencyMs}ms) response from $method $cleanUrl in 3 bullets:\n${resp.body.take(2500)}",
                        systemHint = "Be crisp and technical.",
                    ).getOrDefault("")
                    _operatingState.update {
                        it.copy(
                            apiTest = ApiTestResult(
                                isRunning = false,
                                statusCode = resp.statusCode,
                                latencyMs = resp.latencyMs,
                                responseBody = resp.body.take(6_000),
                                aiExplanation = explanation,
                            ),
                        )
                    }
                    recordAudit("api_test", "$method $cleanUrl → HTTP ${resp.statusCode} (${resp.latencyMs}ms)", resp.statusCode in 200..299)
                },
                onFailure = { err ->
                    _operatingState.update {
                        it.copy(apiTest = ApiTestResult(isRunning = false, error = err.message ?: "Request failed."))
                    }
                    recordAudit("api_test", "$method $cleanUrl failed", false)
                },
            )
        }
    }

    fun runLiveTranslate(text: String, targetLanguage: String) {
        val clean = text.trim()
        if (clean.isEmpty() || _operatingState.value.isTranslating) return
        _operatingState.update { it.copy(isTranslating = true) }
        viewModelScope.launch {
            val out = chatRepo.generateUtilityText(
                prompt = "Translate naturally into $targetLanguage (preserve tone and idioms, output ONLY the translation):\n\n${clean.take(3000)}",
                systemHint = "Output only the translated text.",
            ).getOrElse { err -> err.message ?: "Translation failed." }
            _operatingState.update { it.copy(isTranslating = false, translateOutput = out) }
            recordAudit("translate", "→ $targetLanguage", true)
        }
    }

    fun runDecisionAssistant(question: String, options: String) {
        val clean = question.trim()
        if (clean.isEmpty() || _operatingState.value.isAnalyzingDecision) return
        _operatingState.update { it.copy(isAnalyzingDecision = true) }
        viewModelScope.launch {
            val out = chatRepo.generateUtilityText(
                prompt = "Decision: $clean\nOptions: ${options.ifBlank { "Infer realistic options" }}\n\nCompare clearly with:\n- Pros & Cons per option\n- Key Risks / Trade-offs\n- Practical Recommendation",
                systemHint = "Be balanced, concrete, and realistic.",
            ).getOrElse { err -> err.message ?: "Decision analysis failed." }
            _operatingState.update { it.copy(isAnalyzingDecision = false, decisionOutput = out) }
            recordAudit("decision_assist", clean.take(60), true)
        }
    }

    fun simulateWorkflow(workflow: WorkflowTemplate) {
        val preview = buildString {
            appendLine("DRY-RUN SIMULATION · ${workflow.name}")
            workflow.steps.forEachIndexed { idx, s ->
                appendLine("${idx + 1}. [${s.risk}] ${s.label} (${s.kind}: ${s.target}${if (s.value > 0) "=${s.value}" else ""})")
            }
            append("No device settings changed yet. Tap Run to execute.")
        }
        _operatingState.update {
            it.copy(simulatedWorkflowId = workflow.id, simulatedPreview = preview, workflowStatus = "")
        }
    }

    fun runWorkflow(workflow: WorkflowTemplate) {
        viewModelScope.launch {
            val results = mutableListOf<String>()
            var allOk = true
            workflow.steps.forEach { step ->
                when (step.kind) {
                    "mode" -> {
                        val mode = runCatching { PersonalityMode.valueOf(step.target) }.getOrDefault(PersonalityMode.NORMAL)
                        setPersonalityMode(mode)
                        results.add("✓ Mode → ${mode.label}")
                    }
                    "route" -> {
                        AnshVoiceHub.emitNavigate(step.target)
                        results.add("✓ Opened ${step.target}")
                    }
                    "briefing" -> {
                        buildDailyBriefing()
                        results.add("✓ Building daily briefing")
                    }
                    "tool" -> {
                        val r = AnshToolRegistry.execute(activityRef?.get(), appCtx, step.target, value = step.value)
                        if (!r.ok) allOk = false
                        results.add("${if (r.ok) "✓" else "✗"} ${r.summary}")
                    }
                }
            }
            val summary = results.joinToString("\n")
            _operatingState.update { it.copy(workflowStatus = summary, simulatedPreview = "", simulatedWorkflowId = null) }
            recordAudit("workflow:${workflow.id}", workflow.name, allOk)
            _events.tryEmit("Workflow finished: ${workflow.name}")
        }
    }

    fun deleteMemory(id: String) {
        val next = _uiState.value.memories.filterNot { it.id == id }
        _uiState.update { it.copy(memories = next) }
        viewModelScope.launch(Dispatchers.IO) { prefs.saveMemories(next) }
    }

    fun saveArtifact(title: String, language: String, content: String) {
        if (content.isBlank()) return
        val item = ArtifactItem(
            id = UUID.randomUUID().toString(),
            title = title.trim().ifEmpty { "Saved snippet" },
            language = language.trim().ifEmpty { "text" },
            content = content,
            createdAtMs = System.currentTimeMillis(),
        )
        val next = listOf(item) + _uiState.value.artifacts
        _uiState.update { it.copy(artifacts = next) }
        viewModelScope.launch(Dispatchers.IO) { prefs.saveArtifacts(next) }
        _events.tryEmit("Saved to Artifacts.")
    }

    fun deleteArtifact(id: String) {
        val next = _uiState.value.artifacts.filterNot { it.id == id }
        _uiState.update { it.copy(artifacts = next) }
        viewModelScope.launch(Dispatchers.IO) { prefs.saveArtifacts(next) }
    }

    fun copyText(label: String, text: String) {
        val cm = appCtx.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        cm.setPrimaryClip(ClipData.newPlainText(label, text))
        _events.tryEmit("Copied to clipboard.")
    }

    fun shareText(title: String, text: String) {
        val intent = Intent(Intent.ACTION_SEND).apply {
            type = "text/plain"
            putExtra(Intent.EXTRA_SUBJECT, title)
            putExtra(Intent.EXTRA_TEXT, text)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        runCatching {
            appCtx.startActivity(Intent.createChooser(intent, title).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        }
    }

    fun openQuickTimer(minutes: Int = 15) {
        if (!scheduleRepo.openSetTimer(minutes)) _events.tryEmit("No Clock app available for timers.")
    }

    fun openClockAlarms() {
        if (!scheduleRepo.openAlarms()) _events.tryEmit("No Clock app available.")
    }

    fun addRoutine(name: String, hour: Int, minute: Int, days: List<Int>, brief: Boolean) {
        viewModelScope.launch(Dispatchers.IO) {
            val current = runCatching { JSONArray(AnshNativeFacade.getRoutineAlarmsJson(appCtx)) }.getOrElse { JSONArray() }
            val next = JSONArray()
            for (i in 0 until current.length()) {
                val o = current.optJSONObject(i) ?: continue
                if (!o.optString("name").equals(name, ignoreCase = true)) next.put(o)
            }
            next.put(
                JSONObject()
                    .put("name", name)
                    .put("hour", hour)
                    .put("minute", minute)
                    .put("days", JSONArray(days))
                    .put("brief", brief)
                    .put("lastRun", ""),
            )
            AnshNativeFacade.syncRoutineAlarmsJson(appCtx, next.toString())
            val updated = scheduleRepo.loadRoutines()
            _uiState.update { it.copy(routines = updated) }
            _events.tryEmit("Scheduled routine '$name'.")
        }
    }

    fun deleteRoutine(name: String) {
        viewModelScope.launch(Dispatchers.IO) {
            val current = runCatching { JSONArray(AnshNativeFacade.getRoutineAlarmsJson(appCtx)) }.getOrElse { JSONArray() }
            val next = JSONArray()
            for (i in 0 until current.length()) {
                val o = current.optJSONObject(i) ?: continue
                if (!o.optString("name").equals(name, ignoreCase = true)) next.put(o)
            }
            AnshNativeFacade.syncRoutineAlarmsJson(appCtx, next.toString())
            val updated = scheduleRepo.loadRoutines()
            _uiState.update { it.copy(routines = updated) }
            _events.tryEmit("Deleted routine '$name'.")
        }
    }

    fun saveDeviceConfig(tvHost: String, pcHost: String, pcMac: String) {
        prefs.tvHost = tvHost
        prefs.pcHost = pcHost
        prefs.pcMac = pcMac
        _uiState.update { it.copy(tvHost = tvHost.trim(), pcHost = pcHost.trim(), pcMac = pcMac.trim()) }
        _events.tryEmit("Saved device addresses.")
    }

    fun scanCastDevices() {
        if (_uiState.value.isScanningDevices) return
        _uiState.update { it.copy(isScanningDevices = true) }
        viewModelScope.launch(Dispatchers.IO) {
            val raw = AnshNativeFacade.scanCastDevicesJson(appCtx, 4_000L)
            val obj = runCatching { JSONObject(raw) }.getOrNull()
            val arr = obj?.optJSONArray("devices") ?: JSONArray()
            val found = (0 until arr.length()).mapNotNull { i ->
                val d = arr.optJSONObject(i) ?: return@mapNotNull null
                val host = d.optString("host").trim()
                val name = d.optString("name").trim()
                if (host.isEmpty() || name.isEmpty()) null else CastDeviceItem(
                    id = d.optString("id", host),
                    name = name,
                    model = d.optString("model", ""),
                    host = host,
                    port = d.optInt("port", 8009),
                )
            }
            val err = obj?.optString("error").orEmpty()
            _uiState.update { it.copy(castDevices = found, isScanningDevices = false) }
            _events.tryEmit(
                when {
                    err.isNotBlank() -> err
                    found.isEmpty() -> "No Cast/Android TV devices found on Wi-Fi."
                    else -> "Found ${found.size} TV/Cast device${if (found.size > 1) "s" else ""}."
                },
            )
        }
    }

    fun runTvAction(host: String, action: String) {
        val clean = host.trim()
        if (clean.isEmpty()) {
            _events.tryEmit("Enter or select a TV IP address first.")
            return
        }
        viewModelScope.launch(Dispatchers.IO) {
            val raw = AnshNativeFacade.executeTvRemoteAction(appCtx, clean, action)
            val summary = runCatching { JSONObject(raw).optString("summary") }.getOrNull()
                ?.takeIf { it.isNotBlank() } ?: "TV action finished."
            _events.tryEmit(summary)
        }
    }

    fun wakePc(mac: String, nearIp: String) {
        viewModelScope.launch(Dispatchers.IO) {
            val raw = AnshNativeFacade.sendWakeOnLan(mac.trim(), nearIp.trim())
            val summary = runCatching { JSONObject(raw).optString("summary") }.getOrNull()
                ?.takeIf { it.isNotBlank() } ?: "Wake-on-LAN packet sent."
            _events.tryEmit(summary)
        }
    }

    fun pairPc(host: String, portStr: String, pin: String) {
        if (_pcBusy.value) return
        val port = portStr.trim().toIntOrNull()?.coerceIn(1, 65535) ?: 8787
        _pcBusy.value = true
        viewModelScope.launch {
            val res = PcCompanionClient.pair(appCtx, host, port, pin)
            _pcBusy.value = false
            _uiState.update {
                it.copy(
                    pcHost = prefs.pcHost,
                    pcPort = prefs.pcPort,
                    pcPairedName = prefs.pcPairedName,
                    pcPaired = PcCompanionClient.isPaired(appCtx),
                )
            }
            _events.tryEmit(res.summary)
            recordAudit("pc_pair", res.summary.take(80), res.ok)
            if (res.ok) refreshPcStatus()
        }
    }

    fun unpairPc() {
        PcCompanionClient.unpair(appCtx)
        _pcScreenBytes.value = null
        _pcStatus.value = PcStatusSnapshot(online = false, paired = false, error = "Unpaired.")
        _uiState.update { it.copy(pcPaired = false, pcPairedName = "") }
        _events.tryEmit("PC unpaired.")
    }

    fun refreshPcStatus() {
        viewModelScope.launch {
            val st = PcCompanionClient.fetchStatus(appCtx)
            _pcStatus.value = st
            _uiState.update {
                it.copy(
                    pcPaired = st.paired,
                    pcPairedName = if (st.host.isNotBlank()) st.host else it.pcPairedName,
                )
            }
        }
    }

    fun capturePcScreen() {
        viewModelScope.launch {
            val res = PcCompanionClient.captureScreen(appCtx)
            res.onSuccess { bytes ->
                _pcScreenBytes.value = bytes
            }.onFailure { err ->
                _events.tryEmit(err.message ?: "PC screen capture failed.")
            }
        }
    }

    fun runPcAction(kind: String, value: String = "", intVal: Int = 0, nx: Float = 0.5f, ny: Float = 0.5f) {
        viewModelScope.launch {
            val r = when (kind) {
                "app" -> PcCompanionClient.openApp(appCtx, value)
                "url" -> PcCompanionClient.openUrl(appCtx, value)
                "volume" -> PcCompanionClient.volume(appCtx, value, intVal)
                "media" -> PcCompanionClient.media(appCtx, value)
                "key" -> PcCompanionClient.pressKey(appCtx, value)
                "type" -> PcCompanionClient.typeText(appCtx, value)
                "click" -> PcCompanionClient.mouse(appCtx, value.ifBlank { "click" }, nx, ny)
                "power" -> PcCompanionClient.power(appCtx, value)
                else -> com.ansh.ai.platform.pc.PcActionReply(false, "Unknown PC action.")
            }
            recordAudit("pc_$kind", "$value ${if (intVal > 0) intVal else ""}".trim().take(60), r.ok)
            _events.tryEmit(r.summary)
            if (kind == "app" || kind == "url" || kind == "click" || kind == "key" || kind == "type") {
                kotlinx.coroutines.delay(if (kind == "app" || kind == "url") 800L else 280L)
                capturePcScreen()
            }
        }
    }

    fun checkUpdates(activity: Activity?) {
        viewModelScope.launch {
            _events.tryEmit("Checking for signed updates...")
            val snap = statusRepo.checkForUpdates(activity, force = true)
            _uiState.update { it.copy(update = snap) }
            if (snap.phase == "downloading") startUpdatePolling(activity)
            val msg = when {
                !snap.error.isNullOrBlank() -> snap.error
                !snap.latestVersion.isNullOrBlank() && snap.phase != "up-to-date" -> "Update ${snap.latestVersion} available."
                else -> "You are up to date."
            }
            _events.tryEmit(msg)
        }
    }

    fun startUpdateDownloadAndInstall(activity: Activity?) {
        val releaseId = _uiState.value.update.releaseId ?: return
        autoInstallWhenReady = true
        viewModelScope.launch {
            val snap = statusRepo.downloadUpdate(activity, releaseId)
            _uiState.update { it.copy(update = snap) }
            when {
                !snap.error.isNullOrBlank() -> {
                    autoInstallWhenReady = false
                    _events.tryEmit(snap.error)
                }
                snap.phase == "ready" && activity != null -> {
                    autoInstallWhenReady = false
                    installUpdate(activity)
                }
                snap.phase == "downloading" -> startUpdatePolling(activity)
            }
        }
    }

    private fun startUpdatePolling(activity: Activity?) {
        updatePollJob?.cancel()
        updatePollJob = viewModelScope.launch(Dispatchers.IO) {
            var polls = 0
            while (polls < 600) {
                polls += 1
                val snap = statusRepo.readUpdateSnapshot(activity ?: activityRef?.get())
                _uiState.update { it.copy(update = snap) }
                if (snap.phase == "ready") {
                    val targetActivity = activityRef?.get() ?: activity
                    if (autoInstallWhenReady && targetActivity != null) {
                        autoInstallWhenReady = false
                        installUpdate(targetActivity)
                    }
                    break
                }
                if (snap.phase != "downloading") {
                    if (!snap.error.isNullOrBlank()) autoInstallWhenReady = false
                    break
                }
                delay(900L)
            }
        }
    }

    fun installUpdate(activity: Activity) {
        val releaseId = _uiState.value.update.releaseId ?: return
        viewModelScope.launch {
            val snap = statusRepo.installUpdate(activity, releaseId)
            _uiState.update { it.copy(update = snap) }
            snap.error?.let { _events.tryEmit(it) }
        }
    }

    fun toggleDynamicIslandPreview(enabled: Boolean) {
        _uiState.update { it.copy(dynamicIslandPreview = enabled) }
        AnshVoiceHub.setIslandPreviewEnabled(appCtx, enabled)
    }

    fun emergencyStop() {
        AnshVoiceHub.setIslandPreviewEnabled(appCtx, false)
        voiceEngine.stopSession(resumeWakeWord = false)
        ScreenShareService.stop(appCtx)
        AnshWakeWordService.stop(appCtx)
        AnshNativeFacade.stopWakeWord(appCtx)
        AnshNativeFacade.triggerEmergencyStop()
        _uiState.update { it.copy(dynamicIslandPreview = false, pendingConfirmation = null) }
        _events.tryEmit("Emergency STOP signaled.")
    }

    fun refreshMediaAndNotifications() {
        viewModelScope.launch(Dispatchers.IO) {
            val np = parseNowPlaying()
            val notifs = parseActiveNotifications()
            _uiState.update { it.copy(nowPlaying = np, activeNotifications = notifs) }
        }
    }

    private fun parseNowPlaying(): NowPlayingState {
        val raw = runCatching { AnshNativeFacade.getNowPlayingJson(appCtx) }.getOrNull() ?: return NowPlayingState()
        val obj = runCatching { org.json.JSONObject(raw) }.getOrNull() ?: return NowPlayingState()
        val ok = obj.optBoolean("ok", false)
        return NowPlayingState(
            ok = ok,
            pkg = obj.optString("package"),
            title = obj.optString("title"),
            artist = obj.optString("artist"),
            playing = obj.optBoolean("playing", false),
            positionMs = obj.optLong("position", 0L),
            message = if (ok) "" else obj.optString("summary"),
        )
    }

    private fun parseActiveNotifications(): List<ActiveNotificationItem> {
        if (!AnshNativeFacade.isNotificationAccessEnabled(appCtx)) return emptyList()
        val raw = runCatching { AnshNativeFacade.getActiveNotificationsJson() }.getOrNull() ?: return emptyList()
        val arr = runCatching { org.json.JSONArray(raw) }.getOrNull() ?: return emptyList()
        return buildList {
            for (i in 0 until arr.length()) {
                val obj = arr.optJSONObject(i) ?: continue
                val key = obj.optString("key")
                if (key.isBlank()) continue
                add(
                    ActiveNotificationItem(
                        key = key,
                        pkg = obj.optString("pkg"),
                        app = obj.optString("app"),
                        title = obj.optString("title"),
                        text = obj.optString("text"),
                        postTime = obj.optLong("postTime", 0L),
                        canReply = obj.optBoolean("canReply", false),
                    ),
                )
            }
        }
    }

    fun replyToNotification(key: String, text: String) {
        viewModelScope.launch(Dispatchers.IO) {
            val raw = AnshNativeFacade.replyToNotificationByKeyJson(key, text)
            val obj = runCatching { org.json.JSONObject(raw) }.getOrNull()
            _events.tryEmit(obj?.optString("summary").orEmpty().ifBlank { "Reply finished." })
            refreshMediaAndNotifications()
        }
    }

    fun actOnNotification(key: String, action: String) {
        viewModelScope.launch(Dispatchers.IO) {
            val raw = AnshNativeFacade.actOnNotificationJson(key, action)
            val obj = runCatching { org.json.JSONObject(raw) }.getOrNull()
            _events.tryEmit(obj?.optString("summary").orEmpty().ifBlank { "Done." })
            refreshMediaAndNotifications()
        }
    }

    fun clearContactCandidates() {
        _uiState.update { it.copy(contactCandidates = emptyList(), contactLookupMessage = "") }
    }

    fun resolveContact(activity: Activity?, query: String, app: String) {
        if (activity == null) {
            _events.tryEmit("Open ANSH to look up contacts.")
            return
        }
        viewModelScope.launch(Dispatchers.IO) {
            val raw = AnshNativeFacade.resolveContactJson(activity, query, app)
            val obj = runCatching { org.json.JSONObject(raw) }.getOrNull()
            if (obj == null) {
                _uiState.update { it.copy(contactCandidates = emptyList(), contactLookupMessage = "Lookup failed.") }
                return@launch
            }
            if (obj.optBoolean("ok", false)) {
                val cand = ContactCandidate(
                    name = obj.optString("name"),
                    number = obj.optString("number"),
                    route = obj.optString("route"),
                    app = obj.optString("app", app),
                )
                _uiState.update {
                    it.copy(
                        contactCandidates = listOf(cand),
                        contactLookupMessage = "Found ${cand.name}. Tap Draft or Call to preview.",
                    )
                }
            } else {
                val summary = obj.optString("summary").ifBlank { "No matching contact found." }
                _uiState.update { it.copy(contactCandidates = emptyList(), contactLookupMessage = summary) }
                _events.tryEmit(summary)
            }
        }
    }

    fun sendApprovedComm(activity: Activity?, action: String, candidate: ContactCandidate, text: String) {
        if (activity == null) {
            _events.tryEmit("Open ANSH to complete this action.")
            return
        }
        viewModelScope.launch(Dispatchers.IO) {
            val raw = AnshNativeFacade.sendApprovedCommJson(
                activity = activity,
                action = action,
                name = candidate.name,
                number = candidate.number,
                route = candidate.route,
                app = candidate.app,
                text = text,
                video = false,
            )
            val obj = runCatching { org.json.JSONObject(raw) }.getOrNull()
            val summary = obj?.optString("summary").orEmpty().ifBlank { "Action completed." }
            _events.tryEmit(summary)
        }
    }

    fun openAssistOverlay(activity: Activity?) {
        val ctx = activity ?: appCtx
        AnshNativeFacade.markInternalAssistLaunch()
        val intent = Intent(ctx, com.ansh.ai.assist.AnshAssistActivity::class.java).apply {
            if (activity == null) addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        runCatching { ctx.startActivity(intent) }.onFailure {
            AnshNativeFacade.consumeInternalAssistLaunch()
            _events.tryEmit("Could not open assistant overlay.")
        }
    }

    fun toggleWakeWord(enable: Boolean) {
        if (enable) {
            if (!_uiState.value.permissions.microphone) {
                _events.tryEmit("Allow Mic permission first to enable wake word.")
                return
            }
            prefs.wakeWordEnabled = true
            AnshWakeWordService.start(appCtx)
            _events.tryEmit("Listening for: Ansh, Hey Ansh, Listen, Suno, AI")
        } else {
            prefs.wakeWordEnabled = false
            AnshWakeWordService.stop(appCtx)
            AnshNativeFacade.stopWakeWord(appCtx)
            _events.tryEmit("Wake-word listener stopped.")
        }
        refreshSystemState()
    }

    fun stopWakeWord() {
        toggleWakeWord(false)
    }

    fun openAccessibilitySettings() = AnshNativeFacade.openAccessibilitySettings(appCtx)
    fun openOverlaySettings() = AnshNativeFacade.openOverlaySettings(appCtx)
    fun openNotificationListenerSettings() = AnshNativeFacade.openNotificationListenerSettings(appCtx)
    fun openAppDetailsSettings() = AnshNativeFacade.openAppDetailsSettings(appCtx)

    fun openDefaultAssistantSettings() {
        val intent = Intent(Settings.ACTION_VOICE_INPUT_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        val ok = runCatching { appCtx.startActivity(intent); true }.getOrDefault(false)
        if (!ok) {
            runCatching {
                appCtx.startActivity(Intent(Settings.ACTION_MANAGE_DEFAULT_APPS_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            }
        }
    }

    fun openBatteryOptimizationSettings() {
        val direct = Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS).apply {
            data = Uri.parse("package:${appCtx.packageName}")
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        val ok = runCatching { appCtx.startActivity(direct); true }.getOrDefault(false)
        if (!ok) {
            runCatching {
                appCtx.startActivity(Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            }
        }
    }

    // ── Workspace & Productivity Modules ──

    fun addTask(title: String, dueLabel: String, priority: TaskPriority) {
        val clean = title.trim()
        if (clean.isEmpty()) return
        val item = AnshTask(
            id = UUID.randomUUID().toString(),
            title = clean,
            dueLabel = dueLabel.trim(),
            priority = priority,
            done = false,
            createdAtMs = System.currentTimeMillis(),
        )
        val next = listOf(item) + _workspaceState.value.tasks
        _workspaceState.update { it.copy(tasks = next) }
        viewModelScope.launch(Dispatchers.IO) { prefs.saveTasks(next) }
        _events.tryEmit("Task added.")
    }

    fun toggleTask(id: String) {
        val next = _workspaceState.value.tasks.map { if (it.id == id) it.copy(done = !it.done) else it }
        _workspaceState.update { it.copy(tasks = next) }
        viewModelScope.launch(Dispatchers.IO) { prefs.saveTasks(next) }
    }

    fun deleteTask(id: String) {
        val next = _workspaceState.value.tasks.filterNot { it.id == id }
        _workspaceState.update { it.copy(tasks = next) }
        viewModelScope.launch(Dispatchers.IO) { prefs.saveTasks(next) }
    }

    fun captureClipboard() {
        val cm = appCtx.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        val clip = runCatching { cm.primaryClip }.getOrNull()
        val text = if (clip != null && clip.itemCount > 0) {
            clip.getItemAt(0)?.coerceToText(appCtx)?.toString()?.trim().orEmpty()
        } else {
            ""
        }
        if (text.isEmpty()) {
            _events.tryEmit("Clipboard is empty or unreadable right now.")
            return
        }
        val existing = _workspaceState.value.clips
        if (existing.firstOrNull()?.text == text) {
            _events.tryEmit("Already captured.")
            return
        }
        val next = (listOf(
            ClipboardClip(
                id = UUID.randomUUID().toString(),
                text = text.take(4000),
                tag = "Clip",
                savedAtMs = System.currentTimeMillis(),
            ),
        ) + existing).take(60)
        _workspaceState.update { it.copy(clips = next) }
        viewModelScope.launch(Dispatchers.IO) { prefs.saveClips(next) }
        _events.tryEmit("Captured from clipboard.")
    }

    fun deleteClip(id: String) {
        val next = _workspaceState.value.clips.filterNot { it.id == id }
        _workspaceState.update { it.copy(clips = next) }
        viewModelScope.launch(Dispatchers.IO) { prefs.saveClips(next) }
    }

    fun summarizeClip(text: String) {
        viewModelScope.launch {
            val res = chatRepo.generateUtilityText(
                prompt = "Summarize this copied snippet in 2 crisp bullet points:\n${text.take(2500)}",
                systemHint = "Be concise and clear.",
            )
            res.onSuccess { summary ->
                addMemory("Clipboard Summary", summary)
            }.onFailure { err ->
                _events.tryEmit(err.message ?: "Could not summarize clip.")
            }
        }
    }

    fun loadInstalledApps() {
        viewModelScope.launch(Dispatchers.IO) {
            val apps = AnshNativeFacade.getInstalledLaunchableApps(appCtx)
            _workspaceState.update { it.copy(apps = apps) }
            _events.tryEmit("Indexed ${apps.size} apps.")
        }
    }

    fun launchInstalledApp(packageName: String) {
        val ok = AnshNativeFacade.launchAppByPackage(appCtx, packageName)
        if (!ok) _events.tryEmit("Could not launch app.")
    }

    fun openGoogleHome() {
        val ok = AnshNativeFacade.launchAppByPackage(appCtx, "com.google.android.apps.chromecast.app")
        if (!ok) _events.tryEmit("Google Home app is not installed — use PC & TV Control instead.")
    }

    fun openCalendarInsert(title: String, location: String) {
        val intent = Intent(Intent.ACTION_INSERT).apply {
            data = CalendarContract.Events.CONTENT_URI
            putExtra(CalendarContract.Events.TITLE, title.trim().ifEmpty { "ANSH Event" })
            if (location.isNotBlank()) putExtra(CalendarContract.Events.EVENT_LOCATION, location.trim())
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        val ok = runCatching { appCtx.startActivity(intent); true }.getOrDefault(false)
        if (!ok) _events.tryEmit("No Calendar app available.")
    }

    fun openCalendarView() {
        val uri = CalendarContract.CONTENT_URI.buildUpon().appendPath("time").build()
        val intent = Intent(Intent.ACTION_VIEW, uri).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        val ok = runCatching { appCtx.startActivity(intent); true }.getOrDefault(false)
        if (!ok) _events.tryEmit("No Calendar app available.")
    }

    fun openQuickSetting(action: String) {
        val intent = when (action) {
            "wifi" -> if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) Intent(Settings.Panel.ACTION_WIFI) else Intent(Settings.ACTION_WIFI_SETTINGS)
            "internet" -> if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) Intent(Settings.Panel.ACTION_INTERNET_CONNECTIVITY) else Intent(Settings.ACTION_WIRELESS_SETTINGS)
            "bluetooth" -> Intent(Settings.ACTION_BLUETOOTH_SETTINGS)
            "display" -> Intent(Settings.ACTION_DISPLAY_SETTINGS)
            "sound" -> Intent(Settings.ACTION_SOUND_SETTINGS)
            "battery" -> Intent(Intent.ACTION_POWER_USAGE_SUMMARY)
            "dnd" -> Intent(Settings.ACTION_NOTIFICATION_POLICY_ACCESS_SETTINGS)
            "accessibility" -> Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)
            else -> Intent(Settings.ACTION_SETTINGS)
        }.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        val ok = runCatching { appCtx.startActivity(intent); true }.getOrDefault(false)
        if (!ok) {
            runCatching { appCtx.startActivity(Intent(Settings.ACTION_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
        }
    }

    fun refreshNotificationsSummary() {
        viewModelScope.launch(Dispatchers.IO) {
            val raw = AnshNativeFacade.getActiveNotificationsJson()
            val arr = runCatching { JSONArray(raw) }.getOrNull() ?: JSONArray()
            val highRegex = Regex("\\b(otp|code|bank|urgent|missed call|call|alert|whatsapp|message|dm|security)\\b", RegexOption.IGNORE_CASE)
            val medRegex = Regex("\\b(mail|email|calendar|meeting|reminder|delivery|order)\\b", RegexOption.IGNORE_CASE)
            val items = (0 until arr.length()).mapNotNull { i ->
                val o = arr.optJSONObject(i) ?: return@mapNotNull null
                val app = o.optString("app")
                val title = o.optString("title")
                val text = o.optString("text")
                val combined = "$title $text"
                val priority = when {
                    highRegex.containsMatchIn(combined) -> "HIGH"
                    medRegex.containsMatchIn(combined) -> "MEDIUM"
                    else -> "LOW"
                }
                NotificationDigestItem(app = app, title = title, text = text, priority = priority, postTime = o.optLong("postTime", 0L))
            }.sortedBy {
                when (it.priority) {
                    "HIGH" -> 0
                    "MEDIUM" -> 1
                    else -> 2
                }
            }
            val summary = if (items.isEmpty()) {
                "No active notifications right now."
            } else {
                val prompt = "Summarize these ${items.size} Android notifications in 3 concise priority bullets:\n" +
                    items.take(15).joinToString("\n") { "[${it.priority}] ${it.title}: ${it.text}" }
                chatRepo.generateUtilityText(prompt, "Keep it brief and scannable.").getOrElse {
                    "${items.count { it.priority == "HIGH" }} high · ${items.count { it.priority == "MEDIUM" }} medium · ${items.count { it.priority == "LOW" }} low priority notifications."
                }
            }
            _workspaceState.update { it.copy(notifications = items, notificationSummary = summary) }
        }
    }

    fun runDeepResearch(query: String) {
        val clean = query.trim()
        if (clean.isEmpty() || _workspaceState.value.research.isRunning) return
        viewModelScope.launch {
            _workspaceState.update {
                it.copy(research = DeepResearchState(isRunning = true, statusText = "Step 1/3 · Searching live web sources..."))
            }
            val pass1 = DirectWebSearch.search(clean, maxResults = 6)
            _workspaceState.update {
                it.copy(research = it.research.copy(statusText = "Step 2/3 · Gathering deeper context & comparisons..."))
            }
            val pass2 = DirectWebSearch.search("$clean analysis key details 2026", maxResults = 5)
            val merged = (pass1 + pass2).distinctBy { it.url.ifBlank { it.title } }.take(10)
            if (merged.isEmpty()) {
                _workspaceState.update {
                    it.copy(research = DeepResearchState(isRunning = false, error = "No live web sources returned. Check your internet connection."))
                }
                return@launch
            }
            _workspaceState.update {
                it.copy(
                    research = it.research.copy(
                        statusText = "Step 3/3 · Synthesizing report from ${merged.size} sources...",
                        sources = merged.map { r -> r.title to r.url },
                    ),
                )
            }
            val sourceBlock = DirectWebSearch.formatForPrompt(merged)
            val reportRes = chatRepo.generateUtilityText(
                prompt = "Question: $clean\n\n$sourceBlock\n\nWrite a structured research report with: 1) Executive Summary, 2) Key Findings, 3) Trade-offs / Risks, 4) Actionable Takeaway. Cite source numbers like [1].",
                systemHint = "You are a rigorous research analyst. Never invent facts beyond the provided sources.",
            )
            val report = reportRes.getOrElse { DirectWebSearch.formatForToolReply(merged) }
            _workspaceState.update {
                it.copy(
                    research = DeepResearchState(
                        isRunning = false,
                        statusText = "Complete · ${merged.size} sources analyzed",
                        report = report,
                        sources = merged.map { r -> r.title to r.url },
                    ),
                )
            }
        }
    }

    fun setWeatherCity(city: String) {
        prefs.weatherCity = city
        _workspaceState.update { it.copy(weatherCity = city.trim()) }
        _events.tryEmit(if (city.isBlank()) "Weather city cleared." else "Weather set to ${city.trim()}.")
    }

    fun setIncludeNotificationsInBriefing(enabled: Boolean) {
        prefs.includeNotificationsInBriefing = enabled
        _workspaceState.update { it.copy(includeNotificationsInBriefing = enabled) }
    }

    fun buildDailyBriefing() {
        if (_workspaceState.value.isBuildingBriefing) return
        viewModelScope.launch {
            val tStart = android.os.SystemClock.elapsedRealtime()
            _workspaceState.update { it.copy(isBuildingBriefing = true) }
            val s = _uiState.value
            val ws = _workspaceState.value
            val collected = DailyBriefingBuilder.collect(
                context = appCtx,
                userName = s.userName,
                tasks = ws.tasks,
                reminders = s.reminders,
                routines = s.routines,
                memories = s.memories,
                includeNotifications = ws.includeNotificationsInBriefing,
                hasNotificationAccess = s.permissions.notificationListener,
                weatherCity = ws.weatherCity,
            )
            val aiRes = chatRepo.generateUtilityText(
                prompt = "${collected.promptBlock}\nWrite an organized, natural daily briefing in 4-6 short spoken-friendly lines mentioning counts for tasks, reminders, calendar, routines, weather (if available), approved notifications, and last project update. Never invent missing items.",
                systemHint = "Speak warmly and concisely in ${s.speechLanguage.label}.",
            )
            val totalMs = (android.os.SystemClock.elapsedRealtime() - tStart).coerceAtLeast(1L)
            val text = aiRes.getOrElse { collected.text }
            _workspaceState.update {
                it.copy(
                    isBuildingBriefing = false,
                    dailyBriefing = text,
                    briefingSources = collected.sources.copy(totalMs = totalMs),
                )
            }
        }
    }

    // ── Local-First Document Intelligence ──

    fun importDocumentIntel(uri: Uri) {
        if (_workspaceState.value.docIntel.isProcessing) return
        viewModelScope.launch {
            _workspaceState.update {
                it.copy(docIntel = it.docIntel.copy(isProcessing = true, statusText = "Starting import...", error = null))
            }
            val result = docIntel.importDocument(uri) { step ->
                _workspaceState.update {
                    it.copy(docIntel = it.docIntel.copy(statusText = step))
                }
            }
            result.onSuccess { meta ->
                val docs = docIntel.listDocuments()
                _workspaceState.update {
                    it.copy(
                        docIntel = it.docIntel.copy(
                            docs = docs,
                            activeDocId = meta.id,
                            isProcessing = false,
                            statusText = "Indexed ${meta.pageCount} page(s), ${meta.chunkCount} chunks in ${meta.importMs} ms" +
                                if (meta.ocrPages > 0) " (${meta.ocrPages} OCR)" else "",
                            answerText = "",
                            summaryText = "",
                            keyPointsText = "",
                            chaptersText = "",
                            quizText = "",
                            flashcardsText = "",
                            searchHits = emptyList(),
                            error = null,
                        ),
                    )
                }
                _events.tryEmit("Indexed ${meta.fileName}.")
            }.onFailure { err ->
                _workspaceState.update {
                    it.copy(
                        docIntel = it.docIntel.copy(
                            isProcessing = false,
                            statusText = "",
                            error = err.message ?: "Document import failed.",
                        ),
                    )
                }
            }
        }
    }

    fun selectDocIntel(docId: String) {
        _workspaceState.update {
            it.copy(
                docIntel = it.docIntel.copy(
                    activeDocId = docId,
                    answerText = "",
                    summaryText = "",
                    keyPointsText = "",
                    chaptersText = "",
                    quizText = "",
                    flashcardsText = "",
                    searchHits = emptyList(),
                    error = null,
                ),
            )
        }
    }

    fun deleteDocIntel(docId: String) {
        viewModelScope.launch(Dispatchers.IO) {
            docIntel.deleteDocument(docId)
            val remaining = docIntel.listDocuments()
            _workspaceState.update {
                it.copy(
                    docIntel = it.docIntel.copy(
                        docs = remaining,
                        activeDocId = remaining.firstOrNull()?.id,
                        answerText = "",
                        summaryText = "",
                        keyPointsText = "",
                        chaptersText = "",
                        quizText = "",
                        flashcardsText = "",
                        searchHits = emptyList(),
                    ),
                )
            }
        }
    }

    fun searchDocIntel(query: String) {
        val docId = _workspaceState.value.docIntel.activeDocId ?: return
        viewModelScope.launch(Dispatchers.IO) {
            val (hits, ms) = docIntel.search(docId, query, limit = 8)
            _workspaceState.update {
                it.copy(
                    docIntel = it.docIntel.copy(
                        searchHits = hits,
                        lastQueryMs = ms,
                        statusText = "${hits.size} local match(es) in $ms ms",
                        error = null,
                    ),
                )
            }
        }
    }

    fun askDocIntel(question: String) {
        val docId = _workspaceState.value.docIntel.activeDocId ?: return
        val clean = question.trim()
        if (clean.isEmpty()) return
        viewModelScope.launch {
            _workspaceState.update {
                it.copy(docIntel = it.docIntel.copy(isProcessing = true, statusText = "Retrieving local page excerpts...", error = null))
            }
            val (context, queryMs) = withContext(Dispatchers.IO) { docIntel.buildContextForQuestion(docId, clean, maxChunks = 5) }
            if (context.isBlank()) {
                _workspaceState.update {
                    it.copy(
                        docIntel = it.docIntel.copy(
                            isProcessing = false,
                            lastQueryMs = queryMs,
                            answerText = "No matching passages found in the indexed document.",
                        ),
                    )
                }
                return@launch
            }
            val aiRes = chatRepo.generateUtilityText(
                prompt = "Answer strictly from these document excerpts. Always cite exact page references like [Page 3]. If not stated, say so honestly.\n\nExcerpts:\n$context\n\nQuestion: $clean",
                systemHint = "You are a precise document analyst. Cite [Page N] for every factual claim.",
            )
            val answer = aiRes.getOrElse { "Offline / no AI key — matching excerpts:\n\n$context" }
            _workspaceState.update {
                it.copy(
                    docIntel = it.docIntel.copy(
                        isProcessing = false,
                        lastQueryMs = queryMs,
                        statusText = "Answered using local retrieval ($queryMs ms)",
                        answerText = answer,
                    ),
                )
            }
        }
    }

    fun summarizeDocIntel() {
        val docId = _workspaceState.value.docIntel.activeDocId ?: return
        viewModelScope.launch {
            _workspaceState.update {
                it.copy(docIntel = it.docIntel.copy(isProcessing = true, statusText = "Summarizing document...", error = null))
            }
            val context = withContext(Dispatchers.IO) { docIntel.buildOverviewContext(docId) }
            val aiRes = chatRepo.generateUtilityText(
                prompt = "Write a clear executive summary of this document citing page numbers like [Page 2]:\n\n$context",
                systemHint = "Be structured and accurate.",
            )
            _workspaceState.update {
                it.copy(
                    docIntel = it.docIntel.copy(
                        isProcessing = false,
                        statusText = "Summary ready",
                        summaryText = aiRes.getOrElse { "Add a Gemini/Groq key for AI summary.\n\nPreview:\n${context.take(1200)}" },
                    ),
                )
            }
        }
    }

    fun extractDocKeyPoints() {
        val docId = _workspaceState.value.docIntel.activeDocId ?: return
        viewModelScope.launch {
            _workspaceState.update {
                it.copy(docIntel = it.docIntel.copy(isProcessing = true, statusText = "Extracting key points...", error = null))
            }
            val context = withContext(Dispatchers.IO) { docIntel.buildOverviewContext(docId) }
            val aiRes = chatRepo.generateUtilityText(
                prompt = "Extract 6-10 concise key points from this document, each with its page reference [Page N]:\n\n$context",
                systemHint = "Use crisp bullet points with exact page citations.",
            )
            _workspaceState.update {
                it.copy(
                    docIntel = it.docIntel.copy(
                        isProcessing = false,
                        statusText = "Key points extracted",
                        keyPointsText = aiRes.getOrElse { "Add a Gemini/Groq key for AI key-point extraction." },
                    ),
                )
            }
        }
    }

    fun summarizeDocChapters() {
        val docId = _workspaceState.value.docIntel.activeDocId ?: return
        viewModelScope.launch {
            _workspaceState.update {
                it.copy(docIntel = it.docIntel.copy(isProcessing = true, statusText = "Summarizing chapters...", error = null))
            }
            val digest = withContext(Dispatchers.IO) { docIntel.buildChapterDigestInput(docId) }
            val aiRes = chatRepo.generateUtilityText(
                prompt = "Summarize each chapter/section below in 2 concise lines with page range:\n\n$digest",
                systemHint = "Stay faithful to the provided chapter excerpts.",
            )
            _workspaceState.update {
                it.copy(
                    docIntel = it.docIntel.copy(
                        isProcessing = false,
                        statusText = "Chapter summaries ready",
                        chaptersText = aiRes.getOrElse { digest.take(2000) },
                    ),
                )
            }
        }
    }

    fun generateDocQuiz() {
        val docId = _workspaceState.value.docIntel.activeDocId ?: return
        viewModelScope.launch {
            _workspaceState.update {
                it.copy(docIntel = it.docIntel.copy(isProcessing = true, statusText = "Generating quiz...", error = null))
            }
            val context = withContext(Dispatchers.IO) { docIntel.buildStudyContext(docId) }
            val aiRes = chatRepo.generateUtilityText(
                prompt = "Create a 5-question multiple-choice quiz strictly from this document. Format each as:\nQ1. Question [Page N]\nA) ... B) ... C) ... D) ...\nAnswer: X — brief explanation\n\nExcerpts:\n$context",
                systemHint = "Be accurate and cite [Page N] from the provided excerpts only.",
            )
            _workspaceState.update {
                it.copy(
                    docIntel = it.docIntel.copy(
                        isProcessing = false,
                        statusText = "Quiz ready",
                        quizText = aiRes.getOrElse { "Add a Gemini or Groq key in Settings to generate quizzes from your document." },
                    ),
                )
            }
        }
    }

    fun generateDocFlashcards() {
        val docId = _workspaceState.value.docIntel.activeDocId ?: return
        viewModelScope.launch {
            _workspaceState.update {
                it.copy(docIntel = it.docIntel.copy(isProcessing = true, statusText = "Building revision flashcards...", error = null))
            }
            val context = withContext(Dispatchers.IO) { docIntel.buildStudyContext(docId) }
            val aiRes = chatRepo.generateUtilityText(
                prompt = "Create 8 concise revision flashcards strictly from this document. Format each as:\nCard 1 [Page N]\nFront: question or term\nBack: clear concise answer\n\nExcerpts:\n$context",
                systemHint = "Keep answers crisp and accurate with [Page N] references.",
            )
            _workspaceState.update {
                it.copy(
                    docIntel = it.docIntel.copy(
                        isProcessing = false,
                        statusText = "Flashcards ready",
                        flashcardsText = aiRes.getOrElse { "Add a Gemini or Groq key in Settings to build revision flashcards." },
                    ),
                )
            }
        }
    }

    fun draftEmail(to: String, subject: String, context: String, tone: String) {
        if (context.isBlank() || _workspaceState.value.isDraftingEmail) return
        viewModelScope.launch {
            _workspaceState.update { it.copy(isDraftingEmail = true) }
            val prompt = "Write a $tone email body only (no meta commentary).\nTo: $to\nSubject: $subject\nContext: $context\nSign off as ${_uiState.value.userName}."
            val res = chatRepo.generateUtilityText(prompt, "Write clear, polished emails.")
            res.onSuccess { draft ->
                _workspaceState.update { it.copy(isDraftingEmail = false, emailDraft = draft) }
            }.onFailure { err ->
                _workspaceState.update { it.copy(isDraftingEmail = false) }
                _events.tryEmit(err.message ?: "Email draft failed.")
            }
        }
    }

    fun organizeVoiceNote(transcript: String) {
        val clean = transcript.trim()
        if (clean.isEmpty() || _workspaceState.value.isOrganizingNote) return
        viewModelScope.launch {
            _workspaceState.update { it.copy(isOrganizingNote = true) }
            val prompt = """
Organize this voice/meeting transcript cleanly into:
SUMMARY:
- concise bullets
TASKS:
- action item 1 (or None)

Transcript:
${clean.take(4000)}
            """.trimIndent()
            val res = chatRepo.generateUtilityText(prompt, "Be precise and extract only real action items.")
            res.onSuccess { output ->
                _workspaceState.update { it.copy(isOrganizingNote = false, voiceNoteResult = output) }
                addMemory("Voice Note", output.take(600))
                val tasksPart = output.substringAfter("TASKS:", "").trim()
                val extracted = tasksPart.lines()
                    .map { it.trim().removePrefix("-").removePrefix("•").removePrefix("*").trim() }
                    .filter { it.length >= 4 && !it.equals("none", ignoreCase = true) }
                    .take(6)
                if (extracted.isNotEmpty()) {
                    val now = System.currentTimeMillis()
                    val added = extracted.map { line ->
                        AnshTask(
                            id = UUID.randomUUID().toString(),
                            title = line.take(120),
                            dueLabel = "From Voice Note",
                            priority = TaskPriority.MEDIUM,
                            done = false,
                            createdAtMs = now,
                        )
                    }
                    val next = added + _workspaceState.value.tasks
                    _workspaceState.update { it.copy(tasks = next) }
                    viewModelScope.launch(Dispatchers.IO) { prefs.saveTasks(next) }
                    _events.tryEmit("Saved note & extracted ${added.size} task(s).")
                }
            }.onFailure { err ->
                _workspaceState.update { it.copy(isOrganizingNote = false) }
                _events.tryEmit(err.message ?: "Could not organize note.")
            }
        }
    }

    fun exportPdf(title: String, body: String) {
        viewModelScope.launch(Dispatchers.IO) {
            runCatching { DocumentBuilders.createPdf(appCtx, title, body) }
                .onSuccess { file -> shareExportFile(file, "application/pdf", "Share PDF") }
                .onFailure { err -> _events.tryEmit("PDF export failed: ${err.message}") }
        }
    }

    fun exportPptx(title: String, outline: String, expandWithAi: Boolean) {
        viewModelScope.launch(Dispatchers.IO) {
            val content = if (expandWithAi) {
                _events.tryEmit("Building slides with AI...")
                chatRepo.generateUtilityText(
                    prompt = "Create a 5-slide presentation outline for '$title'. User notes: $outline.\nFormat strictly as:\n# Slide Title\n- bullet\n- bullet",
                    systemHint = "Output only clean slide markdown with short bullets.",
                ).getOrElse { outline.ifBlank { "# $title\n- Generated by ANSH" } }
            } else {
                outline
            }
            runCatching { DocumentBuilders.createPptx(appCtx, title, content) }
                .onSuccess { file ->
                    shareExportFile(
                        file,
                        "application/vnd.openxmlformats-officedocument.presentationml.presentation",
                        "Share PowerPoint Deck",
                    )
                }
                .onFailure { err -> _events.tryEmit("PPTX export failed: ${err.message}") }
        }
    }

    fun analyzeSpreadsheetUri(uri: Uri) {
        viewModelScope.launch(Dispatchers.IO) {
            _workspaceState.update { it.copy(isAnalyzingSheet = true) }
            runCatching { readTextFromUri(uri, 256 * 1024) }
                .onSuccess { (name, text) ->
                    val stats = DocumentBuilders.analyzeCsv(name, text)
                    val summaryPrompt = "Analyze these CSV stats in 3 crisp insights:\nFile: ${stats.fileName}\nRows: ${stats.rowCount}, Cols: ${stats.colCount}, Blanks: ${stats.blankCells}\nHeaders: ${stats.headers.joinToString(", ")}\n" +
                        stats.numericStats.joinToString("\n") { "${it.name}: sum=${it.sum}, avg=${it.avg}, min=${it.min}, max=${it.max}" }
                    val insights = chatRepo.generateUtilityText(summaryPrompt, "Provide practical spreadsheet insights.").getOrDefault("")
                    _workspaceState.update { it.copy(isAnalyzingSheet = false, spreadsheet = stats.copy(aiInsights = insights)) }
                }
                .onFailure { err ->
                    _workspaceState.update { it.copy(isAnalyzingSheet = false) }
                    _events.tryEmit(err.message ?: "Failed to read CSV.")
                }
        }
    }

    fun loadAndSummarizeFileUri(uri: Uri) {
        viewModelScope.launch(Dispatchers.IO) {
            _workspaceState.update { it.copy(fileState = FileAssistantState(isSummarizing = true)) }
            runCatching { readTextFromUri(uri, 64 * 1024) }
                .onSuccess { (name, text) ->
                    val snippet = text.take(400)
                    val sum = chatRepo.generateUtilityText(
                        prompt = "Summarize this file ($name) in 3 clear bullets:\n${text.take(6000)}",
                        systemHint = "Be concise and accurate.",
                    ).getOrDefault("Preview loaded — add a Gemini/Groq key for AI summarization.")
                    _workspaceState.update {
                        it.copy(fileState = FileAssistantState(fileName = name, charCount = text.length, snippet = snippet, summary = sum, isSummarizing = false))
                    }
                }
                .onFailure { err ->
                    _workspaceState.update { it.copy(fileState = FileAssistantState(isSummarizing = false)) }
                    _events.tryEmit(err.message ?: "Could not read file.")
                }
        }
    }

    private fun readTextFromUri(uri: Uri, maxBytes: Int): Pair<String, String> {
        var name = uri.lastPathSegment?.substringAfterLast('/').orEmpty().ifBlank { "document" }
        runCatching {
            appCtx.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
                if (c.moveToFirst()) {
                    val idx = c.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                    if (idx >= 0) c.getString(idx)?.takeIf { it.isNotBlank() }?.let { name = it }
                }
            }
        }
        val bytes = appCtx.contentResolver.openInputStream(uri)?.use { ins ->
            val buf = ByteArrayOutputStream()
            val chunk = ByteArray(4096)
            var total = 0
            while (total < maxBytes) {
                val read = ins.read(chunk, 0, minOf(chunk.size, maxBytes - total))
                if (read <= 0) break
                buf.write(chunk, 0, read)
                total += read
            }
            buf.toByteArray()
        } ?: ByteArray(0)
        val nulCount = bytes.take(512).count { it == 0.toByte() }
        if (nulCount > 4) error("Binary file selected — choose a UTF-8 text or CSV file.")
        return name to String(bytes, StandardCharsets.UTF_8)
    }

    private fun shareExportFile(file: File, mimeType: String, chooserTitle: String) {
        val uri = FileProvider.getUriForFile(appCtx, "${appCtx.packageName}.fileprovider", file)
        val intent = Intent(Intent.ACTION_SEND).apply {
            type = mimeType
            putExtra(Intent.EXTRA_STREAM, uri)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        runCatching {
            appCtx.startActivity(Intent.createChooser(intent, chooserTitle).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        }.onFailure { err ->
            _events.tryEmit("Share failed: ${err.message}")
        }
    }

    private fun buildSupportDiagnostics(): String = buildString {
        appendLine("ANSH Bug / Support Report")
        appendLine("App Version: ${BuildConfig.VERSION_NAME} (Build ${BuildConfig.VERSION_CODE})")
        appendLine("Device: ${Build.MANUFACTURER} ${Build.MODEL}")
        appendLine("Android: ${Build.VERSION.RELEASE} (API ${Build.VERSION.SDK_INT})")
        appendLine("Voice Engine: Gemini Live (${_uiState.value.geminiVoice.voiceName})")
        appendLine("Rust Core: ${if (_uiState.value.rustAvailable) "Active" else "Standby"}")
        appendLine()
        appendLine("Describe the issue here:")
    }

    fun copySupportDiagnostics() {
        copyText("ANSH Diagnostics", buildSupportDiagnostics())
    }

    fun openBugSupport(activity: Activity?) {
        val ctx = activity ?: appCtx
        val email = BuildConfig.ANSH_SUPPORT_EMAIL.trim()
        val body = buildSupportDiagnostics()
        if (email.isNotEmpty()) {
            val intent = Intent(Intent.ACTION_SENDTO).apply {
                data = Uri.parse("mailto:$email")
                putExtra(Intent.EXTRA_SUBJECT, "ANSH Bug Report / Support (v${BuildConfig.VERSION_NAME})")
                putExtra(Intent.EXTRA_TEXT, body)
                if (activity == null) addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            val opened = runCatching { ctx.startActivity(intent); true }.getOrDefault(false)
            if (!opened) {
                copyText("ANSH Bug Report", body)
                _events.tryEmit("No email app found — diagnostics copied.")
            }
        } else {
            val webIntent = Intent(Intent.ACTION_VIEW, Uri.parse("https://ansh-ai.page.gd/")).apply {
                if (activity == null) addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            val opened = runCatching { ctx.startActivity(webIntent); true }.getOrDefault(false)
            if (!opened) _events.tryEmit("Could not open support page.")
        }
    }

    fun postSampleReplyNotification() {
        val ok = AnshNotificationManager.postAssistantReply(
            context = appCtx,
            title = "ANSH",
            message = "Native inline reply ready. Tap Reply to message ANSH directly from the shade.",
            allowInlineReply = true,
        )
        _events.tryEmit(if (ok) "Posted reply notification." else "Grant notification permission first.")
    }

    fun postSampleProgressNotification() {
        val ok = AnshNotificationManager.postTaskProgress(
            context = appCtx,
            title = "ANSH background sync",
            detail = "Syncing local diagnostics (65%)",
            progress = 65,
            max = 100,
            indeterminate = false,
        )
        _events.tryEmit(if (ok) "Posted progress notification." else "Grant notification permission first.")
    }

    override fun onCleared() {
        super.onCleared()
        // Shared AnshVoiceHub stays alive across Activity recreation & background voice.
    }
}
