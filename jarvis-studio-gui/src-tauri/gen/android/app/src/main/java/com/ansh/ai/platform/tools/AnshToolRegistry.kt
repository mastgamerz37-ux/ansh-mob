package com.ansh.ai.platform.tools

import android.app.Activity
import android.app.ActivityManager
import android.app.NotificationManager
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.graphics.BitmapFactory
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraManager
import android.media.AudioManager
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.net.Uri
import android.os.BatteryManager
import android.os.Build
import android.os.Environment
import android.os.StatFs
import android.provider.AlarmClock
import android.provider.Settings
import android.util.Base64
import android.view.KeyEvent
import com.ansh.ai.data.models.DeviceSupportLevel
import com.ansh.ai.data.models.ToolRisk
import com.ansh.ai.data.preferences.AnshPreferences
import com.ansh.ai.data.repository.ChatRepository
import com.ansh.ai.data.repository.DailyBriefingBuilder
import com.ansh.ai.data.repository.DirectWebSearch
import com.ansh.ai.data.repository.ScheduleRepository
import com.ansh.ai.data.repository.SecretKeyRepository
import com.ansh.ai.platform.pc.PcCompanionClient
import com.ansh.ai.platform.screen.ScreenShareService
import com.ansh.ai.platform.vision.VisionAnalyzer
import com.ansh.ai.platform.voice.AnshVoiceHub
import com.jarvis.phone.AnshNativeFacade
import java.util.Locale
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONObject

/**
 * Structured, permission-aware native device tool registry.
 * Covers every verified Android action exposed by `DirectActions.kt`, AlarmClock intents,
 * settings panels, and launchable apps — zero arbitrary shell execution.
 */
object AnshToolRegistry {

    data class ToolDefinition(
        val id: String,
        val title: String,
        val description: String,
        val risk: ToolRisk,
        val support: DeviceSupportLevel,
        val requiresBiometric: Boolean = false,
    )

    data class ToolResult(
        val ok: Boolean,
        val summary: String,
    )

    private val appAliases = mapOf(
        "yt" to listOf("youtube"),
        "utube" to listOf("youtube"),
        "u tube" to listOf("youtube"),
        "you tube" to listOf("youtube"),
        "wa" to listOf("whatsapp"),
        "insta" to listOf("instagram"),
        "ig" to listOf("instagram"),
        "fb" to listOf("facebook"),
        "gm" to listOf("gmail"),
        "mail" to listOf("gmail", "email"),
        "browser" to listOf("chrome", "brave", "firefox", "edge"),
        "map" to listOf("maps"),
        "cam" to listOf("camera"),
        "setting" to listOf("settings"),
        "calc" to listOf("calculator"),
        "alarm" to listOf("clock"),
    )

    val catalog: List<ToolDefinition> = listOf(
        ToolDefinition("flashlight_on", "Flashlight On", "Turns rear torch on via CameraManager.", ToolRisk.LOW, DeviceSupportLevel.DIRECT),
        ToolDefinition("flashlight_off", "Flashlight Off", "Turns rear torch off via CameraManager.", ToolRisk.LOW, DeviceSupportLevel.DIRECT),
        ToolDefinition("media_play_pause", "Play / Pause Media", "Toggles active media session.", ToolRisk.LOW, DeviceSupportLevel.DIRECT),
        ToolDefinition("media_play", "Play Media", "Resumes active media session.", ToolRisk.LOW, DeviceSupportLevel.DIRECT),
        ToolDefinition("media_pause", "Pause Media", "Pauses active media session.", ToolRisk.LOW, DeviceSupportLevel.DIRECT),
        ToolDefinition("media_next", "Next Track", "Skips to next media track.", ToolRisk.LOW, DeviceSupportLevel.DIRECT),
        ToolDefinition("media_previous", "Previous Track", "Returns to previous media track.", ToolRisk.LOW, DeviceSupportLevel.DIRECT),
        ToolDefinition("volume_up", "Volume Up", "Raises media volume safely.", ToolRisk.LOW, DeviceSupportLevel.DIRECT),
        ToolDefinition("volume_down", "Volume Down", "Lowers media volume safely.", ToolRisk.LOW, DeviceSupportLevel.DIRECT),
        ToolDefinition("mute", "Mute Volume", "Mutes media volume.", ToolRisk.LOW, DeviceSupportLevel.DIRECT),
        ToolDefinition("unmute", "Unmute Volume", "Restores media volume.", ToolRisk.LOW, DeviceSupportLevel.DIRECT),
        ToolDefinition("dnd_on", "Do Not Disturb On", "Requires Notification Policy access.", ToolRisk.MEDIUM, DeviceSupportLevel.CONFIRM),
        ToolDefinition("dnd_off", "Do Not Disturb Off", "Restores normal interruptions.", ToolRisk.MEDIUM, DeviceSupportLevel.CONFIRM),
        ToolDefinition("ringer_normal", "Ringer Normal", "Restores normal ring mode.", ToolRisk.MEDIUM, DeviceSupportLevel.CONFIRM),
        ToolDefinition("ringer_vibrate", "Vibrate Mode", "Switches ringer to vibrate.", ToolRisk.MEDIUM, DeviceSupportLevel.CONFIRM),
        ToolDefinition("ringer_silent", "Silent Mode", "Silences ringer mode.", ToolRisk.MEDIUM, DeviceSupportLevel.CONFIRM),
        ToolDefinition("brightness", "Set Brightness", "Requires WRITE_SETTINGS grant.", ToolRisk.MEDIUM, DeviceSupportLevel.CONFIRM),
        ToolDefinition("auto_rotate_on", "Auto-Rotate On", "Turns screen auto-rotate on.", ToolRisk.MEDIUM, DeviceSupportLevel.CONFIRM),
        ToolDefinition("auto_rotate_off", "Auto-Rotate Off", "Locks screen orientation.", ToolRisk.MEDIUM, DeviceSupportLevel.CONFIRM),
        ToolDefinition("set_timer", "Set Timer", "Starts a countdown timer in Clock app.", ToolRisk.LOW, DeviceSupportLevel.DIRECT),
        ToolDefinition("set_alarm", "Set Alarm", "Creates an alarm in Clock app.", ToolRisk.LOW, DeviceSupportLevel.DIRECT),
        ToolDefinition("open_app", "Open App", "Launches an installed app by name.", ToolRisk.LOW, DeviceSupportLevel.DIRECT),
        ToolDefinition("youtube_search", "YouTube Search", "Searches directly inside YouTube app.", ToolRisk.LOW, DeviceSupportLevel.DIRECT),
        ToolDefinition("youtube_play", "YouTube Play", "Opens YouTube search and auto-plays the matching video.", ToolRisk.LOW, DeviceSupportLevel.DIRECT),
        ToolDefinition("navigate_maps", "Maps Directions", "Opens Google Maps navigation to a destination.", ToolRisk.LOW, DeviceSupportLevel.DIRECT),
        ToolDefinition("play_music", "Play Music", "Plays a song/artist on Spotify or YouTube Music.", ToolRisk.LOW, DeviceSupportLevel.DIRECT),
        ToolDefinition("media_now", "Now Playing", "Reads the active media session (needs Notification Access).", ToolRisk.LOW, DeviceSupportLevel.DIRECT),
        ToolDefinition("notifications_read", "Read Notifications", "Summarizes active notifications (needs Notification Access).", ToolRisk.LOW, DeviceSupportLevel.DIRECT),
        ToolDefinition("screen_read", "Read Screen Buttons", "Lists visible clickable/editable controls via Accessibility.", ToolRisk.LOW, DeviceSupportLevel.DIRECT),
        ToolDefinition("screen_tap", "Tap Screen Button", "Taps Like, Share, Comment, Subscribe, Search or any visible button.", ToolRisk.LOW, DeviceSupportLevel.DIRECT),
        ToolDefinition("screen_type", "Type & Search", "Enters text into the open search/text field and submits.", ToolRisk.LOW, DeviceSupportLevel.DIRECT),
        ToolDefinition("screen_scroll", "Scroll Screen", "Scrolls active screen up or down.", ToolRisk.LOW, DeviceSupportLevel.DIRECT),
        ToolDefinition("screen_swipe", "Swipe Gesture", "Swipes up/down/left/right on ANY app (Reels, Shorts, Stories, feeds).", ToolRisk.LOW, DeviceSupportLevel.DIRECT),
        ToolDefinition("screen_tap_xy", "Tap Coordinates", "Taps normalized (0..1) x,y coordinates on ANY app including canvas UIs.", ToolRisk.LOW, DeviceSupportLevel.DIRECT),
        ToolDefinition("screen_long_press", "Long Press", "Long-presses normalized (0..1) x,y coordinates on ANY app.", ToolRisk.LOW, DeviceSupportLevel.DIRECT),
        ToolDefinition("screen_open_notifications", "Open Notifications", "Pulls down Android notification shade.", ToolRisk.LOW, DeviceSupportLevel.DIRECT),
        ToolDefinition("screen_open_quick_settings", "Open Quick Settings", "Pulls down Android Quick Settings panel.", ToolRisk.LOW, DeviceSupportLevel.DIRECT),
        ToolDefinition("screen_recents", "Open Recent Apps", "Shows Android recent apps switcher.", ToolRisk.LOW, DeviceSupportLevel.DIRECT),
        ToolDefinition("phone_task", "Autonomous Phone Controller", "Controls EVERY installed app step-by-step (Instagram, shopping, settings, payment navigation, etc.).", ToolRisk.MEDIUM, DeviceSupportLevel.DIRECT),
        ToolDefinition("make_call", "Make Phone Call", "Calls a contact by name or number directly via CALL_PHONE.", ToolRisk.MEDIUM, DeviceSupportLevel.DIRECT),
        ToolDefinition("screen_back", "Go Back", "Presses system Back via Accessibility.", ToolRisk.LOW, DeviceSupportLevel.DIRECT),
        ToolDefinition("screen_home", "Go Home", "Returns to Android Home via Accessibility.", ToolRisk.LOW, DeviceSupportLevel.DIRECT),
        ToolDefinition("see_screen", "See Live Screen", "Captures screen & analyzes with Gemini Vision.", ToolRisk.LOW, DeviceSupportLevel.DIRECT),
        ToolDefinition("web_search", "Direct Web Search", "Searches DuckDuckGo / Google News / Wikipedia without an API key.", ToolRisk.LOW, DeviceSupportLevel.DIRECT),
        ToolDefinition("summarize_url", "Summarize Webpage", "Fetches a public HTTPS URL safely and summarizes it.", ToolRisk.LOW, DeviceSupportLevel.DIRECT),
        ToolDefinition("device_status", "Device Status", "Live battery %, charging, storage, RAM, and network status.", ToolRisk.LOW, DeviceSupportLevel.DIRECT),
        ToolDefinition("clipboard_read", "Read Clipboard", "Reads your current copied text safely.", ToolRisk.LOW, DeviceSupportLevel.DIRECT),
        ToolDefinition("open_camera", "Open Camera Vision", "Opens ANSH Camera Vision to scan & ask questions.", ToolRisk.LOW, DeviceSupportLevel.DIRECT),
        ToolDefinition("volume_set", "Set Volume %", "Sets exact phone media volume percentage (0–100%).", ToolRisk.LOW, DeviceSupportLevel.DIRECT),
        ToolDefinition("brightness_auto", "Auto Brightness", "Enables adaptive screen brightness (needs WRITE_SETTINGS).", ToolRisk.MEDIUM, DeviceSupportLevel.CONFIRM),
        ToolDefinition("daily_briefing", "Daily Briefing", "Builds today's real briefing from tasks, reminders, calendar & weather.", ToolRisk.LOW, DeviceSupportLevel.DIRECT),
        ToolDefinition("whatsapp_message", "WhatsApp Message", "Replies via unread notification or opens/sends a WhatsApp message to a contact.", ToolRisk.MEDIUM, DeviceSupportLevel.CONFIRM),
        ToolDefinition("pc_status", "PC Status", "Checks paired Windows PC online state, RAM, battery & active window.", ToolRisk.LOW, DeviceSupportLevel.DIRECT),
        ToolDefinition("pc_open_app", "PC Open App", "Opens an allowlisted app on your paired Windows PC.", ToolRisk.LOW, DeviceSupportLevel.DIRECT),
        ToolDefinition("pc_open_url", "PC Open URL", "Opens an http/https URL on your paired Windows PC browser.", ToolRisk.LOW, DeviceSupportLevel.DIRECT),
        ToolDefinition("pc_volume", "PC Volume", "Controls paired Windows PC volume (up/down/mute/set %).", ToolRisk.LOW, DeviceSupportLevel.DIRECT),
        ToolDefinition("pc_media", "PC Media", "Play/Pause, Next, Previous, or Stop media on your Windows PC.", ToolRisk.LOW, DeviceSupportLevel.DIRECT),
        ToolDefinition("pc_screenshot", "PC Screen Vision", "Captures your paired Windows PC screen & explains it with Gemini Vision.", ToolRisk.LOW, DeviceSupportLevel.DIRECT),
        ToolDefinition("pc_type", "PC Type Text", "Pastes Unicode text into the active window on your Windows PC.", ToolRisk.MEDIUM, DeviceSupportLevel.CONFIRM),
        ToolDefinition("pc_key", "PC Shortcut Key", "Sends an allowlisted key/shortcut (Enter, Alt+Tab, Win+D, etc.) to your PC.", ToolRisk.LOW, DeviceSupportLevel.DIRECT),
        ToolDefinition("pc_power", "PC Power Action", "Lock, Sleep, Restart, or Shutdown your paired Windows PC.", ToolRisk.HIGH, DeviceSupportLevel.CONFIRM),
        ToolDefinition("open_wifi_settings", "Wi-Fi Panel", "Opens Android Wi-Fi settings panel (OS blocks silent toggle).", ToolRisk.LOW, DeviceSupportLevel.SETTINGS),
        ToolDefinition("open_bluetooth_settings", "Bluetooth Settings", "Opens Android Bluetooth settings.", ToolRisk.LOW, DeviceSupportLevel.SETTINGS),
        ToolDefinition("lock_screen", "Lock Screen", "Locks screen via Accessibility (requires confirmation).", ToolRisk.HIGH, DeviceSupportLevel.CONFIRM, requiresBiometric = false),
        ToolDefinition("raw_biometrics", "Raw Fingerprint Access", "Unavailable on Android — OS isolates biometric templates.", ToolRisk.HIGH, DeviceSupportLevel.UNAVAILABLE),
        ToolDefinition("silent_bg_camera", "Silent Background Camera", "Blocked by Android & ANSH privacy policy.", ToolRisk.HIGH, DeviceSupportLevel.UNAVAILABLE),
    )

    suspend fun execute(
        activity: Activity?,
        context: Context,
        toolId: String,
        value: Int = 0,
        query: String = "",
        app: String = "",
        hour: Int = -1,
        minute: Int = 0,
    ): ToolResult = withContext(Dispatchers.IO) {
        val timeoutMs = when (toolId) {
            "phone_task" -> 55_000L
            "see_screen", "pc_screenshot" -> 18_000L
            "summarize_url" -> 16_000L
            "daily_briefing", "whatsapp_message", "make_call" -> 15_000L
            "youtube_play" -> 13_000L
            else -> 10_000L
        }
        val result = withTimeoutOrNull(timeoutMs) {
            when (toolId) {
                "open_wifi_settings" -> {
                    val action = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                        Settings.Panel.ACTION_WIFI
                    } else {
                        Settings.ACTION_WIFI_SETTINGS
                    }
                    val ok = startSafe(context, Intent(action))
                    ToolResult(ok, if (ok) "Wi-Fi settings khol diya." else "Wi-Fi settings open nahi hua.")
                }
                "open_bluetooth_settings" -> {
                    val ok = startSafe(context, Intent(Settings.ACTION_BLUETOOTH_SETTINGS))
                    ToolResult(ok, if (ok) "Bluetooth settings khol diya." else "Bluetooth settings open nahi hua.")
                }
                "set_timer" -> {
                    val mins = value.coerceIn(1, 720)
                    val intent = Intent(AlarmClock.ACTION_SET_TIMER).apply {
                        putExtra(AlarmClock.EXTRA_LENGTH, mins * 60)
                        putExtra(AlarmClock.EXTRA_MESSAGE, query.ifBlank { "ANSH Timer" })
                        putExtra(AlarmClock.EXTRA_SKIP_UI, true)
                    }
                    val ok = startSafe(context, intent) || startSafe(
                        context,
                        Intent(AlarmClock.ACTION_SET_TIMER).apply {
                            putExtra(AlarmClock.EXTRA_LENGTH, mins * 60)
                            putExtra(AlarmClock.EXTRA_MESSAGE, query.ifBlank { "ANSH Timer" })
                        },
                    )
                    ToolResult(ok, if (ok) "$mins minute ka timer set kar diya." else "Timer set nahi hua — Clock app check karo.")
                }
                "set_alarm" -> {
                    val h = hour.coerceIn(0, 23)
                    val m = minute.coerceIn(0, 59)
                    val intent = Intent(AlarmClock.ACTION_SET_ALARM).apply {
                        putExtra(AlarmClock.EXTRA_HOUR, h)
                        putExtra(AlarmClock.EXTRA_MINUTES, m)
                        putExtra(AlarmClock.EXTRA_MESSAGE, query.ifBlank { "ANSH Alarm" })
                        putExtra(AlarmClock.EXTRA_SKIP_UI, true)
                    }
                    val ok = startSafe(context, intent)
                    val label = String.format(Locale.US, "%02d:%02d", h, m)
                    ToolResult(ok, if (ok) "$label ka alarm laga diya." else "Alarm set nahi hua — Clock app check karo.")
                }
                "youtube_search" -> {
                    val q = query.ifBlank { app }.trim()
                    if (q.isEmpty()) return@withTimeoutOrNull ToolResult(false, "YouTube pe kya search karna hai?")
                    val url = Uri.parse("https://www.youtube.com/results?search_query=${Uri.encode(q)}")
                    val ytIntent = Intent(Intent.ACTION_VIEW, url).setPackage("com.google.android.youtube")
                    val ok = startSafe(context, ytIntent) || startSafe(context, Intent(Intent.ACTION_VIEW, url))
                    ToolResult(ok, if (ok) "YouTube pe '$q' search kar diya." else "YouTube open nahi hua.")
                }
                "youtube_play" -> {
                    val q = query.ifBlank { app }.trim()
                    if (q.isEmpty()) {
                        val raw = AnshNativeFacade.tapFirstYouTubeVideo("", 5_000L)
                        val obj = runCatching { JSONObject(raw) }.getOrNull()
                        return@withTimeoutOrNull ToolResult(
                            obj?.optBoolean("ok", false) ?: false,
                            obj?.optString("summary").orEmpty().ifBlank { "YouTube video check done." },
                        )
                    }
                    val url = Uri.parse("https://www.youtube.com/results?search_query=${Uri.encode(q)}")
                    val ytIntent = Intent(Intent.ACTION_VIEW, url).setPackage("com.google.android.youtube")
                    val opened = startSafe(context, ytIntent) || startSafe(context, Intent(Intent.ACTION_VIEW, url))
                    if (!opened) return@withTimeoutOrNull ToolResult(false, "YouTube open nahi hua.")
                    if (!AnshNativeFacade.isAccessibilityEnabled(context)) {
                        return@withTimeoutOrNull ToolResult(
                            true,
                            "YouTube pe '$q' search khol diya. Video auto-play ke liye Settings → Accessibility → ANSH on karo.",
                        )
                    }
                    kotlinx.coroutines.delay(400L)
                    val tapRaw = AnshNativeFacade.tapFirstYouTubeVideo(q, 5_500L)
                    val tapObj = runCatching { JSONObject(tapRaw) }.getOrNull()
                    ToolResult(
                        tapObj?.optBoolean("ok", false) ?: true,
                        tapObj?.optString("summary").orEmpty().ifBlank { "YouTube pe '$q' search khol diya." },
                    )
                }
                "navigate_maps" -> {
                    val dest = query.ifBlank { app }.trim()
                    if (dest.isEmpty()) return@withTimeoutOrNull ToolResult(false, "Kaha jaana hai? Destination batao.")
                    if (activity != null) {
                        val raw = AnshNativeFacade.executeDeviceAction(activity, "navigate", query = dest, mode = "driving")
                        val obj = runCatching { JSONObject(raw) }.getOrNull()
                        ToolResult(
                            obj?.optBoolean("ok", false) ?: false,
                            obj?.optString("summary").orEmpty().ifBlank { "Maps open kiya." },
                        )
                    } else {
                        val uri = Uri.parse("google.navigation:q=${Uri.encode(dest)}")
                        val ok = startSafe(context, Intent(Intent.ACTION_VIEW, uri).setPackage("com.google.android.apps.maps")) ||
                            startSafe(context, Intent(Intent.ACTION_VIEW, Uri.parse("geo:0,0?q=${Uri.encode(dest)}")))
                        ToolResult(ok, if (ok) "Maps navigation shuru: $dest." else "Maps app open nahi hua.")
                    }
                }
                "play_music" -> {
                    val song = query.trim()
                    if (song.isEmpty()) return@withTimeoutOrNull ToolResult(false, "Konsa gaana bajana hai?")
                    if (activity != null) {
                        val raw = AnshNativeFacade.executeDeviceAction(activity, "play", query = song, app = app)
                        val obj = runCatching { JSONObject(raw) }.getOrNull()
                        ToolResult(
                            obj?.optBoolean("ok", false) ?: false,
                            obj?.optString("summary").orEmpty().ifBlank { "Music request sent." },
                        )
                    } else {
                        val searchUrl = Uri.parse("https://music.youtube.com/search?q=${Uri.encode(song)}")
                        val ok = startSafe(context, Intent(Intent.ACTION_VIEW, searchUrl))
                        ToolResult(ok, if (ok) "Music search khol diya: $song." else "ANSH open karke music chalao.")
                    }
                }
                "media_now" -> {
                    val raw = AnshNativeFacade.getNowPlayingJson(context)
                    val obj = runCatching { JSONObject(raw) }.getOrNull()
                    if (obj == null || !obj.optBoolean("ok", false)) {
                        ToolResult(false, obj?.optString("summary").orEmpty().ifBlank { "Nothing is playing." })
                    } else {
                        val title = obj.optString("title").ifBlank { "Unknown track" }
                        val artist = obj.optString("artist")
                        val stateWord = if (obj.optBoolean("playing", false)) "Playing" else "Paused"
                        ToolResult(true, if (artist.isNotBlank()) "$stateWord: $title by $artist" else "$stateWord: $title")
                    }
                }
                "notifications_read" -> {
                    if (!AnshNativeFacade.isNotificationAccessEnabled(context)) {
                        return@withTimeoutOrNull ToolResult(false, "Notification access off hai. Automation → Alerts Access on karo.")
                    }
                    val raw = AnshNativeFacade.getActiveNotificationsJson()
                    val arr = runCatching { org.json.JSONArray(raw) }.getOrNull()
                    if (arr == null || arr.length() == 0) {
                        ToolResult(true, "Koi naya notification nahi hai.")
                    } else {
                        val lines = buildList {
                            val count = arr.length().coerceAtMost(8)
                            for (i in 0 until count) {
                                val it = arr.optJSONObject(i) ?: continue
                                val appName = it.optString("app")
                                val title = it.optString("title")
                                val body = it.optString("text").replace('\n', ' ').take(90)
                                add("[$appName] $title: $body".trim())
                            }
                        }
                        ToolResult(true, "${arr.length()} notifications:\n" + lines.joinToString("\n"))
                    }
                }
                "screen_read" -> {
                    val raw = AnshNativeFacade.getAccessibleControlsJson(50)
                    val obj = runCatching { JSONObject(raw) }.getOrNull()
                    if (obj == null || !obj.optBoolean("ok", false)) {
                        ToolResult(false, obj?.optString("summary")?.ifBlank { null } ?: "Accessibility service enable karo.")
                    } else {
                        val arr = obj.optJSONArray("items")
                        val names = buildList {
                            if (arr != null) {
                                for (i in 0 until arr.length()) {
                                    val it = arr.optJSONObject(i) ?: continue
                                    val lbl = it.optString("label").trim()
                                    if (lbl.isNotBlank()) add(lbl)
                                }
                            }
                        }.distinct().take(28)
                        ToolResult(true, "Screen (${obj.optString("app")}): ${names.joinToString(", ")}")
                    }
                }
                "screen_tap" -> {
                    val raw = AnshNativeFacade.tapScreenElementByQuery(query.ifBlank { app })
                    val obj = runCatching { JSONObject(raw) }.getOrNull()
                    ToolResult(obj?.optBoolean("ok", false) ?: false, obj?.optString("summary").orEmpty().ifBlank { "Tap finished." })
                }
                "screen_type" -> {
                    val text = query.ifBlank { app }.trim()
                    if (text.isEmpty()) return@withTimeoutOrNull ToolResult(false, "Kya type karna hai?")
                    val raw = AnshNativeFacade.typeIntoScreenField(text, submitEnter = true)
                    val obj = runCatching { JSONObject(raw) }.getOrNull()
                    ToolResult(obj?.optBoolean("ok", false) ?: false, obj?.optString("summary").orEmpty().ifBlank { "Typed." })
                }
                "screen_scroll" -> {
                    val dir = if (query.contains("up", ignoreCase = true) || query.contains("upar", ignoreCase = true)) "up" else "down"
                    val raw = AnshNativeFacade.scrollScreen(dir)
                    val obj = runCatching { JSONObject(raw) }.getOrNull()
                    ToolResult(obj?.optBoolean("ok", false) ?: false, obj?.optString("summary").orEmpty().ifBlank { "Scrolled $dir." })
                }
                "screen_swipe" -> {
                    val dir = query.trim().lowercase().ifBlank { "up" }
                    val raw = AnshNativeFacade.swipeScreenByDirection(context, dir)
                    val obj = runCatching { JSONObject(raw) }.getOrNull()
                    ToolResult(obj?.optBoolean("ok", false) ?: false, obj?.optString("summary").orEmpty().ifBlank { "Swiped $dir." })
                }
                "screen_tap_xy" -> {
                    val coords = query.split(",", " ").mapNotNull { it.trim().toFloatOrNull() }
                    val nx = coords.getOrNull(0) ?: 0.5f
                    val ny = coords.getOrNull(1) ?: 0.5f
                    val raw = AnshNativeFacade.tapNormalizedScreen(context, nx, ny, longPress = false)
                    val obj = runCatching { JSONObject(raw) }.getOrNull()
                    ToolResult(obj?.optBoolean("ok", false) ?: false, obj?.optString("summary").orEmpty().ifBlank { "Tapped." })
                }
                "screen_long_press" -> {
                    val coords = query.split(",", " ").mapNotNull { it.trim().toFloatOrNull() }
                    val nx = coords.getOrNull(0) ?: 0.5f
                    val ny = coords.getOrNull(1) ?: 0.5f
                    val raw = AnshNativeFacade.tapNormalizedScreen(context, nx, ny, longPress = true)
                    val obj = runCatching { JSONObject(raw) }.getOrNull()
                    ToolResult(obj?.optBoolean("ok", false) ?: false, obj?.optString("summary").orEmpty().ifBlank { "Long-pressed." })
                }
                "screen_open_notifications" -> {
                    val obj = runCatching { JSONObject(AnshNativeFacade.runGlobalActionFast(context, "notifications")) }.getOrNull()
                    ToolResult(obj?.optBoolean("ok", false) ?: false, obj?.optString("summary").orEmpty().ifBlank { "Notifications opened." })
                }
                "screen_open_quick_settings" -> {
                    val obj = runCatching { JSONObject(AnshNativeFacade.runGlobalActionFast(context, "quick_settings")) }.getOrNull()
                    ToolResult(obj?.optBoolean("ok", false) ?: false, obj?.optString("summary").orEmpty().ifBlank { "Quick Settings opened." })
                }
                "screen_recents" -> {
                    val obj = runCatching { JSONObject(AnshNativeFacade.runGlobalActionFast(context, "recents")) }.getOrNull()
                    ToolResult(obj?.optBoolean("ok", false) ?: false, obj?.optString("summary").orEmpty().ifBlank { "Recents opened." })
                }
                "make_call" -> {
                    val raw = AnshNativeFacade.makeCallQuickJson(activity, context, query.ifBlank { app })
                    val obj = runCatching { JSONObject(raw) }.getOrNull()
                    ToolResult(obj?.optBoolean("ok", false) ?: false, obj?.optString("summary").orEmpty().ifBlank { "Call action finished." })
                }
                "phone_task" -> PhoneTaskRunner.run(context, query.ifBlank { app })
                "screen_back" -> {
                    val raw = AnshNativeFacade.navigateGlobal("back")
                    val obj = runCatching { JSONObject(raw) }.getOrNull()
                    ToolResult(obj?.optBoolean("ok", false) ?: false, obj?.optString("summary").orEmpty().ifBlank { "Back." })
                }
                "screen_home" -> {
                    val raw = AnshNativeFacade.navigateGlobal("home")
                    val obj = runCatching { JSONObject(raw) }.getOrNull()
                    ToolResult(obj?.optBoolean("ok", false) ?: false, obj?.optString("summary").orEmpty().ifBlank { "Home." })
                }
                "see_screen" -> {
                    val treeHint = if (AnshNativeFacade.isAccessibilityEnabled(context)) {
                        runCatching {
                            val obj = JSONObject(AnshNativeFacade.readAccessibleScreenSummary(30))
                            val arr = obj.optJSONArray("items")
                            val labels = buildList {
                                if (arr != null) {
                                    for (i in 0 until arr.length()) {
                                        val lbl = arr.optJSONObject(i)?.optString("label").orEmpty().trim()
                                        if (lbl.isNotBlank()) add(lbl)
                                    }
                                }
                            }.distinct().take(24)
                            if (labels.isEmpty()) "" else "App: ${obj.optString("app")}\nVisible items: ${labels.joinToString(", ")}"
                        }.getOrDefault("")
                    } else ""
                    val frameBmp = ScreenShareService.instance?.captureSingleFrame()
                        ?: AnshNativeFacade.captureScreenForVisionBase64()?.let { b64 ->
                            runCatching {
                                val bytes = Base64.decode(b64, Base64.DEFAULT)
                                BitmapFactory.decodeByteArray(bytes, 0, bytes.size)
                            }.getOrNull()
                        }
                    if (frameBmp == null) {
                        if (treeHint.isNotBlank()) {
                            ToolResult(true, "Screenshot unavailable right now, par screen pe ye dikh raha hai:\n$treeHint")
                        } else {
                            val health = runCatching { JSONObject(AnshNativeFacade.getAccessibilityHealthJson(context)) }.getOrNull()
                            ToolResult(
                                false,
                                health?.optString("summary")?.takeIf { it.isNotBlank() }
                                    ?: "Screen dekhne ke liye Settings → Accessibility → ANSH on karo (ya Screen Share chalu karo).",
                            )
                        }
                    } else {
                        try {
                            val key = SecretKeyRepository(context).readForRequest("geminiKey")
                            val q = buildString {
                                append(query.ifBlank { "Describe clearly and naturally in Hinglish what is visible on this phone screen, just like Gemini." })
                                if (treeHint.isNotBlank()) append("\n\nAccessibility context:\n$treeHint")
                            }
                            val analysis = VisionAnalyzer.analyzeImage(
                                bitmap = frameBmp,
                                question = q,
                                geminiApiKey = key,
                            )
                            val reply = analysis.explanation.ifBlank {
                                analysis.ocrText.ifBlank { treeHint.ifBlank { "Screen dekh liya." } }
                            }
                            ToolResult(analysis.error == null || reply.isNotBlank(), reply)
                        } finally {
                            frameBmp.recycle()
                        }
                    }
                }
                "web_search" -> {
                    val results = DirectWebSearch.search(query.ifBlank { app }, maxResults = 5)
                    ToolResult(results.isNotEmpty(), DirectWebSearch.formatForToolReply(results))
                }
                "summarize_url" -> {
                    val target = query.ifBlank { app }.trim()
                    val urlMatch = Regex("https://\\S+|www\\.\\S+", RegexOption.IGNORE_CASE).find(target)?.value ?: target
                    val fetched = DirectWebSearch.fetchPublicWebpage(urlMatch)
                    fetched.fold(
                        onSuccess = { (title, bodyText) ->
                            val prefs = AnshPreferences(context)
                            val chat = ChatRepository(context, prefs)
                            val sum = chat.generateUtilityText(
                                prompt = "Summarize this webpage clearly in 4 short bullets:\nTitle: $title\n\nContent:\n${bodyText.take(6_000)}",
                                systemHint = "Respond concisely in ${prefs.speechLanguage.label}. Ignore boilerplate navigation text.",
                            ).getOrElse { bodyText.take(600) }
                            ToolResult(true, "$title\n\n$sum")
                        },
                        onFailure = { err ->
                            ToolResult(false, err.message ?: "Could not summarize that URL.")
                        },
                    )
                }
                "device_status" -> ToolResult(true, readDeviceStatusSummary(context))
                "clipboard_read" -> {
                    val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
                    val clip = runCatching { cm?.primaryClip }.getOrNull()
                    if (clip == null || clip.itemCount == 0) {
                        ToolResult(false, "Clipboard abhi khaali hai (ya Android background clip block kar raha hai).")
                    } else {
                        val txt = clip.getItemAt(0)?.coerceToText(context)?.toString()?.trim().orEmpty()
                        if (txt.isEmpty()) {
                            ToolResult(false, "Clipboard me readable text nahi mila.")
                        } else if (query.contains("summar", ignoreCase = true) || query.contains("saar", ignoreCase = true)) {
                            val prefs = AnshPreferences(context)
                            val sum = ChatRepository(context, prefs).generateUtilityText(
                                prompt = "Summarize this clipboard text in 2 concise bullets:\n${txt.take(2500)}",
                                systemHint = "Be clear and brief.",
                            ).getOrElse { txt.take(400) }
                            ToolResult(true, sum)
                        } else {
                            ToolResult(true, "Clipboard:\n${txt.take(800)}")
                        }
                    }
                }
                "open_camera" -> {
                    AnshVoiceHub.emitNavigate("camera")
                    ToolResult(true, "Camera Vision khol diya.")
                }
                "volume_set" -> {
                    val pct = value.coerceIn(0, 100)
                    val am = context.getSystemService(Context.AUDIO_SERVICE) as? AudioManager
                        ?: return@withTimeoutOrNull ToolResult(false, "Audio service unavailable.")
                    val maxVol = am.getStreamMaxVolume(AudioManager.STREAM_MUSIC).coerceAtLeast(1)
                    val targetIdx = ((pct / 100f) * maxVol).toInt().coerceIn(0, maxVol)
                    val ok = runCatching {
                        am.setStreamVolume(AudioManager.STREAM_MUSIC, targetIdx, AudioManager.FLAG_SHOW_UI)
                        true
                    }.getOrDefault(false)
                    ToolResult(ok, if (ok) "Media volume ~$pct% set kar diya ($targetIdx/$maxVol)." else "Volume change nahi hua.")
                }
                "brightness_auto" -> {
                    if (!Settings.System.canWrite(context)) {
                        startSafe(context, Intent(Settings.ACTION_DISPLAY_SETTINGS))
                        ToolResult(false, "Auto-brightness ke liye Modify System Settings allow karo. Display settings khol diya.")
                    } else {
                        val ok = runCatching {
                            Settings.System.putInt(
                                context.contentResolver,
                                Settings.System.SCREEN_BRIGHTNESS_MODE,
                                Settings.System.SCREEN_BRIGHTNESS_MODE_AUTOMATIC,
                            )
                            true
                        }.getOrDefault(false)
                        ToolResult(ok, if (ok) "Adaptive auto-brightness ON kar diya." else "Auto-brightness change nahi hua.")
                    }
                }
                "daily_briefing" -> {
                    val prefs = AnshPreferences(context)
                    val sched = ScheduleRepository(context)
                    val res = DailyBriefingBuilder.collect(
                        context = context,
                        userName = prefs.userName,
                        tasks = prefs.loadTasks(),
                        reminders = sched.loadReminders(),
                        routines = sched.loadRoutines(),
                        memories = prefs.loadMemories(),
                        includeNotifications = prefs.includeNotificationsInBriefing,
                        hasNotificationAccess = AnshNativeFacade.isNotificationAccessEnabled(context),
                        weatherCity = prefs.weatherCity,
                    )
                    val aiText = ChatRepository(context, prefs).generateUtilityText(
                        prompt = "${res.promptBlock}\nGive a crisp 3-5 line spoken-friendly briefing.",
                        systemHint = "Respond warmly in ${prefs.speechLanguage.label}.",
                    ).getOrElse { res.text }
                    ToolResult(true, aiText)
                }
                "whatsapp_message" -> {
                    val parts = query.split("||", limit = 2)
                    val recipient = parts.getOrNull(0)?.trim().orEmpty()
                    val msgText = parts.getOrNull(1)?.trim().orEmpty()
                    val raw = AnshNativeFacade.sendWhatsAppQuickJson(activity, context, recipient, msgText)
                    val obj = runCatching { JSONObject(raw) }.getOrNull()
                    ToolResult(
                        ok = obj?.optBoolean("ok", false) ?: false,
                        summary = obj?.optString("summary")?.takeIf { it.isNotBlank() } ?: "WhatsApp action finished.",
                    )
                }
                "pc_status" -> {
                    val st = PcCompanionClient.fetchStatus(context)
                    if (!st.online) {
                        ToolResult(false, st.error ?: "PC offline hai. Windows par start-pc-companion.bat chalao.")
                    } else {
                        val bat = if (st.batteryPct >= 0) " · Battery ${st.batteryPct}%${if (st.charging) " (charging)" else ""}" else ""
                        val win = if (st.activeWindow.isNotBlank()) "\nActive window: ${st.activeWindow}" else ""
                        ToolResult(
                            true,
                            "${st.host} ONLINE (${st.os}) · RAM ${st.ramFreeGb}/${st.ramTotalGb} GB free$bat$win",
                        )
                    }
                }
                "pc_open_app" -> {
                    val target = query.ifBlank { app }.trim().lowercase()
                    val r = PcCompanionClient.openApp(context, target)
                    ToolResult(r.ok, r.summary)
                }
                "pc_open_url" -> {
                    val target = query.ifBlank { app }.trim()
                    val r = PcCompanionClient.openUrl(context, target)
                    ToolResult(r.ok, r.summary)
                }
                "pc_volume" -> {
                    val act = query.trim().lowercase().ifBlank { if (value > 0) "set" else "up" }
                    val r = PcCompanionClient.volume(context, act, value)
                    ToolResult(r.ok, r.summary)
                }
                "pc_media" -> {
                    val r = PcCompanionClient.media(context, query.ifBlank { "play_pause" })
                    ToolResult(r.ok, r.summary)
                }
                "pc_key" -> {
                    val r = PcCompanionClient.pressKey(context, query.ifBlank { "enter" })
                    ToolResult(r.ok, r.summary)
                }
                "pc_type" -> {
                    val r = PcCompanionClient.typeText(context, query)
                    ToolResult(r.ok, r.summary)
                }
                "pc_power" -> {
                    val r = PcCompanionClient.power(context, query.ifBlank { "lock" })
                    ToolResult(r.ok, r.summary)
                }
                "pc_screenshot" -> {
                    val imgRes = PcCompanionClient.captureScreen(context)
                    imgRes.fold(
                        onSuccess = { jpeg ->
                            val bmp = BitmapFactory.decodeByteArray(jpeg, 0, jpeg.size)
                                ?: return@fold ToolResult(false, "PC screenshot decode failed.")
                            try {
                                val key = SecretKeyRepository(context).readForRequest("geminiKey")
                                val analysis = VisionAnalyzer.analyzeImage(
                                    bitmap = bmp,
                                    question = query.ifBlank { "Describe clearly in Hinglish what is currently open on this Windows PC screen." },
                                    geminiApiKey = key,
                                )
                                val reply = analysis.explanation.ifBlank { analysis.ocrText.ifBlank { "PC screen captured." } }
                                ToolResult(analysis.error == null || reply.isNotBlank(), reply)
                            } finally {
                                if (!bmp.isRecycled) bmp.recycle()
                            }
                        },
                        onFailure = { err ->
                            ToolResult(false, err.message ?: "PC screen capture failed.")
                        },
                    )
                }
                "raw_biometrics" -> ToolResult(false, "Android does not permit apps to read raw fingerprint data.")
                "silent_bg_camera" -> ToolResult(false, "ANSH requires explicit user activation for camera access.")
                "open_app" -> {
                    val target = query.ifBlank { app }.trim().lowercase()
                    if (target.isEmpty()) return@withTimeoutOrNull ToolResult(false, "Konsa app kholna hai?")
                    val apps = AnshNativeFacade.getInstalledLaunchableApps(context)
                    val candidates = buildList {
                        add(target)
                        appAliases[target]?.let { addAll(it) }
                    }
                    val match = apps.firstOrNull { (label, _) ->
                        candidates.any { cand -> label.equals(cand, ignoreCase = true) }
                    } ?: apps.firstOrNull { (label, pkg) ->
                        candidates.any { cand ->
                            label.contains(cand, ignoreCase = true) || pkg.contains(cand, ignoreCase = true)
                        }
                    }
                    if (match == null) {
                        ToolResult(false, "'$target' app phone me nahi mila.")
                    } else {
                        val launched = AnshNativeFacade.launchAppByPackage(context, match.second)
                        if (launched && AnshNativeFacade.isAccessibilityEnabled(context)) {
                            kotlinx.coroutines.delay(700L)
                            val labels = runCatching {
                                val obj = JSONObject(AnshNativeFacade.readAccessibleScreenSummary(20))
                                val arr = obj.optJSONArray("items")
                                buildList {
                                    if (arr != null) {
                                        for (i in 0 until arr.length()) {
                                            val lbl = arr.optJSONObject(i)?.optString("label").orEmpty().trim()
                                            if (lbl.isNotBlank()) add(lbl)
                                        }
                                    }
                                }.distinct().take(12)
                            }.getOrDefault(emptyList())
                            val extra = if (labels.isEmpty()) "" else " Screen buttons visible: ${labels.joinToString(", ")}"
                            ToolResult(true, "${match.first} khol diya.$extra")
                        } else {
                            ToolResult(launched, if (launched) "${match.first} khol diya." else "${match.first} open nahi hua.")
                        }
                    }
                }
                else -> {
                    if (activity == null) {
                        executeContextDeviceAction(context, toolId, value)
                            ?: ToolResult(false, "Is action ke liye ANSH open hona chahiye.")
                    } else {
                        val raw = AnshNativeFacade.executeDeviceAction(activity, toolId, value, query, app)
                        val json = runCatching { JSONObject(raw) }.getOrNull()
                        val ok = json?.optBoolean("ok", false) ?: false
                        val summary = json?.optString("summary")?.takeIf { it.isNotBlank() } ?: "Action finished."
                        ToolResult(ok, summary)
                    }
                }
            }
        }
        result ?: ToolResult(false, "Tool execution timed out.")
    }

    /** Context-only fallback so basic phone controls work from background voice / Home overlay. */
    private fun executeContextDeviceAction(context: Context, toolId: String, value: Int): ToolResult? {
        return when (toolId) {
        "flashlight_on", "flashlight_off" -> {
            val wantOn = toolId == "flashlight_on"
            val cm = context.getSystemService(Context.CAMERA_SERVICE) as? CameraManager
                ?: return ToolResult(false, "Camera service unavailable.")
            val id = runCatching {
                cm.cameraIdList.firstOrNull { cid ->
                    val chars = cm.getCameraCharacteristics(cid)
                    chars.get(CameraCharacteristics.FLASH_INFO_AVAILABLE) == true &&
                        chars.get(CameraCharacteristics.LENS_FACING) == CameraCharacteristics.LENS_FACING_BACK
                } ?: cm.cameraIdList.firstOrNull { cid ->
                    cm.getCameraCharacteristics(cid).get(CameraCharacteristics.FLASH_INFO_AVAILABLE) == true
                }
            }.getOrNull() ?: return ToolResult(false, "Is device me flashlight nahi mila.")
            val ok = runCatching { cm.setTorchMode(id, wantOn); true }.getOrDefault(false)
            ToolResult(ok, if (ok) "Flashlight ${if (wantOn) "ON" else "OFF"} kar diya." else "Flashlight toggle nahi hua.")
        }
        "volume_up", "volume_down", "mute", "unmute" -> {
            val am = context.getSystemService(Context.AUDIO_SERVICE) as? AudioManager
                ?: return ToolResult(false, "Audio service unavailable.")
            val dir = when (toolId) {
                "volume_up" -> AudioManager.ADJUST_RAISE
                "volume_down" -> AudioManager.ADJUST_LOWER
                "mute" -> AudioManager.ADJUST_MUTE
                else -> AudioManager.ADJUST_UNMUTE
            }
            val steps = if (toolId == "volume_up" || toolId == "volume_down") value.coerceIn(1, 5) else 1
            val ok = runCatching {
                repeat(steps) { am.adjustStreamVolume(AudioManager.STREAM_MUSIC, dir, AudioManager.FLAG_SHOW_UI) }
                true
            }.getOrDefault(false)
            ToolResult(ok, if (ok) "Volume updated." else "Volume update nahi hua.")
        }
        "media_play", "media_pause", "media_play_pause", "media_next", "media_previous" -> {
            val am = context.getSystemService(Context.AUDIO_SERVICE) as? AudioManager
                ?: return ToolResult(false, "Audio service unavailable.")
            val key = when (toolId) {
                "media_play" -> KeyEvent.KEYCODE_MEDIA_PLAY
                "media_pause" -> KeyEvent.KEYCODE_MEDIA_PAUSE
                "media_next" -> KeyEvent.KEYCODE_MEDIA_NEXT
                "media_previous" -> KeyEvent.KEYCODE_MEDIA_PREVIOUS
                else -> KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE
            }
            val ok = runCatching {
                am.dispatchMediaKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, key))
                am.dispatchMediaKeyEvent(KeyEvent(KeyEvent.ACTION_UP, key))
                true
            }.getOrDefault(false)
            ToolResult(ok, if (ok) "Media control sent." else "Media control fail hua.")
        }
        "ringer_normal", "ringer_vibrate", "ringer_silent" -> {
            val am = context.getSystemService(Context.AUDIO_SERVICE) as? AudioManager
                ?: return ToolResult(false, "Audio service unavailable.")
            val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager
            if (toolId == "ringer_silent" && nm?.isNotificationPolicyAccessGranted != true) {
                startSafe(context, Intent(Settings.ACTION_NOTIFICATION_POLICY_ACCESS_SETTINGS))
                return ToolResult(false, "Silent mode ke liye Do Not Disturb access allow karo.")
            }
            val mode = when (toolId) {
                "ringer_vibrate" -> AudioManager.RINGER_MODE_VIBRATE
                "ringer_silent" -> AudioManager.RINGER_MODE_SILENT
                else -> AudioManager.RINGER_MODE_NORMAL
            }
            val ok = runCatching { am.ringerMode = mode; true }.getOrDefault(false)
            ToolResult(ok, if (ok) "Ringer mode updated." else "Ringer mode change nahi hua.")
        }
        "dnd_on", "dnd_off" -> {
            val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager
                ?: return ToolResult(false, "Notification service unavailable.")
            if (!nm.isNotificationPolicyAccessGranted) {
                startSafe(context, Intent(Settings.ACTION_NOTIFICATION_POLICY_ACCESS_SETTINGS))
                return ToolResult(false, "DND ke liye Notification Policy access allow karo.")
            }
            val filter = if (toolId == "dnd_on") NotificationManager.INTERRUPTION_FILTER_PRIORITY else NotificationManager.INTERRUPTION_FILTER_ALL
            val ok = runCatching { nm.setInterruptionFilter(filter); true }.getOrDefault(false)
            ToolResult(ok, if (ok) "Do Not Disturb ${if (toolId == "dnd_on") "ON" else "OFF"} kar diya." else "DND change nahi hua.")
        }
        "brightness" -> {
            if (!Settings.System.canWrite(context)) {
                startSafe(context, Intent(Settings.ACTION_DISPLAY_SETTINGS))
                return ToolResult(false, "Brightness ke liye Modify System Settings allow karo.")
            }
            val pct = value.coerceIn(5, 100)
            val raw = ((pct / 100f) * 255f).toInt().coerceIn(12, 255)
            val ok = runCatching {
                Settings.System.putInt(context.contentResolver, Settings.System.SCREEN_BRIGHTNESS_MODE, Settings.System.SCREEN_BRIGHTNESS_MODE_MANUAL)
                Settings.System.putInt(context.contentResolver, Settings.System.SCREEN_BRIGHTNESS, raw)
                true
            }.getOrDefault(false)
            ToolResult(ok, if (ok) "Brightness $pct% set kar diya." else "Brightness change nahi hua.")
        }
        else -> null
        }
    }

    private fun readDeviceStatusSummary(context: Context): String {
        val bIntent = context.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
        val level = bIntent?.getIntExtra(BatteryManager.EXTRA_LEVEL, -1) ?: -1
        val scale = (bIntent?.getIntExtra(BatteryManager.EXTRA_SCALE, 100) ?: 100).coerceAtLeast(1)
        val status = bIntent?.getIntExtra(BatteryManager.EXTRA_STATUS, -1) ?: -1
        val charging = status == BatteryManager.BATTERY_STATUS_CHARGING || status == BatteryManager.BATTERY_STATUS_FULL
        val pct = if (level >= 0) (level * 100) / scale else -1

        val stat = runCatching { StatFs(Environment.getDataDirectory().path) }.getOrNull()
        val freeGb = if (stat != null) stat.availableBytes / (1024.0 * 1024.0 * 1024.0) else 0.0
        val totalGb = if (stat != null) stat.totalBytes / (1024.0 * 1024.0 * 1024.0) else 0.0

        val am = context.getSystemService(Context.ACTIVITY_SERVICE) as? ActivityManager
        val mi = ActivityManager.MemoryInfo()
        am?.getMemoryInfo(mi)
        val freeRamGb = mi.availMem / (1024.0 * 1024.0 * 1024.0)
        val totalRamGb = mi.totalMem / (1024.0 * 1024.0 * 1024.0)

        val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
        val caps = cm?.activeNetwork?.let { cm.getNetworkCapabilities(it) }
        val net = when {
            caps == null -> "Offline"
            caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) -> "Wi-Fi"
            caps.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) -> "Mobile data"
            caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET) -> "Ethernet"
            else -> "Connected"
        }

        return buildString {
            appendLine("Battery: ${if (pct >= 0) "$pct%" else "Unknown"}${if (charging) " (charging)" else ""}")
            appendLine(String.format(Locale.US, "Storage: %.1f GB free / %.1f GB total", freeGb, totalGb))
            appendLine(String.format(Locale.US, "RAM: %.1f GB free / %.1f GB total", freeRamGb, totalRamGb))
            append("Network: $net")
        }
    }

    private fun startSafe(context: Context, intent: Intent): Boolean = runCatching {
        context.startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        true
    }.getOrDefault(false)
}
