package net.cheeseverse.shutterlink.service

import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import net.cheeseverse.shutterlink.MainActivity
import net.cheeseverse.shutterlink.R
import net.cheeseverse.shutterlink.data.model.ImportState
import net.cheeseverse.shutterlink.data.model.LiveTransferState

object NotificationHelper {
    const val CHANNEL_LIVE = "live_transfer"
    const val CHANNEL_IMPORT = "camera_import"
    const val ID_LIVE = 1001
    const val ID_IMPORT = 1002

    fun ensureChannels(context: Context) {
        val manager = context.getSystemService(NotificationManager::class.java) ?: return
        manager.createNotificationChannel(
            NotificationChannel(CHANNEL_LIVE, "Live transfer", NotificationManager.IMPORTANCE_LOW).apply {
                description = "Listening for photos sent from the LUMIX camera"
                setShowBadge(false)
            }
        )
        manager.createNotificationChannel(
            NotificationChannel(CHANNEL_IMPORT, "Camera import", NotificationManager.IMPORTANCE_LOW).apply {
                description = "Progress while importing new photos from the camera"
                setShowBadge(false)
            }
        )
    }

    /** Posts a progress notification only when the user allows notifications. */
    fun notifyIfAllowed(context: Context, id: Int, notification: Notification) {
        if (ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) return
        runCatching { NotificationManagerCompat.from(context).notify(id, notification) }
    }

    fun liveNotification(context: Context, state: LiveTransferState): Notification {
        val text = when (state) {
            LiveTransferState.Idle -> "Stopped"
            LiveTransferState.Starting -> "Starting camera listener…"
            is LiveTransferState.Listening -> when {
                state.cameraConnected && state.lastReceived != null -> "Camera connected · last photo ${state.lastReceived}"
                state.cameraConnected -> "Camera connected · waiting for photos"
                state.deviceIp.isNotBlank() -> "Waiting for the camera on ${state.deviceIp}…"
                else -> "Waiting for the camera…"
            }
            is LiveTransferState.Error -> state.message
        }
        val open = PendingIntent.getActivity(
            context,
            0,
            Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        val stop = PendingIntent.getService(
            context,
            1,
            Intent(context, LiveTransferService::class.java).setAction(LiveTransferService.ACTION_STOP),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        return NotificationCompat.Builder(context, CHANNEL_LIVE)
            .setSmallIcon(R.drawable.ic_launcher_foreground)
            .setContentTitle("Shutterlink Live transfer")
            .setContentText(text)
            .setStyle(NotificationCompat.BigTextStyle().bigText(text))
            .setContentIntent(open)
            .setOngoing(state !is LiveTransferState.Error && state !is LiveTransferState.Idle)
            .setOnlyAlertOnce(true)
            .setCategory(NotificationCompat.CATEGORY_SERVICE)
            .addAction(android.R.drawable.ic_menu_close_clear_cancel, "Stop", stop)
            .build()
    }

    fun importNotification(context: Context, state: ImportState): Notification {
        val open = PendingIntent.getActivity(
            context,
            2,
            Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        val cancel = PendingIntent.getService(
            context,
            3,
            Intent(context, CameraImportService::class.java).setAction(CameraImportService.ACTION_CANCEL),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        val builder = NotificationCompat.Builder(context, CHANNEL_IMPORT)
            .setSmallIcon(R.drawable.ic_launcher_foreground)
            .setContentTitle("Importing new photos to Immich")
            .setContentIntent(open)
            .setOnlyAlertOnce(true)
            .setOngoing(true)
            .setCategory(NotificationCompat.CATEGORY_PROGRESS)
        var indeterminate = true
        when (state) {
            ImportState.Idle -> builder.setContentText("Starting…")
            ImportState.Scanning -> builder.setContentText("Scanning the camera…")
            is ImportState.Running -> {
                builder.setContentText("${state.currentName} · ${state.imported + state.queued} queued, ${state.skipped} already in Immich")
                if (state.totalScanned > 0) {
                    builder.setProgress(state.totalScanned, state.scanned.coerceAtMost(state.totalScanned), false)
                    indeterminate = false
                }
            }
            is ImportState.Completed -> builder.setContentText(state.message).setStyle(NotificationCompat.BigTextStyle().bigText(state.message))
            is ImportState.Error -> builder.setContentText(state.message).setStyle(NotificationCompat.BigTextStyle().bigText(state.message))
        }
        if (indeterminate) builder.setProgress(0, 0, true)
        if (state !is ImportState.Completed && state !is ImportState.Error) {
            builder.addAction(android.R.drawable.ic_menu_close_clear_cancel, "Stop", cancel)
        }
        return builder.build()
    }
}
