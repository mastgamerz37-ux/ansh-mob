package com.ansh.ai

import android.Manifest
import android.app.Activity
import android.content.Context
import android.content.Intent
import android.media.projection.MediaProjectionManager
import android.os.Build
import android.os.Bundle
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.fragment.app.FragmentActivity
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.ansh.ai.core.navigation.AnshDestination
import com.ansh.ai.core.navigation.AnshNavHost
import com.ansh.ai.core.systemui.applyAnshEdgeToEdge
import com.ansh.ai.core.theme.AnshTheme
import com.ansh.ai.notifications.NotificationTemplates
import com.ansh.ai.platform.screen.ScreenShareService
import com.ansh.ai.platform.wake.AnshWakeWordService
import com.ansh.ai.viewmodel.AnshViewModel
import com.jarvis.phone.AnshNativeFacade
import com.jarvis.phone.AssistInbox
import com.jarvis.phone.RoutineAlarms
import com.jarvis.phone.ShareInbox

/**
 * Sole launcher and primary UI host for ANSH (Kotlin + Jetpack Compose + Material 3).
 * No WebView or React frontend runtime is loaded on Android.
 * Extends `FragmentActivity` so AndroidX `BiometricPrompt` works natively.
 */
class NativeMainActivity : FragmentActivity() {
    private val viewModel: AnshViewModel by viewModels()
    private var requestedRoute by mutableStateOf<String?>(null)
    private var pendingSharedText by mutableStateOf<String?>(null)
    private var startVoiceToken by mutableIntStateOf(0)

    private val micPermissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission(),
    ) { viewModel.refreshSystemState(this) }

    private val cameraPermissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission(),
    ) { viewModel.refreshSystemState(this) }

    private val notificationPermissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission(),
    ) { viewModel.refreshSystemState(this) }

    private val screenShareLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult(),
    ) { result ->
        val data = result.data
        if (result.resultCode == Activity.RESULT_OK && data != null) {
            ScreenShareService.start(this, result.resultCode, data)
        }
        viewModel.refreshSystemState(this)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        applyAnshEdgeToEdge(darkTheme = true)
        super.onCreate(savedInstanceState)
        AnshNativeFacade.initializeActivity(this)
        viewModel.attachActivity(this)
        handleIncomingIntent(intent)

        setContent {
            val uiState by viewModel.uiState.collectAsStateWithLifecycle()
            AnshTheme(
                themeMode = uiState.themeMode,
                dynamicColor = uiState.dynamicColor,
            ) {
                AnshNavHost(
                    viewModel = viewModel,
                    initialRoute = requestedRoute,
                    sharedText = pendingSharedText,
                    startVoiceToken = startVoiceToken,
                    onSharedTextConsumed = { pendingSharedText = null },
                    onRequestMicPermission = {
                        micPermissionLauncher.launch(Manifest.permission.RECORD_AUDIO)
                    },
                    onRequestCameraPermission = {
                        cameraPermissionLauncher.launch(Manifest.permission.CAMERA)
                    },
                    onRequestNotificationPermission = {
                        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                            notificationPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
                        } else {
                            viewModel.openAppDetailsSettings()
                        }
                    },
                    onRequestScreenShare = {
                        val mgr = getSystemService(Context.MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
                        screenShareLauncher.launch(mgr.createScreenCaptureIntent())
                    },
                )
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handleIncomingIntent(intent)
    }

    override fun onStart() {
        super.onStart()
        AssistInbox.shown = true
    }

    override fun onResume() {
        super.onResume()
        viewModel.attachActivity(this)
        viewModel.refreshSystemState(this)
    }

    @Deprecated("Deprecated in Java")
    override fun onRequestPermissionsResult(
        requestCode: Int,
        permissions: Array<String>,
        grantResults: IntArray,
    ) {
        @Suppress("DEPRECATION")
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        viewModel.refreshSystemState(this)
    }

    override fun onStop() {
        super.onStop()
        AssistInbox.shown = false
        AssistInbox.setCompact(this, false)
    }

    private fun handleIncomingIntent(intent: Intent?) {
        if (intent == null) return
        val routineTapBefore = RoutineAlarms.tap.seq
        RoutineAlarms.takeTap(intent)
        if (RoutineAlarms.tap.seq != routineTapBefore) {
            requestedRoute = AnshDestination.Routines.route
        }

        val shareBefore = ShareInbox.shared.seq
        ShareInbox.take(intent)
        if (ShareInbox.shared.seq != shareBefore) {
            val text = ShareInbox.shared.text.trim()
            if (text.isNotEmpty()) pendingSharedText = text
        }

        if (AssistInbox.take(this, intent) || AssistInbox.takeWake() ||
            intent.getBooleanExtra(AnshWakeWordService.EXTRA_WAKE_TRIGGERED, false)
        ) {
            intent.removeExtra(AnshWakeWordService.EXTRA_WAKE_TRIGGERED)
            startVoiceToken += 1
        }

        val routeExtra = intent.getStringExtra(NotificationTemplates.EXTRA_ROUTE)
        if (!routeExtra.isNullOrBlank()) {
            requestedRoute = routeExtra
        }
    }
}
