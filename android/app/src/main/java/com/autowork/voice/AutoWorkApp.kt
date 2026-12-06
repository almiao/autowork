package com.autowork.voice

import android.app.Application
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

class AutoWorkApp : Application() {
    lateinit var container: AppContainer
        private set

    private val appScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    override fun onCreate() {
        super.onCreate()
        container = AppContainer(this)
        container.workScheduler.scheduleDailyLocalCleanup()

        // Recover any interrupted recording sessions left over from a crash or reboot
        appScope.launch {
            runCatching {
                container.orphanRecoverer.recoverInterruptedSessions()
            }
        }
    }
}
