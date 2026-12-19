package net.cheeseverse.shutterlink.data.camera

import java.io.File
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.charset.StandardCharsets
import java.time.Instant
import java.time.LocalDateTime
import java.time.ZoneId
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.util.Locale

/**
 * Reads the real capture time out of the file itself.
 *
 * The LUMIX DLNA catalog has no date field. X-REC_DATE_TIME is useful for JPEGs but
 * unreliable for videos, so JPEG/RW2 use EXIF DateTimeOriginal and MP4/MOV use the
 * QuickTime mvhd creation time. Panasonic writes camera-local wall-clock time into
 * mvhd (despite the spec saying UTC), so it is interpreted in the phone's time zone.
 */
object CaptureDateParser {
    private const val QT_EPOCH_OFFSET = 2_082_844_800L // 1904-01-01 -> 1970-01-01
    private val exifFormatter: DateTimeFormatter = DateTimeFormatter.ofPattern("yyyy:MM:dd HH:mm:ss", Locale.US)

    fun fromFile(file: File, zone: ZoneId = ZoneId.systemDefault()): Long? {
        if (!file.isFile || file.length() < 8) return null
        val ext = file.extension.lowercase(Locale.US)
        return when (ext) {
            "jpg", "jpeg" -> parseJpegExif(file, zone)
            "mp4", "mov" -> parseMp4(file, zone)
            "rw2", "raw" -> parseTiffExif(readHead(file, 512 * 1024), zone)
            else -> parseJpegExif(file, zone) ?: parseMp4(file, zone)
        }
    }

    fun parseExifString(value: String?, zone: ZoneId = ZoneId.systemDefault()): Long? {
        if (value.isNullOrBlank()) return null
        val text = value.trim().trim('\u0000')
        return runCatching {
            LocalDateTime.parse(text, exifFormatter).atZone(zone).toInstant().toEpochMilli()
        }.getOrNull()
    }

    fun parseJpegExif(file: File, zone: ZoneId = ZoneId.systemDefault()): Long? {
        val data = readHead(file, 512 * 1024)
        if (data.size < 4 || data[0] != 0xFF.toByte() || data[1] != 0xD8.toByte()) return null
        var i = 2
        while (i + 4 <= data.size && data[i] == 0xFF.toByte()) {
            val marker = data[i + 1].toInt() and 0xFF
            if (marker == 0xDA || marker == 0xD9) break
            if (marker == 0x01 || marker in 0xD0..0xD7) {
                i += 2
                continue
            }
            val segLen = ((data[i + 2].toInt() and 0xFF) shl 8) or (data[i + 3].toInt() and 0xFF)
            if (segLen < 2 || i + 2 + segLen > data.size) break
            if (marker == 0xE1 && segLen >= 8) {
                val start = i + 4
                val isExif = data[start] == 'E'.code.toByte() && data[start + 1] == 'x'.code.toByte() &&
                    data[start + 2] == 'i'.code.toByte() && data[start + 3] == 'f'.code.toByte() &&
                    data[start + 4] == 0.toByte() && data[start + 5] == 0.toByte()
                if (isExif) {
                    val tiff = data.copyOfRange(start + 6, i + 2 + segLen)
                    return parseTiffExif(tiff, zone)
                }
            }
            i += 2 + segLen
        }
        return null
    }

    fun parseTiffExif(tiff: ByteArray, zone: ZoneId = ZoneId.systemDefault()): Long? {
        if (tiff.size < 16) return null
        val little = when {
            tiff[0] == 'I'.code.toByte() && tiff[1] == 'I'.code.toByte() -> true
            tiff[0] == 'M'.code.toByte() && tiff[1] == 'M'.code.toByte() -> false
            else -> return null
        }
        val order = if (little) ByteOrder.LITTLE_ENDIAN else ByteOrder.BIG_ENDIAN
        val buf = ByteBuffer.wrap(tiff).order(order)
        // Standard TIFF (42) and Panasonic RW2 (0x55) both store the first IFD offset at byte 4.
        val magic = buf.getShort(2).toInt() and 0xFFFF
        if (magic != 42 && magic != 0x55) return null
        val ifd0 = buf.getInt(4)
        if (ifd0 < 8 || ifd0 + 2 > tiff.size) return null

        // Returns the position of the 4-byte value field for an IFD entry.
        fun findTagValuePos(ifdOffset: Int, tag: Int): Int? {
            if (ifdOffset < 0 || ifdOffset + 2 > tiff.size) return null
            val count = buf.getShort(ifdOffset).toInt() and 0xFFFF
            var pos = ifdOffset + 2
            for (k in 0 until count) {
                if (pos + 12 > tiff.size) return null
                val entryTag = buf.getShort(pos).toInt() and 0xFFFF
                if (entryTag == tag) return pos + 8
                pos += 12
            }
            return null
        }

        var targetIfd = ifd0
        findTagValuePos(ifd0, 0x8769)?.let { valuePos ->
            val pointer = buf.getInt(valuePos)
            if (pointer in 0 until tiff.size) targetIfd = pointer
        }
        val valuePos = findTagValuePos(targetIfd, 0x9003)
            ?: findTagValuePos(ifd0, 0x9003)
            ?: findTagValuePos(ifd0, 0x0132)
            ?: return null
        val count = buf.getInt(valuePos - 4)
        val offset = if (count > 4) buf.getInt(valuePos) else valuePos
        if (offset < 0 || offset >= tiff.size) return null
        val length = minOf(count, tiff.size - offset).coerceAtLeast(0)
        if (length <= 0) return null
        val text = String(tiff, offset, length, StandardCharsets.US_ASCII).substringBefore('\u0000').trim()
        return parseExifString(text, zone)
    }

    fun parseMp4(file: File, zone: ZoneId = ZoneId.systemDefault()): Long? {
        return runCatching {
            RandomAccessFile(file, "r").use { raf ->
                val end = raf.length()
                val moov = findAtom(raf, "moov", 0, end) ?: return@use null
                val mvhd = findAtom(raf, "mvhd", moov.first, moov.second) ?: return@use null
                raf.seek(mvhd.first)
                val version = raf.readUnsignedByte()
                raf.skipBytes(3)
                val creationTime = if (version == 1) raf.readLong() else raf.readInt().toLong() and 0xFFFFFFFFL
                if (creationTime <= QT_EPOCH_OFFSET) return@use null
                val wallSecondsSinceUnix = creationTime - QT_EPOCH_OFFSET
                // Panasonic writes local wall-clock into mvhd; read it as UTC fields, then
                // re-interpret those fields in the phone's local zone.
                val wall = Instant.ofEpochSecond(wallSecondsSinceUnix).atZone(ZoneOffset.UTC).toLocalDateTime()
                if (wall.year !in 1990..2100) return@use null
                wall.atZone(zone).toInstant().toEpochMilli()
            }
        }.getOrNull()
    }

    private fun findAtom(raf: RandomAccessFile, want: String, start: Long, end: Long): Pair<Long, Long>? {
        var pos = start
        while (pos + 8 <= end) {
            raf.seek(pos)
            val size32 = raf.readInt().toLong() and 0xFFFFFFFFL
            val typeBytes = ByteArray(4)
            raf.readFully(typeBytes)
            val type = String(typeBytes, StandardCharsets.US_ASCII)
            var header = 8L
            val size = when {
                size32 == 1L -> {
                    header = 16L
                    raf.readLong()
                }
                size32 == 0L -> end - pos
                else -> size32
            }
            if (size < header || pos + size > end) break
            if (type == want) return (pos + header) to (pos + size)
            pos += size
        }
        return null
    }

    private fun readHead(file: File, maxBytes: Int): ByteArray {
        val length = minOf(file.length(), maxBytes.toLong()).toInt()
        val out = ByteArray(length)
        file.inputStream().use { input ->
            var read = 0
            while (read < length) {
                val n = input.read(out, read, length - read)
                if (n < 0) break
                read += n
            }
            return if (read == length) out else out.copyOf(read)
        }
    }
}
