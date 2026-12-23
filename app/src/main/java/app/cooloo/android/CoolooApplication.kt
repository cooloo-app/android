package app.cooloo.android

import android.app.Application
import app.cooloo.android.data.repo.AppPreferences
import app.cooloo.android.data.repo.CoolooRepository
import app.cooloo.android.service.CoolooForegroundService
import app.cooloo.android.service.CoolooNotifications
import app.cooloo.android.service.CoolooSyncWorker
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

class CoolooApplication : Application() {
    lateinit var preferences: AppPreferences
        private set
    lateinit var repository: CoolooRepository
        private set

    private val appScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    override fun onCreate() {
        super.onCreate()
        CoolooNotifications.ensureChannels(this)
        preferences = AppPreferences(this)
        repository = CoolooRepository(this, preferences)
        repository.start()

        CoolooSyncWorker.schedule(this)
        if (preferences.settings.value.keepAliveEnabled) {
            runCatching { CoolooForegroundService.syncServiceState(this, true) }
        }

        appScope.launch {
            repository.incomingAlerts.collect { alert ->
                CoolooNotifications.postMessageNotification(
                    context = this@CoolooApplication,
                    roomId = alert.roomId,
                    roomName = alert.roomName,
                    senderShort = alert.senderShort,
                    preview = alert.preview
                )
            }
        }
    }
}
