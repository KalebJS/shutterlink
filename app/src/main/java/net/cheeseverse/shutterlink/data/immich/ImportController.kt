package net.cheeseverse.shutterlink.data.immich

import android.content.Context
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import net.cheeseverse.shutterlink.data.camera.CameraConnectionException
import net.cheeseverse.shutterlink.data.camera.CameraRepository
import net.cheeseverse.shutterlink.data.camera.CameraHttpException
import net.cheeseverse.shutterlink.data.camera.LumixProtocol
import net.cheeseverse.shutterlink.data.library.MediaRepository
import net.cheeseverse.shutterlink.data.model.ImportState
import net.cheeseverse.shutterlink.data.settings.SettingsRepository
import net.cheeseverse.shutterlink.data.transfer.ImportItemOutcome
import net.cheeseverse.shutterlink.data.transfer.InvalidMediaException
import net.cheeseverse.shutterlink.data.transfer.MediaTransferManager

/**
 * One-tap scan of the camera card. New media is streamed into durable app-private staging
 * and queued for Immich. Completed items are never downloaded twice.
 */
class ImportController(
    private val context: Context,
    private val cameraRepository: CameraRepository,
    private val settings: SettingsRepository,
    private val mediaRepository: MediaRepository,
    private val transferManager: MediaTransferManager,
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val _state = MutableStateFlow<ImportState>(ImportState.Idle)
    val state: StateFlow<ImportState> = _state.asStateFlow()
    private var job: Job? = null

    val isActive: Boolean get() = job?.isActive == true

    fun start(): Boolean {
        if (job?.isActive == true) return true
        if (!settings.settings.value.immichConfigured) {
            _state.value = ImportState.Error("Set up Immich in Settings before importing.")
            return false
        }
        if (!cameraRepository.isConnected) {
            _state.value = ImportState.Error("Connect to the camera before importing.")
            return false
        }
        job = scope.launch { runImport() }
        return true
    }

    fun cancel() {
        job?.cancel()
    }

    fun clearResult() {
        if (job?.isActive != true) _state.value = ImportState.Idle
    }

    private suspend fun runImport() {
        var scanned = 0
        var imported = 0
        var queuedExisting = 0
        var skipped = 0
        var failed = 0
        try {
            _state.value = ImportState.Scanning
            val total = cameraRepository.refreshTotal()
            if (total <= 0) {
                _state.value = ImportState.Completed(0, 0, 0, 0, "No photos or videos were found on the camera.")
                return
            }
            val pageSize = LumixProtocol.IMPORT_PAGE_SIZE
            val totalPages = LumixProtocol.totalPages(total, pageSize)
            for (pageIndex in 0 until totalPages) {
                if (!scope.isActive) break
                val page = cameraRepository.browsePage(pageIndex, pageSize)
                for (item in page.items) {
                    if (!scope.isActive) break
                    scanned++
                    val name = LumixProtocol.fileNameFor(item)
                    _state.value = ImportState.Running(
                        scanned = scanned,
                        totalScanned = total,
                        imported = imported,
                        queued = queuedExisting + imported,
                        skipped = skipped,
                        failed = failed,
                        currentName = name,
                    )
                    try {
                        when (val outcome = transferManager.importItemFromCamera(item)) {
                            ImportItemOutcome.Skipped -> skipped++
                            is ImportItemOutcome.Queued -> {
                                if (outcome.newlyDownloaded) imported++ else queuedExisting++
                                ImmichUploadWorker.enqueue(context)
                            }
                        }
                    } catch (e: InvalidMediaException) {
                        failed++
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        val message = when (e) {
                            is CameraConnectionException, is CameraHttpException -> e.message
                            else -> e.message
                        } ?: "The camera stopped responding."
                        _state.value = ImportState.Error(
                            message = "Import paused: $message Completed downloads are kept and will resume next time.",
                            imported = imported,
                            queued = queuedExisting + imported,
                        )
                        return
                    }
                    _state.value = ImportState.Running(
                        scanned = scanned,
                        totalScanned = total,
                        imported = imported,
                        queued = queuedExisting + imported,
                        skipped = skipped,
                        failed = failed,
                        currentName = name,
                    )
                }
            }
            if (queuedExisting + imported > 0) ImmichUploadWorker.enqueue(context)
            val totalQueued = queuedExisting + imported
            val message = when {
                totalQueued > 0 && settings.settings.value.uploadWifiOnly ->
                    "Imported $totalQueued new item${if (totalQueued == 1) "" else "s"} into Shutterlink staging. They will upload automatically on Wi-Fi with internet."
                totalQueued > 0 -> "Imported $totalQueued new item${if (totalQueued == 1) "" else "s"} for Immich upload."
                else -> "Everything on the camera is already in Immich."
            }
            _state.value = ImportState.Completed(
                imported = imported,
                queued = totalQueued,
                skipped = skipped,
                failed = failed,
                message = message,
            )
        } catch (e: CancellationException) {
            val totalQueued = queuedExisting + imported
            if (totalQueued > 0) ImmichUploadWorker.enqueue(context)
            _state.value = ImportState.Completed(
                imported = imported,
                queued = totalQueued,
                skipped = skipped,
                failed = failed,
                message = "Import stopped. $totalQueued downloaded item${if (totalQueued == 1) " is" else "s are"} kept in the upload queue.",
            )
            throw e
        } catch (e: Exception) {
            _state.value = ImportState.Error(
                message = e.message ?: "Import failed.",
                imported = imported,
                queued = queuedExisting + imported,
            )
        }
    }
}
