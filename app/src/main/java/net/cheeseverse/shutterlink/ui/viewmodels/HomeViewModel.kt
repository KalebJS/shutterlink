package net.cheeseverse.shutterlink.ui.viewmodels

import android.app.Application
import android.content.Context
import android.content.Intent
import androidx.core.content.ContextCompat
import androidx.lifecycle.AndroidViewModel
import net.cheeseverse.shutterlink.AppContainer
import net.cheeseverse.shutterlink.service.CameraImportService
import net.cheeseverse.shutterlink.service.LiveTransferService

class HomeViewModel(
    application: Application,
    private val container: AppContainer,
) : AndroidViewModel(application) {
    val cameraState = container.cameraRepository.state
    val liveState = container.liveTransfer.state
    val counts = container.mediaRepository.counts
    val importState = container.importController.state
    val settings = container.settings.settings

    fun connect(manualHost: String?) = container.cameraRepository.connect(manualHost)
    fun disconnect() = container.cameraRepository.disconnect()

    fun startLive(context: Context) {
        ContextCompat.startForegroundService(context, Intent(context, LiveTransferService::class.java))
    }

    fun stopLive(context: Context) {
        context.stopService(Intent(context, LiveTransferService::class.java))
        container.liveTransfer.stop()
    }

    fun startImport(context: Context) {
        if (container.importController.isActive) return
        ContextCompat.startForegroundService(context, Intent(context, CameraImportService::class.java))
    }

    fun cancelImport() = container.importController.cancel()
    fun clearImportResult() = container.importController.clearResult()

    fun retryUploads() {
        container.mediaRepository.requeueUploading()
        container.mediaRepository.requeueAuthRequired()
        container.mediaRepository.requeueInterruptedImports()
        container.mediaRepository.requeueFailed()
        net.cheeseverse.shutterlink.data.immich.ImmichUploadWorker.enqueue(getApplication(), replace = true)
    }
}
