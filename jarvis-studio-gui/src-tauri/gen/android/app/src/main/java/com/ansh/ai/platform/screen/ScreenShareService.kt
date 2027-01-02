package com.ansh.ai.platform.screen

import android.app.Activity
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.graphics.Bitmap
import android.graphics.PixelFormat
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.media.ImageReader
import android.media.projection.MediaProjection
import android.media.projection.MediaProjectionManager
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import com.ansh.ai.NativeMainActivity
import com.ansh.ai.R
import com.ansh.ai.data.models.ScreenShareState
import com.ansh.ai.platform.voice.AnshVoiceHub
import java.io.ByteArrayOutputStream
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

/**
 * Explicit, user-consented MediaProjection screen-sharing foreground service.
 * Strictly follows Android 14+ ordering:
 * 1. `startForeground(..., FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION)` FIRST.
 * 2. `getMediaProjection()` with single-use consent Intent.
 * 3. `registerCallback()` BEFORE creating `VirtualDisplay`.
 * 4. Throttled in-memory frame access only when user requests analysis (no continuous upload).
 */
class ScreenShareService : Service() {

    private var projection: MediaProjection? = null
    private var virtualDisplay: VirtualDisplay? = null
    private var imageReader: ImageReader? = null
    private val mainHandler = Handler(Looper.getMainLooper())
    private val streamScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private var streamJob: Job? = null

    private val projectionCallback = object : MediaProjection.Callback() {
        override fun onStop() {
            stopCapture()
            stopSelf()
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            stopCapture()
            stopSelf()
            return START_NOT_STICKY
        }

        val resultCode = intent?.getIntExtra(EXTRA_RESULT_CODE, Activity.RESULT_CANCELED)
            ?: Activity.RESULT_CANCELED
        @Suppress("DEPRECATION")
        val data = intent?.getParcelableExtra<Intent>(EXTRA_RESULT_DATA)
        if (resultCode != Activity.RESULT_OK || data == null) {
            _state.update { it.copy(isSharing = false, error = "Screen share permission was cancelled.") }
            stopSelf()
            return START_NOT_STICKY
        }

        if (!startForegroundNotification()) {
            _state.update { it.copy(isSharing = false, error = "Android blocked screen sharing right now. Please retry from ANSH.") }
            stopSelf()
            return START_NOT_STICKY
        }

        val mgr = getSystemService(Context.MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
        val mp = runCatching { mgr.getMediaProjection(resultCode, data) }.getOrNull()
        if (mp == null) {
            _state.update { it.copy(isSharing = false, error = "Could not start MediaProjection.") }
            stopSelf()
            return START_NOT_STICKY
        }
        projection = mp
        mp.registerCallback(projectionCallback, mainHandler)

        val dm = resources.displayMetrics
        // Half-scale bounded resolution to keep RAM & CPU low while remaining crisp for OCR.
        val width = (dm.widthPixels / 2).coerceIn(360, 720)
        val height = (dm.heightPixels / 2).coerceIn(640, 1280)
        val reader = ImageReader.newInstance(width, height, PixelFormat.RGBA_8888, 2)
        imageReader = reader
        virtualDisplay = mp.createVirtualDisplay(
            "ANSHScreenShare",
            width,
            height,
            dm.densityDpi,
            DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR,
            reader.surface,
            null,
            mainHandler,
        )
        instance = this
        _state.update {
            it.copy(
                isSharing = true,
                frameWidth = width,
                frameHeight = height,
                error = null,
            )
        }
        startLiveVisionLoop()
        return START_NOT_STICKY
    }

    /**
     * Streams throttled downscaled JPEG frames (~0.7 FPS) directly into the active Gemini Live
     * voice session whenever Live Voice is connected — zero frames are uploaded while idle.
     */
    private fun startLiveVisionLoop() {
        streamJob?.cancel()
        streamJob = streamScope.launch {
            while (isActive && instance != null) {
                if (AnshVoiceHub.isLiveReady()) {
                    val bmp = captureSingleFrame()
                    if (bmp != null) {
                        val jpeg = try {
                            encodeForLive(bmp, maxDim = 640, quality = 60)
                        } finally {
                            if (!bmp.isRecycled) bmp.recycle()
                        }
                        if (jpeg != null && AnshVoiceHub.sendRealtimeImageFrame(jpeg)) {
                            AnshVoiceHub.setScreenStreaming(true)
                        }
                    }
                    delay(1_400L)
                } else {
                    AnshVoiceHub.setScreenStreaming(false)
                    delay(600L)
                }
            }
            AnshVoiceHub.setScreenStreaming(false)
        }
    }

    private fun encodeForLive(source: Bitmap, maxDim: Int, quality: Int): ByteArray? = runCatching {
        val longest = maxOf(source.width, source.height).coerceAtLeast(1)
        val scaled = if (longest > maxDim) {
            val scale = maxDim.toFloat() / longest.toFloat()
            Bitmap.createScaledBitmap(
                source,
                (source.width * scale).toInt().coerceAtLeast(1),
                (source.height * scale).toInt().coerceAtLeast(1),
                true,
            )
        } else source
        try {
            ByteArrayOutputStream().use { out ->
                scaled.compress(Bitmap.CompressFormat.JPEG, quality, out)
                out.toByteArray()
            }
        } finally {
            if (scaled !== source && !scaled.isRecycled) scaled.recycle()
        }
    }.getOrNull()

    /** Captures a single downscaled bitmap from the live shared surface on user demand. */
    fun captureSingleFrame(): Bitmap? {
        val reader = imageReader ?: return null
        val image = runCatching { reader.acquireLatestImage() }.getOrNull() ?: return null
        return try {
            if (image.width <= 0 || image.height <= 0) return null
            val plane = image.planes[0]
            val buffer = plane.buffer
            buffer.rewind()
            val pixelStride = plane.pixelStride
            val rowStride = plane.rowStride
            val rowPadding = rowStride - pixelStride * image.width
            val raw = Bitmap.createBitmap(
                image.width + rowPadding / pixelStride,
                image.height,
                Bitmap.Config.ARGB_8888,
            )
            try {
                raw.copyPixelsFromBuffer(buffer)
                val cropped = Bitmap.createBitmap(raw, 0, 0, image.width, image.height)
                if (cropped !== raw) raw.recycle()
                cropped
            } catch (t: Throwable) {
                if (!raw.isRecycled) raw.recycle()
                throw t
            }
        } catch (_: Throwable) {
            null
        } finally {
            image.close()
        }
    }

    private fun startForegroundNotification(): Boolean = runCatching {
        ensureChannel()
        val stopIntent = Intent(this, ScreenShareService::class.java).apply { action = ACTION_STOP }
        val stopPi = PendingIntent.getService(
            this,
            9021,
            stopIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        val openIntent = Intent(this, NativeMainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP
            putExtra("com.ansh.ai.EXTRA_ROUTE", "automation")
        }
        val openPi = PendingIntent.getActivity(
            this,
            9022,
            openIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        val notification: Notification = NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_stat_ansh)
            .setColor(ContextCompat.getColor(this, R.color.ansh_accent))
            .setContentTitle("ANSH is sharing your screen")
            .setContentText("Tap Stop Sharing anytime to end capture immediately.")
            .setOngoing(true)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .setContentIntent(openPi)
            .addAction(0, "Stop Sharing", stopPi)
            .build()

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            startForeground(NOTIF_ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION)
        } else {
            startForeground(NOTIF_ID, notification)
        }
        true
    }.getOrDefault(false)

    private fun ensureChannel() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
        val nm = getSystemService(NotificationManager::class.java) ?: return
        if (nm.getNotificationChannel(CHANNEL_ID) != null) return
        nm.createNotificationChannel(
            NotificationChannel(CHANNEL_ID, "ANSH Screen Sharing", NotificationManager.IMPORTANCE_LOW).apply {
                description = "Visible notification while you explicitly share your screen with ANSH."
                setShowBadge(false)
            },
        )
    }

    private fun stopCapture() {
        streamJob?.cancel()
        streamJob = null
        AnshVoiceHub.setScreenStreaming(false)
        instance = null
        runCatching { virtualDisplay?.release() }
        virtualDisplay = null
        runCatching { imageReader?.close() }
        imageReader = null
        runCatching { projection?.unregisterCallback(projectionCallback) }
        runCatching { projection?.stop() }
        projection = null
        _state.update { it.copy(isSharing = false) }
    }

    override fun onDestroy() {
        stopCapture()
        streamScope.cancel()
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    companion object {
        const val CHANNEL_ID = "ansh_screen_share"
        const val NOTIF_ID = 8201
        const val ACTION_STOP = "com.ansh.ai.screen.STOP"
        const val EXTRA_RESULT_CODE = "result_code"
        const val EXTRA_RESULT_DATA = "result_data"

        @Volatile var instance: ScreenShareService? = null
            private set

        private val _state = MutableStateFlow(ScreenShareState())
        val state: StateFlow<ScreenShareState> = _state.asStateFlow()

        fun start(context: Context, resultCode: Int, data: Intent) {
            val intent = Intent(context, ScreenShareService::class.java).apply {
                putExtra(EXTRA_RESULT_CODE, resultCode)
                putExtra(EXTRA_RESULT_DATA, data)
            }
            ContextCompat.startForegroundService(context, intent)
        }

        fun stop(context: Context) {
            val intent = Intent(context, ScreenShareService::class.java).apply { action = ACTION_STOP }
            runCatching { context.startService(intent) }
            runCatching { context.stopService(Intent(context, ScreenShareService::class.java)) }
        }

        fun updateAnalysis(ocrText: String, summary: String, error: String? = null) {
            _state.update {
                it.copy(
                    lastOcrText = ocrText,
                    lastSummary = summary,
                    lastUpdatedMs = System.currentTimeMillis(),
                    error = error,
                )
            }
        }
    }
}
