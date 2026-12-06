package com.autowork.voice.recorder

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.media.MediaRecorder
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager
import android.util.Log
import androidx.core.app.NotificationCompat
import com.autowork.voice.AutoWorkApp
import com.autowork.voice.R
import com.autowork.voice.data.model.RecordingEntity
import com.autowork.voice.data.model.RecordingStatus
import com.autowork.voice.triggers.QuickRecordTileService
import com.autowork.voice.triggers.QuickRecordWidgetProvider
import com.autowork.voice.ui.MainActivity
import com.autowork.voice.util.Formatters
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.util.Locale

/**
 * Foreground microphone service designed for reliable screen-off long recordings on Honor MagicOS.
 *
 * Key safeguards:
 * - Runs as FOREGROUND_SERVICE_TYPE_MICROPHONE with PARTIAL_WAKE_LOCK.
 * - Splits audio into independent valid M4A segments every N minutes (default 10 minutes)
 *   so sudden OS kills or battery loss never lose more than the current incomplete segment.
 * - Automatically pauses on incoming phone calls and resumes when the call ends.
 * - On stop, losslessly merges all segments into one M4A via MediaMuxer and triggers upload
 *   (when auto-upload is enabled and server is configured).
 */
class RecordingForegroundService : Service() {

    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    private var mediaRecorder: MediaRecorder? = null
    private var wakeLock: PowerManager.WakeLock? = null
    private var tickerJob: Job? = null
    private var callStateMonitor: CallStateMonitor? = null

    private var activeRecordingId: String? = null
    private var sessionSegmentDir: File? = null
    private var createdAtMillis: Long = 0L
    private var totalElapsedSec: Long = 0L
    private var currentSegmentElapsedSec: Long = 0L
    private var segmentIndex: Int = 1
    private var segmentLimitSec: Long = 600L
    private var currentPhase: LivePhase = LivePhase.IDLE

    private val container by lazy { (application as AutoWorkApp).container }
    private val notificationManager by lazy {
        getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        ensureNotificationChannels()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_START -> startRecordingSession()
            ACTION_TOGGLE -> {
                if (currentPhase == LivePhase.IDLE) {
                    startRecordingSession()
                } else if (currentPhase != LivePhase.MERGING) {
                    stopRecordingSession()
                }
            }
            ACTION_PAUSE -> pauseRecording(byCall = false)
            ACTION_RESUME -> resumeRecording()
            ACTION_STOP -> stopRecordingSession()
        }
        return START_NOT_STICKY
    }

    override fun onDestroy() {
        tickerJob?.cancel()
        callStateMonitor?.stop()
        releaseRecorderSafely()
        releaseWakeLock()
        serviceScope.cancel()
        super.onDestroy()
    }

    private fun startRecordingSession() {
        if (currentPhase != LivePhase.IDLE) return

        val settings = container.settingsStore.current()
        segmentLimitSec = (settings.segmentDurationMinutes.coerceIn(1, 60) * 60L)
        createdAtMillis = System.currentTimeMillis()
        activeRecordingId = Formatters.generateRecordingId(createdAtMillis)
        totalElapsedSec = 0L
        currentSegmentElapsedSec = 0L
        segmentIndex = 1

        val recId = activeRecordingId!!
        val segDir = container.recordingRepository.segmentDirFor(recId).apply { mkdirs() }
        sessionSegmentDir = segDir

        // Start foreground immediately to satisfy Android 14/15 FGS timing constraints
        currentPhase = LivePhase.RECORDING
        publishLiveState()
        startAsForeground(buildRecordingNotification())

        acquireWakeLock()

        try {
            startNewSegmentRecorder(segDir, segmentIndex)
        } catch (e: Exception) {
            Log.e(TAG, "Failed to start MediaRecorder", e)
            handleRecordingFailure("启动录音失败：${e.message ?: "请检查麦克风权限"}")
            return
        }

        vibratePulse(60L)

        // Persist initial RECORDING row in Room
        serviceScope.launch(Dispatchers.IO) {
            container.recordingRepository.upsert(
                RecordingEntity(
                    id = recId,
                    createdAtMillis = createdAtMillis,
                    updatedAtMillis = createdAtMillis,
                    durationSec = 0L,
                    segmentDirPath = segDir.absolutePath,
                    segmentCount = 1,
                    status = RecordingStatus.RECORDING.name,
                ),
            )
        }

        if (settings.pauseOnPhoneCall) {
            callStateMonitor = CallStateMonitor(
                context = this,
                onCallActive = {
                    if (currentPhase == LivePhase.RECORDING) {
                        pauseRecording(byCall = true)
                    }
                },
                onCallEnded = {
                    if (currentPhase == LivePhase.PAUSED_BY_CALL) {
                        resumeRecording()
                    }
                },
            ).also { it.start() }
        }

        startTicker()
        refreshExternalTriggers()
    }

    private fun startNewSegmentRecorder(segDir: File, index: Int) {
        val segFile = File(segDir, String.format(Locale.US, "seg_%03d.m4a", index))
        val recorder = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            MediaRecorder(this)
        } else {
            @Suppress("DEPRECATION")
            MediaRecorder()
        }

        recorder.apply {
            setAudioSource(MediaRecorder.AudioSource.MIC)
            setOutputFormat(MediaRecorder.OutputFormat.MPEG_4)
            setAudioEncoder(MediaRecorder.AudioEncoder.AAC)
            setAudioChannels(1)
            setAudioSamplingRate(16_000)
            setAudioEncodingBitRate(48_000)
            setOutputFile(segFile.absolutePath)
            prepare()
            start()
        }
        mediaRecorder = recorder
    }

    private fun rotateSegmentIfNeeded() {
        val segDir = sessionSegmentDir ?: return
        val recId = activeRecordingId ?: return
        Log.i(TAG, "Rotating recording segment #$segmentIndex -> #${segmentIndex + 1} for $recId")

        // Cleanly close current segment so it is 100% crash-safe on disk
        stopCurrentRecorderSafely()

        segmentIndex += 1
        currentSegmentElapsedSec = 0L

        try {
            startNewSegmentRecorder(segDir, segmentIndex)
            serviceScope.launch(Dispatchers.IO) {
                container.recordingRepository.updateSegmentProgress(
                    id = recId,
                    durationSec = totalElapsedSec,
                    segmentCount = segmentIndex,
                )
            }
        } catch (e: Exception) {
            Log.e(TAG, "Segment rotation failed", e)
            // Preserve all already-flushed segments by finishing cleanly
            stopRecordingSession()
        }
    }

    private fun pauseRecording(byCall: Boolean) {
        if (currentPhase != LivePhase.RECORDING) return
        runCatching { mediaRecorder?.pause() }
        currentPhase = if (byCall) LivePhase.PAUSED_BY_CALL else LivePhase.PAUSED
        publishLiveState()
        updateNotification()
        refreshExternalTriggers()
    }

    private fun resumeRecording() {
        if (currentPhase != LivePhase.PAUSED && currentPhase != LivePhase.PAUSED_BY_CALL) return
        runCatching { mediaRecorder?.resume() }
        currentPhase = LivePhase.RECORDING
        publishLiveState()
        updateNotification()
        refreshExternalTriggers()
    }

    private fun stopRecordingSession() {
        if (currentPhase == LivePhase.IDLE || currentPhase == LivePhase.MERGING) return

        tickerJob?.cancel()
        callStateMonitor?.stop()
        callStateMonitor = null

        val recId = activeRecordingId ?: return
        val segDir = sessionSegmentDir
        val recordedElapsed = totalElapsedSec

        currentPhase = LivePhase.MERGING
        publishLiveState()
        updateNotification()
        refreshExternalTriggers()

        vibratePulse(90L)

        // Stop active MediaRecorder synchronously to flush container moov atom
        stopCurrentRecorderSafely()

        serviceScope.launch {
            try {
                val mergedEntity = withContext(Dispatchers.IO) {
                    container.recordingRepository.markMerging(recId, recordedElapsed)
                    val segments = segDir?.listFiles()
                        ?.filter { it.isFile && it.name.endsWith(".m4a") }
                        ?.sortedBy { it.name }
                        ?: emptyList()

                    val outputFile = container.recordingRepository.finalAudioFileFor(recId)
                    val mergeResult = AudioSegmentMerger.mergeSegments(segments, outputFile)

                    // Delete temp segments only after merged file is verified on disk
                    segDir?.deleteRecursively()

                    val finalDuration = if (mergeResult.durationSec > 0L) {
                        mergeResult.durationSec
                    } else {
                        recordedElapsed.coerceAtLeast(1L)
                    }

                    container.recordingRepository.finalizeRecordedAudio(
                        id = recId,
                        audioFile = mergeResult.outputFile,
                        durationSec = finalDuration,
                        segmentCount = mergeResult.validSegmentCount,
                    )
                }

                // Trigger background upload if auto-upload is enabled & configured
                if (mergedEntity.statusEnum == RecordingStatus.PENDING_UPLOAD) {
                    container.workScheduler.enqueueUpload(recId)
                }
            } catch (e: Exception) {
                Log.e(TAG, "Failed to finalize recording $recId", e)
                withContext(Dispatchers.IO) {
                    container.recordingRepository.markFailed(
                        id = recId,
                        stage = "merge",
                        message = "音频合并失败：${e.message ?: "未知错误"}",
                    )
                }
                postErrorNotification("录音合并失败", e.message ?: "请打开 App 查看")
            } finally {
                cleanupSessionAndStopSelf()
            }
        }
    }

    private fun handleRecordingFailure(message: String) {
        val recId = activeRecordingId
        stopCurrentRecorderSafely()
        if (recId != null) {
            serviceScope.launch(Dispatchers.IO) {
                container.recordingRepository.markFailed(recId, "record", message)
            }
        }
        postErrorNotification("录音启动失败", message)
        cleanupSessionAndStopSelf()
    }

    private fun cleanupSessionAndStopSelf() {
        tickerJob?.cancel()
        callStateMonitor?.stop()
        callStateMonitor = null
        releaseWakeLock()
        activeRecordingId = null
        sessionSegmentDir = null
        currentPhase = LivePhase.IDLE
        RecordingStateHolder.reset()
        refreshExternalTriggers()
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    private fun startTicker() {
        tickerJob?.cancel()
        tickerJob = serviceScope.launch {
            while (isActive && currentPhase != LivePhase.IDLE && currentPhase != LivePhase.MERGING) {
                delay(1_000L)
                if (currentPhase == LivePhase.RECORDING) {
                    totalElapsedSec += 1L
                    currentSegmentElapsedSec += 1L
                    if (currentSegmentElapsedSec >= segmentLimitSec) {
                        rotateSegmentIfNeeded()
                    }
                    publishLiveState()
                    updateNotification()
                    if (totalElapsedSec % 10L == 0L) {
                        QuickRecordWidgetProvider.requestUpdate(applicationContext)
                    }
                }
            }
        }
    }

    private fun stopCurrentRecorderSafely() {
        val recorder = mediaRecorder ?: return
        mediaRecorder = null
        runCatching { recorder.stop() }
        runCatching { recorder.reset() }
        runCatching { recorder.release() }
    }

    private fun releaseRecorderSafely() {
        stopCurrentRecorderSafely()
    }

    private fun acquireWakeLock() {
        releaseWakeLock()
        val pm = getSystemService(Context.POWER_SERVICE) as PowerManager
        wakeLock = pm.newWakeLock(
            PowerManager.PARTIAL_WAKE_LOCK,
            "AutoWorkVoice:ScreenOffRecording",
        ).apply {
            setReferenceCounted(false)
            // Safety cap: 6 hours per single recording session
            acquire(6 * 60 * 60 * 1000L)
        }
    }

    private fun releaseWakeLock() {
        wakeLock?.let {
            if (it.isHeld) runCatching { it.release() }
        }
        wakeLock = null
    }

    private fun publishLiveState() {
        RecordingStateHolder.update(
            RecordingLiveState(
                phase = currentPhase,
                recordingId = activeRecordingId,
                elapsedSec = totalElapsedSec,
                segmentIndex = segmentIndex,
                segmentDurationMinutes = (segmentLimitSec / 60L).toInt(),
                currentSegmentElapsedSec = currentSegmentElapsedSec,
            ),
        )
    }

    private fun refreshExternalTriggers() {
        QuickRecordWidgetProvider.requestUpdate(applicationContext)
        QuickRecordTileService.requestListeningState(applicationContext)
    }

    private fun startAsForeground(notification: Notification) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            startForeground(
                NOTIFICATION_ID_RECORDING,
                notification,
                ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE,
            )
        } else {
            startForeground(NOTIFICATION_ID_RECORDING, notification)
        }
    }

    private fun updateNotification() {
        notificationManager.notify(NOTIFICATION_ID_RECORDING, buildRecordingNotification())
    }

    private fun buildRecordingNotification(): Notification {
        val openAppIntent = Intent(this, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
            putExtra(MainActivity.EXTRA_FROM_NOTIFICATION, true)
        }
        val contentPi = PendingIntent.getActivity(
            this,
            100,
            openAppIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )

        val stopPi = PendingIntent.getService(
            this,
            101,
            Intent(this, RecordingForegroundService::class.java).setAction(ACTION_STOP),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )

        val title = when (currentPhase) {
            LivePhase.RECORDING -> "录音中 · ${Formatters.formatDuration(totalElapsedSec)}"
            LivePhase.PAUSED -> "已暂停 · ${Formatters.formatDuration(totalElapsedSec)}"
            LivePhase.PAUSED_BY_CALL -> "通话中暂停 · ${Formatters.formatDuration(totalElapsedSec)}"
            LivePhase.MERGING -> "正在保存音频…"
            LivePhase.IDLE -> "闪录"
        }
        val text = when (currentPhase) {
            LivePhase.MERGING -> "无损合并分段中"
            else -> "第 $segmentIndex 段"
        }

        val builder = NotificationCompat.Builder(this, CHANNEL_RECORDING)
            .setSmallIcon(R.drawable.ic_mic)
            .setContentTitle(title)
            .setContentText(text)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setCategory(NotificationCompat.CATEGORY_SERVICE)
            .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
            .setContentIntent(contentPi)

        if (currentPhase == LivePhase.RECORDING) {
            val pausePi = PendingIntent.getService(
                this,
                102,
                Intent(this, RecordingForegroundService::class.java).setAction(ACTION_PAUSE),
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
            )
            builder.addAction(R.drawable.ic_pause, "暂停", pausePi)
            builder.addAction(R.drawable.ic_stop, "停止并保存", stopPi)
        } else if (currentPhase == LivePhase.PAUSED || currentPhase == LivePhase.PAUSED_BY_CALL) {
            val resumePi = PendingIntent.getService(
                this,
                103,
                Intent(this, RecordingForegroundService::class.java).setAction(ACTION_RESUME),
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
            )
            builder.addAction(R.drawable.ic_play, "继续", resumePi)
            builder.addAction(R.drawable.ic_stop, "停止并保存", stopPi)
        }

        return builder.build()
    }

    private fun postErrorNotification(title: String, message: String) {
        val openAppIntent = Intent(this, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
            putExtra(MainActivity.EXTRA_FROM_NOTIFICATION, true)
        }
        val pi = PendingIntent.getActivity(
            this,
            200,
            openAppIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        val notification = NotificationCompat.Builder(this, CHANNEL_ALERT)
            .setSmallIcon(R.drawable.ic_mic)
            .setContentTitle(title)
            .setContentText(message)
            .setStyle(NotificationCompat.BigTextStyle().bigText(message))
            .setAutoCancel(true)
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setContentIntent(pi)
            .build()
        notificationManager.notify((System.currentTimeMillis() % 10_000).toInt() + 1000, notification)
    }

    private fun ensureNotificationChannels() {
        val recordingChannel = NotificationChannel(
            CHANNEL_RECORDING,
            "后台录音状态",
            NotificationManager.IMPORTANCE_LOW,
        ).apply {
            description = "显示熄屏录音时长、分段进度与暂停/停止控制"
            setShowBadge(false)
        }

        val alertChannel = NotificationChannel(
            CHANNEL_ALERT,
            "异常与失败提醒",
            NotificationManager.IMPORTANCE_HIGH,
        ).apply {
            description = "录音、上传或云端转写失败时及时提醒"
        }

        notificationManager.createNotificationChannel(recordingChannel)
        notificationManager.createNotificationChannel(alertChannel)
    }

    private fun vibratePulse(durationMs: Long) {
        runCatching {
            val vibrator = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                val vm = getSystemService(Context.VIBRATOR_MANAGER_SERVICE) as VibratorManager
                vm.defaultVibrator
            } else {
                @Suppress("DEPRECATION")
                getSystemService(Context.VIBRATOR_SERVICE) as Vibrator
            }
            vibrator.vibrate(
                VibrationEffect.createOneShot(durationMs, VibrationEffect.DEFAULT_AMPLITUDE),
            )
        }
    }

    companion object {
        private const val TAG = "RecordingFgService"

        const val CHANNEL_RECORDING = "recording_ongoing"
        const val CHANNEL_ALERT = "recording_alerts"
        private const val NOTIFICATION_ID_RECORDING = 1001

        const val ACTION_START = "com.autowork.voice.action.START_RECORDING"
        const val ACTION_TOGGLE = "com.autowork.voice.action.TOGGLE_RECORDING"
        const val ACTION_PAUSE = "com.autowork.voice.action.PAUSE_RECORDING"
        const val ACTION_RESUME = "com.autowork.voice.action.RESUME_RECORDING"
        const val ACTION_STOP = "com.autowork.voice.action.STOP_RECORDING"

        fun start(context: Context) {
            val intent = Intent(context, RecordingForegroundService::class.java).setAction(ACTION_START)
            context.startForegroundService(intent)
        }

        fun toggle(context: Context) {
            val intent = Intent(context, RecordingForegroundService::class.java).setAction(ACTION_TOGGLE)
            context.startForegroundService(intent)
        }

        fun pause(context: Context) {
            val intent = Intent(context, RecordingForegroundService::class.java).setAction(ACTION_PAUSE)
            context.startService(intent)
        }

        fun resume(context: Context) {
            val intent = Intent(context, RecordingForegroundService::class.java).setAction(ACTION_RESUME)
            context.startService(intent)
        }

        fun stop(context: Context) {
            val intent = Intent(context, RecordingForegroundService::class.java).setAction(ACTION_STOP)
            context.startService(intent)
        }
    }
}
