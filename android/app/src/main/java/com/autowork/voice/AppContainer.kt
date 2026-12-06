package com.autowork.voice

import android.content.Context
import com.autowork.voice.data.local.AppDatabase
import com.autowork.voice.data.local.SettingsStore
import com.autowork.voice.data.remote.TosMultipartUploader
import com.autowork.voice.data.remote.VoiceApiClient
import com.autowork.voice.data.repository.RecordingRepository
import com.autowork.voice.recorder.ExternalAudioImporter
import com.autowork.voice.recorder.OrphanSessionRecoverer
import com.autowork.voice.worker.WorkScheduler

class AppContainer(context: Context) {
    private val appContext = context.applicationContext

    val settingsStore: SettingsStore = SettingsStore(appContext)
    val database: AppDatabase = AppDatabase.build(appContext)
    val apiClient: VoiceApiClient = VoiceApiClient()
    val tosUploader: TosMultipartUploader = TosMultipartUploader()

    val recordingRepository: RecordingRepository = RecordingRepository(
        context = appContext,
        dao = database.recordingDao(),
        settingsStore = settingsStore,
    )

    val workScheduler: WorkScheduler = WorkScheduler(
        context = appContext,
        settingsStore = settingsStore,
    )

    val orphanRecoverer: OrphanSessionRecoverer = OrphanSessionRecoverer(
        repository = recordingRepository,
        workScheduler = workScheduler,
    )

    val externalAudioImporter: ExternalAudioImporter = ExternalAudioImporter(
        context = appContext,
        repository = recordingRepository,
        workScheduler = workScheduler,
    )
}
