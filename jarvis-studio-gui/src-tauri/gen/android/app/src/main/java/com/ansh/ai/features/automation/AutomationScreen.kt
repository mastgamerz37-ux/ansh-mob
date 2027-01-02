package com.ansh.ai.features.automation

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.KeyboardArrowRight
import androidx.compose.material.icons.rounded.AccessibilityNew
import androidx.compose.material.icons.rounded.CastConnected
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.DarkMode
import androidx.compose.material.icons.rounded.Dock
import androidx.compose.material.icons.rounded.FlashlightOn
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.material.icons.rounded.Mic
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Stop
import androidx.compose.material3.Button
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.ansh.ai.core.components.AnshIconBadge
import com.ansh.ai.core.components.AnshSectionLabel
import com.ansh.ai.core.components.AnshSurfaceCard
import com.ansh.ai.core.components.AnshTopBar
import com.ansh.ai.core.theme.AnshAmber
import com.ansh.ai.core.theme.AnshAmberDim
import com.ansh.ai.core.theme.AnshError
import com.ansh.ai.core.theme.AnshErrorBorderDark
import com.ansh.ai.core.theme.AnshErrorContainerDark
import com.ansh.ai.core.theme.AnshLavender
import com.ansh.ai.core.theme.AnshLavenderDim
import com.ansh.ai.core.theme.AnshSuccess
import com.ansh.ai.core.theme.AnshSuccessDim
import com.ansh.ai.data.models.AnshUiState
import com.ansh.ai.data.models.ContactCandidate
import com.ansh.ai.data.models.ScreenShareState

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun AutomationScreen(
    uiState: AnshUiState,
    screenShareState: ScreenShareState,
    onBack: () -> Unit,
    onRefresh: () -> Unit,
    onEmergencyStop: () -> Unit,
    onToggleIslandPreview: (Boolean) -> Unit,
    onRequestScreenShare: () -> Unit,
    onAnalyzeScreen: () -> Unit,
    onStopScreenShare: () -> Unit,
    onOpenCamera: () -> Unit,
    onReadAccessibleSummary: () -> Unit,
    onRunTool: (String) -> Unit,
    onToggleWakeWord: (Boolean) -> Unit,
    onStopWakeWord: () -> Unit,
    onOpenAccessibility: () -> Unit,
    onOpenOverlay: () -> Unit,
    onOpenNotificationListener: () -> Unit,
    onOpenDefaultAssistant: () -> Unit = {},
    onTryAssistOverlay: () -> Unit = {},
    onOpenStandby: () -> Unit = {},
    onOpenBatterySettings: () -> Unit = {},
    onRefreshMediaAndAlerts: () -> Unit = {},
    onActNotification: (String, String) -> Unit = { _, _ -> },
    onReplyNotification: (String, String) -> Unit = { _, _ -> },
    onResolveContact: (String, String) -> Unit = { _, _ -> },
    onSendApprovedComm: (String, ContactCandidate, String) -> Unit = { _, _, _ -> },
    onClearContactCandidates: () -> Unit = {},
    onOpenDevices: () -> Unit,
) {
    var torchOn by remember { mutableStateOf(false) }
    var moreOpen by remember { mutableStateOf(false) }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .navigationBarsPadding(),
    ) {
        AnshTopBar(
            title = "Automation",
            subtitle = "Control what ANSH can do on this device.",
            breadcrumb = "ISLAND & SCREEN",
            onBack = onBack,
        )

        LazyColumn(
            contentPadding = PaddingValues(horizontal = 20.dp, vertical = 10.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            // Red-tinted Emergency STOP card matching Figma 09
            item(key = "stop") {
                Surface(
                    onClick = onEmergencyStop,
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(22.dp),
                    color = AnshErrorContainerDark,
                    border = BorderStroke(1.dp, AnshErrorBorderDark),
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 16.dp, vertical = 16.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(14.dp),
                    ) {
                        AnshIconBadge(
                            icon = Icons.Rounded.Stop,
                            tint = AnshError,
                            containerColor = AnshError.copy(alpha = 0.16f),
                            size = 42.dp,
                            iconSize = 20.dp,
                        )
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = "Emergency STOP",
                                style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.SemiBold),
                                color = AnshError,
                            )
                            Text(
                                text = "End all active automations",
                                style = MaterialTheme.typography.bodySmall,
                                color = Color(0xFFD99A9D),
                            )
                        }
                    }
                }
            }

            // Screen share card with switch
            item(key = "screen-share-card") {
                AnshSurfaceCard(contentPadding = 16.dp) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(14.dp),
                    ) {
                        AnshIconBadge(
                            icon = Icons.Rounded.CastConnected,
                            tint = AnshLavender,
                            containerColor = AnshLavenderDim,
                            size = 40.dp,
                            iconSize = 20.dp,
                        )
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = "Screen share",
                                style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Medium),
                                color = MaterialTheme.colorScheme.onSurface,
                            )
                            Text(
                                text = if (screenShareState.isSharing) "Sharing · Tap Analyze below" else "Off  ·  Ask before sharing",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                        Switch(
                            checked = screenShareState.isSharing,
                            onCheckedChange = { enable ->
                                if (enable) onRequestScreenShare() else onStopScreenShare()
                            },
                            colors = SwitchDefaults.colors(
                                checkedThumbColor = MaterialTheme.colorScheme.primary,
                                checkedTrackColor = MaterialTheme.colorScheme.primaryContainer,
                                checkedBorderColor = MaterialTheme.colorScheme.primary.copy(alpha = 0.55f),
                                uncheckedThumbColor = Color(0xFFB5BCC8),
                                uncheckedTrackColor = Color(0xFF282C35),
                                uncheckedBorderColor = Color(0xFF3E4450),
                            ),
                        )
                    }

                    AnimatedVisibility(visible = screenShareState.isSharing || screenShareState.lastSummary.isNotBlank() || screenShareState.error != null) {
                        Column(modifier = Modifier.padding(top = 12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            if (screenShareState.isSharing) {
                                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                    Button(onClick = onAnalyzeScreen) { Text("Analyze Screen") }
                                    OutlinedButton(onClick = onStopScreenShare) { Text("Stop") }
                                }
                            }
                            if (screenShareState.lastSummary.isNotBlank()) {
                                Text(screenShareState.lastSummary, style = MaterialTheme.typography.bodySmall)
                            }
                            screenShareState.error?.let {
                                Text(it, style = MaterialTheme.typography.bodySmall, color = AnshError)
                            }
                        }
                    }
                }
            }

            // 3-column Device Controls square grid matching Figma 09
            item(key = "device-controls-header") { AnshSectionLabel("Device controls") }
            item(key = "device-controls-grid") {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    DeviceSquareTile(
                        icon = Icons.Rounded.FlashlightOn,
                        label = if (torchOn) "Torch On" else "Torch",
                        active = torchOn,
                        onClick = {
                            torchOn = !torchOn
                            onRunTool(if (torchOn) "flashlight_on" else "flashlight_off")
                        },
                        modifier = Modifier.weight(1f),
                    )
                    DeviceSquareTile(
                        icon = Icons.Rounded.DarkMode,
                        label = "DND",
                        active = false,
                        onClick = { onRunTool("dnd_on") },
                        modifier = Modifier.weight(1f),
                    )
                    DeviceSquareTile(
                        icon = Icons.Rounded.Lock,
                        label = "Lock",
                        active = false,
                        onClick = { onRunTool("lock_screen") },
                        modifier = Modifier.weight(1f),
                    )
                }
            }

            // Grouped Dynamic Island + Accessibility service card
            item(key = "grouped-services") {
                Surface(
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(22.dp),
                    color = MaterialTheme.colorScheme.surface,
                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
                ) {
                    Column(modifier = Modifier.fillMaxWidth()) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 16.dp, vertical = 14.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(14.dp),
                        ) {
                            AnshIconBadge(
                                icon = Icons.Rounded.Dock,
                                tint = AnshAmber,
                                containerColor = AnshAmberDim,
                                size = 40.dp,
                                iconSize = 20.dp,
                            )
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = "Dynamic Island",
                                    style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Medium),
                                    color = MaterialTheme.colorScheme.onSurface,
                                )
                                Text(
                                    text = "Show ongoing activity near the status bar",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                            Switch(
                                checked = uiState.dynamicIslandPreview,
                                onCheckedChange = onToggleIslandPreview,
                                colors = SwitchDefaults.colors(
                                    checkedThumbColor = MaterialTheme.colorScheme.primary,
                                    checkedTrackColor = MaterialTheme.colorScheme.primaryContainer,
                                    checkedBorderColor = MaterialTheme.colorScheme.primary.copy(alpha = 0.55f),
                                    uncheckedThumbColor = Color(0xFFB5BCC8),
                                    uncheckedTrackColor = Color(0xFF282C35),
                                    uncheckedBorderColor = Color(0xFF3E4450),
                                ),
                            )
                        }

                        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant, thickness = 1.dp)

                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable(onClick = onOpenAccessibility)
                                .padding(horizontal = 16.dp, vertical = 14.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(14.dp),
                        ) {
                            val a11yState = uiState.permissions.accessibilityState
                            val a11yTint = when (a11yState) {
                                "ACTIVE" -> AnshSuccess
                                "STUCK_ENABLED" -> AnshAmber
                                else -> AnshError
                            }
                            AnshIconBadge(
                                icon = Icons.Rounded.AccessibilityNew,
                                tint = a11yTint,
                                containerColor = a11yTint.copy(alpha = 0.14f),
                                size = 40.dp,
                                iconSize = 20.dp,
                            )
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = "Accessibility service",
                                    style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Medium),
                                    color = MaterialTheme.colorScheme.onSurface,
                                )
                                Text(
                                    text = when (a11yState) {
                                        "ACTIVE" -> "Active & working · Controls every app"
                                        "STUCK_ENABLED" -> "ON in Settings, but stopped by Android! Toggle OFF → ON"
                                        else -> "Off · Tap to enable full phone control"
                                    },
                                    style = MaterialTheme.typography.bodySmall,
                                    color = if (a11yState == "STUCK_ENABLED") AnshAmber else MaterialTheme.colorScheme.onSurfaceVariant,
                                    maxLines = 2,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                            Icon(
                                imageVector = Icons.AutoMirrored.Rounded.KeyboardArrowRight,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.size(20.dp),
                            )
                        }
                        if (uiState.permissions.accessibilityState == "STUCK_ENABLED") {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(start = 16.dp, end = 16.dp, bottom = 12.dp),
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                OutlinedButton(onClick = onOpenAccessibility, modifier = Modifier.weight(1f)) {
                                    Text("Toggle OFF→ON", maxLines = 1, style = MaterialTheme.typography.labelSmall)
                                }
                                OutlinedButton(onClick = onOpenBatterySettings, modifier = Modifier.weight(1f)) {
                                    Text("Battery Fix", maxLines = 1, style = MaterialTheme.typography.labelSmall)
                                }
                            }
                        }

                        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant, thickness = 1.dp)

                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 16.dp, vertical = 14.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(14.dp),
                        ) {
                            AnshIconBadge(
                                icon = Icons.Rounded.Mic,
                                tint = AnshAmber,
                                containerColor = AnshAmberDim,
                                size = 40.dp,
                                iconSize = 20.dp,
                            )
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = "Wake word",
                                    style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Medium),
                                    color = MaterialTheme.colorScheme.onSurface,
                                )
                                Text(
                                    text = "Ansh · Hey Ansh · Listen · Suno · AI",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                            Switch(
                                checked = uiState.permissions.wakeWordRunning,
                                onCheckedChange = onToggleWakeWord,
                                colors = SwitchDefaults.colors(
                                    checkedThumbColor = MaterialTheme.colorScheme.primary,
                                    checkedTrackColor = MaterialTheme.colorScheme.primaryContainer,
                                    checkedBorderColor = MaterialTheme.colorScheme.primary.copy(alpha = 0.55f),
                                    uncheckedThumbColor = Color(0xFFB5BCC8),
                                    uncheckedTrackColor = Color(0xFF282C35),
                                    uncheckedBorderColor = Color(0xFF3E4450),
                                ),
                            )
                        }

                        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant, thickness = 1.dp)

                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable(onClick = onOpenDefaultAssistant)
                                .padding(horizontal = 16.dp, vertical = 14.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(14.dp),
                        ) {
                            AnshIconBadge(
                                icon = Icons.Rounded.Dock,
                                tint = AnshLavender,
                                containerColor = AnshLavenderDim,
                                size = 40.dp,
                                iconSize = 20.dp,
                            )
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = "Home button assistant",
                                    style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Medium),
                                    color = MaterialTheme.colorScheme.onSurface,
                                )
                                Text(
                                    text = "Set ANSH default so long-press Home opens overlay",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                            Icon(
                                imageVector = Icons.AutoMirrored.Rounded.KeyboardArrowRight,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.size(20.dp),
                            )
                        }
                    }
                }
            }

            // Local controls chip + toggle for secondary real permissions/tools (keeps `09 · Automation.png` crisp above the fold)
            item(key = "local-chip") {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Surface(
                        shape = RoundedCornerShape(999.dp),
                        color = AnshSuccessDim,
                        border = BorderStroke(1.dp, AnshSuccess.copy(alpha = 0.25f)),
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 12.dp, vertical = 7.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            Icon(Icons.Rounded.Check, contentDescription = null, tint = AnshSuccess, modifier = Modifier.size(14.dp))
                            Text(
                                text = "LOCAL CONTROLS ONLY",
                                style = MaterialTheme.typography.labelSmall.copy(
                                    fontFamily = FontFamily.Monospace,
                                    letterSpacing = 1.1.sp,
                                ),
                                color = AnshSuccess,
                            )
                        }
                    }
                    Surface(
                        onClick = { moreOpen = !moreOpen },
                        shape = RoundedCornerShape(999.dp),
                        color = MaterialTheme.colorScheme.surfaceVariant,
                    ) {
                        Text(
                            text = if (moreOpen) "Less" else "More tools",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.padding(horizontal = 12.dp, vertical = 7.dp),
                        )
                    }
                }
            }

            item(key = "more-tools") {
                AnimatedVisibility(visible = moreOpen) {
                    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                        NowPlayingCard(
                            nowPlaying = uiState.nowPlaying,
                            notificationAccessEnabled = uiState.permissions.notificationListener,
                            onRefresh = onRefreshMediaAndAlerts,
                            onMediaAction = onRunTool,
                            onOpenNotificationAccess = onOpenNotificationListener,
                        )
                        NotificationIntelligenceCard(
                            notifications = uiState.activeNotifications,
                            accessEnabled = uiState.permissions.notificationListener,
                            onRefresh = onRefreshMediaAndAlerts,
                            onOpenAccess = onOpenNotificationListener,
                            onAct = onActNotification,
                            onReply = onReplyNotification,
                        )
                        QuickMessagingPreviewCard(
                            candidates = uiState.contactCandidates,
                            lookupMessage = uiState.contactLookupMessage,
                            onResolve = onResolveContact,
                            onSendApproved = onSendApprovedComm,
                            onClearCandidates = onClearContactCandidates,
                        )
                        AnshSurfaceCard(contentPadding = 14.dp) {
                        FlowRow(
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            OutlinedButton(onClick = { onRunTool("media_play_pause") }) { Text("Play / Pause") }
                            OutlinedButton(onClick = { onRunTool("open_wifi_settings") }) { Text("Wi-Fi Panel") }
                            OutlinedButton(onClick = onOpenCamera) { Text("Camera Vision") }
                            OutlinedButton(onClick = onOpenDevices) { Text("PC & TV") }
                            if (uiState.permissions.accessibility) {
                                OutlinedButton(onClick = onReadAccessibleSummary) { Text("Read Screen") }
                            }
                            OutlinedButton(onClick = onOpenOverlay) {
                                Text(if (uiState.permissions.overlay) "Overlay: On" else "Overlay: Off")
                            }
                            OutlinedButton(onClick = onOpenNotificationListener) {
                                Text(if (uiState.permissions.notificationListener) "Alerts Access: On" else "Alerts Access")
                            }
                            OutlinedButton(onClick = onOpenBatterySettings) { Text("Battery Unrestricted") }
                            OutlinedButton(onClick = onTryAssistOverlay) { Text("Test Overlay") }
                            OutlinedButton(onClick = onOpenStandby) { Text("Standby Mode") }
                            if (uiState.permissions.wakeWordRunning) {
                                OutlinedButton(onClick = onStopWakeWord) { Text("Stop Wake-word") }
                            }
                            OutlinedButton(onClick = onRefresh) {
                                Icon(Icons.Rounded.Refresh, contentDescription = null, modifier = Modifier.size(16.dp))
                                Spacer(Modifier.width(6.dp))
                                Text("Refresh")
                            }
                        }
                        if (uiState.screenSummaryText.isNotBlank()) {
                            Spacer(Modifier.height(10.dp))
                            Text(
                                text = "Accessible screen summary (password fields excluded)",
                                style = MaterialTheme.typography.labelSmall,
                                color = AnshLavender,
                            )
                            Spacer(Modifier.height(4.dp))
                            Text(uiState.screenSummaryText, style = MaterialTheme.typography.bodySmall)
                        }
                    }
                    }
                }
            }
        }
    }
}

@Composable
private fun DeviceSquareTile(
    icon: ImageVector,
    label: String,
    active: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Surface(
        onClick = onClick,
        shape = RoundedCornerShape(20.dp),
        color = if (active) AnshAmberDim else MaterialTheme.colorScheme.surface,
        border = BorderStroke(1.dp, if (active) AnshAmber.copy(alpha = 0.55f) else MaterialTheme.colorScheme.outlineVariant),
        modifier = modifier.height(104.dp),
    ) {
        Column(
            modifier = Modifier.padding(12.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.Center,
        ) {
            AnshIconBadge(
                icon = icon,
                tint = AnshAmber,
                containerColor = if (active) AnshAmber.copy(alpha = 0.24f) else AnshAmberDim,
                size = 42.dp,
                iconSize = 20.dp,
            )
            Spacer(Modifier.height(10.dp))
            Text(
                text = label,
                style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.Medium),
                color = MaterialTheme.colorScheme.onSurface,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}
