package net.cheeseverse.shutterlink.data.camera

import android.net.Network
import kotlinx.coroutines.CancellationException
import net.cheeseverse.shutterlink.data.model.BrowseResult
import net.cheeseverse.shutterlink.data.model.CamReply
import net.cheeseverse.shutterlink.data.model.CameraEndpoint
import net.cheeseverse.shutterlink.data.model.DownloadResult
import okhttp3.Call
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit

class CameraHttpException(val code: Int, message: String) : IOException(message)

/**
 * Blocking LUMIX HTTP client. Every cam.cgi / ContentDirectory request is serialized:
 * these cameras have one controller slot and handle overlapping requests poorly.
 */
class LumixClient(
    val endpoint: CameraEndpoint,
    appUuid: String,
    network: Network? = null,
    private val appName: String = "Shutterlink",
    private val deviceName: String = "Shutterlink",
) : AutoCloseable {
    private val appUuid: String = appUuid
    private val controlLock = Any()
    private val httpBase: String = if (endpoint.httpPort == 80) "http://${endpoint.host}" else "http://${endpoint.host}:${endpoint.httpPort}"
    private val upnpBase: String = "http://${endpoint.host}:${endpoint.upnpPort}"

    @Volatile
    var controlUrl: String = "$upnpBase/Server0/CDS_control"
        private set

    private val controlHttp: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(4, TimeUnit.SECONDS)
        .readTimeout(10, TimeUnit.SECONDS)
        .writeTimeout(10, TimeUnit.SECONDS)
        .callTimeout(15, TimeUnit.SECONDS)
        .followRedirects(false)
        .followSslRedirects(false)
        .apply { if (network != null) socketFactory(network.socketFactory) }
        .build()

    private val mediaHttp: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(6, TimeUnit.SECONDS)
        .readTimeout(30, TimeUnit.SECONDS)
        .writeTimeout(15, TimeUnit.SECONDS)
        .followRedirects(false)
        .followSslRedirects(false)
        .apply { if (network != null) socketFactory(network.socketFactory) }
        .build()

    private val activeCalls: MutableSet<Call> = ConcurrentHashMap.newKeySet()

    private fun <T> execute(client: OkHttpClient, request: Request, block: (Response) -> T): T {
        val call = client.newCall(request)
        activeCalls.add(call)
        try {
            return call.execute().use(block)
        } finally {
            activeCalls.remove(call)
        }
    }

    /** Aborts the currently executing camera request so a cancelled import stops promptly. */
    fun cancelActiveRequests() {
        activeCalls.toList().forEach { it.cancel() }
    }

    private fun camUrl(mode: String, type: String? = null, value: String? = null, value2: String? = null): String {
        val base = (httpBase + "/cam.cgi").toHttpUrlOrNull() ?: throw IOException("Invalid camera address")
        val builder = base.newBuilder().addQueryParameter("mode", mode)
        if (type != null) builder.addQueryParameter("type", type)
        if (value != null) builder.addQueryParameter("value", value)
        if (value2 != null) builder.addQueryParameter("value2", value2)
        return builder.build().toString()
    }

    private fun camText(url: String): String {
        val request = Request.Builder().url(url).get().build()
        return execute(controlHttp, request) { response ->
            if (!response.isSuccessful) throw CameraHttpException(response.code, "Camera HTTP ${response.code}")
            response.body?.string().orEmpty()
        }
    }

    fun call(
        mode: String,
        type: String? = null,
        value: String? = null,
        value2: String? = null,
        busyRetries: Int = 2,
    ): CamReply {
        val url = camUrl(mode, type, value, value2)
        synchronized(controlLock) {
            var reply = CamReply("no_reply")
            for (attempt in 0..busyRetries) {
                reply = LumixProtocol.parseReply(camText(url))
                if (reply.result != "err_busy" || attempt == busyRetries) break
                Thread.sleep(500L * (attempt + 1))
            }
            return reply
        }
    }

    fun requestAccess(): CamReply = call("accctrl", type = "req_acc", value = appUuid, value2 = appName)
    fun setDeviceName(): CamReply = call("setsetting", type = "device_name", value = deviceName)
    fun getState(): CamReply = call("getstate")
    fun playMode(): CamReply = call("camcmd", value = "playmode", busyRetries = 4)
    fun recMode(): CamReply = call("camcmd", value = "recmode", busyRetries = 3)
    fun capture(): CamReply {
        recMode()
        val shot = call("camcmd", value = "capture", busyRetries = 5)
        if (shot.ok) runCatching { call("camcmd", value = "capture_cancel", busyRetries = 2) }
        return shot
    }

    /** Fetch the UPnP device description and find the real ContentDirectory control URL. */
    fun discoverControlUrl(descriptionPath: String? = null) {
        synchronized(controlLock) {
            val paths = listOfNotNull(
                descriptionPath?.takeIf { it.isNotBlank() },
                "/Server0/ddd",
                "/Lumix/Server0/ddd",
            ).distinct()
            for (rawPath in paths) {
                val path = if (rawPath.startsWith("/")) rawPath else "/$rawPath"
                val xml = runCatching { camText(upnpBase + path) }.getOrNull() ?: continue
                val parsed = LumixProtocol.parseDeviceDescription(xml, upnpBase) ?: continue
                val parsedPath = runCatching { java.net.URI(parsed).rawPath }.getOrNull().orEmpty()
                if (parsedPath.isNotBlank()) {
                    controlUrl = "$upnpBase$parsedPath"
                    return
                }
            }
            controlUrl = "$upnpBase/Server0/CDS_control"
        }
    }

    fun browse(
        start: Int,
        count: Int,
        objectId: String = "0",
        isCancelled: () -> Boolean = { false },
    ): BrowseResult {
        synchronized(controlLock) {
            var last: IOException? = null
            for (attempt in 0..1) {
                if (isCancelled()) throw CancellationException("Camera request stopped.")
                try {
                    return browseOnce(objectId, start, count)
                } catch (e: CameraHttpException) {
                    if (isCancelled()) throw CancellationException("Camera request stopped.")
                    last = e
                    if (e.code in 400..499 && e.code != 404) throw e
                } catch (e: IOException) {
                    if (isCancelled()) throw CancellationException("Camera request stopped.")
                    last = e
                }
                if (attempt == 0) {
                    if (isCancelled()) throw CancellationException("Camera request stopped.")
                    runCatching { discoverControlUrl() }
                }
            }
            throw last ?: IOException("Camera did not answer the media list request.")
        }
    }

    /**
     * Fetches a full window even when the camera caps a single Browse response (observed
     * GX85 limit: 50 items). Stops on an empty response, a repeated item, or once the card
     * total is reached.
     */
    fun browseRange(
        start: Int,
        count: Int,
        objectId: String = "0",
        isCancelled: () -> Boolean = { false },
    ): BrowseResult {
        val items = ArrayList<net.cheeseverse.shutterlink.data.model.LumixItem>()
        val seenIds = HashSet<String>()
        var offset = maxOf(0, start)
        var remaining = maxOf(0, count)
        var total = 0
        var guard = 0
        while (remaining > 0 && guard < 12) {
            if (isCancelled()) throw CancellationException("Camera request stopped.")
            guard++
            val part = browse(offset, remaining, objectId, isCancelled)
            total = part.totalMatches
            if (part.items.isEmpty()) break
            var added = 0
            for (item in part.items) {
                val key = item.id.ifBlank { item.title }
                if (key.isNotBlank() && !seenIds.add(key)) continue
                items += item
                added++
            }
            if (added == 0) break
            offset += part.items.size
            remaining -= added
            if (offset >= total) break
        }
        return BrowseResult(items = items, numberReturned = items.size, totalMatches = total)
    }

    private fun browseOnce(objectId: String, start: Int, count: Int): BrowseResult {
        val body = LumixProtocol.browseEnvelope(objectId, start, count).toRequestBody("text/xml; charset=utf-8".toMediaType())
        val request = Request.Builder()
            .url(controlUrl)
            .post(body)
            .header("SOAPACTION", "\"${LumixProtocol.BROWSE_ACTION}\"")
            .build()
        return execute(controlHttp, request) { response ->
            if (!response.isSuccessful) throw CameraHttpException(response.code, "Camera HTTP ${response.code}")
            val text = response.body?.string().orEmpty()
            LumixProtocol.parseBrowseResponse(text)
        }
    }

    /**
     * Downloads a camera resource into [partFile], resuming with Range requests when the
     * camera supports them. Partial bytes stay in [partFile] across failures; callers must
     * validate before publishing. Returns once the full declared size is on disk.
     */
    fun download(
        resourceUrl: String,
        partFile: File,
        expectedSize: Long? = null,
        onProgress: (Long, Long?) -> Unit = { _, _ -> },
        attempts: Int = 3,
        isCancelled: () -> Boolean = { false },
    ): DownloadResult {
        val resource = resourceUrl.toHttpUrlOrNull() ?: throw IOException("Invalid camera media URL")
        val url = resource.newBuilder()
            .scheme("http")
            .host(endpoint.host)
            .port(endpoint.filePort)
            .build()
            .toString()
        var lastError: IOException? = null
        for (attempt in 1..attempts) {
            if (isCancelled()) throw CancellationException("Download stopped.")
            val offset = if (partFile.isFile) partFile.length() else 0L
            val reqBuilder = Request.Builder().url(url).header("Accept-Encoding", "identity")
            if (offset > 0) reqBuilder.header("Range", "bytes=$offset-")
            try {
                return execute(mediaHttp, reqBuilder.build()) { response ->
                    val code = response.code
                    val headers = mutableMapOf<String, String>()
                    for (name in listOf("x-rec_date_time", "x-file_size", "content-length", "content-range", "content-type")) {
                        response.header(name)?.let { headers[name] = it }
                    }
                    if (code == 416) {
                        partFile.delete()
                        throw IOException("Camera rejected resume range")
                    }
                    if (code != 200 && code != 206) {
                        val ex = CameraHttpException(code, "Camera HTTP $code while downloading")
                        if (code in 400..499 && code != 408) throw ex
                        throw ex
                    }
                    val declared = response.header("X-FILE_SIZE")?.toLongOrNull()
                    val contentLength = response.header("Content-Length")?.toLongOrNull()
                    val append = code == 206
                    var total: Long?
                    if (append) {
                        if (offset == 0L) throw IOException("Camera sent a partial response without a range")
                        val range = response.header("Content-Range") ?: throw IOException("Missing Content-Range")
                        val match = Regex("bytes (\\d+)-(\\d+)/(\\d+)").matchEntire(range.trim())
                            ?: throw IOException("Malformed Content-Range")
                        val (first, last, rangedTotal) = match.destructured
                        val firstN = first.toLong()
                        val lastN = last.toLong()
                        val totalN = rangedTotal.toLong()
                        if (firstN != offset || lastN < firstN || lastN >= totalN) throw IOException("Unexpected Content-Range")
                        if (contentLength != null && contentLength != lastN - firstN + 1) throw IOException("Content-Length disagrees with Content-Range")
                        if (declared != null && declared != totalN) throw IOException("X-FILE_SIZE disagrees with Content-Range")
                        total = totalN
                    } else {
                        if (offset > 0L) {
                            partFile.delete()
                        }
                        if (declared != null && contentLength != null && declared != contentLength) throw IOException("X-FILE_SIZE disagrees with Content-Length")
                        total = declared ?: contentLength
                    }
                    if (expectedSize != null && total != null && expectedSize != total) throw IOException("File size changed ($total != $expectedSize)")
                    if (total == null) total = expectedSize
                    partFile.parentFile?.mkdirs()
                    var written = partFile.length()
                    response.body?.byteStream()?.use { input ->
                        FileOutputStream(partFile, append).use { out ->
                            val buffer = ByteArray(64 * 1024)
                            while (true) {
                                if (isCancelled()) throw CancellationException("Download stopped.")
                                val n = input.read(buffer)
                                if (n < 0) break
                                out.write(buffer, 0, n)
                                written += n
                                if (total != null && written > total) throw IOException("Camera sent more bytes than declared")
                                onProgress(written, total)
                            }
                        }
                    }
                    if (partFile.length() == 0L) throw IOException("Camera returned an empty file")
                    if (total != null && partFile.length() != total) throw IOException("Short read ${partFile.length()}/$total")
                    DownloadResult(bytes = partFile.length(), totalBytes = total, headers = headers, attempts = attempt)
                }
            } catch (e: CameraHttpException) {
                if (isCancelled()) throw CancellationException("Download stopped.")
                lastError = e
                // Redirects, auth and most client errors are not worth retrying.
                if (e.code in 300..499 && e.code != 408 && e.code != 429) throw e
            } catch (e: IOException) {
                if (isCancelled()) throw CancellationException("Download stopped.")
                lastError = e
            }
            if (isCancelled()) throw CancellationException("Download stopped.")
            if (attempt < attempts) Thread.sleep(minOf(500L * attempt, 2000L))
        }
        if (isCancelled()) throw CancellationException("Download stopped.")
        throw lastError ?: IOException("Download failed")
    }

    override fun close() {
        cancelActiveRequests()
        controlHttp.dispatcher.cancelAll()
        mediaHttp.dispatcher.cancelAll()
        controlHttp.connectionPool.evictAll()
        mediaHttp.connectionPool.evictAll()
    }
}
