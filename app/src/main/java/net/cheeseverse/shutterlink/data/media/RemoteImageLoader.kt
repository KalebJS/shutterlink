package net.cheeseverse.shutterlink.data.media

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Matrix
import android.net.Network
import android.util.LruCache
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.exifinterface.media.ExifInterface
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.ByteArrayInputStream
import java.io.File
import java.security.MessageDigest
import java.util.concurrent.TimeUnit

/**
 * Small disk + memory cache for camera thumbnails and previews. Files live in
 * filesDir/image-cache, so thumbnails survive backgrounding and are never deleted onStop.
 */
class RemoteImageLoader(
    context: Context,
    private val wifiNetwork: () -> Network? = { null },
) {
    private val cacheDir = File(context.filesDir, "image-cache").apply { mkdirs() }
    private val memory = LruCache<String, Bitmap>((Runtime.getRuntime().maxMemory() / 1024 / 8).toInt().coerceAtLeast(8 * 1024))

    // The camera's embedded file server chokes under parallel connections, so all network
    // fetches go through one lock (one request in flight at a time).
    private val fetchMutex = Mutex()

    @Volatile
    private var clientNetwork: Network? = null
    @Volatile
    private var http: OkHttpClient? = null

    private fun httpFor(network: Network?): OkHttpClient {
        val existing = http
        if (existing != null && clientNetwork == network) return existing
        return synchronized(this) {
            val again = http
            if (again != null && clientNetwork == network) return@synchronized again
            val previous = http
            val built = OkHttpClient.Builder()
                .connectTimeout(4, TimeUnit.SECONDS)
                .readTimeout(25, TimeUnit.SECONDS)
                .followRedirects(false)
                .followSslRedirects(false)
                .apply { if (network != null) socketFactory(network.socketFactory) }
                .build()
            clientNetwork = network
            http = built
            previous?.connectionPool?.evictAll()
            built
        }
    }

    suspend fun load(resourceUrl: String, host: String, filePort: Int = 50001, maxPx: Int = 512): ImageBitmap? =
        withContext(Dispatchers.IO) {
            if (resourceUrl.isBlank() || host.isBlank()) return@withContext null
            val target = rebuildUrl(resourceUrl, host, filePort) ?: return@withContext null
            val key = sha1("$target|$maxPx")
            memory.get(key)?.let { return@withContext it.asImageBitmap() }
            val diskFile = File(cacheDir, "$key.img")
            val bytes = if (diskFile.isFile && diskFile.length() > 0) {
                runCatching { diskFile.readBytes() }.getOrNull()
            } else null
            val payload = bytes ?: runCatching { fetchMutex.withLock { fetch(target) } }.getOrNull() ?: return@withContext null
            if (bytes == null) {
                runCatching { diskFile.writeBytes(payload) }
                trimCache()
            }
            val bitmap = runCatching { decode(payload, maxPx) }.getOrNull() ?: return@withContext null
            memory.put(key, bitmap)
            bitmap.asImageBitmap()
        }

    private fun rebuildUrl(resourceUrl: String, host: String, filePort: Int): String? {
        val parsed = resourceUrl.toHttpUrlOrNull() ?: return null
        return parsed.newBuilder().scheme("http").host(host).port(filePort).build().toString()
    }

    private fun fetch(url: String): ByteArray {
        val request = Request.Builder().url(url).header("Accept-Encoding", "identity").get().build()
        httpFor(wifiNetwork()).newCall(request).execute().use { response ->
            if (!response.isSuccessful) error("HTTP ${response.code}")
            return response.body?.bytes() ?: error("Empty response")
        }
    }

    private fun decode(bytes: ByteArray, maxPx: Int): Bitmap? {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null
        var sample = 1
        while (bounds.outWidth / sample > maxPx * 2 || bounds.outHeight / sample > maxPx * 2) sample *= 2
        val opts = BitmapFactory.Options().apply { inSampleSize = sample }
        val decoded = BitmapFactory.decodeByteArray(bytes, 0, bytes.size, opts) ?: return null
        val orientation = runCatching { ExifInterface(ByteArrayInputStream(bytes)).getAttributeInt(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL) }
            .getOrDefault(ExifInterface.ORIENTATION_NORMAL)
        val matrix = Matrix()
        when (orientation) {
            ExifInterface.ORIENTATION_ROTATE_90 -> matrix.postRotate(90f)
            ExifInterface.ORIENTATION_ROTATE_180 -> matrix.postRotate(180f)
            ExifInterface.ORIENTATION_ROTATE_270 -> matrix.postRotate(270f)
            else -> return decoded
        }
        return runCatching { Bitmap.createBitmap(decoded, 0, 0, decoded.width, decoded.height, matrix, true) }.getOrDefault(decoded)
    }

    private fun trimCache() {
        runCatching {
            val files = cacheDir.listFiles()?.sortedByDescending { it.lastModified() } ?: return
            var total = files.sumOf { it.length() }
            if (total <= MAX_CACHE_BYTES) return
            for (file in files.reversed()) {
                total -= file.length()
                file.delete()
                if (total <= MAX_CACHE_BYTES * 3 / 4) break
            }
        }
    }

    private fun sha1(value: String): String = MessageDigest.getInstance("SHA-1").digest(value.toByteArray())
        .joinToString("") { "%02x".format(it) }

    private companion object {
        const val MAX_CACHE_BYTES = 150L * 1024 * 1024
    }
}
