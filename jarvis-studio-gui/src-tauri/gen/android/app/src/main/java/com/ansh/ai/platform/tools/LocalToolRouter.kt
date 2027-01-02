package com.ansh.ai.platform.tools

/**
 * Ultra-fast deterministic Hinglish / Hindi / English command matcher so everyday
 * phone actions fire instantly (<5 ms) in Chat & Voice without wasting an LLM call.
 */
object LocalToolRouter {

    data class MatchedTool(
        val toolId: String,
        val value: Int = 0,
        val query: String = "",
        val app: String = "",
        val hour: Int = -1,
        val minute: Int = 0,
    )

    fun match(raw: String): MatchedTool? {
        val text = raw.trim().lowercase()
            .replace(Regex("\\b(u\\s+tube|utube|you\\s+tube)\\b"), "youtube")
            .replace(Regex("\\s+"), " ")
        if (text.isEmpty() || text.length > 140) return null

        // Flashlight / Torch (English, Roman Hinglish & Devanagari)
        if (Regex("\\b(torch|flashlight|flash)\\b|टॉर्च|फ्लैश").containsMatchIn(text)) {
            if (Regex("\\b(off|band|close|disable|stop|bujha)\\b|बंद").containsMatchIn(text)) {
                return MatchedTool("flashlight_off")
            }
            if (Regex("\\b(on|chalu|open|start|jala|enable)\\b|चालू|ऑन|जला").containsMatchIn(text)) {
                return MatchedTool("flashlight_on")
            }
        }

        // Wi-Fi / Bluetooth panels
        if (Regex("\\b(wifi|wi-fi)\\b").containsMatchIn(text) &&
            Regex("\\b(open|khol|setting|panel|on|off|connect|check)\\b").containsMatchIn(text)
        ) {
            return MatchedTool("open_wifi_settings")
        }
        if (Regex("\\bbluetooth\\b").containsMatchIn(text) &&
            Regex("\\b(open|khol|setting|on|off|connect)\\b").containsMatchIn(text)
        ) {
            return MatchedTool("open_bluetooth_settings")
        }

        // DND / Ringer
        if (Regex("\\b(dnd|do not disturb)\\b").containsMatchIn(text)) {
            return if (Regex("\\b(off|band|disable)\\b").containsMatchIn(text)) {
                MatchedTool("dnd_off")
            } else {
                MatchedTool("dnd_on")
            }
        }
        if (Regex("\\bvibrate\\b").containsMatchIn(text)) return MatchedTool("ringer_vibrate")
        if (Regex("\\bsilent\\b").containsMatchIn(text) && text.length < 30) return MatchedTool("ringer_silent")

        // Volume & Mute (English, Roman Hinglish & Devanagari)
        if (Regex("\\bunmute\\b|अनम्यूट").containsMatchIn(text)) return MatchedTool("unmute")
        if (Regex("\\bmute\\b|म्यूट").containsMatchIn(text)) return MatchedTool("mute")
        // Exact media volume % ("volume 60 percent", "awaaz 30 pe set karo")
        if (Regex("\\b(volume|awaaz|sound)\\b|वॉल्यूम|आवाज़|आवाज").containsMatchIn(text)) {
            Regex("\\b(\\d{1,3})\\s*(?:%|percent|pe|par)?\\b").find(text)?.let { m ->
                val pct = m.groupValues[1].toIntOrNull()
                if (pct != null && pct in 0..100 && Regex("\\b(set|to|pe|par|%|percent|karo)\\b").containsMatchIn(text)) {
                    return MatchedTool("volume_set", value = pct)
                }
            }
            if (Regex("\\b(up|badha|increase|loud|high|zyada)\\b|बढ़ा|ज्यादा|ऊंचा").containsMatchIn(text)) {
                return MatchedTool("volume_up", value = 2)
            }
            if (Regex("\\b(down|kam|decrease|low|slow|dhire)\\b|कम|धीमा|नीचे").containsMatchIn(text)) {
                return MatchedTool("volume_down", value = 2)
            }
        }

        // Ad skip must take priority over media_next
        if (Regex("\\bskip\\s+ad\\b").containsMatchIn(text)) {
            return MatchedTool("screen_tap", query = "skip")
        }

        // Now playing query
        if (Regex("\\b(what'?s playing|abhi kya baj|kaunsa gaana|which song is playing|now playing)\\b").containsMatchIn(text)) {
            return MatchedTool("media_now")
        }

        // Notification summary
        if (Regex("\\b(read notifications|notifications padho|unread notifications|koi message aaya|show notifications|mere notifications)\\b").containsMatchIn(text)) {
            return MatchedTool("notifications_read")
        }

        // Media playback
        if (Regex("\\b(next song|next track|agla gaana)\\b|^skip$").containsMatchIn(text)) return MatchedTool("media_next")
        if (Regex("\\b(previous song|previous track|pichla gaana)\\b").containsMatchIn(text)) return MatchedTool("media_previous")
        if (Regex("^(play|pause|resume|play pause|gaana roko|music pause)$").containsMatchIn(text)) {
            return MatchedTool("media_play_pause")
        }

        // Music play via Spotify / YouTube Music
        Regex("^play\\s+(.+?)\\s+(?:on|in)\\s+(spotify|youtube music|yt music)$").find(text)?.let { m ->
            val targetApp = if (m.groupValues[2].contains("youtube") || m.groupValues[2].contains("yt")) "youtube_music" else "spotify"
            return MatchedTool("play_music", query = m.groupValues[1].trim(), app = targetApp)
        }
        Regex("^(spotify|yt music|youtube music)\\s+(?:pe|par|me|mein)\\s+(.+?)(?:\\s+(?:bajao|play karo|chalao|lagao))?$").find(text)?.let { m ->
            val song = m.groupValues[2].trim()
            val targetApp = if (m.groupValues[1].contains("youtube") || m.groupValues[1].contains("yt")) "youtube_music" else "spotify"
            if (song.length >= 2 && song !in setOf("kholo", "open", "khol")) {
                return MatchedTool("play_music", query = song, app = targetApp)
            }
        }

        // Google Maps navigation
        Regex("^(?:navigate to|directions to|take me to|route to)\\s+(.+)$").find(text)?.let { m ->
            return MatchedTool("navigate_maps", query = m.groupValues[1].trim())
        }
        Regex("^(?:maps?)\\s+(?:pe|par|me|mein)\\s+(.+?)\\s+(?:navigate|directions|rasta|route)(?:\\s+karo|\\s+dikhao|\\s+batao)?$").find(text)?.let { m ->
            return MatchedTool("navigate_maps", query = m.groupValues[1].trim())
        }

        // Webpage URL summarizer ("summarize https://...", "is link ka summary do")
        Regex("https://\\S+").find(raw)?.let { m ->
            if (Regex("\\b(summar|summary|read|explain|samjha|padh|batao)\\b", RegexOption.IGNORE_CASE).containsMatchIn(text)) {
                return MatchedTool("summarize_url", query = m.value.trimEnd('.', ',', ')'))
            }
        }

        // Device status (battery, storage, RAM, network)
        if (Regex("\\b(battery|storage|ram|device status|phone status|kitni battery|kitna storage|kitni ram)\\b").containsMatchIn(text)) {
            return MatchedTool("device_status")
        }

        // Clipboard read / summarize
        if (Regex("\\b(clipboard|copied text|kya copy|jo copy kiya|read clipboard|summarize clipboard)\\b").containsMatchIn(text)) {
            return MatchedTool("clipboard_read", query = raw.trim())
        }

        // Open ANSH Camera Vision directly
        if (Regex("\\b(open camera vision|camera vision|ansh camera|scan with camera|camera kholo)\\b").containsMatchIn(text)) {
            return MatchedTool("open_camera")
        }

        // Daily briefing
        if (Regex("\\b(daily briefing|aaj ka briefing|morning briefing|aaj ka plan|what do i need to do today|briefing sunao)\\b").containsMatchIn(text)) {
            return MatchedTool("daily_briefing")
        }

        // Auto-brightness
        if (Regex("\\b(auto brightness|adaptive brightness)\\b").containsMatchIn(text)) {
            return MatchedTool("brightness_auto")
        }

        // Brightness
        Regex("\\bbrightness\\s+(?:to\\s+|ko\\s+)?(\\d{1,3})\\b").find(text)?.let { m ->
            val pct = m.groupValues[1].toIntOrNull()?.coerceIn(5, 100) ?: return@let
            return MatchedTool("brightness", value = pct)
        }

        // Lock screen
        if (Regex("\\b(lock screen|lock phone|phone lock|screen lock)\\b").containsMatchIn(text)) {
            return MatchedTool("lock_screen")
        }

        // Timer ("10 minute timer", "set timer for 5 min")
        if (Regex("\\btimer\\b").containsMatchIn(text)) {
            Regex("(\\d{1,3})\\s*(?:min|minute|minutes|m)\\b").find(text)?.let { m ->
                val mins = m.groupValues[1].toIntOrNull()?.coerceIn(1, 720) ?: return@let
                return MatchedTool("set_timer", value = mins)
            }
        }

        // Alarm ("7 baje alarm", "set alarm for 7:30")
        if (Regex("\\balarm\\b").containsMatchIn(text)) {
            Regex("(\\d{1,2})(?::(\\d{2}))?\\s*(am|pm|baje|subah|shaam|raat)?").find(text)?.let { m ->
                var h = m.groupValues[1].toIntOrNull() ?: return@let
                val min = m.groupValues[2].toIntOrNull() ?: 0
                val meridiem = m.groupValues[3]
                if ((meridiem == "pm" || meridiem == "shaam" || meridiem == "raat") && h in 1..11) h += 12
                if (meridiem == "am" && h == 12) h = 0
                if (h in 0..23 && min in 0..59) return MatchedTool("set_alarm", hour = h, minute = min)
            }
        }

        // YouTube open + search / auto-play ("open youtube and search kesariya and play", "play kesariya on youtube")
        Regex("(?:open\\s+youtube|youtube\\s+kholo)(?:\\s+(?:and|aur|phir|then))?\\s+(?:search|play|bajao|chalao|lagao)\\s+(.+)$").find(text)?.let { m ->
            val tail = m.groupValues[1].trim()
            val wantsPlay = text.contains("play") || text.contains("bajao") || text.contains("chalao") || text.contains("lagao")
            val q = tail
                .replace(Regex("\\b(and|aur|phir|then|search|karo|play|bajao|chalao|lagao|song|please)\\b"), " ")
                .replace(Regex("\\s+"), " ")
                .trim()
            if (q.length >= 2) return MatchedTool(if (wantsPlay) "youtube_play" else "youtube_search", query = q)
        }
        Regex("^(?:play|bajao|chalao)\\s+(.+?)\\s+(?:on|in|pe|par)\\s+(?:youtube|yt)$").find(text)?.let { m ->
            return MatchedTool("youtube_play", query = m.groupValues[1].trim())
        }
        Regex("(?:youtube|yt)\\s+(?:pe|par|me|mein|on)\\s+(.+)$").find(text)?.let { m ->
            val rawTail = m.groupValues[1].trim()
            val wantsPlay = Regex("\\b(play|bajao|chalao|lagao)\\b").containsMatchIn(rawTail)
            val q = rawTail
                .replace(Regex("\\s+(?:search karo|search|chalao|lagao|dikhao|play karo|play|bajao|karo)$"), "")
                .trim()
            if (q.length >= 2 && q !in setOf("kholo", "open", "khol", "khol do", "band")) {
                return MatchedTool(if (wantsPlay) "youtube_play" else "youtube_search", query = q)
            }
        }
        Regex("^search\\s+(.+?)\\s+(?:on|in)\\s+(?:youtube|yt)$").find(text)?.let { m ->
            return MatchedTool("youtube_search", query = m.groupValues[1].trim())
        }
        if (Regex("\\b(first video|pehla video|play video|first song)\\b").containsMatchIn(text)) {
            return MatchedTool("youtube_play", query = "")
        }

        // Live screen vision ("meri screen dekho", "phone ki screen dekho", "see my screen")
        if (Regex("\\b(see my screen|read my screen|what'?s on my screen|what is on my screen|meri screen dekho|phone ki screen|screen dekho|screen pe kya|screen par kya|explain screen)\\b").containsMatchIn(text)) {
            return MatchedTool("see_screen", query = raw.trim())
        }

        // WhatsApp messaging (Hinglish & English)
        Regex("^(.+?)\\s+ko\\s+(?:whatsapp|wa)\\s+(?:par|pe|mein|me)\\s+(?:msg|message)?\\s*(.+?)\\s+(?:bhejo|bhej do|send karo|karo)$", RegexOption.IGNORE_CASE).find(raw.trim())?.let { m ->
            val who = m.groupValues[1].trim()
            val msg = m.groupValues[2].trim()
                .removePrefix("ki ")
                .removePrefix("saying ")
                .replace(Regex("\\s+(?:msg|message)$", RegexOption.IGNORE_CASE), "")
                .trim()
            if (who.isNotEmpty() && msg.isNotEmpty()) {
                return MatchedTool("whatsapp_message", query = "$who||$msg")
            }
        }
        Regex("^(?:send\\s+)?(?:a\\s+)?(?:whatsapp|wa)\\s+(?:message\\s+|msg\\s+)?to\\s+(.+?)\\s+(?:saying|that|:)\\s+(.+)$", RegexOption.IGNORE_CASE).find(raw.trim())?.let { m ->
            val who = m.groupValues[1].trim()
            val msg = m.groupValues[2].trim()
            if (who.isNotEmpty() && msg.isNotEmpty()) {
                return MatchedTool("whatsapp_message", query = "$who||$msg")
            }
        }
        Regex("^(?:whatsapp|wa)\\s+([a-z0-9 +]{2,25})\\s*[:,-]\\s*(.+)$", RegexOption.IGNORE_CASE).find(raw.trim())?.let { m ->
            return MatchedTool("whatsapp_message", query = "${m.groupValues[1].trim()}||${m.groupValues[2].trim()}")
        }

        // Paired Windows PC Companion commands
        if (Regex("\\b(pc status|laptop status|pc online|check pc|pc connected)\\b").containsMatchIn(text)) {
            return MatchedTool("pc_status")
        }
        if (Regex("\\b(pc screen|pc screenshot|laptop screen|pc ki screen|pc pe kya|pc par kya)\\b").containsMatchIn(text)) {
            return MatchedTool("pc_screenshot", query = raw.trim())
        }
        if (Regex("\\b(pc|laptop)\\s+(?:par|pe|mein|me)\\s+youtube\\s+(?:kholo|khol do|open karo)\\b").containsMatchIn(text)) {
            return MatchedTool("pc_open_url", query = "https://www.youtube.com")
        }
        Regex("(?:pc|laptop)\\s+(?:par|pe|mein|me)\\s+(https?://\\S+|www\\.\\S+)").find(raw.trim())?.let { m ->
            return MatchedTool("pc_open_url", query = m.groupValues[1].trim())
        }
        Regex("(?:pc|laptop)\\s+(?:par|pe|mein|me)\\s+(chrome|edge|vscode|vs code|notepad|explorer|calc|calculator|taskmgr|task manager|settings|spotify|discord|whatsapp|paint|cmd|powershell)\\s+(?:kholo|khol do|open karo)").find(text)?.let { m ->
            val key = m.groupValues[1].replace("vs code", "vscode").replace("calculator", "calc").replace("task manager", "taskmgr")
            return MatchedTool("pc_open_app", query = key)
        }
        Regex("open\\s+(chrome|edge|vscode|vs code|notepad|explorer|calc|calculator|taskmgr|task manager|settings|spotify|discord|whatsapp|paint|cmd|powershell)\\s+on\\s+(?:my\\s+)?(?:pc|laptop)").find(text)?.let { m ->
            val key = m.groupValues[1].replace("vs code", "vscode").replace("calculator", "calc").replace("task manager", "taskmgr")
            return MatchedTool("pc_open_app", query = key)
        }
        Regex("(?:pc|laptop)\\s+(?:volume|sound)\\s+(\\d{1,3})").find(text)?.let { m ->
            return MatchedTool("pc_volume", query = "set", value = m.groupValues[1].toIntOrNull()?.coerceIn(0, 100) ?: 50)
        }
        if (Regex("\\b(pc|laptop)\\s+mute\\b").containsMatchIn(text)) return MatchedTool("pc_volume", query = "mute")
        if (Regex("\\b(pc|laptop)\\s+(?:volume\\s+up|awaz badhao|volume badhao)\\b").containsMatchIn(text)) return MatchedTool("pc_volume", query = "up")
        if (Regex("\\b(pc|laptop)\\s+(?:volume\\s+down|awaz kam|volume kam)\\b").containsMatchIn(text)) return MatchedTool("pc_volume", query = "down")
        if (Regex("\\b(pc|laptop)\\s+(?:play|pause|play pause|resume)\\b").containsMatchIn(text)) return MatchedTool("pc_media", query = "play_pause")
        if (Regex("\\b(pc|laptop)\\s+next\\b").containsMatchIn(text)) return MatchedTool("pc_media", query = "next")
        if (Regex("\\b(pc|laptop)\\s+(?:prev|previous)\\b").containsMatchIn(text)) return MatchedTool("pc_media", query = "previous")
        if (Regex("\\b(lock pc|pc lock|lock laptop|laptop lock)\\b").containsMatchIn(text)) return MatchedTool("pc_power", query = "lock")
        if (Regex("\\b(sleep pc|pc sleep|laptop sleep)\\b").containsMatchIn(text)) return MatchedTool("pc_power", query = "sleep")
        Regex("^(?:pc|laptop)\\s+(?:par|pe)\\s+type\\s+(?:karo\\s+)?(.+)$", RegexOption.IGNORE_CASE).find(raw.trim())?.let { m ->
            return MatchedTool("pc_type", query = m.groupValues[1].trim())
        }

        // Screen navigation, swipes & global panels
        if (Regex("\\b(next reel|agla reel|next short|swipe up|upar swipe)\\b").containsMatchIn(text)) {
            return MatchedTool("screen_swipe", query = "up")
        }
        if (Regex("\\b(previous reel|pichla reel|swipe down|neeche swipe|niche swipe)\\b").containsMatchIn(text)) {
            return MatchedTool("screen_swipe", query = "down")
        }
        if (Regex("\\bswipe left\\b").containsMatchIn(text)) return MatchedTool("screen_swipe", query = "left")
        if (Regex("\\bswipe right\\b").containsMatchIn(text)) return MatchedTool("screen_swipe", query = "right")
        if (Regex("\\b(open notifications|notification shade|notification panel)\\b").containsMatchIn(text)) {
            return MatchedTool("screen_open_notifications")
        }
        if (Regex("\\b(quick settings|control center)\\b").containsMatchIn(text)) {
            return MatchedTool("screen_open_quick_settings")
        }
        if (Regex("\\b(recent apps|recents|app switcher)\\b").containsMatchIn(text)) {
            return MatchedTool("screen_recents")
        }
        if (Regex("\\b(scroll down|neeche scroll|niche scroll|scroll niche)\\b").containsMatchIn(text)) {
            return MatchedTool("screen_scroll", query = "down")
        }
        if (Regex("\\b(scroll up|upar scroll|oopar scroll)\\b").containsMatchIn(text)) {
            return MatchedTool("screen_scroll", query = "up")
        }
        if (Regex("^(back|go back|back jao|piche jao|peeche jao)$").matches(text)) return MatchedTool("screen_back")
        if (Regex("^(home|go home|home screen|home jao)$").matches(text)) return MatchedTool("screen_home")

        // Direct calling ("Rahul ko call karo", "call Mummy", "98xxxxxxxx pe call lagao")
        Regex("^(.+?)\\s+(?:ko|pe|par)\\s+(?:call|phone)\\s+(?:karo|kar do|laga do|lagao|milao)$", RegexOption.IGNORE_CASE).find(raw.trim())?.let { m ->
            val who = m.groupValues[1].trim()
            if (who.isNotEmpty()) return MatchedTool("make_call", query = who)
        }
        Regex("^(?:please\\s+)?(?:call|dial)\\s+(.+)$", RegexOption.IGNORE_CASE).find(raw.trim())?.let { m ->
            val who = m.groupValues[1].trim()
            val lowerWho = who.lowercase()
            if (who.isNotEmpty() && lowerWho !in setOf("me", "back", "now") &&
                !lowerWho.contains("history") && !lowerWho.contains("log")
            ) {
                return MatchedTool("make_call", query = who)
            }
        }

        // Universal multi-step phone_task for EVERY installed app (no app allowlist — works on
        // Instagram, Telegram, shopping, banking/UPI navigation, Settings, games, custom apps!).
        // Requires either explicit "<app> kholo aur ..." / "open <app> and ...", OR an action verb
        // with a non-pronoun leading target so normal Hinglish like "hindi me samjhao" never hijacks Chat.
        val hinglishStop = setOf(
            "hindi", "english", "hinglish", "urdu", "sanskrit", "short", "detail", "brief",
            "simple", "mere", "mera", "meri", "mujhe", "hum", "aap", "tum", "ye", "vo", "wo",
            "isko", "usko", "is", "us", "iss", "uss", "kuch", "sab", "ek", "ghar", "aaj", "kal",
            "ab", "baad", "photo", "image", "video", "text", "reply", "code", "note", "notes",
            "list", "memory", "chat", "voice", "life", "mind", "dimag", "india", "pakistan",
            "pc", "laptop", "computer", "screen", "phone", "tv",
        )
        val hasActionVerb = Regex(
            "\\b(search|scroll|like|share|comment|follow|unfollow|subscribe|click|tap|press|open|kholo|khol|play|chalao|send|bhejo|msg|message|check|dekho|nikalo|order|buy|book|add|turn|enable|disable|band|chalu|swipe|delete|clear|update|find|dhoond|dhund|karo|kar do|lagao|laga|pay|transfer|recharge|scan)\\b",
            RegexOption.IGNORE_CASE,
        ).containsMatchIn(text)
        if (Regex("^(?:open|kholo)\\s+\\S+\\s+(?:and|aur)\\s+.+", RegexOption.IGNORE_CASE).containsMatchIn(raw.trim()) ||
            Regex("^[a-z0-9 ._-]{2,28}\\s+(?:kholo|khol|open)\\s+(?:and|aur)\\s+.+", RegexOption.IGNORE_CASE).containsMatchIn(raw.trim())
        ) {
            return MatchedTool("phone_task", query = raw.trim())
        }
        Regex("^([a-z0-9._-]{2,24})\\s+(?:me|mein|pe|par)\\s+.{4,}$", RegexOption.IGNORE_CASE).find(raw.trim())?.let { m ->
            val lead = m.groupValues[1].lowercase()
            if (lead !in hinglishStop && hasActionVerb) {
                return MatchedTool("phone_task", query = raw.trim())
            }
        }

        // Common app buttons (anchored so normal sentences containing "save"/"share" never misfire!)
        Regex("^(?:please\\s+)?(like|share|comment|subscribe|dislike|follow|skip|skip ad|save|close|dismiss)(?:\\s+(?:button|karo|kar do|dabao|daba do|click|tap|press|pe click karo))?$").find(text)?.let { m ->
            return MatchedTool("screen_tap", query = m.groupValues[1].trim())
        }
        Regex("^(?:tap|click|press)(?:\\s+on)?\\s+([a-z0-9 ._-]{2,40})$").find(text)?.let { m ->
            return MatchedTool("screen_tap", query = m.groupValues[1].trim())
        }
        Regex("^([a-z0-9 ._-]{2,40})\\s+(?:pe click karo|par click karo|dabao|daba do|click karo|tap karo)$").find(text)?.let { m ->
            return MatchedTool("screen_tap", query = m.groupValues[1].trim())
        }

        // Open app ("open youtube", "whatsapp kholo")
        Regex("^open\\s+([a-z0-9 ._-]{2,28})$").find(text)?.let { m ->
            val app = m.groupValues[1].trim()
            if (app !in setOf("it", "this", "that", "settings panel")) {
                return MatchedTool("open_app", query = app)
            }
        }
        Regex("^([a-z0-9 ._-]{2,28})\\s+(kholo|khol do|open karo)$").find(text)?.let { m ->
            return MatchedTool("open_app", query = m.groupValues[1].trim())
        }

        return null
    }
}
