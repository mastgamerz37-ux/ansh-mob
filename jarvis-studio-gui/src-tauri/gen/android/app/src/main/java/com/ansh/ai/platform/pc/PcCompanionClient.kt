package com.ansh.ai.platform.pc

import android.content.Context
import com.ansh.ai.data.preferences.AnshPreferences
import com.jarvis.phone.AnshNativeFacade
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.io.OutputStreamWriter
import java.net.HttpURLConnection
import java.net.URL
import java.nio.charset.StandardCharsets
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject

data class PcStatusSnapshot(
    val online: Boolean = false,
    val paired: Boolean = false,
    val host: String = "",
    val os: String = "",
    val user: String = "",
    val cpuCount: Int = 0,
    val ramFreeGb: Double = 0.0,
    val ramTotalGb: Double = 0.0,
    val batteryPct: Int = -1,
    val charging: Boolean = false,
    val volumePct: Int = -1,
    val activeWindow: String = "",
    val uptimeSec: Long = 0L,
    val error: String? = null,
)

data class PcActionReply(
    val ok: Boolean,
    val summary: String,
)

/**
 * Authenticated HTTP client talking to `pc-companion/server.mjs` over private LAN / Tailscale.
 * Pairing bearer token is stored strictly in Android Keystore via [AnshNativeFacade].
 */
object PcCompanionClient {
    private const val CONNECT_TIMEOUT_MS = 3_500
    private const val READ_TIMEOUT_MS = 12_000
    private const val MAX_JSON_BYTES = 128 * 1024
    private const val MAX_IMAGE_BYTES = 4 * 1024 * 1024

    fun isPaired(context: Context): Boolean {
        val prefs = AnshPreferences(context)
        return prefs.pcHost.isNotBlank() && !AnshNativeFacade.readPcCompanionToken(context).isNullOrBlank()
    }

    private fun baseUrl(context: Context, overrideHost: String = "", overridePort: Int = 0): String? {
        val prefs = AnshPreferences(context)
        val rawHost = overrideHost.ifBlank { prefs.pcHost }.trim()
            .removePrefix("http://")
            .removePrefix("https://")
            .substringBefore("/")
            .substringBefore(":")
        if (rawHost.isBlank()) return null
        val port = (if (overridePort > 0) overridePort else prefs.pcPort).coerceIn(1, 65535)
        return "http://$rawHost:$port"
    }

    suspend fun pair(
        context: Context,
        host: String,
        port: Int,
        pin: String,
        deviceName: String = "ANSH Android",
    ): PcActionReply = withContext(Dispatchers.IO) {
        val base = baseUrl(context, host, port)
            ?: return@withContext PcActionReply(false, "PC IP address daalo (e.g. 192.168.1.4).")
        val cleanPin = pin.trim()
        if (!Regex("^\\d{6}$").matches(cleanPin)) {
            return@withContext PcActionReply(false, "6-digit Pairing PIN daalo (PC Companion window me dikhta hai).")
        }
        val body = JSONObject()
            .put("pin", cleanPin)
            .put("deviceName", deviceName)
            .toString()
        val res = httpJson("POST", "$base/api/pair", token = null, jsonBody = body)
        res.fold(
            onSuccess = { obj ->
                val token = obj.optString("token")
                if (obj.optBoolean("ok", false) && token.isNotBlank()) {
                    val prefs = AnshPreferences(context)
                    prefs.pcHost = host.trim().removePrefix("http://").removePrefix("https://").substringBefore(":").substringBefore("/")
                    prefs.pcPort = port.coerceIn(1, 65535)
                    prefs.pcPairedName = obj.optString("name", prefs.pcHost)
                    val saved = AnshNativeFacade.savePcCompanionToken(context, token)
                    if (!saved) {
                        PcActionReply(false, "Paired, but Android Keystore failed to store token.")
                    } else {
                        PcActionReply(true, "Connected & paired with ${prefs.pcPairedName}!")
                    }
                } else {
                    PcActionReply(false, obj.optString("error").ifBlank { "Pairing failed." })
                }
            },
            onFailure = { err ->
                PcActionReply(false, "PC unreachable ($base): ${err.message ?: "check start-pc-companion.bat & same Wi-Fi"}")
            },
        )
    }

    fun unpair(context: Context) {
        AnshNativeFacade.clearPcCompanionToken(context)
        AnshPreferences(context).pcPairedName = ""
    }

    suspend fun fetchStatus(context: Context): PcStatusSnapshot = withContext(Dispatchers.IO) {
        val token = AnshNativeFacade.readPcCompanionToken(context)
            ?: return@withContext PcStatusSnapshot(online = false, paired = false, error = "Not paired yet.")
        val base = baseUrl(context)
            ?: return@withContext PcStatusSnapshot(online = false, paired = false, error = "Missing PC IP.")
        val res = httpJson("GET", "$base/api/status", token = token, jsonBody = null)
        res.fold(
            onSuccess = { obj ->
                if (!obj.optBoolean("ok", false)) {
                    PcStatusSnapshot(online = false, paired = true, error = obj.optString("error").ifBlank { "PC status error." })
                } else {
                    PcStatusSnapshot(
                        online = true,
                        paired = true,
                        host = obj.optString("host"),
                        os = obj.optString("os"),
                        user = obj.optString("user"),
                        cpuCount = obj.optInt("cpuCount"),
                        ramFreeGb = obj.optDouble("ramFreeGb", 0.0),
                        ramTotalGb = obj.optDouble("ramTotalGb", 0.0),
                        batteryPct = obj.optInt("batteryPct", -1),
                        charging = obj.optBoolean("charging", false),
                        volumePct = obj.optInt("volumePct", -1),
                        activeWindow = obj.optString("activeWindow"),
                        uptimeSec = obj.optLong("uptimeSec", 0L),
                    )
                }
            },
            onFailure = { err ->
                PcStatusSnapshot(online = false, paired = true, error = err.message ?: "PC offline or server stopped.")
            },
        )
    }

    suspend fun captureScreen(context: Context): Result<ByteArray> = withContext(Dispatchers.IO) {
        val token = AnshNativeFacade.readPcCompanionToken(context)
            ?: return@withContext Result.failure(IllegalStateException("PC paired nahi hai."))
        val base = baseUrl(context)
            ?: return@withContext Result.failure(IllegalStateException("PC IP missing hai."))
        runCatching {
            val conn = (URL("$base/api/screen").openConnection() as HttpURLConnection).apply {
                requestMethod = "GET"
                connectTimeout = CONNECT_TIMEOUT_MS
                readTimeout = READ_TIMEOUT_MS
                setRequestProperty("Authorization", "Bearer $token")
            }
            try {
                val code = conn.responseCode
                if (code !in 200..299) {
                    val errText = conn.errorStream?.let { readBounded(it, 4096).toString(StandardCharsets.UTF_8) }.orEmpty()
                    error(runCatching { JSONObject(errText).optString("error") }.getOrNull()?.takeIf { it.isNotBlank() } ?: "Screen capture HTTP $code")
                }
                readBounded(conn.inputStream, MAX_IMAGE_BYTES)
            } finally {
                conn.disconnect()
            }
        }
    }

    suspend fun openApp(context: Context, app: String): PcActionReply =
        postAction(context, "/api/app", JSONObject().put("app", app.trim().lowercase()))

    suspend fun openUrl(context: Context, url: String): PcActionReply =
        postAction(context, "/api/url", JSONObject().put("url", url.trim()))

    suspend fun volume(context: Context, action: String, value: Int = 0): PcActionReply =
        postAction(context, "/api/volume", JSONObject().put("action", action.trim().lowercase()).put("value", value))

    suspend fun media(context: Context, action: String): PcActionReply =
        postAction(context, "/api/media", JSONObject().put("action", action.trim().lowercase()))

    suspend fun pressKey(context: Context, key: String): PcActionReply =
        postAction(context, "/api/key", JSONObject().put("key", key.trim().lowercase()))

    suspend fun typeText(context: Context, text: String): PcActionReply =
        postAction(context, "/api/type", JSONObject().put("text", text.take(500)))

    suspend fun mouse(context: Context, action: String, nx: Float, ny: Float, delta: Int = -360): PcActionReply =
        postAction(
            context,
            "/api/mouse",
            JSONObject()
                .put("action", action)
                .put("nx", nx.coerceIn(0f, 1f).toDouble())
                .put("ny", ny.coerceIn(0f, 1f).toDouble())
                .put("delta", delta),
        )

    suspend fun power(context: Context, action: String): PcActionReply =
        postAction(context, "/api/power", JSONObject().put("action", action.trim().lowercase()))

    private suspend fun postAction(context: Context, path: String, payload: JSONObject): PcActionReply = withContext(Dispatchers.IO) {
        val token = AnshNativeFacade.readPcCompanionToken(context)
            ?: return@withContext PcActionReply(false, "PC paired nahi hai. PC & TV Devices me IP + PIN se pair karo.")
        val base = baseUrl(context)
            ?: return@withContext PcActionReply(false, "PC IP configure nahi hai.")
        httpJson("POST", "$base$path", token = token, jsonBody = payload.toString()).fold(
            onSuccess = { obj ->
                val ok = obj.optBoolean("ok", false)
                val msg = if (ok) obj.optString("summary").ifBlank { "Done on PC." }
                else obj.optString("error").ifBlank { obj.optString("summary").ifBlank { "PC action failed." } }
                PcActionReply(ok, msg)
            },
            onFailure = { err ->
                PcActionReply(false, "PC offline/error: ${err.message ?: "check start-pc-companion.bat"}")
            },
        )
    }

    private fun httpJson(method: String, urlStr: String, token: String?, jsonBody: String?): Result<JSONObject> = runCatching {
        val conn = (URL(urlStr).openConnection() as HttpURLConnection).apply {
            requestMethod = method
            connectTimeout = CONNECT_TIMEOUT_MS
            readTimeout = READ_TIMEOUT_MS
            setRequestProperty("Accept", "application/json")
            if (!token.isNullOrBlank()) setRequestProperty("Authorization", "Bearer $token")
            if (jsonBody != null) {
                doOutput = true
                setRequestProperty("Content-Type", "application/json; charset=UTF-8")
            }
        }
        try {
            if (jsonBody != null) {
                OutputStreamWriter(conn.outputStream, StandardCharsets.UTF_8).use {
                    it.write(jsonBody)
                    it.flush()
                }
            }
            val code = conn.responseCode
            val stream = if (code in 200..299) conn.inputStream else conn.errorStream
            val raw = stream?.let { readBounded(it, MAX_JSON_BYTES).toString(StandardCharsets.UTF_8) }.orEmpty()
            if (raw.isBlank()) JSONObject().put("ok", code in 200..299).put("error", "HTTP $code")
            else JSONObject(raw)
        } finally {
            conn.disconnect()
        }
    }

    private fun readBounded(stream: InputStream, maxBytes: Int): ByteArray {
        val buf = ByteArray(8192)
        val out = ByteArrayOutputStream()
        var total = 0
        while (total < maxBytes) {
            val n = stream.read(buf, 0, minOf(buf.size, maxBytes - total))
            if (n <= 0) break
            out.write(buf, 0, n)
            total += n
        }
        return out.toByteArray()
    }
}
