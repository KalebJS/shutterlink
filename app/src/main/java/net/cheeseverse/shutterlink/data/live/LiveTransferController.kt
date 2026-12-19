package net.cheeseverse.shutterlink.data.live

import android.content.Context
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import net.cheeseverse.shutterlink.data.library.MediaRepository
import net.cheeseverse.shutterlink.data.media.MediaStoreSaver
import net.cheeseverse.shutterlink.data.media.StagingStore
import net.cheeseverse.shutterlink.data.model.LiveTransferState
import net.cheeseverse.shutterlink.data.settings.SettingsRepository
import java.io.IOException
import java.net.Inet4Address
import java.net.NetworkInterface

class LiveTransferController(
    private val context: Context,
    private val settings: SettingsRepository,
    private val mediaRepository: MediaRepository,
    private val mediaStore: MediaStoreSaver,
    private val staging: StagingStore,
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val _state = MutableStateFlow<LiveTransferState>(LiveTransferState.Idle)
    val state: StateFlow<LiveTransferState> = _state.asStateFlow()

    private val lock = Any()
    private var server: LiveTransferServer? = null
    private var startJob: Job? = null
    private var activeIp: String? = null
    private var cameraConnected = false
    private var receivedCount = 0
    private var lastReceived: String? = null
    private var lastError: String? = null

    fun start() {
        synchronized(lock) {
            if (server != null) return
            if (_state.value is LiveTransferState.Listening || _state.value is LiveTransferState.Starting) {
                startJob?.cancel()
            }
            _state.value = LiveTransferState.Starting
            startJob = scope.launch {
                try {
                    val ip = resolveDeviceIp() ?: throw IOException("Connect the phone to a Wi-Fi network first.")
                    synchronized(lock) {
                        activeIp = ip
                        cameraConnected = false
                        receivedCount = 0
                        lastReceived = null
                        lastError = null
                    }
                    val s = LiveTransferServer(
                        context = context,
                        deviceIp = ip,
                        deviceUuid = settings.deviceUuid,
                        settings = settings,
                        mediaRepository = mediaRepository,
                        mediaStore = mediaStore,
                        staging = staging,
                        onStatus = { update -> applyStatus(update) },
                        onReceived = { name -> applyReceived(name) },
                    )
                    s.start()
                    synchronized(lock) { server = s }
                    publishListening()
                } catch (e: Exception) {
                    synchronized(lock) {
                        server?.stop()
                        server = null
                        activeIp = null
                    }
                    _state.value = LiveTransferState.Error(e.message ?: "Could not start Live transfer.")
                }
            }
        }
    }

    fun stop() {
        synchronized(lock) {
            startJob?.cancel()
            startJob = null
            server?.stop()
            server = null
            activeIp = null
        }
        _state.value = LiveTransferState.Idle
    }

    /** Stops the socket layer without clearing an error that the UI still needs to show. */
    fun shutdown() {
        val keepError = _state.value is LiveTransferState.Error
        synchronized(lock) {
            startJob?.cancel()
            startJob = null
            server?.stop()
            server = null
            activeIp = null
        }
        if (!keepError) _state.value = LiveTransferState.Idle
    }

    private fun applyStatus(update: LiveStatusUpdate) {
        synchronized(lock) {
            if (activeIp == null) return
            update.cameraConnected?.let { cameraConnected = it }
            update.error?.let { lastError = it }
        }
        publishListening()
    }

    private fun applyReceived(name: String) {
        synchronized(lock) {
            if (activeIp == null) return
            receivedCount++
            lastReceived = name
            lastError = null
            cameraConnected = true
        }
        publishListening()
    }

    private fun publishListening() {
        val state = synchronized(lock) {
            val ip = activeIp ?: return
            LiveTransferState.Listening(
                deviceIp = ip,
                cameraConnected = cameraConnected,
                receivedCount = receivedCount,
                lastReceived = lastReceived,
                lastError = lastError,
            )
        }
        _state.value = state
    }

    private fun resolveDeviceIp(): String? {
        val candidates = ArrayList<Inet4Address>()
        val interfaces = runCatching { NetworkInterface.getNetworkInterfaces()?.toList().orEmpty() }.getOrDefault(emptyList())
        for (ni in interfaces) {
            if (!ni.isUp || ni.isLoopback || ni.isPointToPoint) continue
            for (address in ni.inetAddresses.toList()) {
                val v4 = address as? Inet4Address ?: continue
                if (v4.isSiteLocalAddress) candidates += v4
            }
        }
        return (candidates.firstOrNull { it.hostAddress?.startsWith("192.168.54.") == true } ?: candidates.firstOrNull())?.hostAddress
    }
}
