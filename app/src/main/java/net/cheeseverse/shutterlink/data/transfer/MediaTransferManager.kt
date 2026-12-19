package net.cheeseverse.shutterlink.data.transfer

import android.content.Context
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.isActive
import kotlinx.coroutines.withContext
import net.cheeseverse.shutterlink.data.camera.CameraConnectionException
import net.cheeseverse.shutterlink.data.camera.CameraRepository
import net.cheeseverse.shutterlink.data.camera.CaptureDateParser
import net.cheeseverse.shutterlink.data.camera.LumixProtocol
import net.cheeseverse.shutterlink.data.camera.TransferValidator
import net.cheeseverse.shutterlink.data.immich.ImmichUploadWorker
import net.cheeseverse.shutterlink.data.library.MediaRepository
import net.cheeseverse.shutterlink.data.media.MediaStoreSaver
import net.cheeseverse.shutterlink.data.media.StagingStore
import net.cheeseverse.shutterlink.data.model.DownloadOutcome
import net.cheeseverse.shutterlink.data.model.ImmichState
import net.cheeseverse.shutterlink.data.model.LumixItem
import net.cheeseverse.shutterlink.data.model.MediaAsset
import net.cheeseverse.shutterlink.data.model.MediaOrigin
import net.cheeseverse.shutterlink.data.model.SourceKey
import net.cheeseverse.shutterlink.data.settings.SettingsRepository
import java.io.File
import java.io.IOException

class InvalidMediaException(message: String) : IOException(message)

sealed interface ImportItemOutcome {
    data object Skipped : ImportItemOutcome
    data class Queued(val asset: MediaAsset, val newlyDownloaded: Boolean) : ImportItemOutcome
}

/**
 * Streams validated media from the camera into staging, optionally publishes it to the
 * gallery, and records a durable Immich upload row. All camera transfers are serialized
 * by the GX85-friendly single-transfer policy in the import controller/UI.
 */
class MediaTransferManager(
    private val context: Context,
    private val cameraRepository: CameraRepository,
    private val settings: SettingsRepository,
    private val staging: StagingStore,
    private val mediaStore: MediaStoreSaver,
    private val mediaRepository: MediaRepository,
) {
    suspend fun downloadForGallery(
        item: LumixItem,
        onProgress: (Float?) -> Unit = {},
    ): DownloadOutcome = withContext(Dispatchers.IO) {
        val client = cameraRepository.currentClientOrNull() ?: throw CameraConnectionException("Connect to the camera first.")
        val original = item.primaryOriginal ?: throw IOException("This card item has no downloadable original.")
        val kind = item.kind
        val filename = LumixProtocol.fileNameFor(item)
        val cameraKey = cameraRepository.cameraKey
        val sourceKey = SourceKey(cameraKey, filename).toString()
        val mime = LumixProtocol.mimeFor(original, kind)
        val part = staging.partFile(sourceKey, filename)
        val ready = staging.readyFile(sourceKey, filename)
        val settingsNow = settings.settings.value
        val keepForUpload = settingsNow.immichConfigured && settingsNow.autoUpload

        val result = client.download(
            resourceUrl = original.url,
            partFile = part,
            expectedSize = original.size,
            onProgress = { done, total -> onProgress(if (total != null && total > 0) done.toFloat() / total.toFloat() else null) },
            isCancelled = { !isActive },
        )
        if (!TransferValidator.validate(part, kind)) {
            part.delete()
            throw IOException("The camera sent an incomplete or invalid ${filename}. Nothing was saved.")
        }
        staging.promote(part, ready)
        val capture = CaptureDateParser.fromFile(ready)
            ?: LumixProtocol.parseRecDateTime(result.recDateTime)
            ?: System.currentTimeMillis()
        val localUri = mediaStore.publish(ready, filename, mime, kind, capture)
        val downloadedSize = ready.length()
        val stagedPath = if (keepForUpload) ready.path else null
        if (!keepForUpload) ready.delete()
        val existing = mediaRepository.findBySourceKey(sourceKey)
        val saved = mediaRepository.upsert(
            MediaAsset(
                id = existing?.id ?: 0,
                sourceKey = sourceKey,
                cameraKey = cameraKey,
                originalName = filename,
                title = item.title.ifBlank { filename },
                mimeType = mime,
                kind = kind,
                captureEpochMs = capture,
                sizeBytes = original.size ?: downloadedSize,
                localUri = localUri.toString(),
                stagedPath = stagedPath,
                origin = MediaOrigin.DOWNLOAD,
                immichState = if (keepForUpload) ImmichState.QUEUED else ImmichState.NOT_QUEUED,
                error = null,
                createdAt = existing?.createdAt ?: System.currentTimeMillis(),
            )
        )
        if (keepForUpload) ImmichUploadWorker.enqueue(context)
        onProgress(1f)
        DownloadOutcome(
            localUri = saved.localUri,
            queuedForImmich = keepForUpload,
            captureEpochMs = capture,
            originalName = filename,
        )
    }

    suspend fun importItemFromCamera(
        item: LumixItem,
        onProgress: (Float?) -> Unit = {},
    ): ImportItemOutcome = withContext(Dispatchers.IO) {
        val client = cameraRepository.currentClientOrNull() ?: throw CameraConnectionException("Connect to the camera first.")
        val original = item.primaryOriginal ?: throw IOException("This card item has no downloadable original.")
        val kind = item.kind
        val filename = LumixProtocol.fileNameFor(item)
        val cameraKey = cameraRepository.cameraKey
        val sourceKey = SourceKey(cameraKey, filename).toString()
        val mime = LumixProtocol.mimeFor(original, kind)
        val part = staging.partFile(sourceKey, filename)
        val ready = staging.readyFile(sourceKey, filename)
        val existing = mediaRepository.findBySourceKey(sourceKey)
        if (existing != null && existing.isInImmich) return@withContext ImportItemOutcome.Skipped

        val usableStaged = existing?.stagedPath?.let { File(it) }?.takeIf { it.isFile && it.length() > 0 }
        if (usableStaged != null) {
            if (existing.immichState != ImmichState.QUEUED) mediaRepository.updateState(existing.id, ImmichState.QUEUED)
            ImmichUploadWorker.enqueue(context)
            return@withContext ImportItemOutcome.Queued(existing.copy(immichState = ImmichState.QUEUED), newlyDownloaded = false)
        }
        if (existing?.localUri != null) {
            mediaRepository.updateState(existing.id, ImmichState.QUEUED)
            ImmichUploadWorker.enqueue(context)
            return@withContext ImportItemOutcome.Queued(existing.copy(immichState = ImmichState.QUEUED), newlyDownloaded = false)
        }

        val started = mediaRepository.upsert(
            MediaAsset(
                id = existing?.id ?: 0,
                sourceKey = sourceKey,
                cameraKey = cameraKey,
                originalName = filename,
                title = item.title.ifBlank { filename },
                mimeType = mime,
                kind = kind,
                captureEpochMs = existing?.captureEpochMs,
                sizeBytes = original.size,
                localUri = existing?.localUri,
                stagedPath = existing?.stagedPath,
                origin = MediaOrigin.IMMICH_IMPORT,
                immichState = ImmichState.IMPORTING,
                error = null,
                createdAt = existing?.createdAt ?: System.currentTimeMillis(),
            )
        )

        try {
            val result = client.download(
                resourceUrl = original.url,
                partFile = part,
                expectedSize = original.size,
                onProgress = { done, total -> onProgress(if (total != null && total > 0) done.toFloat() / total.toFloat() else null) },
                isCancelled = { !isActive },
            )
            if (!TransferValidator.validate(part, kind)) {
                part.delete()
                throw InvalidMediaException("The camera sent an incomplete or invalid ${filename}.")
            }
            staging.promote(part, ready)
            val capture = CaptureDateParser.fromFile(ready)
                ?: LumixProtocol.parseRecDateTime(result.recDateTime)
                ?: System.currentTimeMillis()
            var localUri = started.localUri
            if (settings.settings.value.keepImportCopies) {
                localUri = runCatching {
                    mediaStore.publish(ready, filename, mime, kind, capture).toString()
                }.getOrElse { started.localUri }
            }
            val queued = mediaRepository.upsert(
                started.copy(
                    originalName = filename,
                    title = item.title.ifBlank { filename },
                    mimeType = mime,
                    kind = kind,
                    captureEpochMs = capture,
                    sizeBytes = ready.length(),
                    localUri = localUri,
                    stagedPath = ready.path,
                    immichState = ImmichState.QUEUED,
                    error = null,
                )
            )
            ImmichUploadWorker.enqueue(context)
            onProgress(1f)
            ImportItemOutcome.Queued(queued, newlyDownloaded = true)
        } catch (e: CancellationException) {
            mediaRepository.updateState(started.id, ImmichState.IMPORT_INTERRUPTED, "Import stopped; partial download kept for resume.")
            throw e
        } catch (e: Exception) {
            mediaRepository.updateState(started.id, ImmichState.IMPORT_INTERRUPTED, e.message ?: "Import interrupted")
            throw e
        }
    }
}
