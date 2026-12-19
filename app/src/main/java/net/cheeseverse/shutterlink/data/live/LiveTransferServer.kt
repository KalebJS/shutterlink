package net.cheeseverse.shutterlink.data.live

import android.content.Context
import android.net.wifi.WifiManager
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import net.cheeseverse.shutterlink.data.camera.CaptureDateParser
import net.cheeseverse.shutterlink.data.camera.TransferValidator
import net.cheeseverse.shutterlink.data.immich.ImmichUploadWorker
import net.cheeseverse.shutterlink.data.library.MediaRepository
import net.cheeseverse.shutterlink.data.media.MediaStoreSaver
import net.cheeseverse.shutterlink.data.media.StagingStore
import net.cheeseverse.shutterlink.data.model.ImmichState
import net.cheeseverse.shutterlink.data.model.MediaAsset
import net.cheeseverse.shutterlink.data.model.MediaKind
import net.cheeseverse.shutterlink.data.model.MediaOrigin
import net.cheeseverse.shutterlink.data.model.SourceKey
import net.cheeseverse.shutterlink.data.settings.SettingsRepository
import java.io.BufferedInputStream
import java.io.ByteArrayOutputStream
import java.io.EOFException
import java.io.FileOutputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.net.DatagramPacket
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.MulticastSocket
import java.net.ServerSocket
import java.net.Socket
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference

data class LiveStatusUpdate(
    val cameraConnected: Boolean? = null,
    val error: String? = null,
)

/**
 * LUMIX MediaServer / DLNA upload receiver. This mirrors the wire protocol the camera
 * already used with Shutterlink, but with proper streaming, validation, and cleanup.
 */
class LiveTransferServer(
    private val context: Context,
    private val deviceIp: String,
    private val deviceUuid: String,
    private val settings: SettingsRepository,
    private val mediaRepository: MediaRepository,
    private val mediaStore: MediaStoreSaver,
    private val staging: StagingStore,
    private val onStatus: (LiveStatusUpdate) -> Unit,
    private val onReceived: (String) -> Unit,
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val advertising = AtomicBoolean(true)
    private val pendingUploadName = AtomicReference<String?>(null)
    @Volatile
    private var cameraIp: String? = null
    private var controlSocket: ServerSocket? = null
    private var mediaSocket: ServerSocket? = null
    private var multicastSocket: MulticastSocket? = null
    private var multicastLock: WifiManager.MulticastLock? = null

    fun start() {
        val wifi = context.getSystemService(WifiManager::class.java)
        multicastLock = wifi?.createMulticastLock("shutterlink-live")?.apply {
            setReferenceCounted(false)
            runCatching { acquire() }
        }
        controlSocket = ServerSocket().apply {
            reuseAddress = true
            bind(InetSocketAddress(PORT_CONTROL))
        }
        mediaSocket = ServerSocket().apply {
            reuseAddress = true
            bind(InetSocketAddress(PORT_MEDIA))
        }
        scope.launch { discoveryLoop() }
        scope.launch { controlAcceptLoop() }
        scope.launch { mediaAcceptLoop() }
    }

    fun stop() {
        advertising.set(false)
        runCatching { controlSocket?.close() }
        runCatching { mediaSocket?.close() }
        runCatching { multicastSocket?.close() }
        multicastSocket = null
        scope.cancel()
        runCatching { multicastLock?.release() }
        multicastLock = null
    }

    private suspend fun discoveryLoop() {
        val socket = try {
            MulticastSocket(null).apply {
                reuseAddress = true
                bind(InetSocketAddress(PORT_SSDP))
                soTimeout = 1500
            }
        } catch (e: Exception) {
            onStatus(LiveStatusUpdate(error = "SSDP discovery port is busy: ${e.message}"))
            return
        }
        multicastSocket = socket
        val group = InetAddress.getByName("239.255.255.250")
        runCatching { socket.joinGroup(group) }
        try {
            while (scope.isActive && advertising.get()) {
                runCatching {
                    sendDiscoveryPackets(socket, group)
                }.onFailure { error ->
                    if (advertising.get()) onStatus(LiveStatusUpdate(error = "Discovery packet failed: ${error.message}"))
                }
                delay(4000)
            }
        } finally {
            runCatching { socket.leaveGroup(group) }
            runCatching { socket.close() }
        }
    }

    private fun sendDiscoveryPackets(socket: MulticastSocket, group: InetAddress) {
        val search = (
            "M-SEARCH * HTTP/1.1\r\n" +
                "HOST: 239.255.255.250:1900\r\n" +
                "MAN: \"ssdp:discover\"\r\n" +
                "MX: 2\r\n" +
                "ST: urn:schemas-upnp-org:device:MediaServer:1\r\n" +
                "\r\n"
            ).toByteArray(Charsets.UTF_8)
        socket.send(DatagramPacket(search, search.size, group, 1900))
        val location = "http://$deviceIp:$PORT_CONTROL/dms/ddd.xml"
        val uuid = "uuid:$deviceUuid"
        val notices = listOf(
            "NT: $uuid\r\nUSN: $uuid" to uuid,
            "NT: upnp:rootdevice\r\nUSN: $uuid::upnp:rootdevice" to uuid,
            "NT: urn:schemas-upnp-org:device:MediaServer:1\r\nUSN: $uuid::urn:schemas-upnp-org:device:MediaServer:1" to uuid,
            "NT: urn:schemas-upnp-org:service:ContentDirectory:1\r\nUSN: $uuid::urn:schemas-upnp-org:service:ContentDirectory:1" to uuid,
            "NT: urn:schemas-upnp-org:service:ConnectionManager:1\r\nUSN: $uuid::urn:schemas-upnp-org:service:ConnectionManager:1" to uuid,
        )
        for ((ntUsn, _) in notices) {
            val packet = (
                "NOTIFY * HTTP/1.1\r\n" +
                    "HOST: 239.255.255.250:1900\r\n" +
                    "CACHE-CONTROL: max-age=1800\r\n" +
                    "LOCATION: $location\r\n" +
                    "$ntUsn\r\n" +
                    "NTS: ssdp:alive\r\n" +
                    "SERVER: Shutterlink/2.0/1\r\n" +
                    "\r\n"
                ).toByteArray(Charsets.UTF_8)
            socket.send(DatagramPacket(packet, packet.size, group, 1900))
        }
    }

    private suspend fun controlAcceptLoop() {
        val server = controlSocket ?: return
        while (scope.isActive) {
            val socket = try {
                server.accept()
            } catch (e: Exception) {
                if (scope.isActive && advertising.get()) onStatus(LiveStatusUpdate(error = "Control listener stopped: ${e.message}"))
                break
            }
            scope.launch { handleControlConnection(socket) }
        }
    }

    private suspend fun mediaAcceptLoop() {
        val server = mediaSocket ?: return
        while (scope.isActive) {
            val socket = try {
                server.accept()
            } catch (e: Exception) {
                if (scope.isActive && advertising.get()) onStatus(LiveStatusUpdate(error = "Media listener stopped: ${e.message}"))
                break
            }
            scope.launch { handleMediaConnection(socket) }
        }
    }

    private fun handleControlConnection(socket: Socket) {
        socket.use { s ->
            runCatching {
                s.soTimeout = 10_000
                val input = BufferedInputStream(s.getInputStream())
                val output = s.getOutputStream()
                val head = LiveHttpCodec.readHead(input) ?: return
                s.inetAddress?.hostAddress?.let { cameraIp = it }
                val method = head.method
                val path = head.path.substringBefore('?')
                when {
                    method == "GET" && path == "/dms/ddd.xml" -> respond(output, 200, XML_TYPE, LiveProtocol.deviceDescriptionXml(deviceUuid).toByteArray(Charsets.UTF_8))
                    method == "POST" && path == "/dms/control_0" -> {
                        val body = readControlBody(input, head.headers)
                        handleSoap(output, head.headers, body)
                    }
                    else -> respond(output, 404, "text/plain; charset=utf-8", "Not found".toByteArray())
                }
            }.onFailure { error ->
                if (advertising.get()) onStatus(LiveStatusUpdate(error = error.message))
            }
        }
    }

    private fun handleSoap(output: OutputStream, headers: Map<String, String>, body: ByteArray) {
        val action = LiveProtocol.soapActionName(headers)
        val bodyText = String(body, Charsets.UTF_8)
        when (action) {
            "X_GetDLNAUploadProfiles" -> {
                advertising.set(false)
                onStatus(LiveStatusUpdate(cameraConnected = true))
                respond(output, 200, XML_TYPE, LiveProtocol.uploadProfilesXml().toByteArray(Charsets.UTF_8))
            }
            "CreateObject" -> {
                val rawName = LiveProtocol.extractCreateObjectTitle(bodyText) ?: LiveProtocol.defaultLiveName()
                val safeName = LiveProtocol.sanitizeFilename(rawName)
                pendingUploadName.set(safeName)
                onStatus(LiveStatusUpdate(cameraConnected = true))
                respond(output, 200, XML_TYPE, LiveProtocol.createObjectXml(deviceIp, PORT_MEDIA, safeName).toByteArray(Charsets.UTF_8))
            }
            else -> respond(output, 200, XML_TYPE, LiveProtocol.emptySoapXml().toByteArray(Charsets.UTF_8))
        }
    }

    private fun handleMediaConnection(socket: Socket) {
        socket.use { s ->
            runCatching {
                s.soTimeout = 45_000
                val remoteIp = s.inetAddress.hostAddress
                val knownCamera = cameraIp
                val allowed = LiveProtocol.isAllowedMediaPeer(
                    remoteIp = remoteIp,
                    remoteIsSiteLocal = s.inetAddress.isSiteLocalAddress,
                    remoteIsLoopback = s.inetAddress.isLoopbackAddress,
                    knownCameraIp = knownCamera,
                )
                if (!allowed) {
                    respond(s.getOutputStream(), 403, "text/plain; charset=utf-8", "Forbidden".toByteArray())
                    return
                }
                if (cameraIp == null) cameraIp = remoteIp
                val input = BufferedInputStream(s.getInputStream())
                val output = s.getOutputStream()
                val head = LiveHttpCodec.readHead(input) ?: return
                output.write("HTTP/1.1 100 Continue\r\nContent-Length: 0\r\n\r\n".toByteArray(Charsets.UTF_8))
                output.flush()
                val part = staging.livePartFile("live")
                try {
                    FileOutputStream(part).use { out ->
                        val transferEncoding = head.headers["transfer-encoding"].orEmpty().lowercase()
                        val contentLength = head.headers["content-length"]?.toLongOrNull()
                        if (transferEncoding.contains("chunked") || contentLength == null) {
                            LiveHttpCodec.copyChunkedBody(input, out, MAX_LIVE_BYTES)
                        } else {
                            LiveHttpCodec.copyExactly(input, out, contentLength, MAX_LIVE_BYTES)
                        }
                    }
                    if (part.length() <= 0L) throw IOException("Empty live transfer")
                    if (!TransferValidator.isValidJpeg(part)) throw IOException("Live transfer was not a valid JPEG")
                    val filename = uniqueLiveFilename(pendingUploadName.getAndSet(null))
                    val capture = CaptureDateParser.fromFile(part) ?: System.currentTimeMillis()
                    val uri = mediaStore.publish(part, filename, "image/jpeg", MediaKind.PHOTO, capture)
                    val current = settings.settings.value
                    val queue = current.immichConfigured && current.autoUpload
                    val size = part.length()
                    val sourceKey = SourceKey("LIVE", filename).toString()
                    val existing = mediaRepository.findBySourceKey(sourceKey)
                    mediaRepository.upsert(
                        MediaAsset(
                            id = existing?.id ?: 0,
                            sourceKey = sourceKey,
                            cameraKey = "LIVE",
                            originalName = filename,
                            title = filename,
                            mimeType = "image/jpeg",
                            kind = MediaKind.PHOTO,
                            captureEpochMs = capture,
                            sizeBytes = size,
                            localUri = uri.toString(),
                            stagedPath = null,
                            origin = MediaOrigin.LIVE,
                            immichState = if (queue) ImmichState.QUEUED else ImmichState.NOT_QUEUED,
                            error = null,
                            createdAt = existing?.createdAt ?: System.currentTimeMillis(),
                        )
                    )
                    if (queue) ImmichUploadWorker.enqueue(context)
                    respond(output, 200, "text/plain; charset=utf-8", ByteArray(0))
                    onReceived(filename)
                } catch (e: Exception) {
                    runCatching { respond(output, 500, "text/plain; charset=utf-8", "Upload failed".toByteArray()) }
                    onStatus(LiveStatusUpdate(error = e.message ?: "Live transfer failed"))
                } finally {
                    runCatching { part.delete() }
                }
            }.onFailure { error ->
                if (advertising.get()) onStatus(LiveStatusUpdate(error = error.message))
            }
        }
    }

    private fun uniqueLiveFilename(proposed: String?): String {
        var name = LiveProtocol.sanitizeFilename(proposed ?: LiveProtocol.defaultLiveName())
        val lastDot = name.lastIndexOf('.')
        if (lastDot <= 0) name += ".JPG"
        val sourceKey = SourceKey("LIVE", name).toString()
        if (mediaRepository.findBySourceKey(sourceKey) == null) return name
        val base = name.substringBeforeLast('.')
        val ext = name.substringAfterLast('.')
        return "${base}_${System.currentTimeMillis()}.$ext"
    }

    private fun readControlBody(input: InputStream, headers: Map<String, String>): ByteArray {
        val transferEncoding = headers["transfer-encoding"].orEmpty().lowercase()
        val contentLength = headers["content-length"]?.toLongOrNull()
        return when {
            transferEncoding.contains("chunked") -> {
                val out = ByteArrayOutputStream()
                LiveHttpCodec.copyChunkedBody(input, out, MAX_CONTROL_BYTES.toLong())
                out.toByteArray()
            }
            contentLength != null -> LiveHttpCodec.readExactly(input, contentLength.toInt().coerceIn(0, MAX_CONTROL_BYTES))
            else -> LiveHttpCodec.readUntilDelimiter(input, "</s:Envelope>".toByteArray(Charsets.UTF_8), MAX_CONTROL_BYTES) ?: ByteArray(0)
        }
    }

    private fun respond(output: OutputStream, code: Int, contentType: String, body: ByteArray) {
        val reason = when (code) {
            200 -> "OK"
            403 -> "Forbidden"
            404 -> "Not Found"
            500 -> "Internal Server Error"
            else -> "OK"
        }
        val header = "HTTP/1.1 $code $reason\r\n" +
            "Content-Type: $contentType\r\n" +
            "Content-Length: ${body.size}\r\n" +
            "Connection: close\r\n" +
            "\r\n"
        output.write(header.toByteArray(Charsets.UTF_8))
        output.write(body)
        output.flush()
    }

    companion object {
        const val PORT_SSDP = 1900
        const val PORT_CONTROL = 49152
        const val PORT_MEDIA = 49153
        private const val XML_TYPE = "text/xml; charset=\"utf-8\""
        private const val MAX_CONTROL_BYTES = 1024 * 1024
        private const val MAX_LIVE_BYTES = 512L * 1024 * 1024
    }
}
