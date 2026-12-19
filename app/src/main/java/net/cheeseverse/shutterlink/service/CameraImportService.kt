package net.cheeseverse.shutterlink.service

import android.app.Service
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.IBinder
import androidx.core.app.ServiceCompat
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch
import net.cheeseverse.shutterlink.ShutterlinkApplication
import net.cheeseverse.shutterlink.data.model.ImportState

class CameraImportService : Service() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val container get() = (application as ShutterlinkApplication).container
    private var collectJob: Job? = null

    override fun onCreate() {
        super.onCreate()
        NotificationHelper.ensureChannels(this)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_CANCEL) {
            container.importController.cancel()
            return START_NOT_STICKY
        }
        ServiceCompat.startForeground(
            this,
            NotificationHelper.ID_IMPORT,
            NotificationHelper.importNotification(this, ImportState.Scanning),
            ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE,
        )
        if (!container.importController.start()) {
            stopForeground(STOP_FOREGROUND_REMOVE)
            stopSelf()
            return START_NOT_STICKY
        }
        collectJob?.cancel()
        collectJob = scope.launch {
            container.importController.state.collectLatest { state ->
                when (state) {
                    ImportState.Idle -> {
                        stopForeground(STOP_FOREGROUND_REMOVE)
                        stopSelf()
                    }
                    ImportState.Scanning, is ImportState.Running -> {
                        NotificationHelper.notifyIfAllowed(this@CameraImportService, NotificationHelper.ID_IMPORT, NotificationHelper.importNotification(this@CameraImportService, state))
                    }
                    is ImportState.Completed, is ImportState.Error -> {
                        NotificationHelper.notifyIfAllowed(this@CameraImportService, NotificationHelper.ID_IMPORT, NotificationHelper.importNotification(this@CameraImportService, state))
                        stopForeground(STOP_FOREGROUND_DETACH)
                        stopSelf()
                    }
                }
            }
        }
        return START_NOT_STICKY
    }

    override fun onDestroy() {
        scope.cancel()
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    companion object {
        const val ACTION_CANCEL = "net.cheeseverse.shutterlink.action.CANCEL_IMPORT"
    }
}
