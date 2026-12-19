package net.cheeseverse.shutterlink.data.immich

import android.content.Context
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import net.cheeseverse.shutterlink.data.camera.CameraConnectionException
import net.cheeseverse.shutterlink.data.camera.CameraRepository
import net.cheeseverse.shutterlink.data.camera.CameraHttpException
import net.cheeseverse.shutterlink.data.camera.LumixProtocol
import net.cheeseverse.shutterlink.data.library.MediaRepository
import net.cheeseverse.shutterlink.data.media.StagingStore
import net.cheeseverse.shutterlink.data.model.ImmichState
import net.cheeseverse.shutterlink.data.model.ImportState
import net.cheeseverse.shutterlink.data.model.MediaAsset
import net.cheeseverse.shutterlink.data.model.MediaKind
import net.cheeseverse.shutterlink.data.model.MediaOrigin
import net.cheeseverse.shutterlink.data.model.SourceKey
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
    private val staging: StagingStore,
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
        _state.value = ImportState.Scanning
        job = scope.launch { runImport() }
        return true
    }

    /** Marks every item currently on the camera card as already present in Immich. */
    fun startMarkAllProcessed(): Boolean {
        if (job?.isActive == true) return true
        if (!cameraRepository.isConnected) {
            _state.value = ImportState.Error("Connect to the camera before marking items as processed.")
            return false
        }
        _state.value = ImportState.Scanning
        job = scope.launch { runMarkAllProcessed() }
        return true
    }

    fun cancel() {
        val current = job
        if (current?.isActive != true) return
        current.cancel()
        cameraRepository.currentClientOrNull()?.cancelActiveRequests()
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
            currentCoroutineContext().ensureActive()
            if (total <= 0) {
                _state.value = ImportState.Completed(0, 0, 0, 0, "No photos or videos were found on the camera.")
                return
            }
            val pageSize = LumixProtocol.IMPORT_PAGE_SIZE
            val totalPages = LumixProtocol.totalPages(total, pageSize)
            val cameraKey = cameraRepository.cameraKey
            val watermark = settings.importWatermark(cameraKey)
            var newestSourceKey: String? = null
            pageLoop@ for (pageIndex in 0 until totalPages) {
                currentCoroutineContext().ensureActive()
                val page = cameraRepository.browsePage(pageIndex, pageSize)
                currentCoroutineContext().ensureActive()
                for (item in page.items) {
                    currentCoroutineContext().ensureActive()
                    val name = LumixProtocol.fileNameFor(item)
                    val sourceKey = SourceKey(cameraKey, name).toString()
                    if (newestSourceKey == null) newestSourceKey = sourceKey
                    val reachedWatermark = watermark != null && sourceKey == watermark
                    // Legacy libraries have no watermark yet: bootstrap it from the first
                    // already-in-Immich item encountered while walking newest-first.
                    val legacyBoundary = watermark == null &&
                        mediaRepository.findBySourceKey(sourceKey)?.isInImmich == true
                    if (reachedWatermark || legacyBoundary) break@pageLoop
                    scanned++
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
                        currentCoroutineContext().ensureActive()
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
            newestSourceKey?.let { settings.setImportWatermark(cameraKey, it) }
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

    private suspend fun runMarkAllProcessed() {
        var scanned = 0
        var marked = 0
        var already = 0
        try {
            _state.value = ImportState.Scanning
            val total = cameraRepository.refreshTotal()
            currentCoroutineContext().ensureActive()
            if (total <= 0) {
                _state.value = ImportState.Completed(0, 0, 0, 0, "No photos or videos were found on the camera.")
                return
            }
            val pageSize = LumixProtocol.IMPORT_PAGE_SIZE
            val totalPages = LumixProtocol.totalPages(total, pageSize)
            val cameraKey = cameraRepository.cameraKey
            var newestSourceKey: String? = null
            for (pageIndex in 0 until totalPages) {
                currentCoroutineContext().ensureActive()
                val page = cameraRepository.browsePage(pageIndex, pageSize)
                currentCoroutineContext().ensureActive()
                if (newestSourceKey == null) {
                    page.items.firstOrNull()?.let { newestSourceKey = SourceKey(cameraKey, LumixProtocol.fileNameFor(it)).toString() }
                }
                val assets = ArrayList<MediaAsset>(page.items.size)
                for (item in page.items) {
                    val filename = LumixProtocol.fileNameFor(item)
                    val original = item.primaryOriginal
                    val kind = item.kind
                    val mime = original?.let { LumixProtocol.mimeFor(it, kind) } ?: when (kind) {
                        MediaKind.VIDEO -> "video/mp4"
                        MediaKind.RAW -> "image/x-panasonic-rw2"
                        MediaKind.PHOTO -> "image/jpeg"
                    }
                    assets += MediaAsset(
                        sourceKey = SourceKey(cameraKey, filename).toString(),
                        cameraKey = cameraKey,
                        originalName = filename,
                        title = item.title.ifBlank { filename },
                        mimeType = mime,
                        kind = kind,
                        captureEpochMs = null,
                        sizeBytes = original?.size,
                        localUri = null,
                        stagedPath = null,
                        origin = MediaOrigin.IMMICH_IMPORT,
                        immichState = ImmichState.DUPLICATE,
                    )
                }
                val result = mediaRepository.markProcessed(assets)
                marked += result.marked
                already += result.alreadyProcessed
                for (item in page.items) {
                    val filename = LumixProtocol.fileNameFor(item)
                    val sourceKey = SourceKey(cameraKey, filename).toString()
                    staging.partFile(sourceKey, filename).delete()
                    staging.readyFile(sourceKey, filename).delete()
                }
                scanned += page.items.size
                _state.value = ImportState.Marking(
                    scanned = scanned,
                    totalScanned = total,
                    marked = marked,
                    currentName = page.items.lastOrNull()?.let { LumixProtocol.fileNameFor(it) }.orEmpty(),
                )
            }
            newestSourceKey?.let { settings.setImportWatermark(cameraKey, it) }
            val message = when {
                marked > 0 -> "Marked $marked item${if (marked == 1) "" else "s"} on the camera as already in Immich. Future imports will skip them."
                else -> "All $total item${if (total == 1) "" else "s"} on the camera are already marked as processed."
            }
            _state.value = ImportState.Completed(
                imported = 0,
                queued = 0,
                skipped = already,
                failed = 0,
                message = message,
            )
        } catch (e: CancellationException) {
            _state.value = ImportState.Completed(
                imported = 0,
                queued = 0,
                skipped = already,
                failed = 0,
                message = if (marked > 0) {
                    "Marking stopped. $marked item${if (marked == 1) " is" else "s are"} marked as already in Immich."
                } else {
                    "Marking stopped."
                },
            )
            throw e
        } catch (e: Exception) {
            _state.value = ImportState.Error(
                message = "Marking paused: ${e.message ?: "The camera stopped responding."}",
                imported = 0,
                queued = marked,
            )
        }
    }
}
