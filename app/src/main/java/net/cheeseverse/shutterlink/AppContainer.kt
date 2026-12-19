package net.cheeseverse.shutterlink

import android.content.Context
import net.cheeseverse.shutterlink.data.camera.CameraRepository
import net.cheeseverse.shutterlink.data.camera.LumixDiscovery
import net.cheeseverse.shutterlink.data.immich.ImmichClient
import net.cheeseverse.shutterlink.data.immich.ImmichUploadWorker
import net.cheeseverse.shutterlink.data.immich.ImportController
import net.cheeseverse.shutterlink.data.library.LibraryDatabase
import net.cheeseverse.shutterlink.data.library.MediaDao
import net.cheeseverse.shutterlink.data.library.MediaRepository
import net.cheeseverse.shutterlink.data.live.LiveTransferController
import net.cheeseverse.shutterlink.data.media.MediaStoreSaver
import net.cheeseverse.shutterlink.data.media.StagingStore
import net.cheeseverse.shutterlink.data.model.ImmichState
import net.cheeseverse.shutterlink.data.network.NetworkMonitor
import net.cheeseverse.shutterlink.data.settings.SecretStore
import net.cheeseverse.shutterlink.data.settings.SettingsRepository
import net.cheeseverse.shutterlink.data.transfer.MediaTransferManager

class AppContainer(context: Context) {
    val appContext: Context = context.applicationContext
    val networkMonitor = NetworkMonitor(appContext)
    private val secretStore = SecretStore(appContext)
    val settings = SettingsRepository(appContext, secretStore)
    private val database = LibraryDatabase(appContext)
    private val mediaDao = MediaDao(database)
    val mediaRepository = MediaRepository(mediaDao)
    val staging = StagingStore(appContext)
    val mediaStore = MediaStoreSaver(appContext)
    val remoteImages = net.cheeseverse.shutterlink.data.media.RemoteImageLoader(
        appContext,
        { networkMonitor.wifiTransportNetwork() },
    )
    val immichClient = ImmichClient()
    val cameraRepository = CameraRepository(
        networkMonitor = networkMonitor,
        discovery = LumixDiscovery { networkMonitor.wifiTransportNetwork() },
        settings = settings,
    )
    val transferManager = MediaTransferManager(
        context = appContext,
        cameraRepository = cameraRepository,
        settings = settings,
        staging = staging,
        mediaStore = mediaStore,
        mediaRepository = mediaRepository,
    )
    val importController = ImportController(
        context = appContext,
        cameraRepository = cameraRepository,
        settings = settings,
        mediaRepository = mediaRepository,
        transferManager = transferManager,
        staging = staging,
    )
    val liveTransfer = LiveTransferController(
        context = appContext,
        settings = settings,
        mediaRepository = mediaRepository,
        mediaStore = mediaStore,
        staging = staging,
    )

    private var networkObserver: AutoCloseable? = null

    init {
        // Recover rows interrupted by a process kill so they stay in the retryable queue.
        mediaRepository.requeueUploading()
        mediaRepository.refresh()
    }

    /** Starts background observers once the Application has published this container. */
    fun start() {
        networkObserver = networkMonitor.observeInternetReady { maybeDrainImmichQueue() }
        maybeDrainImmichQueue()
    }

    /** Called when the UI comes back to the foreground; cheap and safe to call repeatedly. */
    fun onAppForeground() {
        mediaRepository.refresh()
        maybeDrainImmichQueue()
    }

    fun maybeDrainImmichQueue() {
        val current = settings.settings.value
        if (!current.immichConfigured) return
        val pending = mediaDao.countInStates(listOf(ImmichState.QUEUED))
        if (pending > 0) ImmichUploadWorker.enqueue(appContext)
    }

    fun close() {
        networkObserver?.close()
        cameraRepository.disconnect()
        liveTransfer.stop()
    }
}
