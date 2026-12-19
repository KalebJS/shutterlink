package net.cheeseverse.shutterlink.ui.viewmodels

import android.app.Application
import android.content.Context
import android.content.Intent
import androidx.core.content.ContextCompat
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.isActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import net.cheeseverse.shutterlink.AppContainer
import net.cheeseverse.shutterlink.data.camera.LumixProtocol
import net.cheeseverse.shutterlink.data.model.CameraConnectionState
import net.cheeseverse.shutterlink.data.model.GalleryPage
import net.cheeseverse.shutterlink.data.model.LumixItem
import net.cheeseverse.shutterlink.service.CameraImportService

data class GalleryUiState(
    val page: GalleryPage? = null,
    val loading: Boolean = false,
    val error: String? = null,
    val detailItem: LumixItem? = null,
    val downloading: Boolean = false,
    val downloadProgress: Float? = null,
    val message: String? = null,
    val openUri: String? = null,
    val dates: Map<String, Long?> = emptyMap(),
)

class GalleryViewModel(
    application: Application,
    private val container: AppContainer,
) : AndroidViewModel(application) {
    private val _ui = MutableStateFlow(GalleryUiState())
    val ui: StateFlow<GalleryUiState> = _ui.asStateFlow()

    val cameraState = container.cameraRepository.state
    val importState = container.importController.state
    val settings = container.settings.settings
    val counts = container.mediaRepository.counts

    private var loadJob: Job? = null
    private var datesJob: Job? = null
    private var wasConnected = false

    init {
        viewModelScope.launch {
            cameraState.collect { state ->
                val connected = state is CameraConnectionState.Connected
                if (connected && !wasConnected) {
                    loadJob?.cancel()
                    _ui.update { it.copy(page = null, detailItem = null, error = null, loading = false, dates = emptyMap()) }
                    loadPageInternal(0, refreshFirst = false)
                } else if (!connected) {
                    loadJob?.cancel()
                    datesJob?.cancel()
                    _ui.update { it.copy(page = null, loading = false, detailItem = null, error = null, dates = emptyMap()) }
                }
                wasConnected = connected
            }
        }
    }

    fun loadPage(pageIndex: Int) {
        if (loadJob?.isActive == true) return
        loadPageInternal(pageIndex, refreshFirst = false)
    }

    private fun loadPageInternal(pageIndex: Int, refreshFirst: Boolean) {
        loadJob = viewModelScope.launch {
            _ui.update { it.copy(loading = true, error = null) }
            try {
                if (refreshFirst) container.cameraRepository.refreshTotal()
                val page = container.cameraRepository.browsePage(pageIndex, LumixProtocol.PAGE_SIZE)
                val connected = cameraState.value as? CameraConnectionState.Connected
                if (connected != null) {
                    _ui.update { it.copy(page = page, loading = false, error = null, dates = emptyMap()) }
                    loadDates(page, connected.host)
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                val message = e.message ?: "Could not load photos from the camera."
                _ui.update {
                    it.copy(
                        loading = false,
                        error = message,
                        message = if (it.page != null) "Could not load that page: $message" else null,
                    )
                }
            }
        }
    }

    private fun loadDates(page: GalleryPage, host: String) {
        datesJob?.cancel()
        datesJob = viewModelScope.launch {
            for (item in page.items) {
                if (!isActive) break
                val resource = item.thumbUrl ?: item.previewUrl ?: item.primaryOriginal?.url ?: continue
                val epoch = container.remoteImages.captureEpochMs(resource, host) ?: continue
                _ui.update { current ->
                    if (current.page?.pageIndex == page.pageIndex) {
                        current.copy(dates = current.dates + (item.id to epoch))
                    } else {
                        current
                    }
                }
            }
        }
    }

    fun refresh() {
        if (cameraState.value !is CameraConnectionState.Connected) return
        loadJob?.cancel()
        _ui.update { it.copy(detailItem = null) }
        loadPageInternal(0, refreshFirst = true)
    }

    fun older() {
        val page = _ui.value.page ?: return
        if (page.hasOlder) loadPage(page.pageIndex + 1)
    }

    fun newer() {
        val page = _ui.value.page ?: return
        if (page.hasNewer) loadPage(page.pageIndex - 1)
    }

    fun openDetail(item: LumixItem) {
        _ui.update { it.copy(detailItem = item) }
    }

    fun closeDetail() {
        if (_ui.value.downloading) return
        _ui.update { it.copy(detailItem = null) }
    }

    fun download(item: LumixItem) {
        if (_ui.value.downloading) return
        viewModelScope.launch {
            _ui.update { it.copy(downloading = true, downloadProgress = 0f, message = null) }
            try {
                val outcome = container.transferManager.downloadForGallery(item) { progress ->
                    _ui.update { it.copy(downloadProgress = progress) }
                }
                _ui.update {
                    it.copy(
                        downloading = false,
                        downloadProgress = null,
                        detailItem = null,
                        message = if (outcome.queuedForImmich) "Saved to gallery and queued for Immich" else "Saved to DCIM/Shutterlink",
                        openUri = outcome.localUri,
                    )
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _ui.update {
                    it.copy(
                        downloading = false,
                        downloadProgress = null,
                        detailItem = null,
                        message = "Download failed: ${e.message ?: "unknown error"}",
                    )
                }
            }
        }
    }

    fun startImport() {
        if (!settings.value.immichConfigured) {
            _ui.update { it.copy(message = "Set up Immich in Settings first.") }
            return
        }
        if (container.importController.isActive) return
        ContextCompat.startForegroundService(getApplication(), Intent(getApplication(), CameraImportService::class.java))
    }

    fun markAllProcessed() {
        if (!container.cameraRepository.isConnected) {
            _ui.update { it.copy(message = "Connect to the camera first.") }
            return
        }
        if (container.importController.isActive) return
        val intent = Intent(getApplication(), CameraImportService::class.java)
            .setAction(CameraImportService.ACTION_MARK_ALL)
        ContextCompat.startForegroundService(getApplication(), intent)
    }

    fun cancelImport() = container.importController.cancel()
    fun clearImportResult() = container.importController.clearResult()
    fun disconnect() = container.cameraRepository.disconnect()

    fun consumeMessage() = _ui.update { it.copy(message = null) }
    fun consumeOpenUri() = _ui.update { it.copy(openUri = null) }
}
