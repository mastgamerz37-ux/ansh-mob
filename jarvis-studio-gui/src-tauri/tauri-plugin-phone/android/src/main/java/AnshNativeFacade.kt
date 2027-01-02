package com.jarvis.phone

import android.app.Activity
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.Settings
import org.json.JSONObject

/**
 * Public facade allowing the native Jetpack Compose UI (`com.ansh.ai`) inside `:app`
 * to reuse existing `internal` services and Android Keystore storage inside
 * `:tauri-plugin-phone` without duplicating implementations or weakening security.
 */
object AnshNativeFacade {

    @Volatile private var cachedAppContext: Context? = null

    /** Registers lifecycle observers for overlay dedupe and in-app updates. */
    fun initializeActivity(activity: Activity) {
        cachedAppContext = activity.applicationContext
        AppFront.initialize(activity)
        AppUpdates.initialize(activity)
    }

    /** Returns true when a secret is stored in Android Keystore without exposing it. */
    fun isSecretConfigured(context: Context, name: String): Boolean =
        runCatching { !SecureSecretStore(context).get(name).isNullOrBlank() }.getOrDefault(false)

    /** Persists a secret encrypted by Android Keystore AES-256-GCM. Never logs value. */
    fun saveSecret(context: Context, name: String, value: String): Boolean =
        runCatching {
            val trimmed = value.trim()
            if (trimmed.isEmpty()) return false
            SecureSecretStore(context).set(name, trimmed)
            true
        }.getOrDefault(false)

    /** Removes a stored secret from Android Keystore. */
    fun deleteSecret(context: Context, name: String): Boolean =
        runCatching {
            SecureSecretStore(context).delete(name)
            true
        }.getOrDefault(false)

    /** Reads a secret strictly in-memory for outgoing HTTPS AI calls. Never log/persist. */
    fun readSecretForRequest(context: Context, name: String): String? =
        runCatching { SecureSecretStore(context).get(name) }.getOrNull()?.takeIf { it.isNotBlank() }

    /** Returns all supported provider credential names allowed by SecureSecretStore. */
    fun supportedSecretNames(): Set<String> = SecureSecretStore.ALLOWED_NAMES

    /** True ONLY when JarvisAccessibilityService is genuinely bound & alive in memory. */
    fun isAccessibilityEnabled(context: Context): Boolean = JarvisAccessibilityService.instance != null

    /**
     * Exact Accessibility health diagnostics:
     * - `ACTIVE`: bound & receiving events right now
     * - `STUCK_ENABLED`: toggled ON in Android Settings, but system killed/unbound it ("Not working" state!)
     * - `OFF`: not enabled in Android Settings
     */
    fun getAccessibilityHealthJson(context: Context): String {
        cachedAppContext = context.applicationContext
        val bound = JarvisAccessibilityService.instance != null
        val cn = ComponentName(context, JarvisAccessibilityService::class.java)
        val full = cn.flattenToString()
        val short = cn.flattenToShortString()
        val globalEnabled = runCatching {
            Settings.Secure.getInt(context.contentResolver, Settings.Secure.ACCESSIBILITY_ENABLED, 0) == 1
        }.getOrDefault(false)
        val listRaw = runCatching {
            Settings.Secure.getString(context.contentResolver, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES)
        }.getOrNull().orEmpty()
        val listed = listRaw.split(':').any {
            it.equals(full, ignoreCase = true) || it.equals(short, ignoreCase = true)
        }
        val state = when {
            bound -> "ACTIVE"
            listed -> "STUCK_ENABLED"
            else -> "OFF"
        }
        val summary = when (state) {
            "ACTIVE" -> {
                val upSec = ((android.os.SystemClock.elapsedRealtime() - JarvisAccessibilityService.connectedAtMs) / 1000L).coerceAtLeast(0L)
                "Active & working (${upSec}s uptime, ${JarvisAccessibilityService.eventsSeen.get()} events)."
            }
            "STUCK_ENABLED" -> {
                val reason = JarvisAccessibilityService.lastDisconnectReason.ifBlank { "Android ne service bind nahi ki (app update/battery saver)." }
                "Settings me ON hai, par Android ne service rok rakhi hai! $reason Toggle OFF → ON karo + Battery Unrestricted rakho."
            }
            else -> "Off hai. Settings → Accessibility → ANSH on karo (Android 13–16: pehle App Info → ⋮ → Allow restricted settings)."
        }
        return JSONObject()
            .put("state", state)
            .put("bound", bound)
            .put("settingsListed", listed)
            .put("globalEnabled", globalEnabled)
            .put("summary", summary)
            .toString()
    }

    private fun a11yUnavailableMessage(context: Context? = cachedAppContext): String {
        val ctx = context ?: return "Enable Accessibility service first (or toggle OFF → ON if stuck)."
        val health = runCatching { JSONObject(getAccessibilityHealthJson(ctx)) }.getOrNull()
        return health?.optString("summary")?.takeIf { it.isNotBlank() }
            ?: "Enable Accessibility service first."
    }

    /** True when notification listener access is granted to JarvisNotificationListener. */
    fun isNotificationAccessEnabled(context: Context): Boolean {
        val expected = ComponentName(context, JarvisNotificationListener::class.java).flattenToString()
        val enabled = Settings.Secure.getString(
            context.contentResolver,
            "enabled_notification_listeners",
        ) ?: return false
        return enabled.split(':').any { it.equals(expected, ignoreCase = true) }
    }

    /** True when SYSTEM_ALERT_WINDOW ("Display over other apps") is granted. */
    fun canDrawOverlays(context: Context): Boolean = Settings.canDrawOverlays(context)

    /** True when the foreground WakeWordService instance is alive. */
    fun isWakeWordRunning(): Boolean = WakeWordService.instance != null

    /** Requests WakeWordService to stop cleanly. */
    fun stopWakeWord(context: Context) {
        val intent = Intent(context, WakeWordService::class.java).apply {
            action = WakeWordService.ACTION_STOP
        }
        runCatching { context.startService(intent) }
        runCatching { context.stopService(Intent(context, WakeWordService::class.java)) }
    }

    /** Signals emergency STOP to any running accessibility gesture/operator loop. */
    fun triggerEmergencyStop() {
        JarvisAccessibilityService.stopTapSeq.incrementAndGet()
    }

    /** Opens Android Accessibility Settings. */
    fun openAccessibilitySettings(context: Context) {
        openSettingsIntent(context, Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
    }

    /** Opens Android "Display over other apps" settings for this package. */
    fun openOverlaySettings(context: Context) {
        val intent = Intent(
            Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
            Uri.parse("package:${context.packageName}"),
        )
        openSettingsIntent(context, intent)
    }

    /** Opens Android Notification Listener Settings. */
    fun openNotificationListenerSettings(context: Context) {
        openSettingsIntent(context, Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS))
    }

    /** Opens Android App Info Settings (for restricted settings / permissions). */
    fun openAppDetailsSettings(context: Context) {
        val intent = Intent(
            Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
            Uri.parse("package:${context.packageName}"),
        )
        openSettingsIntent(context, intent)
    }

    /** Updates the native cross-app Dynamic Island overlay state. */
    fun updateDynamicIsland(
        context: Context,
        visible: Boolean,
        active: Boolean,
        expanded: Boolean,
        status: String,
        title: String,
        body: String,
    ) {
        DynamicIslandOverlay.update(context, visible, active, expanded, status, title, body)
    }

    /** Reads the current AppUpdates JSON snapshot. */
    fun getUpdateStatusJson(context: Context, activity: Activity? = null): String =
        AppUpdates.command(context, activity, "status", JSONObject()).toString()

    /** Checks GitHub Releases for a newer signed APK update via AppUpdates. */
    fun checkForUpdatesJson(context: Context, activity: Activity? = null, force: Boolean = true): String =
        AppUpdates.command(context, activity, "check", JSONObject().put("force", force)).toString()

    /** Starts background DownloadManager download (Wi-Fi or mobile data) for the verified release. */
    fun downloadUpdateJson(context: Context, activity: Activity? = null, releaseId: String): String =
        AppUpdates.command(context, activity, "download", JSONObject().put("releaseId", releaseId)).toString()

    /** Cancels an active APK update download. */
    fun cancelUpdateJson(context: Context, activity: Activity? = null): String =
        AppUpdates.command(context, activity, "cancel", JSONObject()).toString()

    /** Opens the install flow for a downloaded, signature-verified update. */
    fun installUpdateJson(context: Context, activity: Activity, releaseId: String): String =
        AppUpdates.command(context, activity, "install", JSONObject().put("releaseId", releaseId)).toString()

    /** Reads persisted timed routines JSON from RoutineAlarms preferences. */
    fun getRoutineAlarmsJson(context: Context): String =
        context.getSharedPreferences("jarvis_routine_alarms", Context.MODE_PRIVATE)
            .getString("routines", "[]") ?: "[]"

    /** Replaces and re-arms real Android exact alarms via [RoutineAlarms]. */
    fun syncRoutineAlarmsJson(context: Context, routinesJson: String): String {
        val synced = RoutineAlarms.sync(context.applicationContext, routinesJson)
        return JSONObject()
            .put("count", synced.count)
            .put("nextAt", synced.nextAt)
            .put("exact", synced.exact)
            .put("notifications", synced.notifications)
            .toString()
    }

    /** Discovers Google Cast / Android TV devices on local Wi-Fi via mDNS (blocking: call off main thread). */
    fun scanCastDevicesJson(context: Context, timeoutMs: Long = 4_000L): String {
        val scan = CastDiscovery(context.applicationContext).scan(timeoutMs)
        val arr = org.json.JSONArray()
        scan.devices.forEach { d ->
            arr.put(
                JSONObject()
                    .put("id", d.id)
                    .put("name", d.name)
                    .put("model", d.model)
                    .put("host", d.host)
                    .put("port", d.port),
            )
        }
        return JSONObject()
            .put("devices", arr)
            .put("error", scan.error)
            .toString()
    }

    /**
     * Executes a strictly allowlisted Android TV remote action over network ADB (port 5555).
     * Never accepts arbitrary raw shell strings. Blocking: call off main thread.
     */
    fun executeTvRemoteAction(context: Context, host: String, action: String): String {
        val command = when (action) {
            "home" -> "input keyevent 3"
            "back" -> "input keyevent 4"
            "dp_up" -> "input keyevent 19"
            "dp_down" -> "input keyevent 20"
            "dp_left" -> "input keyevent 21"
            "dp_right" -> "input keyevent 22"
            "dp_center" -> "input keyevent 23"
            "vol_up" -> "input keyevent 24"
            "vol_down" -> "input keyevent 25"
            "power" -> "input keyevent 26"
            "play_pause" -> "input keyevent 85"
            "mute" -> "input keyevent 164"
            else -> return JSONObject()
                .put("ok", false)
                .put("summary", "Unsupported TV remote action: $action")
                .toString()
        }
        val reply = TvAdb(context.applicationContext).shell(host.trim(), command)
        val msg = if (reply.ok && reply.exitCode == 0) {
            "Sent ${action.replace('_', ' ')} to TV."
        } else {
            reply.summary.ifBlank { "TV command returned exit code ${reply.exitCode}." }
        }
        return JSONObject()
            .put("ok", reply.ok && reply.exitCode == 0)
            .put("summary", msg)
            .toString()
    }

    /** Sends a Wake-on-LAN UDP magic packet to wake a PC or TV on the same LAN. */
    fun sendWakeOnLan(mac: String, nearIp: String = ""): String {
        val (ok, summary) = WakeOnLan.send(mac, nearIp)
        return JSONObject()
            .put("ok", ok)
            .put("summary", summary)
            .toString()
    }

    /** Reads persisted waiting reminders JSON via ReminderAlarms. */
    fun getReminderAlarmsJson(context: Context): String =
        ReminderAlarms.toJson(ReminderAlarms.list(context))

    /**
     * Executes a verified device action via existing [DirectActions] (torch, DND, ringer,
     * media, volume, mic mute, brightness, auto_rotate, lock_screen, navigate, play).
     * Never executes shell commands; reply reflects post-action Android state.
     */
    fun executeDeviceAction(
        activity: Activity,
        action: String,
        value: Int = 0,
        query: String = "",
        app: String = "",
        mode: String = "",
    ): String {
        val args = DeviceActionArgs().apply {
            this.action = action
            this.value = value
            this.query = query
            this.app = app
            this.mode = mode
        }
        return DirectActions.device(activity, args).toString()
    }

    /**
     * User-requested accessible UI summary of the active window (excludes password fields
     * and never collects credentials or silently monitors background apps).
     */
    fun readAccessibleScreenSummary(maxNodes: Int = 40): String {
        val svc = JarvisAccessibilityService.instance
            ?: return JSONObject().put("ok", false).put("summary", a11yUnavailableMessage()).toString()
        val snap = svc.snapshot()
        val items = org.json.JSONArray()
        snap.nodes
            .filter { !it.password && (it.text.isNotBlank() || it.description.isNotBlank()) }
            .take(maxNodes.coerceIn(1, 80))
            .forEach { n ->
                items.put(
                    JSONObject()
                        .put("label", n.text.ifBlank { n.description }.take(120))
                        .put("role", n.role)
                        .put("clickable", n.clickable)
                        .put("scrollable", n.scrollable),
                )
            }
        return JSONObject()
            .put("ok", true)
            .put("app", snap.app)
            .put("nodeCount", snap.nodes.size)
            .put("items", items)
            .toString()
    }

    /** Registers a callback invoked when the user taps Stop/Dismiss on the Dynamic Island overlay. */
    fun setDynamicIslandStopHandler(handler: (() -> Unit)?) {
        DynamicIslandOverlay.onStopRequested = handler
    }

    /** True when ANSH holds Android's Default Digital Assistant role (API 29+). */
    fun isDefaultAssistantRoleHeld(context: Context): Boolean {
        if (android.os.Build.VERSION.SDK_INT < android.os.Build.VERSION_CODES.Q) return true
        return runCatching {
            context.getSystemService(android.app.role.RoleManager::class.java)
                ?.isRoleHeld(android.app.role.RoleManager.ROLE_ASSISTANT) == true
        }.getOrDefault(false)
    }

    /** Process-local token so ANSH internal UI / TalkTile can safely open AnshAssistActivity. */
    fun markInternalAssistLaunch() {
        AssistInbox.markInternalTileLaunch()
    }

    /** Consumes the one-shot internal launch token if fresh. */
    fun consumeInternalAssistLaunch(): Boolean = AssistInbox.consumeInternalTileLaunch()

    /** Returns live MediaSession playback details via DirectActions (requires Notification Access). */
    fun getNowPlayingJson(context: Context): String =
        DirectActions.mediaNow(context.applicationContext).toString()

    /** Resolves a contact name/number for messaging or calling preview (never sends or dials). */
    fun resolveContactJson(activity: Activity, to: String, app: String): String {
        val args = CommActionArgs().apply {
            this.action = "resolve"
            this.to = to
            this.app = app
        }
        return DirectActions.comm(activity, args).toString()
    }

    /** Sends a user-approved SMS/WhatsApp message or places an approved call via DirectActions. */
    fun sendApprovedCommJson(
        activity: Activity,
        action: String,
        name: String,
        number: String,
        route: String,
        app: String,
        text: String,
        video: Boolean = false,
    ): String {
        val args = CommActionArgs().apply {
            this.action = action
            this.name = name
            this.number = number
            this.route = route
            this.app = app
            this.text = text
            this.video = video
        }
        return DirectActions.comm(activity, args).toString()
    }

    /** Sends an explicit user-approved RemoteInput reply to a specific notification key. */
    fun replyToNotificationByKeyJson(key: String, text: String): String {
        val svc = JarvisNotificationListener.instance
            ?: return JSONObject().put("ok", false).put("summary", "Notification access is off.").toString()
        val ok = svc.replyByKey(key, text)
        return JSONObject()
            .put("ok", ok)
            .put("summary", if (ok) "Reply sent." else "Could not confirm reply on that notification.")
            .toString()
    }

    /** Presses a safe undoable notification button (`mark_read`, `archive`, `mute`). */
    fun actOnNotificationJson(key: String, action: String): String {
        val svc = JarvisNotificationListener.instance
            ?: return JSONObject().put("ok", false).put("summary", "Notification access is off.").toString()
        val act = NoticeAct.of(action)
            ?: return JSONObject().put("ok", false).put("summary", "Unsupported action: $action").toString()
        return when (svc.press(key, act)) {
            true -> JSONObject().put("ok", true).put("summary", "${act.done}.").toString()
            false -> JSONObject().put("ok", false).put("summary", "App did not respond to ${act.button}.").toString()
            null -> JSONObject().put("ok", false).put("summary", "No ${act.button} button on that notification.").toString()
        }
    }

    /** Reads active notifications from JarvisNotificationListener (empty list if access off). */
    fun getActiveNotificationsJson(): String {
        val svc = JarvisNotificationListener.instance ?: return "[]"
        val arr = org.json.JSONArray()
        svc.items().take(30).forEach { item ->
            arr.put(
                JSONObject()
                    .put("key", item.key)
                    .put("pkg", item.pkg)
                    .put("app", item.app)
                    .put("title", item.title)
                    .put("text", item.text.take(280))
                    .put("postTime", item.postTime)
                    .put("canReply", svc.canReply(item.key)),
            )
        }
        return arr.toString()
    }

    /** Returns structured clickable, editable & scrollable screen controls (password fields excluded). */
    fun getAccessibleControlsJson(maxNodes: Int = 60): String {
        val svc = JarvisAccessibilityService.instance
            ?: return JSONObject().put("ok", false).put("summary", a11yUnavailableMessage()).toString()
        val snap = svc.snapshot()
        val items = org.json.JSONArray()
        snap.nodes
            .filter { !it.password && (it.clickable || it.editable || it.scrollable || it.text.isNotBlank() || it.description.isNotBlank()) }
            .take(maxNodes.coerceIn(1, 120))
            .forEach { n ->
                val label = n.text.ifBlank { n.description }.take(100)
                if (label.isNotBlank() || n.editable) {
                    items.put(
                        JSONObject()
                            .put("index", n.index)
                            .put("label", label.ifBlank { n.role })
                            .put("role", n.role)
                            .put("clickable", n.clickable)
                            .put("editable", n.editable)
                            .put("scrollable", n.scrollable),
                    )
                }
            }
        return JSONObject()
            .put("ok", true)
            .put("app", snap.app)
            .put("items", items)
            .toString()
    }

    private val buttonSynonyms = mapOf(
        "like" to listOf("like", "thumbs up", "like this video", "like video"),
        "dislike" to listOf("dislike", "thumbs down"),
        "comment" to listOf("comment", "comments", "add a comment", "view comments"),
        "share" to listOf("share", "send", "share video"),
        "subscribe" to listOf("subscribe", "follow"),
        "play" to listOf("play", "play video", "resume", "watch"),
        "pause" to listOf("pause", "pause video"),
        "skip" to listOf("skip", "skip ad", "skip ads", "next"),
        "close" to listOf("close", "dismiss", "not now", "no thanks", "cancel"),
        "search" to listOf("search", "search youtube", "find"),
        "send" to listOf("send", "post", "reply"),
    )

    private val ytIgnoreLabels = setOf(
        "home", "shorts", "subscriptions", "you", "library", "search", "search youtube",
        "cast", "notifications", "filters", "voice search", "more options", "account",
        "create", "explore", "back", "navigate up", "close", "clear", "settings",
        "trending", "all", "music", "live", "gaming", "news", "watched", "new to you",
        "recently uploaded", "videos", "playlists", "channels", "unwatched", "mixes",
    )

    /** Taps ANY visible on-screen button/element matching [query] with synonym matching,
     *  stale-snapshot retry, and YouTube first-video support. */
    fun tapScreenElementByQuery(query: String, timeoutMs: Long = 5_000L): String {
        val svc = JarvisAccessibilityService.instance
            ?: return JSONObject().put("ok", false).put("summary", a11yUnavailableMessage()).toString()
        val rawNeedle = query.trim().lowercase()
            .replace(Regex("\\b(button|icon|option|pe|par|ko)\\b"), " ")
            .replace(Regex("\\s+"), " ")
            .trim()
        if (rawNeedle.isEmpty()) {
            return JSONObject().put("ok", false).put("summary", "Tell me which button to tap.").toString()
        }
        if (rawNeedle.contains("first video") || rawNeedle.contains("pehla video") || rawNeedle == "first song") {
            return tapFirstYouTubeVideo("", timeoutMs.coerceAtLeast(3_000L))
        }

        val terms = buildList {
            add(rawNeedle)
            buttonSynonyms[rawNeedle]?.let { addAll(it) }
            val firstWord = rawNeedle.substringBefore(' ')
            buttonSynonyms[firstWord]?.let { addAll(it) }
        }.distinct()

        val maxAttempts = 2
        repeat(maxAttempts) { attempt ->
            val snap = svc.snapshotPreferOtherApp()
            // If user asks plain "play" while inside YouTube search results with no Play button, play first video.
            val best = snap.nodes
                .filter { !it.password && it.enabled && it.bounds.width() > 0 && it.bounds.height() > 0 }
                .mapNotNull { n ->
                    val t = n.text.lowercase().trim()
                    val d = n.description.lowercase().trim()
                    val id = n.id.substringAfterLast('/').lowercase()
                    var bestScore = 0
                    for (term in terms) {
                        val s = when {
                            t == term || d == term -> 110
                            t.startsWith(term) || d.startsWith(term) -> 92
                            t.contains(term) || d.contains(term) -> 76
                            id.contains(term.replace(" ", "_")) || id.contains(term.replace(" ", "")) -> 60
                            else -> 0
                        }
                        if (s > bestScore) bestScore = s
                    }
                    if (bestScore == 0) return@mapNotNull null
                    val bonus = (if (n.clickable) 14 else 0) +
                        (if (n.role.contains("button", ignoreCase = true)) 8 else 0) +
                        (if (snap.app != "com.ansh.ai") 5 else 0)
                    (bestScore + bonus) to n
                }
                .maxByOrNull { it.first }
                ?.second

            if (best == null) {
                if (rawNeedle in setOf("play", "chalao", "bajao") && snap.app == "com.google.android.youtube") {
                    return tapFirstYouTubeVideo("", 4_000L)
                }
                return JSONObject().put("ok", false).put("summary", "Button '$query' screen pe nahi mila. Screen read karke exact naam batao.").toString()
            }

            val label = best.text.ifBlank { best.description }.ifBlank { query }.take(40)
            val latch = java.util.concurrent.CountDownLatch(1)
            var ok = false
            var code = ""
            var summary = "Tapped $label."
            svc.tapFast(
                JarvisAccessibilityService.TargetReceipt(
                    index = best.index,
                    generation = snap.generation,
                    selector = best.selector,
                    expectedApp = snap.app,
                    windowId = best.windowId,
                ),
            ) { receipt ->
                ok = receipt.ok
                code = receipt.code
                summary = if (receipt.ok) "Tapped $label." else receipt.summary
                latch.countDown()
            }
            latch.await(timeoutMs.coerceIn(1_200L, 4_000L), java.util.concurrent.TimeUnit.MILLISECONDS)
            if (ok || code != "stale_observation" || attempt == maxAttempts - 1) {
                return JSONObject().put("ok", ok).put("summary", summary).toString()
            }
            Thread.sleep(100L)
        }
        return JSONObject().put("ok", false).put("summary", "Tap did not complete — try again.").toString()
    }

    /** Waits for YouTube search results and taps the first/best matching real video card to start playback. */
    fun tapFirstYouTubeVideo(queryHint: String, timeoutMs: Long = 6_000L): String {
        val svc = JarvisAccessibilityService.instance
            ?: return JSONObject().put("ok", false).put("summary", a11yUnavailableMessage()).toString()
        val words = queryHint.lowercase()
            .split(Regex("[^a-z0-9]+"))
            .filter { it.length >= 2 && it !in setOf("song", "video", "official", "full", "on", "youtube", "play", "search", "ka", "ki", "ke") }
            .distinct()
        val deadline = android.os.SystemClock.elapsedRealtime() + timeoutMs.coerceIn(2_000L, 9_000L)
        val screenH = svc.resources.displayMetrics.heightPixels

        while (android.os.SystemClock.elapsedRealtime() < deadline) {
            val snap = svc.snapshotPreferOtherApp()
            if (snap.app == "com.google.android.youtube") {
                val candidate = snap.nodes
                    .filter { n ->
                        !n.password && n.enabled && n.bounds.width() > 220 && n.bounds.height() > 70 &&
                            n.bounds.top > (screenH * 0.11f).toInt() &&
                            n.bounds.bottom < (screenH * 0.92f).toInt()
                    }
                    .mapNotNull { n ->
                        val raw = (n.text.ifBlank { n.description }).trim()
                        val lower = raw.lowercase()
                        if (raw.length < 6) return@mapNotNull null
                        if (lower in ytIgnoreLabels) return@mapNotNull null
                        if (lower.contains("sponsored") || lower.startsWith("ad ·") || lower.contains("skip ad")) return@mapNotNull null
                        var score = 0
                        // Strong video-result clues from YouTube Accessibility descriptions
                        if (Regex("\\b(minute|minutes|second|seconds|hour|hours|view|views|ago|go to channel)\\b").containsMatchIn(lower)) {
                            score += 55
                        }
                        if (n.clickable) score += 20
                        val matchedWords = words.count { w -> lower.contains(w) }
                        score += matchedWords * 25
                        // Prefer video cards higher on screen when scores tie
                        val heightBonus = ((screenH - n.bounds.top).coerceAtLeast(0) / 120).coerceAtMost(15)
                        if (score < 45 && raw.length < 22) return@mapNotNull null
                        (score + heightBonus) to n
                    }
                    .maxByOrNull { it.first }
                    ?.second

                if (candidate != null) {
                    val title = candidate.text.ifBlank { candidate.description }.replace('\n', ' ').take(60)
                    val latch = java.util.concurrent.CountDownLatch(1)
                    var ok = false
                    var code = ""
                    var summary = "Playing: $title"
                    svc.tapFast(
                        JarvisAccessibilityService.TargetReceipt(
                            index = candidate.index,
                            generation = snap.generation,
                            selector = candidate.selector,
                            expectedApp = snap.app,
                            windowId = candidate.windowId,
                        ),
                    ) { r ->
                        ok = r.ok
                        code = r.code
                        summary = if (r.ok) "Playing: $title" else r.summary
                        latch.countDown()
                    }
                    latch.await(2_500L, java.util.concurrent.TimeUnit.MILLISECONDS)
                    if (ok) return JSONObject().put("ok", true).put("summary", summary).toString()
                    if (code != "stale_observation") {
                        return JSONObject().put("ok", false).put("summary", summary).toString()
                    }
                }
            }
            Thread.sleep(160L)
        }
        return JSONObject().put("ok", false).put("summary", "YouTube search khol diya, par video auto-tap nahi ho paya.").toString()
    }

    /** Types [text] into the focused or first editable non-password field, optionally submitting Enter/Search. */
    fun typeIntoScreenField(text: String, submitEnter: Boolean = true, timeoutMs: Long = 3_000L): String {
        val svc = JarvisAccessibilityService.instance
            ?: return JSONObject().put("ok", false).put("summary", a11yUnavailableMessage()).toString()
        val snap = svc.snapshotPreferOtherApp()
        val field = snap.nodes.firstOrNull { !it.password && it.editable && it.focused && it.enabled }
            ?: snap.nodes.firstOrNull { !it.password && it.editable && it.enabled }
            ?: return JSONObject().put("ok", false).put("summary", "No editable search/text box is open on screen.").toString()

        val receipt = JarvisAccessibilityService.TargetReceipt(
            index = field.index,
            generation = snap.generation,
            selector = field.selector,
            expectedApp = snap.app,
            windowId = field.windowId,
        )
        val latch = java.util.concurrent.CountDownLatch(1)
        var ok = false
        var summary = "Typed text."
        svc.setTextFast(receipt, text) { r ->
            ok = r.ok
            summary = if (r.ok) "Typed '$text'." else r.summary
            latch.countDown()
        }
        latch.await(timeoutMs.coerceIn(1_000L, 4_000L), java.util.concurrent.TimeUnit.MILLISECONDS)
        if (ok && submitEnter && android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.R) {
            Thread.sleep(90L)
            val fresh = svc.snapshotPreferOtherApp()
            val freshField = fresh.nodes.firstOrNull { !it.password && it.editable && it.focused }
                ?: fresh.nodes.firstOrNull { !it.password && it.editable }
            if (freshField != null) {
                val enterLatch = java.util.concurrent.CountDownLatch(1)
                svc.imeEnterFast(
                    JarvisAccessibilityService.TargetReceipt(
                        index = freshField.index,
                        generation = fresh.generation,
                        selector = freshField.selector,
                        expectedApp = fresh.app,
                        windowId = freshField.windowId,
                    ),
                ) { enterLatch.countDown() }
                enterLatch.await(1_500L, java.util.concurrent.TimeUnit.MILLISECONDS)
                summary = "Searched '$text'."
            }
        }
        return JSONObject().put("ok", ok).put("summary", summary).toString()
    }

    /** Scrolls the active screen `"down"` or `"up"`. */
    fun scrollScreen(direction: String, timeoutMs: Long = 2_500L): String {
        val svc = JarvisAccessibilityService.instance
            ?: return JSONObject().put("ok", false).put("summary", a11yUnavailableMessage()).toString()
        val dir = if (direction.equals("up", ignoreCase = true)) "up" else "down"
        val latch = java.util.concurrent.CountDownLatch(1)
        var ok = false
        var summary = "Scrolled $dir."
        svc.scrollFast(dir) { r ->
            ok = r.ok
            summary = r.summary
            latch.countDown()
        }
        latch.await(timeoutMs.coerceIn(1_000L, 4_000L), java.util.concurrent.TimeUnit.MILLISECONDS)
        return JSONObject().put("ok", ok).put("summary", summary).toString()
    }

    /** Triggers system Back or Home navigation instantly via Accessibility global action. */
    fun navigateGlobal(action: String, timeoutMs: Long = 2_000L): String {
        val svc = JarvisAccessibilityService.instance
            ?: return JSONObject().put("ok", false).put("summary", a11yUnavailableMessage()).toString()
        val latch = java.util.concurrent.CountDownLatch(1)
        var ok = false
        var summary = ""
        val cb: (JarvisAccessibilityService.ActionReceipt) -> Unit = { r ->
            ok = r.ok
            summary = r.summary
            latch.countDown()
        }
        when (action.lowercase()) {
            "home" -> svc.goGlobalFast(android.accessibilityservice.AccessibilityService.GLOBAL_ACTION_HOME, "Home", cb)
            "quick_settings" -> svc.goGlobalFast(android.accessibilityservice.AccessibilityService.GLOBAL_ACTION_QUICK_SETTINGS, "Quick settings", cb)
            else -> svc.goGlobalFast(android.accessibilityservice.AccessibilityService.GLOBAL_ACTION_BACK, "Back", cb)
        }
        latch.await(timeoutMs.coerceIn(800L, 3_000L), java.util.concurrent.TimeUnit.MILLISECONDS)
        return JSONObject().put("ok", ok).put("summary", summary.ifBlank { "Done." }).toString()
    }

    /** Captures a live screenshot via Android 11+ Accessibility takeScreenshot (retries once on rate limit). */
    fun captureScreenForVisionBase64(timeoutMs: Long = 4_000L): String? {
        val svc = JarvisAccessibilityService.instance ?: return null
        if (android.os.Build.VERSION.SDK_INT < android.os.Build.VERSION_CODES.R) return null
        repeat(2) { attempt ->
            val latch = java.util.concurrent.CountDownLatch(1)
            var result: String? = null
            svc.captureScreenshotBase64 { b64 ->
                result = b64
                latch.countDown()
            }
            latch.await(timeoutMs.coerceIn(1_200L, 5_000L), java.util.concurrent.TimeUnit.MILLISECONDS)
            if (!result.isNullOrBlank()) return result
            if (attempt == 0) Thread.sleep(650L)
        }
        return null
    }

    /** Lists user-launchable installed apps (label to packageName) sorted alphabetically. */
    fun getInstalledLaunchableApps(context: Context): List<Pair<String, String>> {
        val pm = context.packageManager
        val intent = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
        return runCatching {
            pm.queryIntentActivities(intent, 0)
                .mapNotNull { ri ->
                    val pkg = ri.activityInfo?.packageName ?: return@mapNotNull null
                    val label = ri.loadLabel(pm).toString().trim()
                    if (label.isEmpty() || pkg == context.packageName) null else label to pkg
                }
                .distinctBy { it.second }
                .sortedBy { it.first.lowercase() }
        }.getOrDefault(emptyList())
    }

    /** Launches an installed app by package name using its launcher intent. */
    fun launchAppByPackage(context: Context, packageName: String): Boolean = runCatching {
        val intent = context.packageManager.getLaunchIntentForPackage(packageName) ?: return false
        intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        context.startActivity(intent)
        true
    }.getOrDefault(false)

    // ── Isolated Android Keystore store for ANSH Google OAuth 2.0 session tokens ──

    private fun authStore(context: Context): SecureSecretStore = SecureSecretStore(
        context = context.applicationContext,
        keyAlias = "ansh.auth.session.v1",
        preferencesName = "ansh_auth_session_ciphertexts_v1",
        allowedNames = AUTH_SECRET_NAMES,
        allowedPattern = null,
    )

    private val AUTH_SECRET_NAMES = setOf("accessToken", "refreshToken", "userProfileJson")

    fun saveAuthSession(
        context: Context,
        accessToken: String,
        refreshToken: String,
        userProfileJson: String,
    ): Boolean = runCatching {
        val store = authStore(context)
        store.set("accessToken", accessToken)
        store.set("refreshToken", refreshToken)
        store.set("userProfileJson", userProfileJson)
        true
    }.onFailure { err ->
        android.util.Log.w("AnshAuth", "Failed to save auth session: ${err.javaClass.simpleName}")
    }.getOrDefault(false)

    fun readAuthAccessToken(context: Context): String? =
        runCatching { authStore(context).get("accessToken") }.getOrNull()?.takeIf { it.isNotBlank() }

    fun readAuthRefreshToken(context: Context): String? =
        runCatching { authStore(context).get("refreshToken") }.getOrNull()?.takeIf { it.isNotBlank() }

    fun readAuthUserJson(context: Context): String? =
        runCatching { authStore(context).get("userProfileJson") }.getOrNull()?.takeIf { it.isNotBlank() }

    fun clearAuthSession(context: Context) {
        val store = authStore(context)
        AUTH_SECRET_NAMES.forEach { name -> runCatching { store.delete(name) } }
    }

    // ── Isolated Android Keystore store for paired Windows PC Companion bearer token ──

    private fun pcStore(context: Context): SecureSecretStore = SecureSecretStore(
        context = context.applicationContext,
        keyAlias = "ansh.pc.companion.v1",
        preferencesName = "ansh_pc_companion_ciphertexts_v1",
        allowedNames = setOf("token"),
        allowedPattern = null,
    )

    fun savePcCompanionToken(context: Context, token: String): Boolean = runCatching {
        pcStore(context).set("token", token.trim())
        true
    }.getOrDefault(false)

    fun readPcCompanionToken(context: Context): String? =
        runCatching { pcStore(context).get("token") }.getOrNull()?.takeIf { it.isNotBlank() }

    fun clearPcCompanionToken(context: Context) {
        runCatching { pcStore(context).delete("token") }
    }

    /**
     * WhatsApp quick helper callable from both foreground UI and background VoiceService:
     * 1. Replies inline via active WhatsApp notification `RemoteInput` when available (works minimized!).
     * 2. Else resolves contact via `ContactsContract` (when `READ_CONTACTS` granted) or accepts raw digits.
     * 3. Else uses `DirectActions.comm` when an Activity is attached (including WhatsApp's own search).
     */
    fun sendWhatsAppQuickJson(
        activity: Activity?,
        context: Context,
        recipient: String,
        message: String,
    ): String {
        val appCtx = context.applicationContext
        val to = recipient.trim()
        val text = message.trim()
        if (to.isEmpty()) return JSONObject().put("ok", false).put("summary", "Kisko WhatsApp message bhejna hai? Naam ya number batao.").toString()
        if (text.isEmpty()) return JSONObject().put("ok", false).put("summary", "Message text kya bhejna hai?").toString()

        // 1. Fast path: reply to active WhatsApp notification (works even in background!).
        val notifSvc = JarvisNotificationListener.instance
        if (notifSvc != null) {
            val match = notifSvc.items().firstOrNull { item ->
                (item.pkg == "com.whatsapp" || item.pkg == "com.whatsapp.w4b") &&
                    notifSvc.canReply(item.key) &&
                    (item.title.equals(to, ignoreCase = true) ||
                        item.title.contains(to, ignoreCase = true))
            }
            if (match != null && notifSvc.replyByKey(match.key, text)) {
                return JSONObject()
                    .put("ok", true)
                    .put("summary", "WhatsApp notification reply bhej diya: ${match.title} — \"$text\"")
                    .toString()
            }
        }

        // 2. If Activity is attached, delegate to DirectActions.comm (full contact lookup + WA search + a11y send).
        val rawDigitsHint = to.filter { it.isDigit() }
        if (activity != null && rawDigitsHint.length < 10) {
            val resolveRaw = resolveContactJson(activity, to, "whatsapp")
            val resolved = runCatching { JSONObject(resolveRaw) }.getOrNull()
            if (resolved != null && resolved.optBoolean("ok", false)) {
                return sendApprovedCommJson(
                    activity = activity,
                    action = "message",
                    name = resolved.optString("name", to),
                    number = resolved.optString("number"),
                    route = resolved.optString("route"),
                    app = "whatsapp",
                    text = text,
                )
            }
            if (resolved != null && resolved.optString("summary").isNotBlank()) {
                return resolved.toString()
            }
        }

        // 3. Background fallback when Activity is null: resolve phone digits directly via ContactsContract + click-to-chat.
        val pkg = listOf("com.whatsapp", "com.whatsapp.w4b").firstOrNull { p ->
            runCatching { appCtx.packageManager.getPackageInfo(p, 0); true }.getOrDefault(false)
        } ?: return JSONObject().put("ok", false).put("summary", "Phone me WhatsApp installed nahi mila.").toString()

        val digitsOnly = to.filter { it.isDigit() }
        var resolvedName = to
        var resolvedNumber = if (digitsOnly.length >= 10) (if (to.trim().startsWith("+")) "+$digitsOnly" else digitsOnly) else ""
        if (resolvedNumber.isBlank() &&
            androidx.core.content.ContextCompat.checkSelfPermission(appCtx, android.Manifest.permission.READ_CONTACTS)
            == android.content.pm.PackageManager.PERMISSION_GRANTED
        ) {
            runCatching {
                val uri = android.provider.ContactsContract.CommonDataKinds.Phone.CONTENT_URI
                val proj = arrayOf(
                    android.provider.ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME,
                    android.provider.ContactsContract.CommonDataKinds.Phone.NUMBER,
                )
                appCtx.contentResolver.query(uri, proj, null, null, null)?.use { c ->
                    while (c.moveToNext()) {
                        val name = c.getString(0).orEmpty()
                        val num = c.getString(1).orEmpty()
                        if (name.equals(to, ignoreCase = true) || name.contains(to, ignoreCase = true)) {
                            resolvedName = name
                            resolvedNumber = num
                            if (name.equals(to, ignoreCase = true)) break
                        }
                    }
                }
            }
        }
        if (resolvedNumber.isBlank()) {
            return JSONObject()
                .put("ok", false)
                .put("summary", "\"$to\" ka number nahi mila. Contacts permission allow karo ya ANSH kholke try karo.")
                .toString()
        }
        val cleanDigits = if (resolvedNumber.trim().startsWith("+")) {
            resolvedNumber.filter { it.isDigit() }
        } else {
            val d = resolvedNumber.filter { it.isDigit() }
            if (d.length == 10) {
                val tm = appCtx.getSystemService(android.telephony.TelephonyManager::class.java)
                val iso = listOf(tm?.networkCountryIso, tm?.simCountryIso, java.util.Locale.getDefault().country)
                    .firstOrNull { !it.isNullOrBlank() }?.uppercase(java.util.Locale.ROOT) ?: "IN"
                val e164 = android.telephony.PhoneNumberUtils.formatNumberToE164(resolvedNumber, iso)
                e164?.filter { it.isDigit() } ?: "91$d"
            } else d
        }
        val intent = Intent(
            Intent.ACTION_VIEW,
            android.net.Uri.parse("https://api.whatsapp.com/send?phone=$cleanDigits&text=${android.net.Uri.encode(text)}"),
        ).setPackage(pkg).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        val opened = runCatching { appCtx.startActivity(intent); true }.getOrDefault(false)
        if (!opened) {
            return JSONObject().put("ok", false).put("summary", "WhatsApp open nahi ho paaya.").toString()
        }
        val svc = JarvisAccessibilityService.instance
        if (svc != null && !svc.isDeviceLocked()) {
            val tapped = svc.clickInApp(pkg, "send", "Send", 6_000)
            if (tapped) {
                return JSONObject().put("ok", true).put("summary", "WhatsApp par $resolvedName ko message bhej diya: \"$text\"").toString()
            }
        }
        return JSONObject()
            .put("ok", true)
            .put("summary", "WhatsApp chat khol diya ($resolvedName) message typed hai — Send tap kar do (Accessibility ON rakhoge to ANSH khud Send tap kar dega).")
            .toString()
    }

    /**
     * Direct phone calling callable from foreground UI or background VoiceService:
     * - Resolves contact name via `ContactsContract` (or uses raw digits).
     * - Emergency numbers always open dialer (Android OS security rule).
     * - Uses `Intent.ACTION_CALL` immediately when `CALL_PHONE` is granted; else opens dialer.
     */
    fun makeCallQuickJson(
        activity: Activity?,
        context: Context,
        recipient: String,
    ): String {
        val appCtx = context.applicationContext
        val to = recipient.trim()
        if (to.isEmpty()) return JSONObject().put("ok", false).put("summary", "Kisko call karna hai? Naam ya number batao.").toString()

        val hasDigits = to.filter { it.isDigit() }
        var resolvedName = to
        var resolvedNumber = if (hasDigits.length >= 3 && to.all { it.isDigit() || it in "+- ()" }) to.trim() else ""

        if (resolvedNumber.isBlank()) {
            if (androidx.core.content.ContextCompat.checkSelfPermission(appCtx, android.Manifest.permission.READ_CONTACTS)
                != android.content.pm.PackageManager.PERMISSION_GRANTED
            ) {
                if (activity != null) {
                    androidx.core.app.ActivityCompat.requestPermissions(activity, arrayOf(android.Manifest.permission.READ_CONTACTS, android.Manifest.permission.CALL_PHONE), 211)
                }
                return JSONObject().put("ok", false).put("summary", "Contacts permission allow karo taaki '$to' ka number mil sake.").toString()
            }
            val matches = mutableListOf<Pair<String, String>>()
            runCatching {
                val uri = android.provider.ContactsContract.CommonDataKinds.Phone.CONTENT_URI
                val proj = arrayOf(
                    android.provider.ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME,
                    android.provider.ContactsContract.CommonDataKinds.Phone.NUMBER,
                )
                appCtx.contentResolver.query(uri, proj, null, null, null)?.use { c ->
                    while (c.moveToNext()) {
                        val name = c.getString(0).orEmpty().trim()
                        val num = c.getString(1).orEmpty().trim()
                        if (name.isEmpty() || num.isEmpty()) continue
                        if (name.equals(to, ignoreCase = true) || name.contains(to, ignoreCase = true)) {
                            matches.add(name to num)
                        }
                    }
                }
            }
            val exact = matches.filter { it.first.equals(to, ignoreCase = true) }
            val unique = (if (exact.isNotEmpty()) exact else matches).distinctBy { it.second.filter { c -> c.isDigit() }.takeLast(10) }
            if (unique.isEmpty()) {
                return JSONObject().put("ok", false).put("summary", "Contacts me '$to' nahi mila.").toString()
            }
            if (unique.size > 1 && exact.isEmpty()) {
                val names = unique.take(4).joinToString(", ") { it.first }
                return JSONObject().put("ok", false).put("summary", "Multiple contacts mile: $names. Exact naam batao.").toString()
            }
            resolvedName = unique.first().first
            resolvedNumber = unique.first().second
        }

        val telUri = android.net.Uri.fromParts("tel", resolvedNumber, null)
        val isEmergency = DirectMatch.isWellKnownEmergencyNumber(resolvedNumber) || runCatching {
            val tm = appCtx.getSystemService(android.telephony.TelephonyManager::class.java)
            if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.Q) {
                tm?.isEmergencyNumber(resolvedNumber) == true
            } else {
                @Suppress("DEPRECATION")
                android.telephony.PhoneNumberUtils.isEmergencyNumber(resolvedNumber)
            }
        }.getOrDefault(false)

        if (isEmergency) {
            val dial = Intent(Intent.ACTION_DIAL, telUri).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            val ok = runCatching { appCtx.startActivity(dial); true }.getOrDefault(false)
            return JSONObject().put("ok", ok).put("summary", "Emergency number $resolvedNumber dialer me khol diya — Call tap karo.").toString()
        }

        val canCall = androidx.core.content.ContextCompat.checkSelfPermission(appCtx, android.Manifest.permission.CALL_PHONE) ==
            android.content.pm.PackageManager.PERMISSION_GRANTED
        if (canCall) {
            val callIntent = Intent(Intent.ACTION_CALL, telUri).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            val ok = runCatching { appCtx.startActivity(callIntent); true }.getOrDefault(false)
            return JSONObject()
                .put("ok", ok)
                .put("summary", if (ok) "$resolvedName ($resolvedNumber) ko call laga diya." else "Call start nahi ho paaya.")
                .toString()
        }

        if (activity != null) {
            androidx.core.app.ActivityCompat.requestPermissions(activity, arrayOf(android.Manifest.permission.CALL_PHONE), 212)
        }
        val dialIntent = Intent(Intent.ACTION_DIAL, telUri).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        runCatching { appCtx.startActivity(dialIntent) }
        return JSONObject()
            .put("ok", false)
            .put("summary", "Direct calling ke liye Phone (CALL_PHONE) permission allow karo. Abhi dialer me $resolvedName khol diya hai.")
            .toString()
    }

    /** Universal normalized swipe gesture (`up`, `down`, `left`, `right`, or custom coordinates). */
    fun swipeScreenByDirection(context: Context, direction: String, timeoutMs: Long = 3_000L): String {
        val svc = JarvisAccessibilityService.instance
            ?: return JSONObject().put("ok", false).put("summary", a11yUnavailableMessage(context)).toString()
        val (x1, y1, x2, y2) = when (direction.trim().lowercase()) {
            "up", "next", "next_reel", "reel" -> listOf(0.5f, 0.80f, 0.5f, 0.22f)
            "down", "prev", "previous" -> listOf(0.5f, 0.25f, 0.5f, 0.80f)
            "left" -> listOf(0.84f, 0.50f, 0.16f, 0.50f)
            "right" -> listOf(0.16f, 0.50f, 0.84f, 0.50f)
            else -> listOf(0.5f, 0.78f, 0.5f, 0.24f)
        }
        val latch = java.util.concurrent.CountDownLatch(1)
        var ok = false
        var summary = "Swiped $direction."
        svc.swipeNormalizedFast(x1, y1, x2, y2, 240L) { r ->
            ok = r.ok
            summary = if (r.ok) "Swiped $direction." else r.summary
            latch.countDown()
        }
        latch.await(timeoutMs.coerceIn(1_000L, 4_000L), java.util.concurrent.TimeUnit.MILLISECONDS)
        return JSONObject().put("ok", ok).put("summary", summary).toString()
    }

    /** Universal normalized coordinate tap (0..1) — works on ANY app including canvas/custom controls. */
    fun tapNormalizedScreen(context: Context, nx: Float, ny: Float, longPress: Boolean = false, timeoutMs: Long = 3_000L): String {
        val svc = JarvisAccessibilityService.instance
            ?: return JSONObject().put("ok", false).put("summary", a11yUnavailableMessage(context)).toString()
        val latch = java.util.concurrent.CountDownLatch(1)
        var ok = false
        var summary = ""
        val cb: (JarvisAccessibilityService.ActionReceipt) -> Unit = { r ->
            ok = r.ok
            summary = r.summary
            latch.countDown()
        }
        if (longPress) svc.longPressNormalizedFast(nx, ny, cb) else svc.tapNormalizedFast(nx, ny, cb)
        latch.await(timeoutMs.coerceIn(1_000L, 4_000L), java.util.concurrent.TimeUnit.MILLISECONDS)
        return JSONObject().put("ok", ok).put("summary", summary.ifBlank { "Gesture timed out." }).toString()
    }

    /** Global Android actions: back, home, recents, notifications, quick_settings, lock_screen. */
    fun runGlobalActionFast(context: Context, name: String): String {
        val svc = JarvisAccessibilityService.instance
            ?: return JSONObject().put("ok", false).put("summary", a11yUnavailableMessage(context)).toString()
        val action = when (name.trim().lowercase()) {
            "back" -> android.accessibilityservice.AccessibilityService.GLOBAL_ACTION_BACK
            "home" -> android.accessibilityservice.AccessibilityService.GLOBAL_ACTION_HOME
            "recents" -> android.accessibilityservice.AccessibilityService.GLOBAL_ACTION_RECENTS
            "notifications" -> android.accessibilityservice.AccessibilityService.GLOBAL_ACTION_NOTIFICATIONS
            "quick_settings" -> android.accessibilityservice.AccessibilityService.GLOBAL_ACTION_QUICK_SETTINGS
            "lock_screen" -> if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.P) {
                android.accessibilityservice.AccessibilityService.GLOBAL_ACTION_LOCK_SCREEN
            } else {
                return JSONObject().put("ok", false).put("summary", "Lock screen needs Android 9+.").toString()
            }
            else -> return JSONObject().put("ok", false).put("summary", "Unknown global action: $name").toString()
        }
        val latch = java.util.concurrent.CountDownLatch(1)
        var ok = false
        var summary = ""
        svc.goGlobalFast(action, "Done: $name.") { r ->
            ok = r.ok
            summary = r.summary
            latch.countDown()
        }
        latch.await(2_000L, java.util.concurrent.TimeUnit.MILLISECONDS)
        return JSONObject().put("ok", ok).put("summary", summary.ifBlank { "$name failed." }).toString()
    }

    /** Returns true if user pressed emergency STOP since [baselineSeq]. */
    fun stopSequence(): Int = JarvisAccessibilityService.stopTapSeq.get()

    private fun openSettingsIntent(context: Context, intent: Intent) {
        runCatching {
            intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            context.startActivity(intent)
        }
    }
}
