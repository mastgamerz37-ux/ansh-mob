package com.ansh.ai.features.devices

import android.graphics.BitmapFactory
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.automirrored.rounded.KeyboardArrowLeft
import androidx.compose.material.icons.automirrored.rounded.KeyboardArrowRight
import androidx.compose.material.icons.automirrored.rounded.Send
import androidx.compose.material.icons.automirrored.rounded.VolumeDown
import androidx.compose.material.icons.automirrored.rounded.VolumeOff
import androidx.compose.material.icons.automirrored.rounded.VolumeUp
import androidx.compose.material.icons.rounded.Cast
import androidx.compose.material.icons.rounded.Computer
import androidx.compose.material.icons.rounded.Home
import androidx.compose.material.icons.rounded.KeyboardArrowDown
import androidx.compose.material.icons.rounded.KeyboardArrowUp
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.PowerSettingsNew
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.SkipNext
import androidx.compose.material.icons.rounded.SkipPrevious
import androidx.compose.material.icons.rounded.Tv
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.ansh.ai.core.components.AnshIconBadge
import com.ansh.ai.core.components.AnshSectionLabel
import com.ansh.ai.core.components.AnshStatusChip
import com.ansh.ai.core.components.AnshSurfaceCard
import com.ansh.ai.core.components.AnshTopBar
import com.ansh.ai.core.theme.AnshAmber
import com.ansh.ai.core.theme.AnshAmberBorder
import com.ansh.ai.core.theme.AnshAmberDim
import com.ansh.ai.core.theme.AnshError
import com.ansh.ai.core.theme.AnshLavender
import com.ansh.ai.core.theme.AnshLavenderDim
import com.ansh.ai.data.models.AnshUiState
import com.ansh.ai.platform.pc.PcStatusSnapshot
import kotlinx.coroutines.delay

/**
 * Full PC Companion Control Deck + Android TV Remote + Wake-on-LAN screen.
 * Talks to `pc-companion/server.mjs` using Keystore-stored bearer token over private LAN / Tailscale.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun DevicesScreen(
    uiState: AnshUiState,
    pcStatus: PcStatusSnapshot,
    pcScreenBytes: ByteArray?,
    pcBusy: Boolean,
    onBack: () -> Unit,
    onSaveConfig: (tvHost: String, pcHost: String, pcMac: String) -> Unit,
    onScanCast: () -> Unit,
    onTvAction: (host: String, action: String) -> Unit,
    onWakePc: (mac: String, nearIp: String) -> Unit,
    onPairPc: (host: String, port: String, pin: String) -> Unit,
    onUnpairPc: () -> Unit,
    onRefreshPcStatus: () -> Unit,
    onCapturePcScreen: () -> Unit,
    onPcAction: (kind: String, value: String, intVal: Int, nx: Float, ny: Float) -> Unit,
) {
    var tvHost by remember(uiState.tvHost) { mutableStateOf(uiState.tvHost) }
    var pcHost by remember(uiState.pcHost) { mutableStateOf(uiState.pcHost) }
    var pcPort by remember(uiState.pcPort) { mutableStateOf(uiState.pcPort.toString()) }
    var pcPin by remember { mutableStateOf("") }
    var pcMac by remember(uiState.pcMac) { mutableStateOf(uiState.pcMac) }
    var pcTypeText by remember { mutableStateOf("") }
    var pcVolume by remember { mutableFloatStateOf(50f) }
    var livePcScreen by remember { mutableStateOf(false) }
    var imgBoxSize by remember { mutableStateOf(IntSize.Zero) }
    var confirmPowerAction by remember { mutableStateOf<String?>(null) }
    var showAddresses by remember { mutableStateOf(tvHost.isBlank() && pcMac.isBlank()) }
    var showVolumeRow by remember { mutableStateOf(false) }

    val lifecycleOwner = LocalLifecycleOwner.current
    val pcBitmap by produceState<androidx.compose.ui.graphics.ImageBitmap?>(initialValue = null, key1 = pcScreenBytes) {
        value = withContext(Dispatchers.Default) {
            pcScreenBytes?.let { bytes ->
                runCatching { BitmapFactory.decodeByteArray(bytes, 0, bytes.size)?.asImageBitmap() }.getOrNull()
            }
        }
    }

    LaunchedEffect(pcStatus.volumePct) {
        if (pcStatus.volumePct in 0..100) {
            pcVolume = pcStatus.volumePct.toFloat()
        }
    }
    LaunchedEffect(uiState.pcPaired) {
        if (uiState.pcPaired) onRefreshPcStatus()
    }
    LaunchedEffect(livePcScreen, uiState.pcPaired, lifecycleOwner) {
        if (livePcScreen && uiState.pcPaired) {
            lifecycleOwner.lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
                while (true) {
                    onCapturePcScreen()
                    delay(2_200L)
                }
            }
        }
    }

    confirmPowerAction?.let { act ->
        AlertDialog(
            onDismissRequest = { confirmPowerAction = null },
            title = { Text("Confirm PC ${act.replaceFirstChar { it.uppercase() }}?") },
            text = { Text("This will send a ${act} command to ${uiState.pcPairedName.ifBlank { pcHost }}.") },
            confirmButton = {
                Button(onClick = {
                    onPcAction("power", act, 0, 0.5f, 0.5f)
                    confirmPowerAction = null
                }) { Text("Confirm") }
            },
            dismissButton = {
                TextButton(onClick = { confirmPowerAction = null }) { Text("Cancel") }
            },
        )
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .navigationBarsPadding(),
    ) {
        AnshTopBar(
            title = "PC & TV Devices",
            subtitle = "Full Windows PC control & trusted TV remote.",
            breadcrumb = "LOCAL NETWORK",
            onBack = onBack,
        )

        LazyColumn(
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(horizontal = 20.dp, vertical = 10.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            // ── FULL WINDOWS PC COMPANION SECTION ──
            item(key = "sec-pc") { AnshSectionLabel("Windows PC Companion") }

            item(key = "pc-pair-card") {
                AnshSurfaceCard(contentPadding = 16.dp) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween,
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(10.dp),
                            modifier = Modifier.weight(1f),
                        ) {
                            AnshIconBadge(
                                icon = Icons.Rounded.Computer,
                                tint = AnshAmber,
                                containerColor = AnshAmberDim,
                                size = 40.dp,
                                iconSize = 20.dp,
                            )
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = uiState.pcPairedName.ifBlank { pcHost.ifBlank { "Windows PC" } },
                                    style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.SemiBold),
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                                Text(
                                    text = when {
                                        pcStatus.online -> "${pcStatus.os} · RAM ${pcStatus.ramFreeGb}/${pcStatus.ramTotalGb} GB free"
                                        uiState.pcPaired -> pcStatus.error ?: "Paired · Tap refresh to check"
                                        else -> "Run pc-companion\\start-pc-companion.bat on PC"
                                    },
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    maxLines = 2,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                        }
                        AnshStatusChip(
                            label = when {
                                pcStatus.online -> "Online"
                                uiState.pcPaired -> "Paired"
                                else -> "Pair"
                            },
                            active = pcStatus.online,
                        )
                    }

                    if (pcStatus.online && pcStatus.activeWindow.isNotBlank()) {
                        Spacer(Modifier.height(8.dp))
                        Text(
                            text = "ACTIVE: ${pcStatus.activeWindow}",
                            style = MaterialTheme.typography.labelSmall.copy(fontFamily = FontFamily.Monospace),
                            color = AnshLavender,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }

                    Spacer(Modifier.height(12.dp))

                    if (!uiState.pcPaired) {
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                            OutlinedTextField(
                                value = pcHost,
                                onValueChange = { pcHost = it },
                                label = { Text("PC IP") },
                                singleLine = true,
                                shape = RoundedCornerShape(14.dp),
                                modifier = Modifier.weight(1.4f),
                            )
                            OutlinedTextField(
                                value = pcPort,
                                onValueChange = { pcPort = it.filter { c -> c.isDigit() } },
                                label = { Text("Port") },
                                singleLine = true,
                                shape = RoundedCornerShape(14.dp),
                                modifier = Modifier.weight(0.8f),
                            )
                        }
                        Spacer(Modifier.height(8.dp))
                        OutlinedTextField(
                            value = pcPin,
                            onValueChange = { pcPin = it.filter { c -> c.isDigit() }.take(6) },
                            label = { Text("6-digit Pairing PIN (shown in PC window)") },
                            singleLine = true,
                            shape = RoundedCornerShape(14.dp),
                            modifier = Modifier.fillMaxWidth(),
                        )
                        Spacer(Modifier.height(10.dp))
                        Button(
                            onClick = { onPairPc(pcHost, pcPort, pcPin) },
                            enabled = !pcBusy && pcHost.isNotBlank() && pcPin.length == 6,
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            if (pcBusy) CircularProgressIndicator(modifier = Modifier.size(16.dp), strokeWidth = 2.dp, color = Color(0xFF161106))
                            else Text("Pair & Connect PC")
                        }
                    } else {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            OutlinedButton(onClick = onRefreshPcStatus, modifier = Modifier.weight(1f)) {
                                Icon(Icons.Rounded.Refresh, contentDescription = null, modifier = Modifier.size(16.dp))
                                Spacer(Modifier.width(6.dp))
                                Text("Refresh")
                            }
                            OutlinedButton(
                                onClick = {
                                    livePcScreen = false
                                    onUnpairPc()
                                },
                                modifier = Modifier.weight(1f),
                            ) {
                                Text("Unpair", color = AnshError)
                            }
                        }
                    }
                }
            }

            if (uiState.pcPaired) {
                item(key = "pc-screen-card") {
                    AnshSurfaceCard(contentPadding = 14.dp) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween,
                        ) {
                            Text("Live PC Screen (tap image to click)", style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold))
                            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                FilterChip(
                                    selected = livePcScreen,
                                    onClick = { livePcScreen = !livePcScreen },
                                    label = { Text(if (livePcScreen) "Live ON" else "Live") },
                                )
                                AmberPillAction(label = "Snap", onClick = onCapturePcScreen)
                            }
                        }
                        Spacer(Modifier.height(10.dp))
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .aspectRatio(16f / 9f)
                                .clip(RoundedCornerShape(14.dp))
                                .background(Color(0xFF0A0B0D))
                                .onSizeChanged { imgBoxSize = it }
                                .pointerInput(pcBitmap, imgBoxSize) {
                                    detectTapGestures { offset ->
                                        val bmp = pcBitmap ?: return@detectTapGestures
                                        if (imgBoxSize.width <= 0 || imgBoxSize.height <= 0 || bmp.width <= 0 || bmp.height <= 0) {
                                            return@detectTapGestures
                                        }
                                        // Map tap inside ContentScale.Fit rendered bounds (ignores letterbox/pillarbox bars).
                                        val boxW = imgBoxSize.width.toFloat()
                                        val boxH = imgBoxSize.height.toFloat()
                                        val scale = minOf(boxW / bmp.width.toFloat(), boxH / bmp.height.toFloat())
                                        val drawW = bmp.width.toFloat() * scale
                                        val drawH = bmp.height.toFloat() * scale
                                        val left = (boxW - drawW) / 2f
                                        val top = (boxH - drawH) / 2f
                                        val nx = ((offset.x - left) / drawW).coerceIn(0f, 1f)
                                        val ny = ((offset.y - top) / drawH).coerceIn(0f, 1f)
                                        onPcAction("click", "click", 0, nx, ny)
                                    }
                                },
                            contentAlignment = Alignment.Center,
                        ) {
                            val renderedBmp = pcBitmap
                            if (renderedBmp != null) {
                                Image(
                                    bitmap = renderedBmp,
                                    contentDescription = "Live PC Screen",
                                    contentScale = ContentScale.Fit,
                                    modifier = Modifier.fillMaxSize(),
                                )
                            } else {
                                Text(
                                    "Tap Snap or Live to view your PC screen.",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                        }
                    }
                }

                item(key = "pc-apps-card") {
                    AnshSurfaceCard(contentPadding = 14.dp) {
                        Text("Quick Apps", style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold))
                        Spacer(Modifier.height(8.dp))
                        FlowRow(
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            listOf(
                                "chrome" to "Chrome",
                                "vscode" to "VS Code",
                                "notepad" to "Notepad",
                                "explorer" to "Files",
                                "calc" to "Calc",
                                "taskmgr" to "Task Mgr",
                                "settings" to "Settings",
                                "spotify" to "Spotify",
                                "whatsapp" to "WhatsApp",
                            ).forEach { (id, label) ->
                                OutlinedButton(
                                    onClick = { onPcAction("app", id, 0, 0.5f, 0.5f) },
                                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
                                ) { Text(label, style = MaterialTheme.typography.labelMedium) }
                            }
                            OutlinedButton(
                                onClick = { onPcAction("url", "https://www.youtube.com", 0, 0.5f, 0.5f) },
                                contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
                            ) { Text("YouTube", style = MaterialTheme.typography.labelMedium) }
                        }
                    }
                }

                item(key = "pc-controls-card") {
                    AnshSurfaceCard(contentPadding = 14.dp) {
                        Text("Volume, Media & Keyboard", style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold))
                        Spacer(Modifier.height(8.dp))
                        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
                            IconButton(onClick = { onPcAction("volume", "mute", 0, 0.5f, 0.5f) }) {
                                Icon(Icons.AutoMirrored.Rounded.VolumeOff, contentDescription = "Mute PC")
                            }
                            Slider(
                                value = pcVolume,
                                onValueChange = { pcVolume = it },
                                onValueChangeFinished = {
                                    onPcAction("volume", "set", pcVolume.toInt(), 0.5f, 0.5f)
                                },
                                valueRange = 0f..100f,
                                modifier = Modifier.weight(1f),
                            )
                            Text("${pcVolume.toInt()}%", style = MaterialTheme.typography.labelSmall.copy(fontFamily = FontFamily.Monospace))
                        }
                        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            OutlinedButton(onClick = { onPcAction("media", "previous", 0, 0.5f, 0.5f) }, modifier = Modifier.weight(1f)) {
                                Icon(Icons.Rounded.SkipPrevious, contentDescription = "Previous", modifier = Modifier.size(18.dp))
                            }
                            OutlinedButton(onClick = { onPcAction("media", "play_pause", 0, 0.5f, 0.5f) }, modifier = Modifier.weight(1f)) {
                                Icon(Icons.Rounded.PlayArrow, contentDescription = "Play/Pause", modifier = Modifier.size(18.dp))
                            }
                            OutlinedButton(onClick = { onPcAction("media", "next", 0, 0.5f, 0.5f) }, modifier = Modifier.weight(1f)) {
                                Icon(Icons.Rounded.SkipNext, contentDescription = "Next", modifier = Modifier.size(18.dp))
                            }
                        }
                        Spacer(Modifier.height(8.dp))
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .horizontalScroll(rememberScrollState()),
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            listOf(
                                "enter" to "Enter",
                                "space" to "Space",
                                "win_d" to "Win+D",
                                "alt_tab" to "Alt+Tab",
                                "ctrl_w" to "Ctrl+W",
                                "ctrl_t" to "Ctrl+T",
                                "f5" to "F5",
                                "f11" to "F11",
                                "escape" to "Esc",
                            ).forEach { (k, label) ->
                                OutlinedButton(
                                    onClick = { onPcAction("key", k, 0, 0.5f, 0.5f) },
                                    contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
                                ) { Text(label, style = MaterialTheme.typography.labelSmall) }
                            }
                        }
                        Spacer(Modifier.height(10.dp))
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            OutlinedTextField(
                                value = pcTypeText,
                                onValueChange = { pcTypeText = it },
                                label = { Text("Type text on PC") },
                                singleLine = true,
                                shape = RoundedCornerShape(14.dp),
                                modifier = Modifier.weight(1f),
                            )
                            Surface(
                                onClick = {
                                    if (pcTypeText.isNotBlank()) {
                                        onPcAction("type", pcTypeText, 0, 0.5f, 0.5f)
                                        pcTypeText = ""
                                    }
                                },
                                shape = RoundedCornerShape(14.dp),
                                color = AnshAmberDim,
                                border = BorderStroke(1.dp, AnshAmberBorder),
                                modifier = Modifier.size(48.dp),
                            ) {
                                Box(contentAlignment = Alignment.Center) {
                                    Icon(Icons.AutoMirrored.Rounded.Send, contentDescription = "Send text", tint = AnshAmber, modifier = Modifier.size(18.dp))
                                }
                            }
                        }
                        Spacer(Modifier.height(10.dp))
                        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            OutlinedButton(onClick = { onPcAction("power", "lock", 0, 0.5f, 0.5f) }, modifier = Modifier.weight(1f), contentPadding = PaddingValues(4.dp)) {
                                Icon(Icons.Rounded.Lock, contentDescription = null, modifier = Modifier.size(14.dp))
                                Spacer(Modifier.width(3.dp))
                                Text("Lock", style = MaterialTheme.typography.labelSmall)
                            }
                            OutlinedButton(onClick = { confirmPowerAction = "sleep" }, modifier = Modifier.weight(1f), contentPadding = PaddingValues(4.dp)) {
                                Text("Sleep", style = MaterialTheme.typography.labelSmall)
                            }
                            OutlinedButton(onClick = { confirmPowerAction = "restart" }, modifier = Modifier.weight(1f), contentPadding = PaddingValues(4.dp)) {
                                Text("Restart", style = MaterialTheme.typography.labelSmall)
                            }
                            OutlinedButton(onClick = { confirmPowerAction = "shutdown" }, modifier = Modifier.weight(1f), contentPadding = PaddingValues(4.dp)) {
                                Text("Off", color = AnshError, style = MaterialTheme.typography.labelSmall)
                            }
                        }
                    }
                }
            }

            // ── WAKE-ON-LAN & DISCOVER ──
            item(key = "sec-discover") { AnshSectionLabel("Wake-on-LAN & TV") }

            item(key = "studio-pc-card") {
                AnshSurfaceCard(contentPadding = 14.dp) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        AnshIconBadge(
                            icon = Icons.Rounded.PowerSettingsNew,
                            tint = AnshLavender,
                            containerColor = AnshLavenderDim,
                            size = 42.dp,
                            iconSize = 20.dp,
                        )
                        Column(modifier = Modifier.weight(1f)) {
                            Text("Studio PC", style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Medium))
                            Text(
                                if (pcMac.isNotBlank()) "Wake-on-LAN  ·  Ready ($pcMac)" else "Wake-on-LAN  ·  Add MAC below",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                        AmberPillAction(
                            label = "Wake",
                            enabled = pcMac.isNotBlank(),
                            onClick = { onWakePc(pcMac, pcHost) },
                        )
                    }
                }
            }

            // ── TV REMOTE ──
            item(key = "tv-card") {
                AnshSurfaceCard(contentPadding = 18.dp) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween,
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(10.dp),
                            modifier = Modifier.weight(1f),
                        ) {
                            Icon(Icons.Rounded.Tv, contentDescription = null, tint = AnshLavender, modifier = Modifier.size(20.dp))
                            Text(
                                text = tvHost.ifBlank { "Android TV" },
                                style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Medium),
                                color = MaterialTheme.colorScheme.onSurface,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                        AnshStatusChip(label = if (tvHost.isNotBlank()) "Connected" else "Setup", active = tvHost.isNotBlank())
                    }
                    Spacer(Modifier.height(14.dp))
                    Column(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        DPadKey(Icons.Rounded.KeyboardArrowUp, "Up", tvHost.isNotBlank()) { onTvAction(tvHost, "dp_up") }
                        Row(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
                            DPadKey(Icons.AutoMirrored.Rounded.KeyboardArrowLeft, "Left", tvHost.isNotBlank()) { onTvAction(tvHost, "dp_left") }
                            Surface(
                                onClick = { onTvAction(tvHost, "dp_center") },
                                enabled = tvHost.isNotBlank(),
                                shape = RoundedCornerShape(16.dp),
                                color = AnshAmberDim,
                                border = BorderStroke(1.dp, AnshAmberBorder),
                                modifier = Modifier.size(width = 66.dp, height = 46.dp),
                            ) {
                                Box(contentAlignment = Alignment.Center) {
                                    Text("OK", style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.SemiBold), color = AnshAmber)
                                }
                            }
                            DPadKey(Icons.AutoMirrored.Rounded.KeyboardArrowRight, "Right", tvHost.isNotBlank()) { onTvAction(tvHost, "dp_right") }
                        }
                        DPadKey(Icons.Rounded.KeyboardArrowDown, "Down", tvHost.isNotBlank()) { onTvAction(tvHost, "dp_down") }
                    }
                    Spacer(Modifier.height(14.dp))
                    Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        RemotePillButton(Icons.AutoMirrored.Rounded.ArrowBack, "Back", tvHost.isNotBlank(), { onTvAction(tvHost, "back") }, Modifier.weight(1f))
                        RemotePillButton(Icons.AutoMirrored.Rounded.VolumeUp, "Volume", tvHost.isNotBlank(), { showVolumeRow = !showVolumeRow }, Modifier.weight(1f))
                        RemotePillButton(Icons.Rounded.PowerSettingsNew, "Power", tvHost.isNotBlank(), { onTvAction(tvHost, "power") }, Modifier.weight(1f))
                    }
                    AnimatedVisibility(visible = showVolumeRow) {
                        Row(modifier = Modifier.fillMaxWidth().padding(top = 10.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            OutlinedButton(onClick = { onTvAction(tvHost, "vol_down") }, enabled = tvHost.isNotBlank(), modifier = Modifier.weight(1f)) {
                                Icon(Icons.AutoMirrored.Rounded.VolumeDown, contentDescription = "Volume down", modifier = Modifier.size(16.dp))
                            }
                            OutlinedButton(onClick = { onTvAction(tvHost, "mute") }, enabled = tvHost.isNotBlank(), modifier = Modifier.weight(1f)) {
                                Icon(Icons.AutoMirrored.Rounded.VolumeOff, contentDescription = "Mute", modifier = Modifier.size(16.dp))
                            }
                            OutlinedButton(onClick = { onTvAction(tvHost, "vol_up") }, enabled = tvHost.isNotBlank(), modifier = Modifier.weight(1f)) {
                                Icon(Icons.AutoMirrored.Rounded.VolumeUp, contentDescription = "Volume up", modifier = Modifier.size(16.dp))
                            }
                            OutlinedButton(onClick = { onTvAction(tvHost, "home") }, enabled = tvHost.isNotBlank(), modifier = Modifier.weight(1f)) {
                                Icon(Icons.Rounded.Home, contentDescription = "Home", modifier = Modifier.size(16.dp))
                            }
                            OutlinedButton(onClick = { onTvAction(tvHost, "play_pause") }, enabled = tvHost.isNotBlank(), modifier = Modifier.weight(1f)) {
                                Icon(Icons.Rounded.PlayArrow, contentDescription = "Play/Pause", modifier = Modifier.size(16.dp))
                            }
                        }
                    }
                }
            }

            item(key = "cast-scan-card") {
                AnshSurfaceCard(contentPadding = 14.dp) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        AnshIconBadge(Icons.Rounded.Cast, AnshLavender, AnshLavenderDim, 42.dp, 20.dp)
                        Column(modifier = Modifier.weight(1f)) {
                            Text("Cast scan", style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Medium))
                            Text("Find TV devices on this Wi-Fi", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                        AmberPillAction(label = if (uiState.isScanningDevices) "..." else "Scan", loading = uiState.isScanningDevices, onClick = onScanCast)
                    }
                }
            }

            if (uiState.castDevices.isNotEmpty()) {
                items(items = uiState.castDevices, key = { it.id }) { dev ->
                    AnshSurfaceCard(
                        onClick = {
                            tvHost = dev.host
                            onSaveConfig(dev.host, pcHost, pcMac)
                        },
                        contentPadding = 14.dp,
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween,
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text(dev.name, style = MaterialTheme.typography.titleMedium)
                                Text(
                                    "${dev.model.ifBlank { "Cast device" }}  ·  ${dev.host}:${dev.port}",
                                    style = MaterialTheme.typography.labelSmall.copy(fontFamily = FontFamily.Monospace),
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                            AnshStatusChip(label = if (tvHost == dev.host) "Selected" else "Use", active = tvHost == dev.host)
                        }
                    }
                }
            }

            item(key = "addresses-toggle") {
                OutlinedButton(onClick = { showAddresses = !showAddresses }, modifier = Modifier.fillMaxWidth()) {
                    Text(if (showAddresses) "Hide TV IP & Wake-on-LAN MAC" else "Configure TV IP & Wake-on-LAN MAC")
                }
            }

            if (showAddresses) {
                item(key = "addresses-card") {
                    AnshSurfaceCard {
                        OutlinedTextField(
                            value = tvHost,
                            onValueChange = { tvHost = it },
                            label = { Text("TV IP address (e.g. 192.168.1.42)") },
                            singleLine = true,
                            shape = RoundedCornerShape(14.dp),
                            modifier = Modifier.fillMaxWidth(),
                        )
                        Spacer(Modifier.height(10.dp))
                        OutlinedTextField(
                            value = pcMac,
                            onValueChange = { pcMac = it },
                            label = { Text("PC MAC (AA:BB:CC:DD:EE:FF)") },
                            singleLine = true,
                            shape = RoundedCornerShape(14.dp),
                            modifier = Modifier.fillMaxWidth(),
                        )
                        Spacer(Modifier.height(10.dp))
                        OutlinedTextField(
                            value = pcHost,
                            onValueChange = { pcHost = it },
                            label = { Text("PC LAN IP (e.g. 192.168.1.4)") },
                            singleLine = true,
                            shape = RoundedCornerShape(14.dp),
                            modifier = Modifier.fillMaxWidth(),
                        )
                        Spacer(Modifier.height(12.dp))
                        Button(
                            onClick = {
                                onSaveConfig(tvHost, pcHost, pcMac)
                                showAddresses = false
                            },
                            modifier = Modifier.fillMaxWidth(),
                        ) { Text("Save device targets") }
                    }
                }
            }
        }
    }
}

@Composable
private fun DPadKey(icon: ImageVector, label: String, enabled: Boolean, onClick: () -> Unit) {
    Surface(
        onClick = onClick,
        enabled = enabled,
        shape = RoundedCornerShape(16.dp),
        color = MaterialTheme.colorScheme.surfaceVariant,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
        modifier = Modifier.size(width = 66.dp, height = 46.dp),
    ) {
        Box(contentAlignment = Alignment.Center) {
            Icon(imageVector = icon, contentDescription = label, tint = MaterialTheme.colorScheme.onSurface, modifier = Modifier.size(22.dp))
        }
    }
}

@Composable
private fun RemotePillButton(
    icon: ImageVector,
    label: String,
    enabled: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Surface(
        onClick = onClick,
        enabled = enabled,
        shape = RoundedCornerShape(999.dp),
        color = MaterialTheme.colorScheme.surfaceVariant,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
        modifier = modifier.height(44.dp),
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.Center,
            modifier = Modifier.padding(horizontal = 8.dp),
        ) {
            Icon(imageVector = icon, contentDescription = null, tint = MaterialTheme.colorScheme.onSurface, modifier = Modifier.size(16.dp))
            Spacer(Modifier.width(6.dp))
            Text(text = label, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurface, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
    }
}

@Composable
private fun AmberPillAction(
    label: String,
    enabled: Boolean = true,
    loading: Boolean = false,
    onClick: () -> Unit,
) {
    Surface(
        onClick = onClick,
        enabled = enabled && !loading,
        shape = RoundedCornerShape(999.dp),
        color = AnshAmberDim,
        border = BorderStroke(1.dp, AnshAmberBorder),
    ) {
        Box(modifier = Modifier.padding(horizontal = 16.dp, vertical = 9.dp), contentAlignment = Alignment.Center) {
            if (loading) CircularProgressIndicator(modifier = Modifier.size(15.dp), strokeWidth = 2.dp, color = AnshAmber)
            else Text(text = label, style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.SemiBold), color = AnshAmber)
        }
    }
}
