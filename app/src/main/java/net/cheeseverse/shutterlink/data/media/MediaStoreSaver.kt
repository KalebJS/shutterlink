package net.cheeseverse.shutterlink.data.media

import android.content.ContentValues
import android.content.Context
import android.net.Uri
import android.os.Environment
import android.provider.MediaStore
import net.cheeseverse.shutterlink.data.model.MediaKind
import java.io.File
import java.io.IOException

/** Publishes a finished, validated staging file to the phone gallery with complete metadata. */
class MediaStoreSaver(private val context: Context) {
    fun publish(
        file: File,
        displayName: String,
        mimeType: String,
        kind: MediaKind,
        captureEpochMs: Long?,
    ): Uri {
        val resolver = context.contentResolver
        val collection = if (kind == MediaKind.VIDEO) {
            MediaStore.Video.Media.EXTERNAL_CONTENT_URI
        } else {
            MediaStore.Images.Media.EXTERNAL_CONTENT_URI
        }
        val safeName = displayName.replace(Regex("[^A-Za-z0-9._-]"), "_").ifBlank { "LUMIX_${System.currentTimeMillis()}.JPG" }
        val nowMillis = System.currentTimeMillis()
        val nowSeconds = nowMillis / 1000
        val captureMillis = captureEpochMs ?: nowMillis
        val captureSeconds = captureMillis / 1000
        // DATE_TAKEN is read-only/derived on several MediaProvider versions. Set it and the
        // file mtime best-effort; the authoritative capture date is kept in media_assets and
        // sent to Immich. Real camera JPEGs/RW2 carry EXIF that MediaStore can scan.
        runCatching { file.setLastModified(captureMillis) }
        val values = ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, safeName)
            put(MediaStore.MediaColumns.MIME_TYPE, mimeType)
            put(MediaStore.MediaColumns.RELATIVE_PATH, Environment.DIRECTORY_DCIM + "/Shutterlink")
            put(MediaStore.MediaColumns.DATE_ADDED, nowSeconds)
            put(MediaStore.MediaColumns.DATE_MODIFIED, captureSeconds)
            put(MediaStore.MediaColumns.DATE_TAKEN, captureMillis)
            put(MediaStore.MediaColumns.IS_PENDING, 1)
        }
        val uri = resolver.insert(collection, values) ?: throw IOException("Could not create a gallery entry.")
        try {
            resolver.openOutputStream(uri)?.use { output ->
                file.inputStream().use { input -> input.copyTo(output, 64 * 1024) }
            } ?: throw IOException("Could not open the gallery file for writing.")
            // Set DATE_TAKEN again when publishing; some MediaProvider versions drop it on
            // the pending insert or replace it with the scan time.
            val done = ContentValues().apply {
                put(MediaStore.MediaColumns.IS_PENDING, 0)
                put(MediaStore.MediaColumns.DATE_TAKEN, captureSeconds * 1000)
            }
            resolver.update(uri, done, null, null)
            return uri
        } catch (e: Exception) {
            runCatching { resolver.delete(uri, null, null) }
            throw e
        }
    }

    fun sizeOf(uri: Uri): Long? {
        return runCatching {
            context.contentResolver.query(uri, arrayOf(MediaStore.MediaColumns.SIZE), null, null, null)?.use { cursor ->
                if (cursor.moveToFirst() && !cursor.isNull(0)) cursor.getLong(0) else null
            }
        }.getOrNull()
    }
}
