package com.ansh.ai.data.repository

import android.Manifest
import android.app.Activity
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.os.BatteryManager
import android.os.Build
import android.provider.AlarmClock
import androidx.core.content.ContextCompat
import com.ansh.ai.data.models.AppUpdateSnapshot
import com.ansh.ai.data.models.ChatMessage
import com.ansh.ai.data.models.MemoryEntry
import com.ansh.ai.data.models.MessageRole
import com.ansh.ai.data.models.PermissionSnapshot
import com.ansh.ai.data.models.ProviderKeySpec
import com.ansh.ai.data.models.ReminderItem
import com.ansh.ai.data.models.RoutineItem
import com.ansh.ai.data.models.SpeechLanguage
import com.ansh.ai.data.preferences.AnshPreferences
import com.ansh.ai.notifications.AnshNotificationManager
import com.ansh.ai.platform.screen.ScreenShareService
import com.ansh.ai.platform.security.BiometricHelper
import com.ansh.ai.platform.wake.AnshWakeWordService
import com.jarvis.phone.AnshNativeFacade
import java.io.BufferedReader
import java.io.InputStreamReader
import java.io.OutputStreamWriter
import java.net.HttpURLConnection
import java.net.URL
import java.nio.charset.StandardCharsets
import java.util.UUID
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject

class SecretKeyRepository(private val context: Context) {
    private val appCtx = context.applicationContext

    private val specs = listOf(
        Triple("geminiKey", "Google Gemini", "Primary AI & Gemini Live voice"),
        Triple("groqKey", "Groq", "Fast open-weight backup"),
        Triple("openrouterKey", "OpenRouter", "Multi-model free/backup router"),
        Triple("mistralKey", "Mistral", "Efficient reasoning fallback"),
        Triple("nvidiaKey", "NVIDIA NIM", "Nemotron backup models"),
    )

    fun loadStatuses(): List<ProviderKeySpec> = specs.map { (name, display, hint) ->
        ProviderKeySpec(
            secretName = name,
            displayName = display,
            hint = hint,
            configured = AnshNativeFacade.isSecretConfigured(appCtx, name),
        )
    }

    fun save(secretName: String, value: String): Boolean =
        AnshNativeFacade.saveSecret(appCtx, secretName, value)

    fun delete(secretName: String): Boolean =
        AnshNativeFacade.deleteSecret(appCtx, secretName)

    /** Reads credential strictly in-memory for outgoing HTTPS calls. Never log/persist. */
    fun readForRequest(secretName: String): String? =
        AnshNativeFacade.readSecretForRequest(appCtx, secretName)
}

class DeviceStatusRepository(private val context: Context) {
    private val appCtx = context.applicationContext

    fun readPermissions(): PermissionSnapshot {
        val mic = ContextCompat.checkSelfPermission(appCtx, Manifest.permission.RECORD_AUDIO) ==
            PackageManager.PERMISSION_GRANTED
        val camera = ContextCompat.checkSelfPermission(appCtx, Manifest.permission.CAMERA) ==
            PackageManager.PERMISSION_GRANTED
        val bluetooth = Build.VERSION.SDK_INT < Build.VERSION_CODES.S ||
            ContextCompat.checkSelfPermission(appCtx, Manifest.permission.BLUETOOTH_CONNECT) ==
            PackageManager.PERMISSION_GRANTED
        val calendar = ContextCompat.checkSelfPermission(appCtx, Manifest.permission.READ_CALENDAR) ==
            PackageManager.PERMISSION_GRANTED
        val callPhone = ContextCompat.checkSelfPermission(appCtx, Manifest.permission.CALL_PHONE) ==
            PackageManager.PERMISSION_GRANTED
        val contacts = ContextCompat.checkSelfPermission(appCtx, Manifest.permission.READ_CONTACTS) ==
            PackageManager.PERMISSION_GRANTED
        val a11yJson = runCatching { JSONObject(AnshNativeFacade.getAccessibilityHealthJson(appCtx)) }.getOrNull()
        val a11yState = a11yJson?.optString("state", "OFF") ?: "OFF"
        val a11yDiag = a11yJson?.optString("summary", "").orEmpty()
        val notifications = AnshNotificationManager.canPost(appCtx)
        val (bioOk, bioStatus) = BiometricHelper.availability(appCtx)
        return PermissionSnapshot(
            microphone = mic,
            camera = camera,
            notifications = notifications,
            accessibility = a11yState == "ACTIVE",
            accessibilityState = a11yState,
            accessibilityDiagnostic = a11yDiag,
            callPhone = callPhone,
            contacts = contacts,
            overlay = AnshNativeFacade.canDrawOverlays(appCtx),
            notificationListener = AnshNativeFacade.isNotificationAccessEnabled(appCtx),
            calendar = calendar,
            bluetoothConnect = bluetooth,
            wakeWordRunning = AnshWakeWordService.running.value || AnshNativeFacade.isWakeWordRunning(),
            screenShareRunning = ScreenShareService.state.value.isSharing,
            defaultAssistantHeld = AnshNativeFacade.isDefaultAssistantRoleHeld(appCtx),
            biometricAvailable = bioOk,
            biometricStatus = bioStatus,
        )
    }

    fun readBattery(): Pair<Int, Boolean> {
        val intent = appCtx.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
            ?: return -1 to false
        val level = intent.getIntExtra(BatteryManager.EXTRA_LEVEL, -1)
        val scale = intent.getIntExtra(BatteryManager.EXTRA_SCALE, 100).coerceAtLeast(1)
        val status = intent.getIntExtra(BatteryManager.EXTRA_STATUS, -1)
        val charging = status == BatteryManager.BATTERY_STATUS_CHARGING ||
            status == BatteryManager.BATTERY_STATUS_FULL
        val percent = if (level >= 0) (level * 100) / scale else -1
        return percent to charging
    }

    fun readUpdateSnapshot(activity: Activity? = null): AppUpdateSnapshot =
        parseUpdateJson(AnshNativeFacade.getUpdateStatusJson(appCtx, activity))

    suspend fun checkForUpdates(activity: Activity? = null, force: Boolean = true): AppUpdateSnapshot =
        withContext(Dispatchers.IO) {
            parseUpdateJson(AnshNativeFacade.checkForUpdatesJson(appCtx, activity, force = force))
        }

    suspend fun downloadUpdate(activity: Activity? = null, releaseId: String): AppUpdateSnapshot =
        withContext(Dispatchers.IO) {
            parseUpdateJson(AnshNativeFacade.downloadUpdateJson(appCtx, activity, releaseId))
        }

    suspend fun installUpdate(activity: Activity, releaseId: String): AppUpdateSnapshot =
        withContext(Dispatchers.IO) {
            parseUpdateJson(AnshNativeFacade.installUpdateJson(appCtx, activity, releaseId))
        }

    private fun parseUpdateJson(raw: String): AppUpdateSnapshot {
        val obj = runCatching { JSONObject(raw) }.getOrNull() ?: return AppUpdateSnapshot()
        val release = obj.optJSONObject("release")
        val notes = buildList {
            release?.optJSONArray("features")?.let { arr ->
                for (i in 0 until arr.length()) {
                    val item = arr.optJSONObject(i) ?: continue
                    item.optString("title").trim().takeIf { it.isNotEmpty() }?.let { add(it) }
                }
            }
            release?.optJSONArray("fixes")?.let { arr ->
                for (i in 0 until arr.length()) {
                    val item = arr.optJSONObject(i) ?: continue
                    item.optString("title").trim().takeIf { it.isNotEmpty() }?.let { add(it) }
                }
            }
        }
        return AppUpdateSnapshot(
            phase = obj.optString("phase", "idle").ifBlank { "idle" },
            latestVersion = release?.optString("versionName")?.takeIf { it.isNotBlank() },
            releaseId = release?.optString("id")?.takeIf { it.isNotBlank() },
            title = release?.optString("title").orEmpty(),
            notes = notes,
            downloadedBytes = obj.optLong("downloaded", 0L).coerceAtLeast(0L),
            totalBytes = obj.optLong("total", 0L).coerceAtLeast(0L),
            legacy = release?.optBoolean("legacy", false) ?: false,
            incompatible = release?.optBoolean("incompatible", false) ?: false,
            error = obj.optString("error").takeIf { it.isNotBlank() },
        )
    }
}

class ScheduleRepository(private val context: Context) {
    private val appCtx = context.applicationContext

    fun loadRoutines(): List<RoutineItem> {
        val raw = AnshNativeFacade.getRoutineAlarmsJson(appCtx)
        val arr = runCatching { JSONArray(raw) }.getOrNull() ?: return emptyList()
        return (0 until arr.length()).mapNotNull { i ->
            val o = arr.optJSONObject(i) ?: return@mapNotNull null
            val name = o.optString("name").trim()
            if (name.isEmpty()) return@mapNotNull null
            val daysArr = o.optJSONArray("days") ?: JSONArray()
            val days = (0 until daysArr.length()).mapNotNull { d ->
                daysArr.optInt(d, -1).takeIf { it in 0..6 }
            }
            RoutineItem(
                name = name,
                hour = o.optInt("hour", 0),
                minute = o.optInt("minute", 0),
                days = days,
                lastRun = o.optString("lastRun", ""),
                nextAtMs = o.optLong("at", -1L),
                brief = o.optBoolean("brief", false),
            )
        }.sortedBy { if (it.nextAtMs > 0) it.nextAtMs else Long.MAX_VALUE }
    }

    fun loadReminders(): List<ReminderItem> {
        val raw = AnshNativeFacade.getReminderAlarmsJson(appCtx)
        val arr = runCatching { JSONArray(raw) }.getOrNull() ?: return emptyList()
        return (0 until arr.length()).mapNotNull { i ->
            val o = arr.optJSONObject(i) ?: return@mapNotNull null
            val id = o.optString("id").trim()
            val text = o.optString("text").trim()
            val at = o.optLong("at", -1L)
            if (id.isEmpty() || text.isEmpty() || at <= 0) null else ReminderItem(id, text, at)
        }.sortedBy { it.atMs }
    }

    fun openSetTimer(minutes: Int, message: String = "ANSH Timer"): Boolean = runCatching {
        val intent = Intent(AlarmClock.ACTION_SET_TIMER).apply {
            flags = Intent.FLAG_ACTIVITY_NEW_TASK
            putExtra(AlarmClock.EXTRA_LENGTH, (minutes.coerceAtLeast(1) * 60))
            putExtra(AlarmClock.EXTRA_MESSAGE, message)
            putExtra(AlarmClock.EXTRA_SKIP_UI, false)
        }
        appCtx.startActivity(intent)
        true
    }.getOrDefault(false)

    fun openAlarms(): Boolean = runCatching {
        val intent = Intent(AlarmClock.ACTION_SHOW_ALARMS).apply {
            flags = Intent.FLAG_ACTIVITY_NEW_TASK
        }
        appCtx.startActivity(intent)
        true
    }.getOrDefault(false)
}

/**
 * Real multi-provider LLM chat repository with automatic failover across Android Keystore
 * credentials (`geminiKey`, `groqKey`, `openrouterKey`, `mistralKey`, `nvidiaKey`).
 * Zero mock responses — reports actionable errors when keys are missing or providers fail.
 */
class ChatRepository(
    context: Context,
    private val preferences: AnshPreferences,
) {
    private val keys = SecretKeyRepository(context)

    suspend fun sendMessage(
        userText: String,
        historyOverride: List<ChatMessage>? = null,
        memoriesOverride: List<MemoryEntry>? = null,
    ): ChatMessage = withContext(Dispatchers.IO) {
        val cleaned = userText.trim()
        val history = (historyOverride ?: preferences.loadMessages()).takeLast(12)
        val memories = memoriesOverride ?: preferences.loadMemories()
        val userName = preferences.userName
        val lang = preferences.speechLanguage
        val webResults = if (DirectWebSearch.shouldAutoSearch(cleaned)) {
            DirectWebSearch.search(cleaned, maxResults = 5)
        } else {
            emptyList()
        }
        val basePrompt = buildSystemPrompt(userName, lang, memories, cleaned)
        val systemPrompt = if (webResults.isEmpty()) {
            basePrompt
        } else {
            "$basePrompt\n\n${DirectWebSearch.formatForPrompt(webResults)}\nUse these live web results accurately and cite short links when helpful."
        }

        val providers = buildProviderChain()
        if (providers.isEmpty()) {
            if (webResults.isNotEmpty()) {
                return@withContext ChatMessage(
                    id = UUID.randomUUID().toString(),
                    role = MessageRole.ASSISTANT,
                    content = DirectWebSearch.formatForToolReply(webResults),
                    timestampMs = System.currentTimeMillis(),
                    providerLabel = "Direct Web Search",
                )
            }
            return@withContext ChatMessage(
                id = UUID.randomUUID().toString(),
                role = MessageRole.ASSISTANT,
                content = "Koi AI key configured nahi hai. Settings -> Keystore API keys me Gemini key add karo.",
                timestampMs = System.currentTimeMillis(),
                providerLabel = "Setup required",
                isError = true,
            )
        }

        val failures = mutableListOf<String>()
        for (provider in providers) {
            val secret = keys.readForRequest(provider.secretName) ?: continue
            val tried = mutableSetOf<String>()
            val queue = ArrayDeque(provider.models)
            var discovered = false
            var lastErr = "empty response"

            while (queue.isNotEmpty()) {
                val model = queue.removeFirst()
                if (!tried.add(model)) continue
                val result = runCatching {
                    when (provider.kind) {
                        ProviderKind.GEMINI -> callGemini(secret, model, systemPrompt, history, cleaned)
                        ProviderKind.OPENAI_COMPAT -> callOpenAiCompat(
                            endpoint = provider.endpoint,
                            apiKey = secret,
                            model = model,
                            systemPrompt = systemPrompt,
                            history = history,
                            userText = cleaned,
                        )
                    }
                }
                val text = result.getOrNull()?.trim()
                if (!text.isNullOrEmpty()) {
                    val reply = ChatMessage(
                        id = UUID.randomUUID().toString(),
                        role = MessageRole.ASSISTANT,
                        content = text,
                        timestampMs = System.currentTimeMillis(),
                        providerLabel = "${provider.displayName} · ${model.substringAfterLast('/')}",
                    )
                    if (historyOverride == null) {
                        val userMsg = ChatMessage(
                            id = UUID.randomUUID().toString(),
                            role = MessageRole.USER,
                            content = cleaned,
                            timestampMs = System.currentTimeMillis(),
                        )
                        preferences.appendMessages(listOf(userMsg, reply))
                    }
                    return@withContext reply
                }
                lastErr = result.exceptionOrNull()?.message?.take(120) ?: "empty response"
                // Auth errors (401/403) won't succeed on another model of the same provider.
                if (lastErr.startsWith("HTTP 401") || lastErr.startsWith("HTTP 403")) break
                // If static candidates ran out with 404/400, dynamically discover active models once.
                if (queue.isEmpty() && !discovered && (lastErr.startsWith("HTTP 404") || lastErr.startsWith("HTTP 400"))) {
                    discovered = true
                    val fresh = when (provider.secretName) {
                        "geminiKey" -> AiModelResolver.discoverGeminiModels(secret)
                        "groqKey" -> AiModelResolver.discoverGroqModels(secret)
                        else -> emptyList()
                    }
                    fresh.filter { it !in tried }.forEach { queue.addLast(it) }
                }
            }
            failures.add("${provider.displayName}: $lastErr")
        }

        ChatMessage(
            id = UUID.randomUUID().toString(),
            role = MessageRole.ASSISTANT,
            content = "Saare configured AI providers fail hue:\n" + failures.joinToString("\n"),
            timestampMs = System.currentTimeMillis(),
            providerLabel = "Failover exhausted",
            isError = true,
        )
    }

    /** Lightweight single-turn AI helper used by Workspace tools (no chat history pollution). */
    suspend fun generateUtilityText(prompt: String, systemHint: String = "Be concise, structured, and helpful."): Result<String> =
        withContext(Dispatchers.IO) {
            val providers = buildProviderChain()
            if (providers.isEmpty()) return@withContext Result.failure(IllegalStateException("Add a Gemini or Groq key in Settings first."))
            var lastErr = "No AI provider succeeded."
            for (provider in providers) {
                val secret = keys.readForRequest(provider.secretName) ?: continue
                val tried = mutableSetOf<String>()
                val queue = ArrayDeque(provider.models)
                var discovered = false
                while (queue.isNotEmpty()) {
                    val model = queue.removeFirst()
                    if (!tried.add(model)) continue
                    val res = runCatching {
                        when (provider.kind) {
                            ProviderKind.GEMINI -> callGemini(secret, model, systemHint, emptyList(), prompt)
                            ProviderKind.OPENAI_COMPAT -> callOpenAiCompat(provider.endpoint, secret, model, systemHint, emptyList(), prompt)
                        }
                    }
                    val txt = res.getOrNull()?.trim()
                    if (!txt.isNullOrEmpty()) return@withContext Result.success(txt)
                    lastErr = res.exceptionOrNull()?.message?.take(120) ?: "empty response"
                    if (lastErr.startsWith("HTTP 401") || lastErr.startsWith("HTTP 403")) break
                    if (queue.isEmpty() && !discovered && (lastErr.startsWith("HTTP 404") || lastErr.startsWith("HTTP 400"))) {
                        discovered = true
                        val fresh = when (provider.secretName) {
                            "geminiKey" -> AiModelResolver.discoverGeminiModels(secret)
                            "groqKey" -> AiModelResolver.discoverGroqModels(secret)
                            else -> emptyList()
                        }
                        fresh.filter { it !in tried }.forEach { queue.addLast(it) }
                    }
                }
            }
            Result.failure(IllegalStateException(lastErr))
        }

    /** Contextual memory retrieval: ranks memories by keyword overlap + recency. */
    private fun selectRelevantMemories(memories: List<MemoryEntry>, query: String): List<MemoryEntry> {
        val now = System.currentTimeMillis()
        val eligible = memories.filter { !it.isPrivate && (it.expiresAtMs == 0L || it.expiresAtMs > now) }
        // Memories are stored newest-first (index 0).
        if (eligible.size <= 10) return eligible
        val tokens = query.lowercase().split(Regex("[^a-z0-9]+")).filter { it.length >= 3 }.toSet()
        if (tokens.isEmpty()) return eligible.take(10)
        return eligible.sortedByDescending { m ->
            val hay = (m.category + " " + m.content).lowercase()
            val hits = tokens.count { hay.contains(it) }
            val recencyBoost = if (m.updatedAtMs > 0L) 0.1 else 0.0
            hits + recencyBoost
        }.take(12)
    }

    private fun buildSystemPrompt(
        userName: String,
        lang: SpeechLanguage,
        memories: List<MemoryEntry>,
        query: String = "",
    ): String {
        val langHint = when (lang) {
            SpeechLanguage.HINGLISH -> "Speak naturally in crisp Hinglish (Roman Hindi + English mix) unless the user asks for pure Hindi or English."
            SpeechLanguage.HINDI -> "Respond clearly in natural Hindi (Devanagari when helpful) matching the user's tone."
            SpeechLanguage.ENGLISH_IN, SpeechLanguage.ENGLISH_US -> "Respond clearly in natural, concise English unless the user speaks Hindi or Hinglish."
        }
        val relevant = selectRelevantMemories(memories, query)
        val memoryBlock = if (relevant.isEmpty()) {
            ""
        } else {
            "\nContextual memory (relevant decisions, preferences & notes):\n" +
                relevant.joinToString("\n") { "- [${it.category}] ${it.content}" }
        }
        val mode = preferences.personalityMode
        return "You are ANSH, a smart personal AI operating assistant built for $userName by Anshu Dubey. " +
            "Active mode: ${mode.label}. ${mode.instruction} Keep spoken-friendly replies concise. " +
            "$langHint$memoryBlock"
    }

    private fun buildProviderChain(): List<ProviderSpec> = listOf(
        ProviderSpec(
            secretName = "geminiKey",
            displayName = "Gemini",
            kind = ProviderKind.GEMINI,
            endpoint = "",
            models = AiModelResolver.geminiCandidates(),
        ),
        ProviderSpec(
            secretName = "groqKey",
            displayName = "Groq",
            kind = ProviderKind.OPENAI_COMPAT,
            endpoint = "https://api.groq.com/openai/v1/chat/completions",
            models = AiModelResolver.groqCandidates(),
        ),
        ProviderSpec(
            secretName = "openrouterKey",
            displayName = "OpenRouter",
            kind = ProviderKind.OPENAI_COMPAT,
            endpoint = "https://openrouter.ai/api/v1/chat/completions",
            models = listOf("openrouter/free", "google/gemini-flash-latest", "openai/gpt-oss-120b"),
        ),
        ProviderSpec(
            secretName = "mistralKey",
            displayName = "Mistral",
            kind = ProviderKind.OPENAI_COMPAT,
            endpoint = "https://api.mistral.ai/v1/chat/completions",
            models = listOf("mistral-small-latest", "mistral-medium-latest"),
        ),
        ProviderSpec(
            secretName = "nvidiaKey",
            displayName = "NVIDIA NIM",
            kind = ProviderKind.OPENAI_COMPAT,
            endpoint = "https://integrate.api.nvidia.com/v1/chat/completions",
            models = listOf("nvidia/nemotron-3.5-lightning", "nvidia/nemotron-3-ultra-550b-a55b"),
        ),
    ).filter { keys.readForRequest(it.secretName) != null }

    private fun callGemini(
        apiKey: String,
        model: String,
        systemPrompt: String,
        history: List<ChatMessage>,
        userText: String,
    ): String {
        val contents = JSONArray()
        history.filter { !it.isError && it.role != MessageRole.SYSTEM }.forEach { msg ->
            contents.put(
                JSONObject()
                    .put("role", if (msg.role == MessageRole.ASSISTANT) "model" else "user")
                    .put("parts", JSONArray().put(JSONObject().put("text", msg.content))),
            )
        }
        contents.put(
            JSONObject()
                .put("role", "user")
                .put("parts", JSONArray().put(JSONObject().put("text", userText))),
        )
        val body = JSONObject()
            .put("system_instruction", JSONObject().put("parts", JSONArray().put(JSONObject().put("text", systemPrompt))))
            .put("contents", contents)
            .toString()

        // Pass key via HTTP header rather than query string so it never lands in URL logs.
        val url = "https://generativelanguage.googleapis.com/v1beta/models/$model:generateContent"
        val raw = postJson(url, body, mapOf("x-goog-api-key" to apiKey))
        val obj = JSONObject(raw)
        val candidates = obj.optJSONArray("candidates") ?: error("No response candidates")
        val parts = candidates.optJSONObject(0)
            ?.optJSONObject("content")
            ?.optJSONArray("parts")
            ?: error("Empty Gemini response")
        return buildString {
            for (i in 0 until parts.length()) {
                val text = parts.optJSONObject(i)?.optString("text").orEmpty()
                if (text.isNotEmpty()) append(text)
            }
        }
    }

    private fun callOpenAiCompat(
        endpoint: String,
        apiKey: String,
        model: String,
        systemPrompt: String,
        history: List<ChatMessage>,
        userText: String,
    ): String {
        val messages = JSONArray()
        messages.put(JSONObject().put("role", "system").put("content", systemPrompt))
        history.filter { !it.isError && it.role != MessageRole.SYSTEM }.forEach { msg ->
            messages.put(
                JSONObject()
                    .put("role", if (msg.role == MessageRole.ASSISTANT) "assistant" else "user")
                    .put("content", msg.content),
            )
        }
        messages.put(JSONObject().put("role", "user").put("content", userText))
        val body = JSONObject()
            .put("model", model)
            .put("messages", messages)
            .toString()
        val raw = postJson(endpoint, body, mapOf("Authorization" to "Bearer $apiKey"))
        val obj = JSONObject(raw)
        return obj.optJSONArray("choices")
            ?.optJSONObject(0)
            ?.optJSONObject("message")
            ?.optString("content")
            ?.trim()
            ?: error("Empty completion")
    }

    private fun postJson(urlString: String, body: String, headers: Map<String, String>): String {
        val conn = (URL(urlString).openConnection() as HttpURLConnection).apply {
            requestMethod = "POST"
            connectTimeout = 15_000
            readTimeout = 25_000
            doOutput = true
            setRequestProperty("Content-Type", "application/json; charset=UTF-8")
            headers.forEach { (k, v) -> setRequestProperty(k, v) }
        }
        return try {
            OutputStreamWriter(conn.outputStream, StandardCharsets.UTF_8).use { writer ->
                writer.write(body)
                writer.flush()
            }
            val code = conn.responseCode
            val stream = if (code in 200..299) conn.inputStream else conn.errorStream
            val text = if (stream != null) {
                BufferedReader(InputStreamReader(stream, StandardCharsets.UTF_8)).use { reader ->
                    val buf = CharArray(8192)
                    val sb = StringBuilder()
                    while (sb.length < 2_000_000) {
                        val n = reader.read(buf)
                        if (n <= 0) break
                        sb.append(buf, 0, minOf(n, 2_000_000 - sb.length))
                    }
                    sb.toString()
                }
            } else {
                ""
            }
            if (code !in 200..299) {
                error(AiModelResolver.extractErrorMessage(code, text))
            }
            text
        } finally {
            conn.disconnect()
        }
    }

    private enum class ProviderKind { GEMINI, OPENAI_COMPAT }

    private data class ProviderSpec(
        val secretName: String,
        val displayName: String,
        val kind: ProviderKind,
        val endpoint: String,
        val models: List<String>,
    )
}
