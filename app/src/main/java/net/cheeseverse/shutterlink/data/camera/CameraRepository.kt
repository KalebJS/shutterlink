package net.cheeseverse.shutterlink.data.camera

import android.util.Log
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import net.cheeseverse.shutterlink.data.model.BrowseResult
import net.cheeseverse.shutterlink.data.model.CameraConnectionState
import net.cheeseverse.shutterlink.data.model.CameraEndpoint
import net.cheeseverse.shutterlink.data.model.DiscoveredCamera
import net.cheeseverse.shutterlink.data.model.GalleryPage
import net.cheeseverse.shutterlink.data.model.LumixItem
import net.cheeseverse.shutterlink.data.network.NetworkMonitor
import net.cheeseverse.shutterlink.data.settings.SettingsRepository
import java.io.IOException

class CameraConnectionException(message: String) : Exception(message)

/**
 * Owns the live camera session independently of any Activity. The repository is
 * application-scoped, so rotation does not drop discovery, pairing, or keepalive state.
 */
class CameraRepository(
    private val networkMonitor: NetworkMonitor,
    private val discovery: LumixDiscovery,
    private val settings: SettingsRepository,
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val _state = MutableStateFlow<CameraConnectionState>(CameraConnectionState.Disconnected)
    val state: StateFlow<CameraConnectionState> = _state.asStateFlow()

    @Volatile
    private var client: LumixClient? = null

    @Volatile
    var cameraKey: String = "LUMIX"
        private set

    private var connectJob: Job? = null
    private var keepaliveJob: Job? = null

    val isConnected: Boolean get() = client != null && _state.value is CameraConnectionState.Connected

    fun currentClientOrNull(): LumixClient? = client

    fun connect(manualHost: String? = null) {
        connectJob?.cancel()
        keepaliveJob?.cancel()
        client?.close()
        client = null
        connectJob = scope.launch { runConnect(manualHost) }
    }

    fun disconnect() {
        connectJob?.cancel()
        keepaliveJob?.cancel()
        client?.close()
        client = null
        cameraKey = "LUMIX"
        _state.value = CameraConnectionState.Disconnected
    }

    private suspend fun runConnect(manualHost: String?) {
        val manual = manualHost?.let { LumixProtocol.normalizeManualHost(it) }
        val candidates: List<DiscoveredCamera> = if (manual != null) {
            listOf(DiscoveredCamera(host = manual))
        } else {
            _state.value = CameraConnectionState.Searching("Looking for your LUMIX camera on Wi-Fi…")
            val found = discovery.discover()
            if (found.isNotEmpty()) {
                found
            } else {
                val last = settings.settings.value.lastCameraHost
                listOfNotNull(last, "192.168.54.1").distinct().map { DiscoveredCamera(host = it) }
            }
        }

        var lastError: Throwable? = null
        for (candidate in candidates) {
            if (connectJob?.isActive != true) return
            _state.value = CameraConnectionState.Searching("Trying camera at ${candidate.host}…")
            val network = networkMonitor.wifiTransportNetwork()
            val newClient = LumixClient(
                endpoint = CameraEndpoint(host = candidate.host),
                appUuid = settings.deviceUuid,
                network = network,
            )
            try {
                val key = establishSession(newClient, candidate)
                client = newClient
                cameraKey = key.ifBlank { "LUMIX" }
                settings.setLastCameraHost(candidate.host)
                _state.value = CameraConnectionState.Connected(
                    cameraKey = cameraKey,
                    host = candidate.host,
                    totalItems = lastKnownTotal,
                )
                startKeepalive(newClient)
                return
            } catch (e: CancellationException) {
                newClient.close()
                throw e
            } catch (e: Exception) {
                Log.w("Shutterlink", "Connect attempt to ${candidate.host} failed (network=$network)", e)
                lastError = e
                newClient.close()
            }
        }

        val message = when (lastError) {
            is CameraConnectionException -> lastError.message.orEmpty()
            is CameraHttpException -> "The camera answered HTTP ${lastError.code} instead of its control API. On the camera choose “Wi-Fi → New Connection → Remote Shooting & View”, not a send-images mode, then try again."
            is IOException -> "Could not reach a camera. Check that the phone is on the camera’s Wi-Fi and the camera is in “Remote Shooting & View” mode."
            else -> lastError?.message ?: "Could not connect to the camera."
        }
        _state.value = CameraConnectionState.Failed(message = message, canRetry = true, suggestManualIp = true)
    }

    private var lastKnownTotal: Int = 0

    private suspend fun claimAccess(c: LumixClient): String {
        val access = runCatching { c.getState() }.getOrNull()
        if (access != null && access.result == "err_already_connected") {
            throw CameraConnectionException(replyMessage(access.result))
        }
        val request = c.requestAccess()
        return when {
            request.needsCameraPrompt -> {
                _state.value = CameraConnectionState.WaitingForCameraPrompt(
                    "Accept the connection prompt on your LUMIX camera screen, then leave it awake."
                )
                waitForCameraPrompt(c)
                val confirmed = c.requestAccess()
                if (!confirmed.ok) throw CameraConnectionException(replyMessage(confirmed.result))
                confirmed.fields.getOrNull(1).orEmpty()
            }
            request.ok -> request.fields.getOrNull(1).orEmpty()
            else -> throw CameraConnectionException(replyMessage(request.result))
        }
    }

    private suspend fun establishSession(c: LumixClient, candidate: DiscoveredCamera): String {
        val cameraKey = claimAccess(c)
        runCatching { c.setDeviceName() }

        _state.value = CameraConnectionState.Connecting("Switching the camera to playback mode…")
        val play = c.playMode()
        if (!play.ok) throw CameraConnectionException(replyMessage(play.result))
        runCatching { c.discoverControlUrl(candidate.descriptionPath) }

        _state.value = CameraConnectionState.Connecting("Reading the camera’s media list…")
        var last: Exception? = null
        for (attempt in 0..3) {
            try {
                val first = c.browse(0, 1)
                lastKnownTotal = first.totalMatches
                return cameraKey
            } catch (e: Exception) {
                last = e
                if (attempt < 3) delay(700)
            }
        }
        throw last ?: CameraConnectionException("The camera did not return its media list.")
    }

    private suspend fun waitForCameraPrompt(c: LumixClient) {
        val deadline = System.currentTimeMillis() + 95_000
        while (System.currentTimeMillis() < deadline) {
            delay(2000)
            val reply = runCatching { c.getState() }.getOrNull() ?: continue
            if (reply.result == "err_user_refused") {
                throw CameraConnectionException("The connection was refused on the camera. Tap Connect to try again.")
            }
            if (reply.ok && reply.result == "ok") return
        }
        throw CameraConnectionException("Timed out waiting for you to accept the connection on the camera.")
    }

    private fun startKeepalive(c: LumixClient) {
        keepaliveJob?.cancel()
        keepaliveJob = scope.launch {
            var failures = 0
            while (isActive) {
                delay(1000)
                val reply = runCatching { c.getState() }.getOrNull()
                if (reply != null && reply.ok) {
                    failures = 0
                } else {
                    failures++
                    if (reply?.result == "err_reject" || failures >= 3) {
                        if (client === c) {
                            client = null
                            cameraKey = "LUMIX"
                            c.close()
                            _state.value = CameraConnectionState.Failed(
                                message = "The camera connection was lost. Reconnect when the camera is awake.",
                                canRetry = true,
                                suggestManualIp = true,
                            )
                        }
                        break
                    }
                }
            }
        }
    }

    suspend fun refreshTotal(): Int = kotlinx.coroutines.withContext(Dispatchers.IO) {
        val c = client ?: throw CameraConnectionException("Connect to the camera first.")
        val result = c.browse(0, 1, isCancelled = { !isActive })
        lastKnownTotal = result.totalMatches
        (_state.value as? CameraConnectionState.Connected)?.let { connected ->
            _state.value = connected.copy(totalItems = result.totalMatches)
        }
        result.totalMatches
    }

    suspend fun browsePage(pageIndex: Int, pageSize: Int = LumixProtocol.PAGE_SIZE): GalleryPage =
        kotlinx.coroutines.withContext(Dispatchers.IO) {
            val connected = _state.value as? CameraConnectionState.Connected
                ?: throw CameraConnectionException("Connect to the camera first.")
            val total = connected.totalItems
            val c = client ?: throw CameraConnectionException("Connect to the camera first.")
            val window = LumixProtocol.pageWindow(total, pageIndex, pageSize)
                ?: return@withContext GalleryPage(emptyList(), pageIndex, total, LumixProtocol.totalPages(total, pageSize), 0)
            val result = c.browseRange(window.start, window.count, isCancelled = { !isActive })
            if (result.totalMatches != total) {
                lastKnownTotal = result.totalMatches
                (_state.value as? CameraConnectionState.Connected)?.let { current ->
                    _state.value = current.copy(totalItems = result.totalMatches)
                }
            }
            GalleryPage(
                // The camera catalog is oldest-to-newest; reverse the page so the newest
                // items appear first within each page (and import scans newest-first).
                items = result.items.asReversed(),
                pageIndex = pageIndex,
                totalItems = result.totalMatches,
                totalPages = LumixProtocol.totalPages(total, pageSize).coerceAtLeast(1),
                numberReturned = result.numberReturned,
            )
        }

    suspend fun capturePhoto(): Result<Unit> = kotlinx.coroutines.withContext(Dispatchers.IO) {
        val c = client ?: return@withContext Result.failure(CameraConnectionException("Connect to the camera first."))
        runCatching {
            val reply = c.capture()
            if (!reply.ok) throw CameraConnectionException(replyMessage(reply.result))
        }
    }

    companion object {
        fun replyMessage(result: String): String = when {
            result == "err_already_connected" -> "Another device (probably the Panasonic Image App) is controlling the camera. Close it and try again."
            result == "err_user_refused" -> "The connection was refused on the camera."
            result == "err_unsuitable_app" -> "The camera refused this app. Put it in “Remote Shooting & View” mode and try again."
            result == "err_busy" -> "The camera is busy. Wait a moment and try again."
            result == "err_reject" -> "The camera rejected the request. Accept the prompt on the camera and try again."
            result == "err_others_requesting" -> "Another device is requesting the camera. Close it and try again."
            result == "no_reply" -> "The camera did not answer."
            result.startsWith("err") -> "Camera replied: $result"
            else -> "Camera replied: $result"
        }
    }
}
