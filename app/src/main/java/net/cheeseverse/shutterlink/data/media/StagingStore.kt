package net.cheeseverse.shutterlink.data.media

import android.content.Context
import java.io.File

/**
 * Durable app-private staging. Pending Immich imports live in filesDir/ready until the
 * upload completes, so the OS cannot evict them like cacheDir. Incomplete camera downloads
 * live in filesDir/parts and are used for Range resume.
 */
class StagingStore(context: Context) {
    val root: File = File(context.filesDir, "staging").apply { mkdirs() }
    val partsDir: File = File(root, "parts").apply { mkdirs() }
    val readyDir: File = File(root, "ready").apply { mkdirs() }
    val livePartsDir: File = File(root, "live-parts").apply { mkdirs() }

    fun partFile(sourceKey: String, originalName: String): File =
        File(partsDir, safeName(sourceKey) + "__" + safeName(originalName) + ".part")

    fun readyFile(sourceKey: String, originalName: String): File =
        File(readyDir, safeName(sourceKey) + "__" + safeName(originalName))

    fun promote(part: File, ready: File): File {
        ready.parentFile?.mkdirs()
        if (ready.exists()) ready.delete()
        if (!part.renameTo(ready)) {
            part.inputStream().use { input -> ready.outputStream().use { output -> input.copyTo(output, 64 * 1024) } }
            part.delete()
        }
        return ready
    }

    fun livePartFile(prefix: String = "live"): File = File(livePartsDir, "${safeName(prefix)}_${System.currentTimeMillis()}.part")

    fun totalStagedBytes(): Long = root.walkTopDown().filter { it.isFile }.sumOf { it.length() }

    fun deletePart(sourceKey: String, originalName: String) {
        partFile(sourceKey, originalName).delete()
    }

    private fun safeName(value: String): String = value
        .replace(Regex("[^A-Za-z0-9._-]"), "_")
        .take(120)
        .ifBlank { "media" }
}
