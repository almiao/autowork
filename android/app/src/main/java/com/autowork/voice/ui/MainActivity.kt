package com.autowork.voice.ui

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.core.content.ContextCompat
import com.autowork.voice.AutoWorkApp
import com.autowork.voice.recorder.LivePhase
import com.autowork.voice.recorder.RecordingForegroundService
import com.autowork.voice.recorder.RecordingStateHolder
import com.autowork.voice.ui.theme.AutoWorkVoiceTheme

private enum class AppScreen {
    HOME,
    SETTINGS,
    GUIDE,
}

class MainActivity : ComponentActivity() {

    private val viewModel: MainViewModel by viewModels()
    private var pendingStartRecordingAfterPermission = false

    private val permissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions(),
    ) { grants ->
        val audioGranted = grants[Manifest.permission.RECORD_AUDIO] == true ||
            hasPermission(Manifest.permission.RECORD_AUDIO)

        if (audioGranted && pendingStartRecordingAfterPermission) {
            pendingStartRecordingAfterPermission = false
            RecordingForegroundService.start(this)
        } else if (!audioGranted && pendingStartRecordingAfterPermission) {
            pendingStartRecordingAfterPermission = false
            viewModel.showMessage("需要麦克风权限才能开始录音")
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()

        val handledShare = handleIncomingShareIntent(intent)
        val fromNotification = intent?.getBooleanExtra(EXTRA_FROM_NOTIFICATION, false) == true
        val forceAutoStart = intent?.getBooleanExtra(EXTRA_AUTO_START_AFTER_PERMISSION, false) == true
        val autoRecordOnLaunch = (application as AutoWorkApp)
            .container
            .settingsStore
            .current()
            .autoRecordOnLaunch

        if (savedInstanceState == null && !handledShare && !fromNotification) {
            if (forceAutoStart || autoRecordOnLaunch) {
                if (RecordingStateHolder.state.value.phase == LivePhase.IDLE) {
                    requestPermissionsAndStartRecording()
                }
            } else {
                requestOptionalRuntimePermissions()
            }
        }

        setContent {
            AutoWorkVoiceTheme {
                val recordings by viewModel.recordings.collectAsState()
                val liveState by viewModel.liveState.collectAsState()
                val settings by viewModel.settings.collectAsState()
                val playingId by viewModel.playingRecordingId.collectAsState()
                val snackbarMessage by viewModel.snackbarMessage.collectAsState()
                val connectionTest by viewModel.connectionTest.collectAsState()

                var currentScreen by remember { mutableStateOf(AppScreen.HOME) }

                BackHandler(enabled = currentScreen != AppScreen.HOME) {
                    viewModel.resetConnectionTest()
                    currentScreen = AppScreen.HOME
                }

                when (currentScreen) {
                    AppScreen.HOME -> {
                        HomeScreen(
                            recordings = recordings,
                            liveState = liveState,
                            settings = settings,
                            playingRecordingId = playingId,
                            snackbarMessage = snackbarMessage,
                            onSnackbarShown = { viewModel.clearSnackbar() },
                            onStartRecording = { requestPermissionsAndStartRecording() },
                            onPauseRecording = { RecordingForegroundService.pause(this) },
                            onResumeRecording = { RecordingForegroundService.resume(this) },
                            onStopRecording = { RecordingForegroundService.stop(this) },
                            onOpenGuide = { currentScreen = AppScreen.GUIDE },
                            onOpenSettings = { currentScreen = AppScreen.SETTINGS },
                            onRefreshStatus = { viewModel.refreshCloudStatuses() },
                            onUploadOrRetry = { id -> viewModel.uploadOrRetry(id) },
                            onUploadAllPending = { viewModel.uploadAllPendingOrLocal() },
                            onTogglePlayback = { entity -> viewModel.toggleLocalPlayback(entity) },
                            onSaveMetadata = { id, title, tags, note ->
                                viewModel.saveMetadata(id, title, tags, note)
                            },
                            onDeleteRecording = { id -> viewModel.deleteRecording(id) },
                        )
                    }
                    AppScreen.SETTINGS -> {
                        SettingsScreen(
                            settings = settings,
                            connectionTest = connectionTest,
                            onBack = {
                                viewModel.resetConnectionTest()
                                currentScreen = AppScreen.HOME
                            },
                            onOpenGuide = { currentScreen = AppScreen.GUIDE },
                            onUpdateSettings = { transform -> viewModel.updateSettings(transform) },
                            onTestConnection = { url, token -> viewModel.testServerConnection(url, token) },
                        )
                    }
                    AppScreen.GUIDE -> {
                        GuideScreen(
                            onBack = { currentScreen = AppScreen.HOME },
                        )
                    }
                }
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handleIncomingShareIntent(intent)
    }

    private fun handleIncomingShareIntent(intent: Intent?): Boolean {
        if (intent?.action != Intent.ACTION_SEND) return false
        val mime = intent.type ?: return false
        if (!mime.startsWith("audio/")) return false

        val uri: Uri? = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            intent.getParcelableExtra(Intent.EXTRA_STREAM, Uri::class.java)
        } else {
            @Suppress("DEPRECATION")
            intent.getParcelableExtra(Intent.EXTRA_STREAM)
        }
        if (uri != null) {
            viewModel.importExternalAudio(uri)
            return true
        }
        return false
    }

    private fun requestPermissionsAndStartRecording() {
        val required = buildNeededPermissions(includeAudio = true)
        if (hasPermission(Manifest.permission.RECORD_AUDIO)) {
            if (required.isNotEmpty()) {
                permissionLauncher.launch(required.toTypedArray())
            }
            RecordingForegroundService.start(this)
        } else {
            pendingStartRecordingAfterPermission = true
            permissionLauncher.launch(required.toTypedArray())
        }
    }

    private fun requestOptionalRuntimePermissions() {
        val needed = buildNeededPermissions(includeAudio = false)
        if (needed.isNotEmpty()) {
            permissionLauncher.launch(needed.toTypedArray())
        }
    }

    private fun buildNeededPermissions(includeAudio: Boolean): List<String> = buildList {
        if (includeAudio && !hasPermission(Manifest.permission.RECORD_AUDIO)) {
            add(Manifest.permission.RECORD_AUDIO)
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            !hasPermission(Manifest.permission.POST_NOTIFICATIONS)
        ) {
            add(Manifest.permission.POST_NOTIFICATIONS)
        }
        if (!hasPermission(Manifest.permission.READ_PHONE_STATE)) {
            add(Manifest.permission.READ_PHONE_STATE)
        }
    }

    private fun hasPermission(permission: String): Boolean =
        ContextCompat.checkSelfPermission(this, permission) == PackageManager.PERMISSION_GRANTED

    companion object {
        const val EXTRA_FROM_NOTIFICATION = "extra_from_notification"
        const val EXTRA_AUTO_START_AFTER_PERMISSION = "extra_auto_start_after_permission"
    }
}
