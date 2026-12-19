package net.cheeseverse.shutterlink.data.library

import android.content.ContentValues
import android.content.Context
import android.database.Cursor
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import net.cheeseverse.shutterlink.data.model.ImmichState
import net.cheeseverse.shutterlink.data.model.MediaAsset
import net.cheeseverse.shutterlink.data.model.MediaKind
import net.cheeseverse.shutterlink.data.model.MediaOrigin
import java.util.concurrent.ConcurrentHashMap

class LibraryDatabase(context: Context) : SQLiteOpenHelper(context, "shutterlink.db", null, 1) {
    override fun onCreate(db: SQLiteDatabase) {
        db.execSQL(
            """
            CREATE TABLE media_assets (
                id INTEGER PRIMARY KEY AUTOINCREMENT,
                source_key TEXT NOT NULL UNIQUE,
                camera_key TEXT NOT NULL,
                original_name TEXT NOT NULL,
                title TEXT NOT NULL,
                mime_type TEXT NOT NULL,
                kind TEXT NOT NULL,
                capture_epoch_ms INTEGER,
                size_bytes INTEGER,
                local_uri TEXT,
                staged_path TEXT,
                origin TEXT NOT NULL,
                immich_state TEXT NOT NULL,
                immich_asset_id TEXT,
                error TEXT,
                attempts INTEGER NOT NULL DEFAULT 0,
                created_at INTEGER NOT NULL
            )
            """.trimIndent()
        )
        db.execSQL("CREATE INDEX idx_media_assets_state ON media_assets(immich_state)")
    }

    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) = Unit
}

class MediaDao(private val helper: LibraryDatabase) {
    private val lock = Any()

    fun findBySourceKey(sourceKey: String): MediaAsset? = synchronized(lock) {
        helper.readableDatabase.rawQuery("SELECT * FROM media_assets WHERE source_key = ? LIMIT 1", arrayOf(sourceKey)).use { cursor ->
            if (cursor.moveToFirst()) cursor.toAsset() else null
        }
    }

    fun findById(id: Long): MediaAsset? = synchronized(lock) {
        helper.readableDatabase.rawQuery("SELECT * FROM media_assets WHERE id = ? LIMIT 1", arrayOf(id.toString())).use { cursor ->
            if (cursor.moveToFirst()) cursor.toAsset() else null
        }
    }

    fun upsert(asset: MediaAsset): MediaAsset = synchronized(lock) {
        val existing = findBySourceKey(asset.sourceKey)
        val values = asset.toValues()
        if (existing != null) {
            val id = existing.id
            values.remove("id")
            values.put("id", id)
            // Preserve an already recorded local URI if this update does not carry one.
            if (asset.localUri == null && existing.localUri != null) values.put("local_uri", existing.localUri)
            values.put("created_at", existing.createdAt)
            helper.writableDatabase.update("media_assets", values, "id = ?", arrayOf(id.toString()))
            asset.copy(id = id, createdAt = existing.createdAt, localUri = asset.localUri ?: existing.localUri)
        } else {
            val id = helper.writableDatabase.insertOrThrow("media_assets", null, values)
            asset.copy(id = id)
        }
    }

    fun updateStagedPath(id: Long, stagedPath: String?) = synchronized(lock) {
        val values = ContentValues().apply { put("staged_path", stagedPath) }
        helper.writableDatabase.update("media_assets", values, "id = ?", arrayOf(id.toString()))
    }

    fun updateState(id: Long, state: ImmichState, error: String? = null) = synchronized(lock) {
        val values = ContentValues().apply {
            put("immich_state", state.name)
            if (error == null) putNull("error") else put("error", error)
        }
        helper.writableDatabase.update("media_assets", values, "id = ?", arrayOf(id.toString()))
    }

    fun updateAfterUploadAttempt(id: Long, state: ImmichState, assetId: String?, error: String?, incrementAttempts: Boolean) = synchronized(lock) {
        val current = findById(id) ?: return@synchronized
        val values = ContentValues().apply {
            put("immich_state", state.name)
            if (assetId != null) put("immich_asset_id", assetId)
            if (error == null) putNull("error") else put("error", error)
            put("attempts", if (incrementAttempts) current.attempts + 1 else current.attempts)
        }
        helper.writableDatabase.update("media_assets", values, "id = ?", arrayOf(id.toString()))
    }

    fun queuedForUpload(): List<MediaAsset> = synchronized(lock) {
        queryList("SELECT * FROM media_assets WHERE immich_state = ? ORDER BY created_at ASC, id ASC", arrayOf(ImmichState.QUEUED.name))
    }

    fun all(): List<MediaAsset> = synchronized(lock) {
        queryList("SELECT * FROM media_assets ORDER BY COALESCE(capture_epoch_ms, created_at) DESC, id DESC LIMIT 500", emptyArray())
    }

    fun countInStates(states: List<ImmichState>): Int = synchronized(lock) {
        if (states.isEmpty()) return 0
        val placeholders = states.joinToString(",") { "?" }
        val args = states.map { it.name }.toTypedArray()
        helper.readableDatabase.rawQuery("SELECT COUNT(*) FROM media_assets WHERE immich_state IN ($placeholders)", args).use { cursor ->
            if (cursor.moveToFirst()) cursor.getInt(0) else 0
        }
    }

    fun requeueAuthRequired(): Int = synchronized(lock) {
        val values = ContentValues().apply {
            put("immich_state", ImmichState.QUEUED.name)
            putNull("error")
        }
        helper.writableDatabase.update("media_assets", values, "immich_state = ?", arrayOf(ImmichState.AUTH_REQUIRED.name))
    }

    fun requeueInterruptedImports(): Int = synchronized(lock) {
        val values = ContentValues().apply {
            put("immich_state", ImmichState.QUEUED.name)
            putNull("error")
        }
        helper.writableDatabase.update("media_assets", values, "immich_state = ? AND (staged_path IS NOT NULL OR local_uri IS NOT NULL)", arrayOf(ImmichState.IMPORT_INTERRUPTED.name))
    }

    fun requeueFailed(): Int = synchronized(lock) {
        val values = ContentValues().apply {
            put("immich_state", ImmichState.QUEUED.name)
            putNull("error")
        }
        helper.writableDatabase.update("media_assets", values, "immich_state = ? AND (staged_path IS NOT NULL OR local_uri IS NOT NULL)", arrayOf(ImmichState.FAILED.name))
    }

    /** Rows left in UPLOADING after a killed worker/process are safe to upload again. */
    fun requeueUploading(): Int = synchronized(lock) {
        val values = ContentValues().apply {
            put("immich_state", ImmichState.QUEUED.name)
        }
        helper.writableDatabase.update("media_assets", values, "immich_state = ?", arrayOf(ImmichState.UPLOADING.name))
    }

    private fun queryList(sql: String, args: Array<String>): List<MediaAsset> {
        val out = ArrayList<MediaAsset>()
        helper.readableDatabase.rawQuery(sql, args).use { cursor ->
            while (cursor.moveToNext()) out += cursor.toAsset()
        }
        return out
    }

    private fun Cursor.toAsset(): MediaAsset = MediaAsset(
        id = getLong(getColumnIndexOrThrow("id")),
        sourceKey = getString(getColumnIndexOrThrow("source_key")),
        cameraKey = getString(getColumnIndexOrThrow("camera_key")),
        originalName = getString(getColumnIndexOrThrow("original_name")),
        title = getString(getColumnIndexOrThrow("title")),
        mimeType = getString(getColumnIndexOrThrow("mime_type")),
        kind = runCatching { MediaKind.valueOf(getString(getColumnIndexOrThrow("kind"))) }.getOrDefault(MediaKind.PHOTO),
        captureEpochMs = getColumnIndexOrThrow("capture_epoch_ms").let { if (isNull(it)) null else getLong(it) },
        sizeBytes = getColumnIndexOrThrow("size_bytes").let { if (isNull(it)) null else getLong(it) },
        localUri = getColumnIndexOrThrow("local_uri").let { if (isNull(it)) null else getString(it) },
        stagedPath = getColumnIndexOrThrow("staged_path").let { if (isNull(it)) null else getString(it) },
        origin = runCatching { MediaOrigin.valueOf(getString(getColumnIndexOrThrow("origin"))) }.getOrDefault(MediaOrigin.DOWNLOAD),
        immichState = runCatching { ImmichState.valueOf(getString(getColumnIndexOrThrow("immich_state"))) }.getOrDefault(ImmichState.NOT_QUEUED),
        immichAssetId = getColumnIndexOrThrow("immich_asset_id").let { if (isNull(it)) null else getString(it) },
        error = getColumnIndexOrThrow("error").let { if (isNull(it)) null else getString(it) },
        attempts = getInt(getColumnIndexOrThrow("attempts")),
        createdAt = getLong(getColumnIndexOrThrow("created_at")),
    )

    private fun MediaAsset.toValues(): ContentValues = ContentValues().apply {
        put("source_key", sourceKey)
        put("camera_key", cameraKey)
        put("original_name", originalName)
        put("title", title)
        put("mime_type", mimeType)
        put("kind", kind.name)
        if (captureEpochMs == null) putNull("capture_epoch_ms") else put("capture_epoch_ms", captureEpochMs)
        if (sizeBytes == null) putNull("size_bytes") else put("size_bytes", sizeBytes)
        if (localUri == null) putNull("local_uri") else put("local_uri", localUri)
        if (stagedPath == null) putNull("staged_path") else put("staged_path", stagedPath)
        put("origin", origin.name)
        put("immich_state", immichState.name)
        if (immichAssetId == null) putNull("immich_asset_id") else put("immich_asset_id", immichAssetId)
        if (error == null) putNull("error") else put("error", error)
        put("attempts", attempts)
        put("created_at", createdAt)
    }
}

data class LibraryCounts(
    val waiting: Int = 0,
    val authRequired: Int = 0,
    val failed: Int = 0,
    val interrupted: Int = 0,
    val uploaded: Int = 0,
    val total: Int = 0,
)

data class MarkProcessedResult(
    val marked: Int,
    val alreadyProcessed: Int,
)

class MediaRepository(private val dao: MediaDao) {
    private val _library = MutableStateFlow<List<MediaAsset>>(emptyList())
    val library: StateFlow<List<MediaAsset>> = _library.asStateFlow()

    private val _counts = MutableStateFlow(LibraryCounts())
    val counts: StateFlow<LibraryCounts> = _counts.asStateFlow()

    private val lock = Any()

    fun findBySourceKey(sourceKey: String): MediaAsset? = dao.findBySourceKey(sourceKey)
    fun queued(): List<MediaAsset> = dao.queuedForUpload()
    fun findById(id: Long): MediaAsset? = dao.findById(id)

    fun upsert(asset: MediaAsset): MediaAsset {
        val saved = dao.upsert(asset)
        refresh()
        return saved
    }

    /**
     * Marks camera items as already present in Immich without downloading them. Existing
     * upload rows are converted to DUPLICATE and their private staged copy is dropped.
     */
    fun markProcessed(assets: List<MediaAsset>): MarkProcessedResult {
        if (assets.isEmpty()) return MarkProcessedResult(0, 0)
        var marked = 0
        var already = 0
        synchronized(lock) {
            for (asset in assets) {
                val existing = dao.findBySourceKey(asset.sourceKey)
                if (existing?.isInImmich == true) {
                    already++
                    continue
                }
                dao.upsert(
                    asset.copy(
                        id = existing?.id ?: 0,
                        captureEpochMs = existing?.captureEpochMs,
                        sizeBytes = asset.sizeBytes ?: existing?.sizeBytes,
                        localUri = existing?.localUri,
                        stagedPath = null,
                        origin = existing?.origin ?: MediaOrigin.IMMICH_IMPORT,
                        immichState = ImmichState.DUPLICATE,
                        immichAssetId = existing?.immichAssetId,
                        error = null,
                        attempts = existing?.attempts ?: 0,
                        createdAt = existing?.createdAt ?: System.currentTimeMillis(),
                    )
                )
                marked++
            }
        }
        refresh()
        return MarkProcessedResult(marked = marked, alreadyProcessed = already)
    }

    fun updateStagedPath(id: Long, path: String?) {
        dao.updateStagedPath(id, path)
        refresh()
    }

    fun updateState(id: Long, state: ImmichState, error: String? = null) {
        dao.updateState(id, state, error)
        refresh()
    }

    fun updateAfterUploadAttempt(id: Long, state: ImmichState, assetId: String? = null, error: String? = null, incrementAttempts: Boolean = true) {
        dao.updateAfterUploadAttempt(id, state, assetId, error, incrementAttempts)
        refresh()
    }

    fun requeueAuthRequired(): Int {
        val n = dao.requeueAuthRequired()
        refresh()
        return n
    }

    fun requeueInterruptedImports(): Int {
        val n = dao.requeueInterruptedImports()
        refresh()
        return n
    }

    fun requeueFailed(): Int {
        val n = dao.requeueFailed()
        refresh()
        return n
    }

    fun requeueUploading(): Int {
        val n = dao.requeueUploading()
        refresh()
        return n
    }

    fun refresh() {
        synchronized(lock) {
            _library.value = dao.all()
            _counts.value = LibraryCounts(
                waiting = dao.countInStates(listOf(ImmichState.QUEUED, ImmichState.UPLOADING)),
                authRequired = dao.countInStates(listOf(ImmichState.AUTH_REQUIRED)),
                failed = dao.countInStates(listOf(ImmichState.FAILED)),
                interrupted = dao.countInStates(listOf(ImmichState.IMPORT_INTERRUPTED, ImmichState.IMPORTING)),
                uploaded = dao.countInStates(listOf(ImmichState.UPLOADED, ImmichState.DUPLICATE)),
                total = dao.all().size,
            )
        }
    }
}
