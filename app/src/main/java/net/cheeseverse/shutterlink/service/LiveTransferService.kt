package net.cheeseverse.shutterlink.service

import android.app.Service
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.IBinder
import androidx.core.app.ServiceCompat
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch
import net.cheeseverse.shutterlink.ShutterlinkApplication
import net.cheeseverse.shutterlink.data.model.LiveTransferState

class LiveTransferService : Service() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val container get() = (application as ShutterlinkApplication).container

    override fun onCreate() {
        super.onCreate()
        NotificationHelper.ensureChannels(this)
        scope.launch {
            container.liveTransfer.state.collectLatest { state ->
                when (state) {
                    LiveTransferState.Idle -> Unit
                    is LiveTransferState.Error -> {
                        NotificationHelper.notifyIfAllowed(this@LiveTransferService, NotificationHelper.ID_LIVE, NotificationHelper.liveNotification(this@LiveTransferService, state))
                        stopForeground(STOP_FOREGROUND_REMOVE)
                        stopSelf()
                    }
                    else -> {
                        NotificationHelper.notifyIfAllowed(this@LiveTransferService, NotificationHelper.ID_LIVE, NotificationHelper.liveNotification(this@LiveTransferService, state))
                    }
                }
            }
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            container.liveTransfer.stop()
            stopForeground(STOP_FOREGROUND_REMOVE)
            stopSelf()
            return START_NOT_STICKY
        }
        val notification = NotificationHelper.liveNotification(this, LiveTransferState.Starting)
        ServiceCompat.startForeground(
            this,
            NotificationHelper.ID_LIVE,
            notification,
            ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE,
        )
        container.liveTransfer.start()
        return START_STICKY
    }

    override fun onDestroy() {
        scope.cancel()
        container.liveTransfer.shutdown()
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    companion object {
        const val ACTION_STOP = "net.cheeseverse.shutterlink.action.STOP_LIVE"
    }
}
