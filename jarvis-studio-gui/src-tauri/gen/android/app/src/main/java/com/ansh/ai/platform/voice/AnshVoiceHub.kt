package com.ansh.ai.platform.voice

import android.app.Activity
import android.content.Context
import com.ansh.ai.data.models.ChatMessage
import com.ansh.ai.data.models.MessageRole
import com.ansh.ai.data.preferences.AnshPreferences
import com.ansh.ai.data.repository.SecretKeyRepository
import com.ansh.ai.platform.VoiceEngine
import com.ansh.ai.platform.tools.AnshToolRegistry
import com.ansh.ai.platform.wake.AnshWakeWordService
import com.jarvis.phone.AnshNativeFacade
import java.lang.ref.WeakReference
import java.util.UUID
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Shared application-scoped voice holder so Home-button Assist overlay, background
 * Dynamic Island, and full-screen `NativeMainActivity` share ONE seamless live session
 * with zero mic conflicts or lost conversation context.
 */
object AnshVoiceHub {
    data class ToolEvent(val toolId: String, val ok: Boolean, val summary: String)

    @Volatile private var engine: VoiceEngine? = null
    @Volatile private var appCtx: Context? = null
    @Volatile private var activityRef: WeakReference<Activity>? = null
    @Volatile private var islandPreviewEnabled: Boolean = false

    private val _turns = MutableSharedFlow<Pair<ChatMessage?, ChatMessage?>>(extraBufferCapacity = 16)
    val turns: SharedFlow<Pair<ChatMessage?, ChatMessage?>> = _turns.asSharedFlow()

    private val _toolEvents = MutableSharedFlow<ToolEvent>(extraBufferCapacity = 16)
    val toolEvents: SharedFlow<ToolEvent> = _toolEvents.asSharedFlow()

    private val _navEvents = MutableSharedFlow<String>(extraBufferCapacity = 8)
    val navEvents: SharedFlow<String> = _navEvents.asSharedFlow()

    private val _cameraStreaming = MutableStateFlow(false)
    val cameraStreaming: StateFlow<Boolean> = _cameraStreaming.asStateFlow()

    private val _screenStreaming = MutableStateFlow(false)
    val screenStreaming: StateFlow<Boolean> = _screenStreaming.asStateFlow()

    fun setCameraStreaming(active: Boolean) { _cameraStreaming.value = active }
    fun setScreenStreaming(active: Boolean) { _screenStreaming.value = active }

    fun isLiveReady(): Boolean = engine?.isLiveReady() == true

    fun sendRealtimeImageFrame(jpegBytes: ByteArray): Boolean =
        engine?.sendRealtimeImageFrame(jpegBytes) == true

    fun emitNavigate(route: String) {
        _navEvents.tryEmit(route)
    }

    fun attachActivity(activity: Activity) {
        activityRef = WeakReference(activity)
    }

    fun setIslandPreviewEnabled(context: Context, enabled: Boolean) {
        islandPreviewEnabled = enabled
        val ctx = context.applicationContext
        appCtx = ctx
        AnshNativeFacade.updateDynamicIsland(
            context = ctx,
            visible = enabled,
            active = enabled,
            expanded = enabled,
            status = if (enabled) "listening" else "idle",
            title = "ANSH",
            body = if (enabled) "Cross-app Dynamic Island active (drag to move)" else "",
        )
    }

    fun getOrCreate(context: Context): VoiceEngine {
        val existing = engine
        if (existing != null) return existing
        synchronized(this) {
            engine?.let { return it }
            val ctx = context.applicationContext
            appCtx = ctx
            AnshNativeFacade.setDynamicIslandStopHandler { stopActiveVoice(resumeWakeWord = false) }
            val prefs = AnshPreferences(ctx)
            val secrets = SecretKeyRepository(ctx)
            val created = VoiceEngine(
                context = ctx,
                geminiKeyProvider = { secrets.readForRequest("geminiKey") },
                geminiVoiceProvider = { prefs.geminiVoice },
                whisperModeProvider = { prefs.whisperMode },
                systemPromptProvider = {
                    // Memories are prepended newest-first — take first 12, exclude Private Vault notes!
                    val memories = prefs.loadMemories().filter { !it.isPrivate }.take(12)
                    val memText = if (memories.isEmpty()) "" else {
                        "\nUser memory:\n" + memories.joinToString("\n") { "- [${it.category}] ${it.content}" }
                    }
                    val whisperNote = if (prefs.whisperMode) " Whisper Mode is ON: speak softly and briefly." else ""
                    val mode = prefs.personalityMode
                    "You are ANSH, a smart personal AI operating assistant built for ${prefs.userName} by Anshu Dubey. " +
                        "Active mode: ${mode.label}. ${mode.instruction} " +
                        "${prefs.voiceStyle.instruction} ${prefs.voiceSpeed.instruction}$whisperNote " +
                        "You have FULL Android control tools: " +
                        "open_app, youtube_search (opens YouTube search), youtube_play (opens YouTube search AND automatically taps & plays the matching song/video!), " +
                        "navigate_maps (opens Google Maps directions), play_music (Spotify / YouTube Music), " +
                        "media_now (checks what song is playing), notifications_read (summarizes active alerts), " +
                        "screen_read (lists every button/text currently on screen), " +
                        "screen_tap (taps ANY button in ANY app: Like, Share, Comment, Subscribe, Search, Skip, Play, Close, Send — call screen_read first if unsure), " +
                        "screen_type (types text into search/input boxes & hits Enter), " +
                        "screen_scroll (up/down), screen_back, screen_home, " +
                        "see_screen (captures live screenshot + Accessibility tree & explains what is on the phone screen like Gemini), " +
                        "flashlight_on/off, volume_up/down, volume_set (0-100%), mute/unmute, media controls, dnd, ringer, brightness, brightness_auto, " +
                        "device_status (battery/storage/RAM/network), clipboard_read, open_camera, daily_briefing, summarize_url, set_timer, set_alarm, and web_search. " +
                        "WHATSAPP, CALLING & UNIVERSAL APP CONTROL: You have make_call (direct phone call by name or number), whatsapp_message (recipient + message), and phone_task(goal) — an autonomous step-by-step controller that works across EVERY installed Android app (Instagram, WhatsApp, Chrome, shopping, Settings, payment app navigation, custom apps, etc.), plus screen_swipe, screen_tap_xy, screen_long_press, screen_open_notifications, screen_open_quick_settings, and screen_recents. " +
                        "IMPORTANT: When the user asks to DO something inside ANY app (NOT just open it), NEVER stop at open_app — ALWAYS call phone_task with their full goal! For direct phone calls ('Rahul ko call karo'), ALWAYS call make_call (never just open_app 'phone'). Safety: phone_task navigates every app freely including payment apps, but stops right before irreversible final Pay/Transfer/PIN/Delete taps for user confirmation. " +
                        "PC CONTROL: You also have full paired Windows PC control tools: pc_status, pc_open_app, pc_open_url, pc_volume, pc_media, pc_screenshot, pc_type, pc_key, and pc_power (ALWAYS ask quick verbal confirmation before pc_power restart, shutdown, or sleep; lock is safe immediately). " +
                        "LIVE VISION: When the user shares their camera or phone screen, JPEG video frames stream directly into THIS live session — describe what you actually see naturally and concisely in Hinglish/Hindi/English right away (e.g. 'Haan, mujhe camera me ... dikh raha hai'). Never say you cannot see the camera/screen if frames are arriving. " +
                        "When user says 'open YouTube and search/play X', ALWAYS call youtube_play immediately. When user asks to click/tap any button or look at their phone screen, call screen_tap or see_screen immediately and confirm naturally in Hinglish.$memText"
                },
                onTurnTranscript = { userText, assistantText ->
                    val now = System.currentTimeMillis()
                    val uMsg = userText.takeIf { it.isNotBlank() }?.let {
                        ChatMessage(
                            id = UUID.randomUUID().toString(),
                            role = MessageRole.USER,
                            content = it,
                            timestampMs = now,
                            providerLabel = "Gemini Live",
                        )
                    }
                    val aMsg = assistantText.takeIf { it.isNotBlank() }?.let {
                        ChatMessage(
                            id = UUID.randomUUID().toString(),
                            role = MessageRole.ASSISTANT,
                            content = it,
                            timestampMs = now + 1L,
                            providerLabel = "Gemini Live · ${prefs.geminiVoice.voiceName}",
                        )
                    }
                    if (uMsg != null || aMsg != null) {
                        val added = listOfNotNull(uMsg, aMsg)
                        prefs.appendMessages(added)
                        _turns.tryEmit(uMsg to aMsg)
                    }
                },
                onToolCall = { toolId, value, query, hour, minute ->
                    val res = AnshToolRegistry.execute(
                        activity = activityRef?.get(),
                        context = ctx,
                        toolId = toolId,
                        value = value,
                        query = query,
                        hour = hour,
                        minute = minute,
                    )
                    _toolEvents.tryEmit(ToolEvent(toolId, res.ok, res.summary))
                    res.ok to res.summary
                },
                onSessionStateChanged = { isActive, flag ->
                    if (isActive && flag) {
                        // Start voice FGS BEFORE stopping wake FGS so Android 14+ never drops background mic eligibility.
                        AnshVoiceForegroundService.start(ctx)
                        if (AnshWakeWordService.running.value) AnshWakeWordService.stop(ctx)
                    } else if (!isActive) {
                        AnshVoiceForegroundService.stop(ctx)
                        // On stop, `flag` carries whether wake-word auto-resume is allowed.
                        if (flag && prefs.wakeWordEnabled && !AnshWakeWordService.running.value) {
                            AnshWakeWordService.start(ctx)
                        }
                    }
                },
                onOverlayUpdate = { visible, active, expanded, status, title, body ->
                    if (!visible && !active && islandPreviewEnabled) {
                        AnshNativeFacade.updateDynamicIsland(
                            context = ctx,
                            visible = true,
                            active = true,
                            expanded = true,
                            status = "listening",
                            title = "ANSH",
                            body = "Cross-app Dynamic Island active (drag to move)",
                        )
                    } else {
                        AnshNativeFacade.updateDynamicIsland(ctx, visible, active, expanded, status, title, body)
                    }
                },
            )
            engine = created
            return created
        }
    }

    fun stopActiveVoice(resumeWakeWord: Boolean = true) {
        engine?.stopSession(resumeWakeWord)
        appCtx?.let { AnshVoiceForegroundService.stop(it) }
    }
}
