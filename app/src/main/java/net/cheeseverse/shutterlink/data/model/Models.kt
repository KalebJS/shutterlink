package net.cheeseverse.shutterlink.data.model

enum class MediaKind { PHOTO, VIDEO, RAW }

enum class ResourceRole { THUMB, PREVIEW, JPEG, RAW, VIDEO, OTHER }

data class DidlResource(
    val url: String,
    val mime: String,
    val pn: String,
    val size: Long?,
    val role: ResourceRole,
)

data class LumixItem(
    val id: String,
    val title: String,
    val resources: List<DidlResource>,
) {
    val thumbUrl: String?
        get() = resources.firstOrNull { it.role == ResourceRole.THUMB }?.url

    val previewUrl: String?
        get() = resources.firstOrNull { it.role == ResourceRole.PREVIEW }?.url
            ?: thumbUrl
            ?: primaryOriginal?.url

    /** Original files ordered JPEG, video, RAW. RAW+JPEG items expose the JPEG as primary. */
    val originals: List<DidlResource>
        get() = resources.filter { it.role == ResourceRole.JPEG || it.role == ResourceRole.VIDEO || it.role == ResourceRole.RAW }
            .sortedBy { rolePriority(it.role) }

    val primaryOriginal: DidlResource?
        get() = originals.firstOrNull()
            ?: resources.filter { it.role == ResourceRole.OTHER }.maxByOrNull { it.size ?: 0L }

    val kind: MediaKind
        get() = when (primaryOriginal?.role) {
            ResourceRole.VIDEO -> MediaKind.VIDEO
            ResourceRole.RAW -> MediaKind.RAW
            else -> MediaKind.PHOTO
        }

    private fun rolePriority(role: ResourceRole): Int = when (role) {
        ResourceRole.JPEG -> 0
        ResourceRole.VIDEO -> 1
        ResourceRole.RAW -> 2
        else -> 3
    }
}

data class CamReply(
    val result: String,
    val fields: List<String> = emptyList(),
    val state: Map<String, String> = emptyMap(),
    val raw: String = "",
) {
    val ok: Boolean get() = result == "ok" || result.startsWith("ok_")
    val needsCameraPrompt: Boolean get() = result.startsWith("ok_under_research")
}

data class BrowseResult(
    val items: List<LumixItem>,
    val numberReturned: Int,
    val totalMatches: Int,
)

data class SourceKey(val cameraKey: String, val filename: String) {
    override fun toString(): String = "$cameraKey|$filename"
}

data class GalleryPage(
    val items: List<LumixItem>,
    val pageIndex: Int,
    val totalItems: Int,
    val totalPages: Int,
    val numberReturned: Int,
) {
    val hasNewer: Boolean get() = pageIndex > 0
    val hasOlder: Boolean get() = pageIndex + 1 < totalPages
}

sealed interface CameraConnectionState {
    data object Disconnected : CameraConnectionState
    data class Searching(val message: String) : CameraConnectionState
    data class WaitingForCameraPrompt(val message: String) : CameraConnectionState
    data class Connecting(val message: String) : CameraConnectionState
    data class Connected(
        val cameraKey: String,
        val host: String,
        val totalItems: Int,
    ) : CameraConnectionState

    data class Failed(
        val message: String,
        val canRetry: Boolean = true,
        val suggestManualIp: Boolean = false,
    ) : CameraConnectionState
}

fun cameraDisplayName(cameraKey: String): String {
    val upper = cameraKey.uppercase()
    return when {
        upper.contains("GX80") || upper.contains("GX85") || upper.contains("GX7MK2") -> "LUMIX GX85 / GX80"
        cameraKey.isBlank() -> "LUMIX camera"
        else -> cameraKey
    }
}

enum class ImmichState {
    NOT_QUEUED,
    IMPORTING,
    IMPORT_INTERRUPTED,
    QUEUED,
    UPLOADING,
    UPLOADED,
    DUPLICATE,
    AUTH_REQUIRED,
    FAILED,
}

enum class MediaOrigin { DOWNLOAD, LIVE, IMMICH_IMPORT }

data class MediaAsset(
    val id: Long = 0,
    val sourceKey: String,
    val cameraKey: String,
    val originalName: String,
    val title: String,
    val mimeType: String,
    val kind: MediaKind,
    val captureEpochMs: Long?,
    val sizeBytes: Long?,
    val localUri: String?,
    val stagedPath: String?,
    val origin: MediaOrigin,
    val immichState: ImmichState,
    val immichAssetId: String? = null,
    val error: String? = null,
    val attempts: Int = 0,
    val createdAt: Long = System.currentTimeMillis(),
) {
    val isInImmich: Boolean get() = immichState == ImmichState.UPLOADED || immichState == ImmichState.DUPLICATE
    val isWaitingForUpload: Boolean get() = immichState == ImmichState.QUEUED || immichState == ImmichState.UPLOADING
}

data class AppSettings(
    val immichBaseUrl: String = "",
    val immichConfigured: Boolean = false,
    val autoUpload: Boolean = true,
    val keepImportCopies: Boolean = false,
    val uploadWifiOnly: Boolean = true,
    val lastCameraHost: String? = null,
)

data class DiscoveredCamera(
    val host: String,
    val descriptionPath: String? = null,
    val location: String? = null,
    val server: String? = null,
)

data class CameraEndpoint(
    val host: String,
    val httpPort: Int = 80,
    val upnpPort: Int = 60606,
    val filePort: Int = 50001,
)

data class DownloadResult(
    val bytes: Long,
    val totalBytes: Long?,
    val headers: Map<String, String>,
    val attempts: Int,
) {
    val recDateTime: String? get() = headers["x-rec_date_time"]
}

data class DownloadOutcome(
    val localUri: String?,
    val queuedForImmich: Boolean,
    val captureEpochMs: Long,
    val originalName: String,
)

data class ImmichUploadResult(val assetId: String, val duplicate: Boolean)

data class ImmichConnectionInfo(
    val serverUrl: String,
    val serverVersion: String?,
    val email: String?,
    val name: String?,
)

sealed interface ImportState {
    data object Idle : ImportState
    data object Scanning : ImportState
    data class Running(
        val scanned: Int,
        val totalScanned: Int,
        val imported: Int,
        val queued: Int,
        val skipped: Int,
        val failed: Int,
        val currentName: String,
    ) : ImportState

    data class Marking(
        val scanned: Int,
        val totalScanned: Int,
        val marked: Int,
        val currentName: String,
    ) : ImportState

    data class Completed(
        val imported: Int,
        val queued: Int,
        val skipped: Int,
        val failed: Int,
        val message: String,
    ) : ImportState

    data class Error(
        val message: String,
        val imported: Int = 0,
        val queued: Int = 0,
    ) : ImportState
}

sealed interface LiveTransferState {
    data object Idle : LiveTransferState
    data object Starting : LiveTransferState
    data class Listening(
        val deviceIp: String,
        val cameraConnected: Boolean = false,
        val receivedCount: Int = 0,
        val lastReceived: String? = null,
        val lastError: String? = null,
    ) : LiveTransferState

    data class Error(val message: String) : LiveTransferState
}
