package com.ansh.ai.features.camera

import android.graphics.Bitmap
import android.graphics.Bitmap.CompressFormat
import android.graphics.Matrix
import android.os.SystemClock
import androidx.camera.core.Camera
import androidx.camera.core.CameraSelector
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.ImageCapture
import androidx.camera.core.ImageCaptureException
import androidx.camera.core.ImageProxy
import androidx.camera.core.Preview
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.view.PreviewView
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.Send
import androidx.compose.material.icons.rounded.CameraAlt
import androidx.compose.material.icons.rounded.Cameraswitch
import androidx.compose.material.icons.rounded.DocumentScanner
import androidx.compose.material.icons.rounded.FlashOff
import androidx.compose.material.icons.rounded.FlashOn
import androidx.compose.material.icons.rounded.Mic
import androidx.compose.material.icons.rounded.Stop
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.ansh.ai.core.components.AnshBrandPill
import com.ansh.ai.core.components.AnshSurfaceCard
import com.ansh.ai.core.components.AnshTopBar
import com.ansh.ai.core.theme.AnshAmber
import com.ansh.ai.core.theme.AnshError
import com.ansh.ai.core.theme.AnshLavender
import com.ansh.ai.data.models.AnshUiState
import com.ansh.ai.data.models.VoiceSnapshot
import com.ansh.ai.data.models.VoiceState
import com.ansh.ai.platform.voice.AnshVoiceHub
import java.io.ByteArrayOutputStream
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicLong

/**
 * Unified Gemini Live Camera Vision screen:
 * - Opens straight into Live Voice + Camera streaming (zero typing required!)
 * - Streams throttled ~1 FPS 640px JPEG frames directly into the SINGLE shared Gemini Live voice session
 * - Optional OCR snapshot / typed question routes through the exact same Live Voice session (no second voice).
 */
@Composable
fun CameraAssistantScreen(
    uiState: AnshUiState,
    voiceState: VoiceSnapshot,
    onBack: () -> Unit,
    onRequestCameraPermission: () -> Unit,
    onRequestMicPermission: () -> Unit,
    onToggleLiveVoice: () -> Unit,
    onEnsureLiveVoice: () -> Unit,
    onAnalyzeBitmap: (Bitmap, String, Boolean) -> Unit,
) {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    var lensFacing by remember { mutableIntStateOf(CameraSelector.LENS_FACING_BACK) }
    var flashOn by remember { mutableStateOf(false) }
    var showTypeBar by remember { mutableStateOf(false) }
    var question by remember { mutableStateOf("") }
    var imageCapture by remember { mutableStateOf<ImageCapture?>(null) }
    var camera by remember { mutableStateOf<Camera?>(null) }
    var cameraProvider by remember { mutableStateOf<ProcessCameraProvider?>(null) }
    var bindError by remember { mutableStateOf<String?>(null) }

    val previewView = remember { PreviewView(context) }
    val analysisExecutor = remember { Executors.newSingleThreadExecutor() }
    val lastSentMs = remember { AtomicLong(0L) }
    val liveActive = voiceState.isLiveConnected && voiceState.state != VoiceState.IDLE && voiceState.state != VoiceState.ERROR

    // Auto-start the single unified Gemini Live session ONLY from IDLE/ERROR (never double-fire while CONNECTING).
    LaunchedEffect(uiState.permissions.camera, uiState.permissions.microphone) {
        if (uiState.permissions.camera && uiState.permissions.microphone &&
            (voiceState.state == VoiceState.IDLE || voiceState.state == VoiceState.ERROR)
        ) {
            onEnsureLiveVoice()
        }
    }

    val captureAndAnalyze: () -> Unit = {
        val cap = imageCapture
        if (cap != null) {
            cap.takePicture(
                ContextCompat.getMainExecutor(context),
                object : ImageCapture.OnImageCapturedCallback() {
                    override fun onCaptureSuccess(image: ImageProxy) {
                        val bmp = runCatching { imageProxyToBitmap(image) }.getOrNull()
                        image.close()
                        if (bmp != null) {
                            onAnalyzeBitmap(
                                bmp,
                                question.trim().ifBlank {
                                    "Look closely at this camera photo and tell me naturally in Hinglish what you see (like 'Haan, mujhe camera me ... dikh raha hai')."
                                },
                                true,
                            )
                        }
                    }

                    override fun onError(exception: ImageCaptureException) {
                        bindError = exception.message ?: "Capture failed."
                    }
                },
            )
        }
    }

    LaunchedEffect(uiState.permissions.camera, lensFacing) {
        if (!uiState.permissions.camera) return@LaunchedEffect
        val future = ProcessCameraProvider.getInstance(context)
        future.addListener({
            runCatching {
                val provider = future.get()
                cameraProvider = provider
                val preview = Preview.Builder().build().also {
                    it.setSurfaceProvider(previewView.surfaceProvider)
                }
                val capture = ImageCapture.Builder()
                    .setCaptureMode(ImageCapture.CAPTURE_MODE_MINIMIZE_LATENCY)
                    .build()
                val analyzer = ImageAnalysis.Builder()
                    .setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST)
                    .setOutputImageFormat(ImageAnalysis.OUTPUT_IMAGE_FORMAT_RGBA_8888)
                    .build()
                    .also { analysis ->
                        analysis.setAnalyzer(analysisExecutor) { proxy ->
                            try {
                                val now = SystemClock.elapsedRealtime()
                                if (AnshVoiceHub.isLiveReady() && now - lastSentMs.get() >= 1_000L) {
                                    lastSentMs.set(now)
                                    val bmp = runCatching { imageProxyToBitmap(proxy) }.getOrNull()
                                    if (bmp != null) {
                                        val jpeg = try {
                                            encodeJpeg(bmp, maxDim = 640, quality = 58)
                                        } finally {
                                            if (!bmp.isRecycled) bmp.recycle()
                                        }
                                        if (jpeg != null) {
                                            val ok = AnshVoiceHub.sendRealtimeImageFrame(jpeg)
                                            AnshVoiceHub.setCameraStreaming(ok)
                                        }
                                    }
                                } else if (!AnshVoiceHub.isLiveReady()) {
                                    AnshVoiceHub.setCameraStreaming(false)
                                }
                            } finally {
                                proxy.close()
                            }
                        }
                    }
                val selector = CameraSelector.Builder().requireLensFacing(lensFacing).build()
                provider.unbindAll()
                val bound = provider.bindToLifecycle(lifecycleOwner, selector, preview, capture, analyzer)
                camera = bound
                imageCapture = capture
                bound.cameraControl.enableTorch(flashOn && lensFacing == CameraSelector.LENS_FACING_BACK)
                bindError = null
            }.onFailure { err ->
                bindError = err.message ?: "Camera unavailable."
            }
        }, ContextCompat.getMainExecutor(context))
    }

    DisposableEffect(Unit) {
        onDispose {
            AnshVoiceHub.setCameraStreaming(false)
            runCatching { cameraProvider?.unbindAll() }
            cameraProvider = null
            runCatching { analysisExecutor.shutdownNow() }
        }
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .navigationBarsPadding(),
    ) {
        AnshTopBar(
            title = "Camera Vision",
            subtitle = if (liveActive) "ANSH is seeing your camera live." else "Tap mic and talk — no typing needed.",
            breadcrumb = if (lensFacing == CameraSelector.LENS_FACING_BACK) "GEMINI LIVE / REAR" else "GEMINI LIVE / FRONT",
            onBack = onBack,
            trailing = {
                AnshBrandPill(
                    active = uiState.permissions.camera && liveActive,
                    label = when {
                        !uiState.permissions.camera -> "CAMERAX"
                        liveActive -> "LIVE VISION"
                        else -> "READY"
                    },
                )
            },
        )

        if (!uiState.permissions.camera) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 20.dp, vertical = 24.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                AnshSurfaceCard {
                    Text("Camera permission required", style = MaterialTheme.typography.titleMedium)
                    Spacer(Modifier.height(6.dp))
                    Text(
                        "ANSH opens the camera only while you are on this screen and streams frames only during your active Gemini Live session.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Spacer(Modifier.height(14.dp))
                    Button(onClick = onRequestCameraPermission) {
                        Text("Allow Camera")
                    }
                }
            }
            return
        }

        Column(
            modifier = Modifier
                .weight(1f)
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 20.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            // Viewfinder with amber L-shaped corner brackets
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(340.dp)
                    .clip(RoundedCornerShape(26.dp))
                    .background(Color(0xFF0A0B0D)),
            ) {
                AndroidView(factory = { previewView }, modifier = Modifier.fillMaxSize())

                Canvas(
                    modifier = Modifier
                        .align(Alignment.Center)
                        .size(width = 176.dp, height = 166.dp),
                ) {
                    val len = 26.dp.toPx()
                    val stroke = 2.6.dp.toPx()
                    val w = size.width
                    val h = size.height
                    drawLine(AnshAmber, Offset(0f, 0f), Offset(len, 0f), strokeWidth = stroke, cap = StrokeCap.Round)
                    drawLine(AnshAmber, Offset(0f, 0f), Offset(0f, len), strokeWidth = stroke, cap = StrokeCap.Round)
                    drawLine(AnshAmber, Offset(w, 0f), Offset(w - len, 0f), strokeWidth = stroke, cap = StrokeCap.Round)
                    drawLine(AnshAmber, Offset(w, 0f), Offset(w, len), strokeWidth = stroke, cap = StrokeCap.Round)
                    drawLine(AnshAmber, Offset(0f, h), Offset(len, h), strokeWidth = stroke, cap = StrokeCap.Round)
                    drawLine(AnshAmber, Offset(0f, h), Offset(0f, h - len), strokeWidth = stroke, cap = StrokeCap.Round)
                    drawLine(AnshAmber, Offset(w, h), Offset(w - len, h), strokeWidth = stroke, cap = StrokeCap.Round)
                    drawLine(AnshAmber, Offset(w, h), Offset(w, h - len), strokeWidth = stroke, cap = StrokeCap.Round)
                }

                // Status pill
                Surface(
                    shape = RoundedCornerShape(999.dp),
                    color = Color(0xCC101114),
                    border = BorderStroke(1.dp, if (liveActive) AnshAmber.copy(alpha = 0.65f) else Color(0x33FFFFFF)),
                    modifier = Modifier
                        .align(Alignment.TopStart)
                        .padding(14.dp),
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.CameraAlt,
                            contentDescription = null,
                            tint = if (liveActive) AnshAmber else Color.White,
                            modifier = Modifier.size(14.dp),
                        )
                        Text(
                            text = if (liveActive) "LIVE  ·  1 FPS" else "PREVIEW  ·  1×",
                            style = MaterialTheme.typography.labelSmall.copy(
                                fontFamily = FontFamily.Monospace,
                                letterSpacing = 1.sp,
                            ),
                            color = Color.White,
                        )
                    }
                }

                if (lensFacing == CameraSelector.LENS_FACING_BACK) {
                    Surface(
                        shape = CircleShape,
                        color = Color(0xCC101114),
                        border = BorderStroke(1.dp, Color(0x33FFFFFF)),
                        modifier = Modifier
                            .align(Alignment.TopEnd)
                            .padding(14.dp)
                            .size(40.dp),
                    ) {
                        IconButton(onClick = {
                            flashOn = !flashOn
                            camera?.cameraControl?.enableTorch(flashOn)
                        }) {
                            Icon(
                                imageVector = if (flashOn) Icons.Rounded.FlashOn else Icons.Rounded.FlashOff,
                                contentDescription = "Toggle flash",
                                tint = if (flashOn) AnshAmber else Color.White,
                                modifier = Modifier.size(18.dp),
                            )
                        }
                    }
                }

                Surface(
                    shape = CircleShape,
                    color = Color(0xCC101114),
                    border = BorderStroke(1.dp, Color(0x33FFFFFF)),
                    modifier = Modifier
                        .align(Alignment.BottomEnd)
                        .padding(14.dp)
                        .size(44.dp),
                ) {
                    IconButton(onClick = {
                        flashOn = false
                        lensFacing = if (lensFacing == CameraSelector.LENS_FACING_BACK) {
                            CameraSelector.LENS_FACING_FRONT
                        } else {
                            CameraSelector.LENS_FACING_BACK
                        }
                    }) {
                        Icon(
                            imageVector = Icons.Rounded.Cameraswitch,
                            contentDescription = "Switch camera",
                            tint = Color.White,
                            modifier = Modifier.size(20.dp),
                        )
                    }
                }
            }

            // Primary hands-free control: ONE Gemini Live Voice button (zero typing required!)
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Surface(
                    onClick = {
                        if (!uiState.permissions.microphone) {
                            onRequestMicPermission()
                        } else {
                            onToggleLiveVoice()
                        }
                    },
                    shape = RoundedCornerShape(999.dp),
                    color = if (liveActive) Color(0xFF3A1D1D) else AnshAmber,
                    border = BorderStroke(
                        1.dp,
                        if (liveActive) AnshError.copy(alpha = 0.65f) else AnshAmber,
                    ),
                    modifier = Modifier
                        .weight(1f)
                        .height(54.dp),
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 18.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.Center,
                    ) {
                        Icon(
                            imageVector = if (liveActive) Icons.Rounded.Stop else Icons.Rounded.Mic,
                            contentDescription = null,
                            tint = if (liveActive) AnshError else Color(0xFF161106),
                            modifier = Modifier.size(22.dp),
                        )
                        Spacer(Modifier.width(8.dp))
                        Text(
                            text = when {
                                !uiState.permissions.microphone -> "Allow Mic to Talk"
                                liveActive -> when (voiceState.state) {
                                    VoiceState.SPEAKING -> "ANSH speaking · Stop"
                                    VoiceState.GENERATING_AUDIO -> "Thinking · Stop"
                                    else -> "Listening live · Stop"
                                }
                                else -> "Talk live with camera"
                            },
                            style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold),
                            color = if (liveActive) Color.White else Color(0xFF161106),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
                Surface(
                    onClick = captureAndAnalyze,
                    enabled = !uiState.cameraAnalysis.isAnalyzing,
                    shape = CircleShape,
                    color = MaterialTheme.colorScheme.surfaceVariant,
                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
                    modifier = Modifier.size(54.dp),
                ) {
                    Box(contentAlignment = Alignment.Center) {
                        if (uiState.cameraAnalysis.isAnalyzing) {
                            CircularProgressIndicator(modifier = Modifier.size(18.dp), strokeWidth = 2.dp, color = AnshAmber)
                        } else {
                            Icon(
                                imageVector = Icons.Rounded.DocumentScanner,
                                contentDescription = "Snapshot OCR",
                                tint = AnshLavender,
                                modifier = Modifier.size(22.dp),
                            )
                        }
                    }
                }
            }

            // Optional type bar (collapsed by default — no typing needed!)
            OutlinedButton(
                onClick = { showTypeBar = !showTypeBar },
                modifier = Modifier.fillMaxWidth(),
            ) {
                Text(if (showTypeBar) "Hide typed question" else "Type a question instead (optional)")
            }

            AnimatedVisibility(visible = showTypeBar) {
                Surface(
                    shape = RoundedCornerShape(999.dp),
                    color = MaterialTheme.colorScheme.surfaceVariant,
                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(start = 14.dp, end = 6.dp, top = 4.dp, bottom = 4.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        OutlinedTextField(
                            value = question,
                            onValueChange = { question = it },
                            placeholder = {
                                Text("Optional: ask about this frame", color = MaterialTheme.colorScheme.onSurfaceVariant)
                            },
                            singleLine = true,
                            colors = OutlinedTextFieldDefaults.colors(
                                focusedBorderColor = Color.Transparent,
                                unfocusedBorderColor = Color.Transparent,
                                focusedContainerColor = Color.Transparent,
                                unfocusedContainerColor = Color.Transparent,
                            ),
                            modifier = Modifier.weight(1f),
                        )
                        Surface(
                            onClick = captureAndAnalyze,
                            enabled = !uiState.cameraAnalysis.isAnalyzing,
                            shape = CircleShape,
                            color = AnshAmber,
                            modifier = Modifier.size(44.dp),
                        ) {
                            Box(contentAlignment = Alignment.Center) {
                                Icon(
                                    imageVector = Icons.AutoMirrored.Rounded.Send,
                                    contentDescription = "Send snapshot",
                                    tint = Color(0xFF161106),
                                    modifier = Modifier.size(20.dp),
                                )
                            }
                        }
                    }
                }
            }

            bindError?.let {
                Text(it, style = MaterialTheme.typography.bodySmall, color = AnshError)
            }
            voiceState.errorMessage?.let {
                Text(it, style = MaterialTheme.typography.bodySmall, color = AnshError)
            }

            // Live Gemini transcript + OCR card
            AnshSurfaceCard(contentPadding = 16.dp) {
                Text(
                    text = "ANSH  ·  LIVE VOICE TRANSCRIPT",
                    style = MaterialTheme.typography.labelSmall.copy(
                        fontFamily = FontFamily.Monospace,
                        letterSpacing = 1.2.sp,
                    ),
                    color = AnshAmber,
                )
                Spacer(Modifier.height(6.dp))
                val liveReply = voiceState.lastSpokenReply.ifBlank { uiState.cameraAnalysis.lastAnswer }
                val youSaid = voiceState.partialTranscript
                if (youSaid.isNotBlank()) {
                    Text(
                        text = "You: $youSaid",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Spacer(Modifier.height(4.dp))
                }
                Text(
                    text = when {
                        uiState.cameraAnalysis.isAnalyzing -> "Scanning frame & sending to Gemini Live..."
                        liveReply.isNotBlank() -> liveReply
                        liveActive -> "Camera live hai! Bas bolo — 'Ye kya hai?', 'Isko padho', ya 'Explain karo'."
                        else -> "Just point the camera and speak. Same single Gemini Live voice answers."
                    },
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurface,
                )

                if (uiState.cameraAnalysis.lastOcrText.isNotBlank()) {
                    Spacer(Modifier.height(12.dp))
                    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant, thickness = 1.dp)
                    Spacer(Modifier.height(10.dp))
                    Text(
                        text = "OCR  ·  DETECTED TEXT",
                        style = MaterialTheme.typography.labelSmall.copy(
                            fontFamily = FontFamily.Monospace,
                            letterSpacing = 1.2.sp,
                        ),
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Spacer(Modifier.height(4.dp))
                    Text(
                        text = uiState.cameraAnalysis.lastOcrText,
                        style = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace),
                        color = AnshLavender,
                    )
                }
                uiState.cameraAnalysis.error?.let {
                    Spacer(Modifier.height(8.dp))
                    Text(it, style = MaterialTheme.typography.bodySmall, color = AnshError)
                }
            }
            Spacer(Modifier.height(12.dp))
        }
    }
}

private fun imageProxyToBitmap(image: ImageProxy): Bitmap {
    val raw = image.toBitmap()
    val rot = image.imageInfo.rotationDegrees
    if (rot == 0) return raw
    val m = Matrix().apply { postRotate(rot.toFloat()) }
    return try {
        val rotated = Bitmap.createBitmap(raw, 0, 0, raw.width, raw.height, m, true)
        if (rotated !== raw) raw.recycle()
        rotated
    } catch (t: Throwable) {
        if (!raw.isRecycled) raw.recycle()
        throw t
    }
}

private fun encodeJpeg(source: Bitmap, maxDim: Int, quality: Int): ByteArray? = runCatching {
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
            scaled.compress(CompressFormat.JPEG, quality, out)
            out.toByteArray()
        }
    } finally {
        if (scaled !== source && !scaled.isRecycled) scaled.recycle()
    }
}.getOrNull()
