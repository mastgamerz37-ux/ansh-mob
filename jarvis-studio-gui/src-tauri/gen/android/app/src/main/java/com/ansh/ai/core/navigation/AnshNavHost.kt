package com.ansh.ai.core.navigation

import android.app.Activity
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.DialogProperties
import androidx.activity.compose.LocalActivity
import androidx.compose.ui.platform.LocalConfiguration
import androidx.fragment.app.FragmentActivity
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.navigation.NavGraph.Companion.findStartDestination
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.compose.rememberNavController
import com.ansh.ai.core.components.AnshBottomBar
import com.ansh.ai.core.components.AnshNavigationRail
import com.ansh.ai.core.components.AnshSplashScreen
import com.ansh.ai.data.auth.AuthStatus
import com.ansh.ai.features.artifacts.ArtifactsScreen
import com.ansh.ai.features.auth.AuthScreen
import com.ansh.ai.features.automation.AutomationScreen
import com.ansh.ai.features.camera.CameraAssistantScreen
import com.ansh.ai.features.chat.ChatScreen
import com.ansh.ai.features.command.CommandCenterScreen
import com.ansh.ai.features.devices.DevicesScreen
import com.ansh.ai.features.diagnostics.DeviceDiagnosticsScreen
import com.ansh.ai.features.home.HomeScreen
import com.ansh.ai.features.memory.MemoryScreen
import com.ansh.ai.features.routines.RoutinesScreen
import com.ansh.ai.features.settings.SettingsScreen
import com.ansh.ai.features.standby.StandbyScreen
import com.ansh.ai.features.voice.VoiceScreen
import com.ansh.ai.features.workspace.WorkspaceScreen
import com.ansh.ai.viewmodel.AnshViewModel

@Composable
fun AnshNavHost(
    viewModel: AnshViewModel,
    initialRoute: String?,
    sharedText: String? = null,
    startVoiceToken: Int = 0,
    onSharedTextConsumed: () -> Unit = {},
    onRequestMicPermission: () -> Unit,
    onRequestCameraPermission: () -> Unit,
    onRequestNotificationPermission: () -> Unit,
    onRequestScreenShare: () -> Unit,
) {
    val navController = rememberNavController()
    val uiState by viewModel.uiState.collectAsStateWithLifecycle()
    val workspaceState by viewModel.workspaceState.collectAsStateWithLifecycle()
    val operatingState by viewModel.operatingState.collectAsStateWithLifecycle()
    val voiceState by viewModel.voiceState.collectAsStateWithLifecycle()
    val authState by viewModel.authState.collectAsStateWithLifecycle()
    val screenShareState by viewModel.screenShareState.collectAsStateWithLifecycle()
    val backStack by navController.currentBackStackEntryAsState()
    val currentRoute = backStack?.destination?.route
    val snackbarHostState = remember { SnackbarHostState() }
    val activity = LocalActivity.current
    val fragmentActivity = activity as? FragmentActivity
    var splashDone by remember { mutableStateOf(false) }
    var paletteOpen by remember { mutableStateOf(false) }

    LaunchedEffect(Unit) {
        viewModel.events.collect { msg ->
            snackbarHostState.showSnackbar(msg)
        }
    }

    LaunchedEffect(Unit) {
        viewModel.navEvents.collect { route ->
            runCatching {
                navController.navigate(AnshDestination.fromRoute(route).route) { launchSingleTop = true }
            }
        }
    }

    // 1. Show smooth 1.0-second GPU-composited splash animation on cold launch.
    if (!splashDone) {
        AnshSplashScreen(onFinished = { splashDone = true })
        return
    }

    // 2. Login-first gate: if user isn't signed in (or session is still restoring),
    //    show AuthScreen cleanly with NO back button before entering Home.
    if (authState.status != AuthStatus.SIGNED_IN) {
        Scaffold(
            contentWindowInsets = WindowInsets(0, 0, 0, 0),
            snackbarHost = { SnackbarHost(snackbarHostState) },
        ) { gatePadding ->
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(bottom = gatePadding.calculateBottomPadding()),
            ) {
                AuthScreen(
                    authState = authState,
                    onBack = null,
                    onContinueWithGoogle = { viewModel.signInWithGoogle(activity) },
                    onRetryRestore = viewModel::restoreAuthSession,
                    onLogout = { viewModel.logout(activity) },
                    onLogoutAll = { viewModel.logoutAll(activity) },
                )
            }
        }
        return
    }

    LaunchedEffect(initialRoute) {
        if (!initialRoute.isNullOrBlank() && initialRoute != currentRoute) {
            runCatching {
                navController.navigate(AnshDestination.fromRoute(initialRoute).route) {
                    launchSingleTop = true
                }
            }
        }
    }

    LaunchedEffect(sharedText) {
        if (!sharedText.isNullOrBlank()) {
            viewModel.sendMessage(sharedText)
            onSharedTextConsumed()
            navController.navigate(AnshDestination.Chat.route) { launchSingleTop = true }
        }
    }

    LaunchedEffect(startVoiceToken) {
        if (startVoiceToken > 0) {
            navController.navigate(AnshDestination.Voice.route) { launchSingleTop = true }
            if (!uiState.permissions.microphone) onRequestMicPermission()
            else viewModel.ensureVoiceListening()
        }
    }

    val navigateTo: (AnshDestination) -> Unit = { dest ->
        navController.navigate(dest.route) {
            if (dest in AnshDestination.bottomNav) {
                popUpTo(navController.graph.findStartDestination().id) {
                    saveState = true
                }
                restoreState = true
            }
            launchSingleTop = true
        }
    }

    val showBottomBar = currentRoute in setOf(
        AnshDestination.Home.route,
        AnshDestination.Chat.route,
        AnshDestination.Memory.route,
        AnshDestination.Routines.route,
    )
    val useNavRail = LocalConfiguration.current.screenWidthDp >= 600 && showBottomBar

    Scaffold(
        contentWindowInsets = WindowInsets(0, 0, 0, 0),
        snackbarHost = { SnackbarHost(snackbarHostState) },
        bottomBar = {
            if (showBottomBar && !useNavRail) {
                AnshBottomBar(
                    destinations = AnshDestination.bottomNav,
                    currentRoute = currentRoute,
                    onNavigate = navigateTo,
                )
            }
        },
    ) { innerPadding ->
        Row(
            modifier = Modifier
                .fillMaxSize()
                .padding(bottom = innerPadding.calculateBottomPadding()),
        ) {
            if (useNavRail) {
                AnshNavigationRail(
                    destinations = AnshDestination.bottomNav,
                    currentRoute = currentRoute,
                    onNavigate = navigateTo,
                )
            }
            Box(modifier = Modifier.weight(1f).fillMaxSize()) {
            NavHost(
                navController = navController,
                startDestination = AnshDestination.Home.route,
                enterTransition = {
                    fadeIn(animationSpec = tween(200)) +
                        scaleIn(
                            initialScale = 0.96f,
                            animationSpec = spring(stiffness = Spring.StiffnessMediumLow),
                        ) +
                        slideInHorizontally(
                            initialOffsetX = { it / 14 },
                            animationSpec = spring(stiffness = Spring.StiffnessMediumLow),
                        )
                },
                exitTransition = {
                    fadeOut(animationSpec = tween(150)) +
                        scaleOut(targetScale = 0.98f, animationSpec = tween(150))
                },
                popEnterTransition = {
                    fadeIn(animationSpec = tween(190)) +
                        scaleIn(
                            initialScale = 0.97f,
                            animationSpec = spring(stiffness = Spring.StiffnessMediumLow),
                        )
                },
                popExitTransition = {
                    fadeOut(animationSpec = tween(150)) +
                        slideOutHorizontally(
                            targetOffsetX = { it / 14 },
                            animationSpec = tween(170),
                        )
                },
            ) {
                composable(AnshDestination.Home.route) {
                    HomeScreen(
                        uiState = uiState,
                        voiceState = voiceState,
                        onNavigate = navigateTo,
                        onOrbTap = {
                            if (!uiState.permissions.microphone) onRequestMicPermission()
                            else viewModel.ensureVoiceListening()
                        },
                        onOpenCommandPalette = { paletteOpen = true },
                        onRequestMicPermission = onRequestMicPermission,
                        onQuickTimer = { viewModel.openQuickTimer(15) },
                        onSendPrompt = { viewModel.sendMessage(it) },
                    )
                }
                composable(AnshDestination.Voice.route) {
                    VoiceScreen(
                        uiState = uiState,
                        voiceState = voiceState,
                        onClose = { navController.popBackStack() },
                        onToggleListen = {
                            if (!uiState.permissions.microphone) onRequestMicPermission()
                            else viewModel.toggleVoiceListening()
                        },
                        onInterrupt = viewModel::interruptVoice,
                        onToggleMute = viewModel::toggleMute,
                        onTestVoice = viewModel::testVoice,
                        onSelectLanguage = viewModel::setSpeechLanguage,
                        onOpenSettings = { navigateTo(AnshDestination.Settings) },
                    )
                }
                composable(AnshDestination.Chat.route) {
                    ChatScreen(
                        uiState = uiState,
                        onSend = { viewModel.sendMessage(it) },
                        onClear = viewModel::clearChatHistory,
                        onCopy = viewModel::copyText,
                        onRegenerate = viewModel::regenerateLastReply,
                        onExportChat = viewModel::exportChatTranscript,
                        onSaveArtifact = viewModel::saveArtifact,
                        onOpenVoice = { navigateTo(AnshDestination.Voice) },
                        onOpenArtifacts = { navigateTo(AnshDestination.Artifacts) },
                        onOpenSettings = { navigateTo(AnshDestination.Settings) },
                    )
                }
                composable(AnshDestination.Memory.route) {
                    MemoryScreen(
                        uiState = uiState,
                        privateVaultUnlocked = operatingState.privateVaultUnlocked,
                        onUnlockVault = { viewModel.unlockPrivateVault(fragmentActivity) },
                        onAddMemory = viewModel::addMemory,
                        onDeleteMemory = viewModel::deleteMemory,
                        onOpenSettings = { navigateTo(AnshDestination.Settings) },
                    )
                }
                composable(AnshDestination.Routines.route) {
                    RoutinesScreen(
                        uiState = uiState,
                        onRefresh = { viewModel.refreshSystemState(activity) },
                        onQuickTimer = { viewModel.openQuickTimer(it) },
                        onOpenAlarms = viewModel::openClockAlarms,
                        onAddRoutine = viewModel::addRoutine,
                        onDeleteRoutine = viewModel::deleteRoutine,
                        onOpenSettings = { navigateTo(AnshDestination.Settings) },
                    )
                }
                composable(AnshDestination.Standby.route) {
                    StandbyScreen(
                        uiState = uiState,
                        voiceState = voiceState,
                        onClose = { navController.popBackStack() },
                        onOrbTap = {
                            if (!uiState.permissions.microphone) onRequestMicPermission()
                            else {
                                viewModel.toggleVoiceListening()
                                navigateTo(AnshDestination.Voice)
                            }
                        },
                    )
                }
                composable(AnshDestination.Artifacts.route) {
                    ArtifactsScreen(
                        uiState = uiState,
                        onBack = { navController.popBackStack() },
                        onCopy = viewModel::copyText,
                        onShare = viewModel::shareText,
                        onDelete = viewModel::deleteArtifact,
                    )
                }
                composable(AnshDestination.Camera.route) {
                    CameraAssistantScreen(
                        uiState = uiState,
                        voiceState = voiceState,
                        onBack = { navController.popBackStack() },
                        onRequestCameraPermission = onRequestCameraPermission,
                        onRequestMicPermission = onRequestMicPermission,
                        onToggleLiveVoice = viewModel::toggleVoiceListening,
                        onEnsureLiveVoice = viewModel::ensureVoiceListening,
                        onAnalyzeBitmap = viewModel::analyzeCameraBitmap,
                    )
                }
                composable(AnshDestination.Diagnostics.route) {
                    DeviceDiagnosticsScreen(
                        uiState = uiState,
                        voiceState = voiceState,
                        onBack = { navController.popBackStack() },
                        onRefresh = { viewModel.refreshSystemState(activity) },
                        onTestVoice = viewModel::testVoice,
                        onTestBiometric = { viewModel.testBiometric(fragmentActivity) },
                    )
                }
                composable(AnshDestination.Automation.route) {
                    AutomationScreen(
                        uiState = uiState,
                        screenShareState = screenShareState,
                        onBack = { navController.popBackStack() },
                        onRefresh = { viewModel.refreshSystemState(activity) },
                        onEmergencyStop = viewModel::emergencyStop,
                        onToggleIslandPreview = viewModel::toggleDynamicIslandPreview,
                        onRequestScreenShare = onRequestScreenShare,
                        onAnalyzeScreen = viewModel::analyzeSharedScreen,
                        onStopScreenShare = viewModel::stopScreenSharing,
                        onOpenCamera = { navigateTo(AnshDestination.Camera) },
                        onReadAccessibleSummary = viewModel::readAccessibleScreenSummary,
                        onRunTool = { toolId -> viewModel.requestToolExecution(activity, toolId) },
                        onToggleWakeWord = viewModel::toggleWakeWord,
                        onStopWakeWord = viewModel::stopWakeWord,
                        onOpenAccessibility = viewModel::openAccessibilitySettings,
                        onOpenOverlay = viewModel::openOverlaySettings,
                        onOpenNotificationListener = viewModel::openNotificationListenerSettings,
                        onOpenDefaultAssistant = viewModel::openDefaultAssistantSettings,
                        onTryAssistOverlay = { viewModel.openAssistOverlay(activity) },
                        onOpenStandby = { navigateTo(AnshDestination.Standby) },
                        onOpenBatterySettings = viewModel::openBatteryOptimizationSettings,
                        onRefreshMediaAndAlerts = viewModel::refreshMediaAndNotifications,
                        onActNotification = viewModel::actOnNotification,
                        onReplyNotification = viewModel::replyToNotification,
                        onResolveContact = { q, app -> viewModel.resolveContact(activity, q, app) },
                        onSendApprovedComm = { action, cand, text -> viewModel.sendApprovedComm(activity, action, cand, text) },
                        onClearContactCandidates = viewModel::clearContactCandidates,
                        onOpenDevices = { navigateTo(AnshDestination.Devices) },
                    )
                }
                composable(AnshDestination.Devices.route) {
                    val pcStatus by viewModel.pcStatus.collectAsStateWithLifecycle()
                    val pcScreenBytes by viewModel.pcScreenBytes.collectAsStateWithLifecycle()
                    val pcBusy by viewModel.pcBusy.collectAsStateWithLifecycle()
                    DevicesScreen(
                        uiState = uiState,
                        pcStatus = pcStatus,
                        pcScreenBytes = pcScreenBytes,
                        pcBusy = pcBusy,
                        onBack = { navController.popBackStack() },
                        onSaveConfig = viewModel::saveDeviceConfig,
                        onScanCast = viewModel::scanCastDevices,
                        onTvAction = viewModel::runTvAction,
                        onWakePc = viewModel::wakePc,
                        onPairPc = viewModel::pairPc,
                        onUnpairPc = viewModel::unpairPc,
                        onRefreshPcStatus = viewModel::refreshPcStatus,
                        onCapturePcScreen = viewModel::capturePcScreen,
                        onPcAction = viewModel::runPcAction,
                    )
                }
                composable(AnshDestination.Workspace.route) {
                    WorkspaceScreen(
                        uiState = uiState,
                        workspaceState = workspaceState,
                        onBack = { navController.popBackStack() },
                        onOpenDevices = { navigateTo(AnshDestination.Devices) },
                        onOpenVoice = { navigateTo(AnshDestination.Voice) },
                        onOpenNotificationListener = viewModel::openNotificationListenerSettings,
                        onSpeakText = viewModel::speakPlainText,
                        onCopy = viewModel::copyText,
                        onSaveArtifact = viewModel::saveArtifact,
                        onSaveMemory = { cat, text -> viewModel.addMemory(cat, text) },
                        onBuildDailyBriefing = viewModel::buildDailyBriefing,
                        onSetWeatherCity = viewModel::setWeatherCity,
                        onSetIncludeNotificationsInBriefing = viewModel::setIncludeNotificationsInBriefing,
                        onRefreshPermissions = { viewModel.refreshSystemState(activity) },
                        onImportDocIntel = viewModel::importDocumentIntel,
                        onSelectDocIntel = viewModel::selectDocIntel,
                        onDeleteDocIntel = viewModel::deleteDocIntel,
                        onSearchDocIntel = viewModel::searchDocIntel,
                        onAskDocIntel = viewModel::askDocIntel,
                        onSummarizeDocIntel = viewModel::summarizeDocIntel,
                        onExtractDocKeyPoints = viewModel::extractDocKeyPoints,
                        onSummarizeDocChapters = viewModel::summarizeDocChapters,
                        onGenerateDocQuiz = viewModel::generateDocQuiz,
                        onGenerateDocFlashcards = viewModel::generateDocFlashcards,
                        onOpenQuickSetting = viewModel::openQuickSetting,
                        onToggleTorch = { on ->
                            viewModel.requestToolExecution(activity, if (on) "flashlight_on" else "flashlight_off")
                        },
                        onRunDeepResearch = viewModel::runDeepResearch,
                        onAddTask = viewModel::addTask,
                        onToggleTask = viewModel::toggleTask,
                        onDeleteTask = viewModel::deleteTask,
                        onOpenCalendarInsert = viewModel::openCalendarInsert,
                        onOpenCalendarView = viewModel::openCalendarView,
                        onOrganizeVoiceNote = viewModel::organizeVoiceNote,
                        onExportPdf = viewModel::exportPdf,
                        onExportPptx = viewModel::exportPptx,
                        onAnalyzeSpreadsheetUri = viewModel::analyzeSpreadsheetUri,
                        onLoadAndSummarizeFileUri = viewModel::loadAndSummarizeFileUri,
                        onDraftEmail = viewModel::draftEmail,
                        onRefreshApps = viewModel::loadInstalledApps,
                        onLaunchApp = viewModel::launchInstalledApp,
                        onCaptureClipboard = viewModel::captureClipboard,
                        onSummarizeClip = viewModel::summarizeClip,
                        onDeleteClip = viewModel::deleteClip,
                        onRefreshNotifications = viewModel::refreshNotificationsSummary,
                        onOpenGoogleHome = viewModel::openGoogleHome,
                    )
                }
                composable(AnshDestination.CommandCenter.route) {
                    CommandCenterScreen(
                        uiState = uiState,
                        operatingState = operatingState,
                        onBack = { navController.popBackStack() },
                        onSetPersonalityMode = viewModel::setPersonalityMode,
                        onRunAgentTeam = viewModel::runAgentTeam,
                        onDecomposeTask = viewModel::decomposeTask,
                        onAnalyzeRepo = viewModel::analyzeGithubRepo,
                        onRunBugDetective = viewModel::runBugDetective,
                        onRunCodeReview = viewModel::runCodeReview,
                        onRunApiTest = viewModel::runApiTest,
                        onTranslate = viewModel::runLiveTranslate,
                        onAnalyzeDecision = viewModel::runDecisionAssistant,
                        onSimulateWorkflow = viewModel::simulateWorkflow,
                        onRunWorkflow = viewModel::runWorkflow,
                        onAddVoiceShortcut = viewModel::addVoiceShortcut,
                        onDeleteVoiceShortcut = viewModel::deleteVoiceShortcut,
                        onClearAuditLog = viewModel::clearAuditLog,
                        onSpeakText = viewModel::speakPlainText,
                        onCopy = viewModel::copyText,
                        onSaveArtifact = viewModel::saveArtifact,
                        onExportPdf = viewModel::exportPdf,
                        onRequestMic = onRequestMicPermission,
                        onRequestCamera = onRequestCameraPermission,
                        onRequestNotifs = onRequestNotificationPermission,
                        onOpenAccessibility = viewModel::openAccessibilitySettings,
                        onOpenOverlay = viewModel::openOverlaySettings,
                        onOpenNotifListener = viewModel::openNotificationListenerSettings,
                        onOpenDefaultAssistant = viewModel::openDefaultAssistantSettings,
                    )
                }
                composable(AnshDestination.Auth.route) {
                    AuthScreen(
                        authState = authState,
                        onBack = { navController.popBackStack() },
                        onContinueWithGoogle = { viewModel.signInWithGoogle(activity) },
                        onRetryRestore = viewModel::restoreAuthSession,
                        onLogout = { viewModel.logout(activity) },
                        onLogoutAll = { viewModel.logoutAll(activity) },
                    )
                }
                composable(AnshDestination.Settings.route) {
                    SettingsScreen(
                        uiState = uiState,
                        authState = authState,
                        onBack = { navController.popBackStack() },
                        onOpenAccount = { navigateTo(AnshDestination.Auth) },
                        onSetThemeMode = viewModel::setThemeMode,
                        onSetDynamicColor = viewModel::setDynamicColor,
                        onSetLanguage = viewModel::setSpeechLanguage,
                        onSetGeminiVoice = viewModel::setGeminiVoice,
                        onSetVoiceStyle = viewModel::setVoiceStyle,
                        onSetVoiceSpeed = viewModel::setVoiceSpeed,
                        onSetWhisperMode = viewModel::setWhisperMode,
                        onSetSttProvider = viewModel::setSttProvider,
                        onSetSpeakReplies = viewModel::setSpeakReplies,
                        onSetNotificationsEnabled = viewModel::setNotificationsEnabled,
                        onSetBiometricLock = viewModel::setBiometricLockEnabled,
                        onSaveApiKey = viewModel::saveApiKey,
                        onDeleteApiKey = viewModel::deleteApiKey,
                        onTestVoice = viewModel::testVoice,
                        onTestBiometric = { viewModel.testBiometric(fragmentActivity) },
                        onOpenDiagnostics = { navigateTo(AnshDestination.Diagnostics) },
                        onRequestNotificationPermission = onRequestNotificationPermission,
                        onRequestMicPermission = onRequestMicPermission,
                        onTestReplyNotification = viewModel::postSampleReplyNotification,
                        onTestProgressNotification = viewModel::postSampleProgressNotification,
                        onCheckUpdates = { viewModel.checkUpdates(activity) },
                        onInstallUpdate = { activity?.let { viewModel.installUpdate(it) } },
                        onOpenAppDetails = viewModel::openAppDetailsSettings,
                        onOpenDevices = { navigateTo(AnshDestination.Devices) },
                        onBugSupport = { viewModel.openBugSupport(activity) },
                        onCopyDiagnostics = viewModel::copySupportDiagnostics,
                    )
                }
            }
            }
        }
    }

    // Direct in-app update popup (no "Later" option — downloads in background & installs directly).
    val upd = uiState.update
    val showUpdateDialog = !upd.latestVersion.isNullOrBlank() &&
        !upd.releaseId.isNullOrBlank() &&
        !upd.legacy &&
        !upd.incompatible &&
        upd.phase in setOf("available", "downloading", "ready", "awaiting_permission", "installing", "awaiting_confirmation")
    if (showUpdateDialog) {
        val isDownloading = upd.phase == "downloading"
        val isInstalling = upd.phase == "installing" || upd.phase == "awaiting_confirmation"
        val isReady = upd.phase == "ready"
        val needsPerm = upd.phase == "awaiting_permission"
        val progress = if (upd.totalBytes > 0L) (upd.downloadedBytes.toFloat() / upd.totalBytes.toFloat()).coerceIn(0f, 1f) else -1f
        AlertDialog(
            onDismissRequest = { /* Mandatory update popup — no Later button */ },
            properties = DialogProperties(dismissOnBackPress = false, dismissOnClickOutside = false),
            shape = MaterialTheme.shapes.extraLarge,
            title = {
                Text(
                    text = when {
                        isDownloading -> "Downloading ANSH ${upd.latestVersion}"
                        isInstalling -> "Installing ANSH ${upd.latestVersion}"
                        isReady -> "Ready to install ${upd.latestVersion}"
                        needsPerm -> "Allow install for ${upd.latestVersion}"
                        else -> "Update available: ANSH ${upd.latestVersion}"
                    },
                )
            },
            text = {
                androidx.compose.foundation.layout.Column(
                    verticalArrangement = androidx.compose.foundation.layout.Arrangement.spacedBy(10.dp),
                ) {
                    if (upd.notes.isNotEmpty() && !isDownloading) {
                        upd.notes.take(5).forEach { note ->
                            Text("• $note", style = MaterialTheme.typography.bodySmall)
                        }
                    } else if (!isDownloading && !needsPerm) {
                        Text(
                            text = "Verified signed update ready to download in background and install directly.",
                            style = MaterialTheme.typography.bodySmall,
                        )
                    }
                    if (needsPerm) {
                        Text(
                            text = "Turn on 'Allow from this source' in Android Settings, then return and tap Install Now.",
                            style = MaterialTheme.typography.bodySmall,
                        )
                    }
                    if (isDownloading) {
                        if (progress >= 0f) {
                            LinearProgressIndicator(
                                progress = { progress },
                                modifier = Modifier.fillMaxWidth(),
                            )
                            val doneMb = upd.downloadedBytes / (1024f * 1024f)
                            val totalMb = upd.totalBytes / (1024f * 1024f)
                            val pct = (progress * 100f).toInt()
                            Text(
                                text = String.format(java.util.Locale.US, "%.1f / %.1f MB (%d%%) — downloading in background…", doneMb, totalMb, pct),
                                style = MaterialTheme.typography.bodySmall,
                            )
                        } else {
                            LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                            Text(
                                text = "Starting background download…",
                                style = MaterialTheme.typography.bodySmall,
                            )
                        }
                    }
                    if (isInstalling) {
                        LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                        Text(
                            text = "Confirm the Android installer prompt to finish updating.",
                            style = MaterialTheme.typography.bodySmall,
                        )
                    }
                    upd.error?.let { err ->
                        Text(
                            text = err,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.error,
                        )
                    }
                }
            },
            confirmButton = {
                when {
                    isDownloading -> Button(enabled = false, onClick = {}) { Text("Downloading…") }
                    isInstalling -> Button(enabled = false, onClick = {}) { Text("Installing…") }
                    isReady || needsPerm -> Button(
                        onClick = { activity?.let { viewModel.installUpdate(it) } },
                    ) { Text("Install Now") }
                    else -> Button(
                        onClick = { viewModel.startUpdateDownloadAndInstall(activity) },
                    ) { Text(if (upd.error != null) "Retry Download" else "Download & Install") }
                }
            },
        )
    }

    // Global Command Palette modal (quick jump to screens, modes & workflows)
    if (paletteOpen) {
        var q by remember { mutableStateOf("") }
        val entries = remember(operatingState.personalityMode) {
            listOf(
                Triple("Command Center", "Agents, Dev Lab, Translator & Workflows") { navigateTo(AnshDestination.CommandCenter) },
                Triple("Workspace", "Daily Briefing, PDF/OCR Intel, Tasks, CSV & Email") { navigateTo(AnshDestination.Workspace) },
                Triple("Camera Vision", "Scan objects, text & live scene description") { navigateTo(AnshDestination.Camera) },
                Triple("Automation", "Dynamic Island, Screen Share & Wake Word") { navigateTo(AnshDestination.Automation) },
                Triple("PC & TV Devices", "Cast scan, TV remote & Wake-on-LAN") { navigateTo(AnshDestination.Devices) },
                Triple("Diagnostics", "Voice latency, system health & tools matrix") { navigateTo(AnshDestination.Diagnostics) },
                Triple("Artifacts", "Saved code snippets & mission outputs") { navigateTo(AnshDestination.Artifacts) },
                Triple("Settings", "Voice, Keystore API keys, Updates & Support") { navigateTo(AnshDestination.Settings) },
            ) + com.ansh.ai.data.models.PersonalityMode.entries.map { m ->
                Triple("Mode: ${m.label}", m.tagline) { viewModel.setPersonalityMode(m) }
            } + com.ansh.ai.data.models.DefaultWorkflows.templates.map { wf ->
                Triple("Run: ${wf.name}", wf.description) { viewModel.runWorkflow(wf) }
            }
        }
        val filtered = remember(entries, q) {
            if (q.isBlank()) entries.take(10)
            else entries.filter { it.first.contains(q, true) || it.second.contains(q, true) }.take(12)
        }
        AlertDialog(
            onDismissRequest = { paletteOpen = false },
            title = { Text("Command Palette") },
            text = {
                androidx.compose.foundation.layout.Column(
                    verticalArrangement = androidx.compose.foundation.layout.Arrangement.spacedBy(8.dp),
                ) {
                    androidx.compose.material3.OutlinedTextField(
                        value = q,
                        onValueChange = { q = it },
                        placeholder = { Text("Jump to screen, mode, or workflow...") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth(),
                    )
                    androidx.compose.foundation.layout.Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(max = 320.dp)
                            .verticalScroll(rememberScrollState()),
                    ) {
                        filtered.forEach { (title, sub, action) ->
                            TextButton(
                                onClick = {
                                    paletteOpen = false
                                    action()
                                },
                                modifier = Modifier.fillMaxWidth(),
                            ) {
                                androidx.compose.foundation.layout.Column(modifier = Modifier.fillMaxWidth()) {
                                    Text(title, style = MaterialTheme.typography.labelLarge)
                                    Text(sub, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                }
                            }
                        }
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = { paletteOpen = false }) { Text("Close") }
            },
        )
    }

    // Permission-aware confirmation dialog for Medium / High risk device actions
    uiState.pendingConfirmation?.let { pending ->
        AlertDialog(
            onDismissRequest = viewModel::dismissToolConfirmation,
            shape = MaterialTheme.shapes.extraLarge,
            title = { Text("${pending.title} (${pending.risk.label})") },
            text = { Text(pending.description + if (pending.requiresBiometric) "\n\nBiometric verification required." else "") },
            confirmButton = {
                TextButton(onClick = { viewModel.confirmPendingTool(fragmentActivity) }) {
                    Text("Confirm")
                }
            },
            dismissButton = {
                TextButton(onClick = viewModel::dismissToolConfirmation) {
                    Text("Cancel")
                }
            },
        )
    }
}
