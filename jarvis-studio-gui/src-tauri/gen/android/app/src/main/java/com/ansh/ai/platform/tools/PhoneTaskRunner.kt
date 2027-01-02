package com.ansh.ai.platform.tools

import android.content.Context
import android.graphics.BitmapFactory
import android.util.Base64
import com.ansh.ai.data.preferences.AnshPreferences
import com.ansh.ai.data.repository.ChatRepository
import com.ansh.ai.data.repository.SecretKeyRepository
import com.ansh.ai.platform.screen.ScreenShareService
import com.ansh.ai.platform.vision.VisionAnalyzer
import com.ansh.ai.platform.voice.AnshVoiceHub
import com.jarvis.phone.AnshNativeFacade
import kotlinx.coroutines.delay
import org.json.JSONObject

/**
 * Universal multi-step Android UI automation loop that works across EVERY installed app
 * (social, shopping, utility, settings, messaging, finance navigation, custom apps).
 *
 * - Reads live Accessibility tree (+ Gemini Vision screenshot fallback for canvas/low-label UIs).
 * - Checks emergency STOP sequence before every step.
 * - Excludes password fields & pauses right before irreversible final payment/delete/PIN actions.
 */
object PhoneTaskRunner {
    private const val MAX_STEPS = 10

    private val SENSITIVE_FINAL_TAP = Regex(
        "\\b(pay now|confirm pay|confirm payment|proceed to pay|send money|transfer now|place order|complete payment|delete account|factory reset|erase all|enter upi pin|upi pin)\\b",
        RegexOption.IGNORE_CASE,
    )

    suspend fun run(context: Context, goal: String): AnshToolRegistry.ToolResult {
        val cleanGoal = goal.trim()
        if (cleanGoal.isEmpty()) {
            return AnshToolRegistry.ToolResult(false, "Kya kaam karna hai phone par? Poora command batao.")
        }
        val health = runCatching { JSONObject(AnshNativeFacade.getAccessibilityHealthJson(context)) }.getOrNull()
        if (health?.optString("state") != "ACTIVE") {
            return AnshToolRegistry.ToolResult(
                false,
                health?.optString("summary")?.takeIf { it.isNotBlank() }
                    ?: "Accessibility service active nahi hai.",
            )
        }

        val prefs = AnshPreferences(context)
        val chat = ChatRepository(context, prefs)
        val startStopSeq = AnshNativeFacade.stopSequence()
        val history = mutableListOf<String>()
        var lastSig = ""
        var repeatCount = 0

        AnshNativeFacade.updateDynamicIsland(
            context = context,
            visible = true,
            active = true,
            expanded = true,
            status = "working",
            title = "ANSH · Controlling phone",
            body = cleanGoal.take(70),
        )

        try {
            for (step in 1..MAX_STEPS) {
                if (AnshNativeFacade.stopSequence() != startStopSeq) {
                    return AnshToolRegistry.ToolResult(false, "STOP dabane par task turant rok diya (step $step).")
                }

                val summaryJson = runCatching {
                    JSONObject(AnshNativeFacade.readAccessibleScreenSummary(maxNodes = 48))
                }.getOrNull()
                val currentApp = summaryJson?.optString("app").orEmpty()
                val items = summaryJson?.optJSONArray("items")
                val uiLines = buildList {
                    if (items != null) {
                        for (i in 0 until items.length()) {
                            val it = items.optJSONObject(i) ?: continue
                            val lbl = it.optString("label").trim()
                            val flags = buildList {
                                if (it.optBoolean("clickable")) add("btn")
                                if (it.optBoolean("editable")) add("input")
                                if (it.optBoolean("scrollable")) add("scroll")
                            }.joinToString(",")
                            if (lbl.isNotBlank() || it.optBoolean("editable")) {
                                add("- ${lbl.ifBlank { "[input box]" }}${if (flags.isNotEmpty()) " ($flags)" else ""}")
                            }
                        }
                    }
                }.take(40)

                val visionHint = if (uiLines.size < 4) {
                    val bmp = ScreenShareService.instance?.captureSingleFrame()
                        ?: AnshNativeFacade.captureScreenForVisionBase64(2_800L)?.let { b64 ->
                            runCatching {
                                val bytes = Base64.decode(b64, Base64.DEFAULT)
                                BitmapFactory.decodeByteArray(bytes, 0, bytes.size)
                            }.getOrNull()
                        }
                    if (bmp != null) {
                        try {
                            val key = SecretKeyRepository(context).readForRequest("geminiKey")
                            val vis = VisionAnalyzer.analyzeImage(
                                bitmap = bmp,
                                question = "List key visible buttons/inputs with approximate normalized x,y positions (0.0 to 1.0) for goal: $cleanGoal",
                                geminiApiKey = key,
                            )
                            vis.explanation.take(500)
                        } finally {
                            if (!bmp.isRecycled) bmp.recycle()
                        }
                    } else ""
                } else ""

                val prompt = buildString {
                    appendLine("Goal: $cleanGoal")
                    appendLine("Step: $step / $MAX_STEPS")
                    appendLine("Current app: ${currentApp.ifBlank { "unknown" }}")
                    appendLine("History:")
                    if (history.isEmpty()) appendLine("- (none yet)") else history.takeLast(6).forEach { appendLine("- $it") }
                    appendLine("Visible UI elements (passwords excluded):")
                    if (uiLines.isEmpty()) appendLine("- (minimal accessibility labels)") else uiLines.forEach { appendLine(it) }
                    if (visionHint.isNotBlank()) {
                        appendLine("Vision hint:")
                        appendLine(visionHint)
                    }
                    appendLine()
                    appendLine("Reply with STRICT JSON ONLY (no markdown, no backticks), choosing ONE action:")
                    appendLine("""{"action":"open_app","target":"app name","reason":"short reason"}""")
                    appendLine("""{"action":"tap","target":"exact visible label","reason":"short reason"}""")
                    appendLine("""{"action":"tap_xy","x":0.5,"y":0.5,"reason":"short reason"}""")
                    appendLine("""{"action":"type","target":"text to type","submit":true,"reason":"short reason"}""")
                    appendLine("""{"action":"swipe","direction":"up|down|left|right","reason":"short reason"}""")
                    appendLine("""{"action":"global","target":"back|home|recents|notifications|quick_settings","reason":"short reason"}""")
                    appendLine("""{"action":"wait","reason":"waiting for app/network"}""")
                    appendLine("""{"action":"confirm_sensitive","reason":"what final irreversible payment/transfer/delete/PIN step needs user approval"}""")
                    appendLine("""{"action":"done","reason":"concise Hinglish summary of what was completed"}""")
                    appendLine("Rules: Never enter passwords/PINs/OTPs. You may freely open, search & navigate ANY app including payment apps, but return confirm_sensitive immediately BEFORE pressing final Pay/Send Money/Transfer/Place Order/Delete.")
                }

                val rawReply = chat.generateUtilityText(
                    prompt = prompt,
                    systemHint = "You are a precise Android UI controller. Output ONE valid JSON object only.",
                ).getOrElse { err ->
                    return AnshToolRegistry.ToolResult(false, "Planner error (step $step): ${err.message}")
                }

                val cmd = parseActionJson(rawReply)
                    ?: return AnshToolRegistry.ToolResult(false, "UI planner ne valid action nahi diya (step $step): ${rawReply.take(120)}")

                val action = cmd.optString("action").trim().lowercase()
                val target = cmd.optString("target").trim()
                val reason = cmd.optString("reason").trim()

                // Repeat-failure loop breaker so a stuck screen never burns all 10 LLM calls.
                val sig = "$action|$target|${cmd.optDouble("x", -1.0)}|${cmd.optDouble("y", -1.0)}"
                if (sig == lastSig && action != "wait") {
                    repeatCount += 1
                    if (repeatCount >= 2) {
                        return AnshToolRegistry.ToolResult(
                            false,
                            "Same action ('$action $target') baar-baar repeat ho raha tha — task safely rok diya. Screen check karke batao.",
                        )
                    }
                } else {
                    lastSig = sig
                    repeatCount = 0
                }

                AnshNativeFacade.updateDynamicIsland(
                    context = context,
                    visible = true,
                    active = true,
                    expanded = true,
                    status = "working",
                    title = "ANSH · Step $step/$MAX_STEPS",
                    body = reason.ifBlank { "$action $target" }.take(70),
                )

                if (AnshNativeFacade.stopSequence() != startStopSeq) {
                    return AnshToolRegistry.ToolResult(false, "STOP dabane par task rok diya.")
                }

                when (action) {
                    "done" -> {
                        return AnshToolRegistry.ToolResult(true, reason.ifBlank { "Task complete: $cleanGoal" })
                    }
                    "confirm_sensitive" -> {
                        return AnshToolRegistry.ToolResult(
                            true,
                            "Screen ready hai! Safety ke liye final sensitive step ($reason) tum khud confirm/tap kar do.",
                        )
                    }
                    "open_app" -> {
                        val apps = AnshNativeFacade.getInstalledLaunchableApps(context)
                        val match = apps.firstOrNull { (label, _) -> label.equals(target, ignoreCase = true) }
                            ?: apps.firstOrNull { (label, pkg) ->
                                label.contains(target, ignoreCase = true) || pkg.contains(target, ignoreCase = true)
                            }
                        if (match == null) {
                            history.add("open_app('$target') -> NOT FOUND")
                        } else {
                            val ok = AnshNativeFacade.launchAppByPackage(context, match.second)
                            history.add("open_app('${match.first}') -> ${if (ok) "OK" else "FAILED"}")
                            delay(900L)
                        }
                    }
                    "tap" -> {
                        if (SENSITIVE_FINAL_TAP.containsMatchIn(target) || SENSITIVE_FINAL_TAP.containsMatchIn(reason)) {
                            return AnshToolRegistry.ToolResult(
                                true,
                                "Final sensitive step ('$target') tak pahunch gaya — safety ke liye isse tum khud tap kar do.",
                            )
                        }
                        val r = JSONObject(AnshNativeFacade.tapScreenElementByQuery(target, 4_000L))
                        history.add("tap('$target') -> ${r.optString("summary")}")
                        delay(550L)
                    }
                    "tap_xy" -> {
                        if (SENSITIVE_FINAL_TAP.containsMatchIn(reason) || SENSITIVE_FINAL_TAP.containsMatchIn(target)) {
                            return AnshToolRegistry.ToolResult(
                                true,
                                "Safety ke liye final sensitive tap ($reason) tum khud confirm/tap kar do.",
                            )
                        }
                        val x = cmd.optDouble("x", 0.5).toFloat().coerceIn(0.02f, 0.98f)
                        val y = cmd.optDouble("y", 0.5).toFloat().coerceIn(0.02f, 0.98f)
                        val r = JSONObject(AnshNativeFacade.tapNormalizedScreen(context, x, y, longPress = false))
                        history.add("tap_xy($x,$y) -> ${r.optString("summary")}")
                        delay(550L)
                    }
                    "type" -> {
                        if (SENSITIVE_FINAL_TAP.containsMatchIn(reason)) {
                            return AnshToolRegistry.ToolResult(
                                true,
                                "Sensitive field ($reason) safety ke liye tum khud enter karo.",
                            )
                        }
                        val submit = cmd.optBoolean("submit", true)
                        val r = JSONObject(AnshNativeFacade.typeIntoScreenField(target, submitEnter = submit))
                        history.add("type('$target') -> ${r.optString("summary")}")
                        delay(650L)
                    }
                    "swipe" -> {
                        val dir = cmd.optString("direction", "up")
                        val r = JSONObject(AnshNativeFacade.swipeScreenByDirection(context, dir))
                        history.add("swipe($dir) -> ${r.optString("summary")}")
                        delay(500L)
                    }
                    "global" -> {
                        val r = JSONObject(AnshNativeFacade.runGlobalActionFast(context, target))
                        history.add("global($target) -> ${r.optString("summary")}")
                        delay(450L)
                    }
                    "wait" -> {
                        history.add("wait")
                        delay(800L)
                    }
                    else -> {
                        history.add("unknown($action)")
                    }
                }
            }
            return AnshToolRegistry.ToolResult(
                true,
                "Max $MAX_STEPS steps complete hue. Last action: ${history.lastOrNull().orEmpty()}. Check screen & bolo agar aage continue karna ho.",
            )
        } finally {
            if (!AnshVoiceHub.isLiveReady()) {
                AnshNativeFacade.updateDynamicIsland(context, false, false, false, "idle", "", "")
            }
        }
    }

    private fun parseActionJson(raw: String): JSONObject? {
        val cleaned = raw.trim()
            .removePrefix("```json")
            .removePrefix("```")
            .removeSuffix("```")
            .trim()
        val start = cleaned.indexOf('{')
        val end = cleaned.lastIndexOf('}')
        if (start < 0 || end <= start) return null
        return runCatching { JSONObject(cleaned.substring(start, end + 1)) }.getOrNull()
    }
}
