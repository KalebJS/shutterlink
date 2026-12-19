package net.cheeseverse.shutterlink.data.immich

import android.content.Context
import android.net.Uri
import androidx.work.BackoffPolicy
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import net.cheeseverse.shutterlink.ShutterlinkApplication
import net.cheeseverse.shutterlink.data.model.ImmichState
import net.cheeseverse.shutterlink.data.model.MediaAsset
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.security.MessageDigest
import java.util.concurrent.TimeUnit

class ImmichUploadWorker(
    appContext: Context,
    params: WorkerParameters,
) : CoroutineWorker(appContext, params) {

    override suspend fun doWork(): Result = withContext(Dispatchers.IO) {
        val app = applicationContext as? ShutterlinkApplication ?: return@withContext Result.success()
        val container = app.container
        val settings = container.settings.settings.value
        if (!settings.immichConfigured) return@withContext Result.success()
        val apiKey = container.settings.immichApiKey()
        if (apiKey.isBlank()) return@withContext Result.success()

        val networkReady = if (settings.uploadWifiOnly) {
            container.networkMonitor.isInternetReadyWifi()
        } else {
            container.networkMonitor.isInternetReady()
        }
        if (!networkReady) return@withContext Result.retry()

        val queued = container.mediaRepository.queued()
        if (queued.isEmpty()) return@withContext Result.success()

        var retryNeeded = false
        for (asset in queued) {
            if (isStopped) return@withContext Result.retry()
            val current = container.mediaRepository.findById(asset.id) ?: continue
            if (current.immichState != ImmichState.QUEUED) continue
            container.mediaRepository.updateAfterUploadAttempt(current.id, ImmichState.UPLOADING, incrementAttempts = false)
            try {
                val source = buildSource(container, current) ?: throw ImmichPermanentException("No local file is available for ${current.originalName}.")
                val sha1 = sha1Of(source)
                val result = container.immichClient.upload(
                    serverUrl = settings.immichBaseUrl,
                    apiKey = apiKey,
                    source = source,
                    createdEpochMs = current.captureEpochMs ?: current.createdAt,
                    modifiedEpochMs = current.captureEpochMs ?: current.createdAt,
                    sha1Hex = sha1,
                )
                val nextState = if (result.duplicate) ImmichState.DUPLICATE else ImmichState.UPLOADED
                container.mediaRepository.updateAfterUploadAttempt(
                    id = current.id,
                    state = nextState,
                    assetId = result.assetId,
                    error = null,
                    incrementAttempts = true,
                )
                current.stagedPath?.let { path -> runCatching { File(path).delete() } }
                if (current.stagedPath != null) container.mediaRepository.updateStagedPath(current.id, null)
            } catch (e: ImmichAuthException) {
                container.mediaRepository.updateAfterUploadAttempt(
                    id = current.id,
                    state = ImmichState.AUTH_REQUIRED,
                    error = e.message,
                    incrementAttempts = true,
                )
                break
            } catch (e: ImmichPermanentException) {
                container.mediaRepository.updateAfterUploadAttempt(
                    id = current.id,
                    state = ImmichState.FAILED,
                    error = e.message,
                    incrementAttempts = true,
                )
            } catch (e: IOException) {
                container.mediaRepository.updateAfterUploadAttempt(
                    id = current.id,
                    state = ImmichState.QUEUED,
                    error = e.message ?: "Upload failed; will retry.",
                    incrementAttempts = true,
                )
                retryNeeded = true
                break
            }
        }
        container.mediaRepository.refresh()
        if (retryNeeded) Result.retry() else Result.success()
    }

    private fun buildSource(container: net.cheeseverse.shutterlink.AppContainer, asset: MediaAsset): UploadSource? {
        val staged = asset.stagedPath?.let { File(it) }?.takeIf { it.isFile && it.length() > 0 }
        if (staged != null) {
            return UploadSource(
                filename = asset.originalName,
                mimeType = asset.mimeType,
                length = staged.length(),
                open = { staged.inputStream() },
            )
        }
        val localUri = asset.localUri?.let { Uri.parse(it) } ?: return null
        val resolver = applicationContext.contentResolver
        var length = container.mediaStore.sizeOf(localUri) ?: -1L
        if (length <= 0) {
            length = runCatching {
                resolver.openInputStream(localUri)?.use { input ->
                    var total = 0L
                    val buf = ByteArray(64 * 1024)
                    while (true) {
                        val n = input.read(buf)
                        if (n < 0) break
                        total += n
                    }
                    total
                } ?: -1L
            }.getOrDefault(-1L)
        }
        if (length <= 0) return null
        return UploadSource(
            filename = asset.originalName,
            mimeType = asset.mimeType,
            length = length,
            open = { resolver.openInputStream(localUri) ?: throw IOException("Cannot open ${asset.originalName}") },
        )
    }

    private fun sha1Of(source: UploadSource): String {
        val digest = MessageDigest.getInstance("SHA-1")
        source.open().use { input: InputStream ->
            val buf = ByteArray(64 * 1024)
            while (true) {
                val n = input.read(buf)
                if (n < 0) break
                digest.update(buf, 0, n)
            }
        }
        return digest.digest().joinToString("") { "%02x".format(it) }
    }

    companion object {
        const val WORK_NAME = "immich-upload-drain"

        fun enqueue(context: Context, replace: Boolean = false) {
            val app = context.applicationContext as? ShutterlinkApplication ?: return
            val wifiOnly = app.container.settings.settings.value.uploadWifiOnly
            val constraints = Constraints.Builder()
                .setRequiredNetworkType(if (wifiOnly) NetworkType.UNMETERED else NetworkType.CONNECTED)
                .build()
            val request = OneTimeWorkRequestBuilder<ImmichUploadWorker>()
                .setConstraints(constraints)
                .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 30, TimeUnit.SECONDS)
                .addTag(WORK_NAME)
                .build()
            val policy = if (replace) ExistingWorkPolicy.REPLACE else ExistingWorkPolicy.APPEND_OR_REPLACE
            WorkManager.getInstance(context).enqueueUniqueWork(WORK_NAME, policy, request)
        }
    }
}
