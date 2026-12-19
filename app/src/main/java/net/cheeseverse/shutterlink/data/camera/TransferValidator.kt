package net.cheeseverse.shutterlink.data.camera

import net.cheeseverse.shutterlink.data.model.MediaKind
import java.io.File
import java.io.RandomAccessFile

/**
 * Hardware-observed LUMIX files can carry padding after a JPEG's EOI marker, so the
 * end marker is checked after trimming trailing 0xFF/0x00 bytes. Nothing is published
 * until the complete, validated file is on disk.
 */
object TransferValidator {
    fun validate(file: File, kind: MediaKind): Boolean {
        if (!file.isFile || file.length() <= 0) return false
        return when (kind) {
            MediaKind.PHOTO -> isValidJpeg(file)
            MediaKind.RAW -> isValidRaw(file)
            MediaKind.VIDEO -> isValidMp4(file)
        }
    }

    fun isValidJpeg(file: File): Boolean {
        if (file.length() < 4) return false
        RandomAccessFile(file, "r").use { raf ->
            val head = ByteArray(2)
            raf.readFully(head)
            if (head[0] != 0xFF.toByte() || head[1] != 0xD8.toByte()) return false
            // GX85 originals carry a small trailer after EOI (FF padding plus up to a few
            // hundred bytes of camera data), so look for EOI within the final 8 KB.
            val tailLen = minOf(file.length(), 8192L).toInt()
            val tail = ByteArray(tailLen)
            raf.seek(file.length() - tailLen)
            raf.readFully(tail)
            for (i in tail.size - 2 downTo 0) {
                if (tail[i] == 0xFF.toByte() && tail[i + 1] == 0xD9.toByte()) return true
            }
            return false
        }
    }

    fun isValidRaw(file: File): Boolean {
        if (file.length() < 8) return false
        val head = ByteArray(4)
        file.inputStream().use { it.read(head) }
        val validHeader = (head[0] == 'I'.code.toByte() && head[1] == 'I'.code.toByte() &&
            (head[2] == 'U'.code.toByte() || head[2] == '*'.code.toByte())) ||
            (head[0] == 'M'.code.toByte() && head[1] == 'M'.code.toByte() && head[2] == 0.toByte() && head[3] == '*'.code.toByte())
        return validHeader
    }

    fun isValidMp4(file: File): Boolean {
        if (file.length() < 12) return false
        val head = ByteArray(12)
        file.inputStream().use { input ->
            var read = 0
            while (read < head.size) {
                val n = input.read(head, read, head.size - read)
                if (n < 0) return false
                read += n
            }
        }
        // ISO Base Media files start with an ftyp box; allow a leading free/wide box.
        val type1 = String(head, 4, 4, Charsets.US_ASCII)
        if (type1 == "ftyp") return true
        return type1 == "free" || type1 == "wide" || type1 == "skip" || type1 == "mdat"
    }
}
