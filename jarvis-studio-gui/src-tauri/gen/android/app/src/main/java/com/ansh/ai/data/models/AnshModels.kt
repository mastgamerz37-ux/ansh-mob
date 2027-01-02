package com.ansh.ai.data.models

enum class AnshThemeMode(val label: String) {
    DARK("Dark"),
    LIGHT("Light"),
    SYSTEM("System"),
}

enum class SpeechLanguage(val code: String, val label: String, val ttsLocaleTag: String) {
    HINGLISH("en-hi", "Hinglish", "en-IN"),
    HINDI("hi-IN", "Hindi", "hi-IN"),
    ENGLISH_IN("en-IN", "English (India)", "en-IN"),
    ENGLISH_US("en-US", "English (US)", "en-US"),
    ;

    companion object {
        fun fromCode(code: String?): SpeechLanguage =
            entries.firstOrNull { it.code.equals(code, ignoreCase = true) } ?: HINGLISH
    }
}

enum class GeminiVoice(val voiceName: String, val label: String, val description: String) {
    CHARON("Charon", "Charon", "Calm deep male"),
    PUCK("Puck", "Puck", "Energetic friendly male"),
    AOEDE("Aoede", "Aoede", "Smooth natural female"),
    KORE("Kore", "Kore", "Warm clear female"),
    FENRIR("Fenrir", "Fenrir", "Bold expressive male"),
    ;

    companion object {
        fun fromName(name: String?): GeminiVoice =
            entries.firstOrNull { it.voiceName.equals(name, ignoreCase = true) } ?: CHARON
    }
}

enum class SttProvider(val label: String) {
    GEMINI_LIVE("Gemini Live"),
    AUTO_HYBRID("Gemini Live"),
    GROQ_WHISPER("Gemini Live"),
    ANDROID_SPEECH("Gemini Live"),
}

enum class VoiceState(val label: String) {
    IDLE("Ready"),
    LISTENING("Listening"),
    TRANSCRIBING("Transcribing"),
    THINKING("Thinking"),
    GENERATING_AUDIO("Preparing voice"),
    SPEAKING("Speaking"),
    INTERRUPTED("Interrupted"),
    ERROR("Needs attention"),
}

data class VoiceMetrics(
    val vadToSttMs: Long = 0L,
    val sttMs: Long = 0L,
    val llmMs: Long = 0L,
    val ttsStartMs: Long = 0L,
    val totalTurnMs: Long = 0L,
    val bargeInStopMs: Long = 0L,
    val bargeInCount: Int = 0,
    val reconnectCount: Int = 0,
    val lastSttEngine: String = "",
    val lastTtsEngine: String = "",
)

data class VoiceSnapshot(
    val state: VoiceState = VoiceState.IDLE,
    val isMuted: Boolean = false,
    val isLiveConnected: Boolean = false,
    val partialTranscript: String = "",
    val lastSpokenReply: String = "",
    val activeEngine: String = "Gemini Live",
    val activeVoice: String = "Charon",
    val rmsDb: Float = 0f,
    val errorMessage: String? = null,
    val statusDetail: String = "",
    val metrics: VoiceMetrics = VoiceMetrics(),
)

enum class MessageRole { USER, ASSISTANT, SYSTEM }

data class ChatMessage(
    val id: String,
    val role: MessageRole,
    val content: String,
    val timestampMs: Long,
    val providerLabel: String = "",
    val isError: Boolean = false,
)

data class MemoryEntry(
    val id: String,
    val category: String,
    val content: String,
    val updatedAtMs: Long,
    val expiresAtMs: Long = 0L,
    val isPrivate: Boolean = false,
)

data class RoutineItem(
    val name: String,
    val hour: Int,
    val minute: Int,
    val days: List<Int>,
    val lastRun: String,
    val nextAtMs: Long,
    val brief: Boolean,
)

data class ReminderItem(
    val id: String,
    val text: String,
    val atMs: Long,
)

data class ArtifactItem(
    val id: String,
    val title: String,
    val language: String,
    val content: String,
    val createdAtMs: Long,
)

data class ProviderKeySpec(
    val secretName: String,
    val displayName: String,
    val hint: String,
    val configured: Boolean = false,
)

data class PermissionSnapshot(
    val microphone: Boolean = false,
    val camera: Boolean = false,
    val notifications: Boolean = false,
    val accessibility: Boolean = false,
    val accessibilityState: String = "OFF",
    val accessibilityDiagnostic: String = "",
    val callPhone: Boolean = false,
    val contacts: Boolean = false,
    val overlay: Boolean = false,
    val notificationListener: Boolean = false,
    val calendar: Boolean = false,
    val bluetoothConnect: Boolean = false,
    val wakeWordRunning: Boolean = false,
    val screenShareRunning: Boolean = false,
    val defaultAssistantHeld: Boolean = false,
    val biometricAvailable: Boolean = false,
    val biometricStatus: String = "Unknown",
)

data class AppUpdateSnapshot(
    val phase: String = "idle",
    val latestVersion: String? = null,
    val releaseId: String? = null,
    val title: String = "",
    val notes: List<String> = emptyList(),
    val downloadedBytes: Long = 0L,
    val totalBytes: Long = 0L,
    val legacy: Boolean = false,
    val incompatible: Boolean = false,
    val error: String? = null,
)

enum class ToolRisk(val label: String) {
    LOW("Low risk"),
    MEDIUM("Confirm"),
    HIGH("High risk"),
}

enum class DeviceSupportLevel(val label: String) {
    DIRECT("Direct"),
    CONFIRM("Confirm"),
    SETTINGS("System Settings"),
    UNAVAILABLE("OS Restricted"),
}

data class ToolActionRecord(
    val id: String,
    val toolId: String,
    val summary: String,
    val ok: Boolean,
    val risk: ToolRisk,
    val timestampMs: Long,
)

data class PendingToolConfirmation(
    val toolId: String,
    val title: String,
    val description: String,
    val risk: ToolRisk,
    val requiresBiometric: Boolean = false,
    val value: Int = 0,
    val query: String = "",
    val app: String = "",
)

data class DeviceInfoItem(
    val label: String,
    val value: String,
)

data class DeviceInfoSection(
    val title: String,
    val items: List<DeviceInfoItem>,
)

data class ScreenShareState(
    val isSharing: Boolean = false,
    val lastOcrText: String = "",
    val lastSummary: String = "",
    val frameWidth: Int = 0,
    val frameHeight: Int = 0,
    val lastUpdatedMs: Long = 0L,
    val error: String? = null,
)

data class CameraAnalysisState(
    val isAnalyzing: Boolean = false,
    val lastOcrText: String = "",
    val lastAnswer: String = "",
    val error: String? = null,
)

data class CastDeviceItem(
    val id: String,
    val name: String,
    val model: String,
    val host: String,
    val port: Int,
)

data class NowPlayingState(
    val ok: Boolean = false,
    val pkg: String = "",
    val title: String = "",
    val artist: String = "",
    val playing: Boolean = false,
    val positionMs: Long = 0L,
    val message: String = "",
)

data class ActiveNotificationItem(
    val key: String,
    val pkg: String,
    val app: String,
    val title: String,
    val text: String,
    val postTime: Long,
    val canReply: Boolean,
)

data class ContactCandidate(
    val name: String,
    val number: String,
    val route: String,
    val app: String,
)

data class AnshUiState(
    val themeMode: AnshThemeMode = AnshThemeMode.DARK,
    val dynamicColor: Boolean = false,
    val userName: String = "Ansh",
    val speechLanguage: SpeechLanguage = SpeechLanguage.HINGLISH,
    val geminiVoice: GeminiVoice = GeminiVoice.CHARON,
    val personalityMode: PersonalityMode = PersonalityMode.NORMAL,
    val voiceStyle: VoiceStyle = VoiceStyle.BALANCED,
    val voiceSpeed: VoiceSpeed = VoiceSpeed.NORMAL,
    val whisperMode: Boolean = false,
    val sttProvider: SttProvider = SttProvider.GEMINI_LIVE,
    val speakReplies: Boolean = true,
    val notificationsEnabled: Boolean = true,
    val biometricLockEnabled: Boolean = false,
    val isHydrating: Boolean = true,
    val messages: List<ChatMessage> = emptyList(),
    val isSendingChat: Boolean = false,
    val memories: List<MemoryEntry> = emptyList(),
    val routines: List<RoutineItem> = emptyList(),
    val reminders: List<ReminderItem> = emptyList(),
    val artifacts: List<ArtifactItem> = emptyList(),
    val providers: List<ProviderKeySpec> = emptyList(),
    val permissions: PermissionSnapshot = PermissionSnapshot(),
    val update: AppUpdateSnapshot = AppUpdateSnapshot(),
    val rustAvailable: Boolean = false,
    val rustLastMicros: Long = -1L,
    val batteryPercent: Int = -1,
    val isCharging: Boolean = false,
    val dynamicIslandPreview: Boolean = false,
    val deviceSections: List<DeviceInfoSection> = emptyList(),
    val toolHistory: List<ToolActionRecord> = emptyList(),
    val pendingConfirmation: PendingToolConfirmation? = null,
    val screenSummaryText: String = "",
    val cameraAnalysis: CameraAnalysisState = CameraAnalysisState(),
    val tvHost: String = "",
    val pcHost: String = "",
    val pcMac: String = "",
    val pcPort: Int = 8787,
    val pcPairedName: String = "",
    val pcPaired: Boolean = false,
    val castDevices: List<CastDeviceItem> = emptyList(),
    val isScanningDevices: Boolean = false,
    val nowPlaying: NowPlayingState = NowPlayingState(),
    val activeNotifications: List<ActiveNotificationItem> = emptyList(),
    val contactCandidates: List<ContactCandidate> = emptyList(),
    val contactLookupMessage: String = "",
    val statusMessage: String? = null,
)
