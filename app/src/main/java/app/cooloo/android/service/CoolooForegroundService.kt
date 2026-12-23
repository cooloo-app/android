package app.cooloo.android.service

import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import androidx.core.app.ServiceCompat
import app.cooloo.android.CoolooApplication
import app.cooloo.android.data.repo.ConnectionState
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

class CoolooForegroundService : Service() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var pollJob: Job? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        CoolooNotifications.ensureChannels(this)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val notification = CoolooNotifications.buildStatusNotification(this, "后台保持连接中…")
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            ServiceCompat.startForeground(
                this,
                CoolooNotifications.FOREGROUND_ID,
                notification,
                ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC
            )
        } else {
            startForeground(CoolooNotifications.FOREGROUND_ID, notification)
        }

        val repo = (application as CoolooApplication).repository
        repo.start()
        pollJob?.cancel()
        pollJob = scope.launch {
            while (isActive) {
                val st = repo.connectionState.value
                val text = when (st) {
                    is ConnectionState.Connected -> "已连接 ${st.host}:${st.port}"
                    is ConnectionState.Connecting -> "正在连接 ${st.host}:${st.port}…"
                    else -> "等待重连…"
                }
                val nm = getSystemService(Context.NOTIFICATION_SERVICE) as android.app.NotificationManager
                nm.notify(
                    CoolooNotifications.FOREGROUND_ID,
                    CoolooNotifications.buildStatusNotification(this@CoolooForegroundService, text)
                )
                if (st is ConnectionState.Connected) {
                    repo.refreshRooms()
                }
                delay(15_000L)
            }
        }
        return START_STICKY
    }

    override fun onDestroy() {
        pollJob?.cancel()
        scope.cancel()
        super.onDestroy()
    }

    companion object {
        fun syncServiceState(context: Context, enabled: Boolean) {
            val intent = Intent(context, CoolooForegroundService::class.java)
            if (enabled) {
                context.startForegroundService(intent)
            } else {
                context.stopService(intent)
            }
        }
    }
}
