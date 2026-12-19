package net.cheeseverse.shutterlink.data.camera

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.charset.StandardCharsets
import java.nio.file.Files
import java.time.LocalDateTime
import java.time.ZoneId
import java.time.ZoneOffset

class CaptureDateParserTest {
    @get:Rule
    val temp = TemporaryFolder()

    @Test
    fun readsExifDateTimeOriginalFromJpegAndRw2Tiff() {
        val exifJpeg = buildJpegWithExif("2026:06:18 14:03:13")
        val ny = ZoneId.of("America/New_York")
        val expected = LocalDateTime.of(2026, 6, 18, 14, 3, 13).atZone(ny).toInstant().toEpochMilli()
        assertEquals(expected, CaptureDateParser.parseJpegExif(temp.newFile("photo.jpg").apply { writeBytes(exifJpeg) }, ny))
        assertEquals(expected, CaptureDateParser.parseTiffExif(buildTiff("2026:06:18 14:03:13"), ny))
        assertNull(CaptureDateParser.parseJpegExif(temp.newFile("bad.jpg").apply { writeBytes("not a jpeg".toByteArray()) }, ny))
    }

    @Test
    fun rw2SignatureVariantWithExifSubIfdIsParsed() {
        val tiff = buildTiff("2025:12:31 23:59:58", rw2 = true)
        val ny = ZoneId.of("America/New_York")
        val expected = LocalDateTime.of(2025, 12, 31, 23, 59, 58).atZone(ny).toInstant().toEpochMilli()
        assertEquals(expected, CaptureDateParser.parseTiffExif(tiff, ny))
        assertEquals("IIU\u0000".let { 0x55 }, tiff[2].toInt() and 0xFF)
    }

    @Test
    fun mp4MvhdIsReadAsPanasonicLocalWallClockNotUtc() {
        val wall = LocalDateTime.of(2026, 6, 21, 12, 30, 0)
        val mp4 = buildMp4(wall)
        val file = temp.newFile("clip.mp4").apply { writeBytes(mp4) }
        val ny = ZoneId.of("America/New_York")
        val expectedNy = wall.atZone(ny).toInstant().toEpochMilli()
        val expectedUtc = wall.atZone(ZoneOffset.UTC).toInstant().toEpochMilli()
        assertEquals(expectedNy, CaptureDateParser.parseMp4(file, ny))
        assertEquals(expectedUtc, CaptureDateParser.parseMp4(file, ZoneOffset.UTC))
    }

    @Test
    fun recDateHeaderFallbackParsesCameraLocalTime() {
        val zone = ZoneId.of("America/Los_Angeles")
        val expected = LocalDateTime.of(2026, 10, 22, 12, 40, 20).atZone(zone).toInstant().toEpochMilli()
        assertEquals(expected, LumixProtocol.parseRecDateTime("2026-10-22T12:40:20", zone))
        assertEquals(expected, LumixProtocol.parseRecDateTime("2026-10-22T12:40:20.000", zone))
        assertNull(LumixProtocol.parseRecDateTime("nonsense"))
        assertNull(LumixProtocol.parseRecDateTime(null))
    }

    @Test
    fun fromFileDispatchesByExtensionAndRejectsPlainFiles() {
        val jpeg = temp.newFile("plain.jpg").apply { writeBytes(byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 0xFF.toByte(), 0xD9.toByte())) }
        val text = temp.newFile("notes.txt").apply { writeBytes("not an image".toByteArray()) }
        assertNull(CaptureDateParser.fromFile(jpeg))
        assertNull(CaptureDateParser.fromFile(text))
        assertNull(CaptureDateParser.fromFile(temp.newFile("empty.jpg")))
    }

    @Test
    fun mp4Version1MvhdAndMissingOrZeroTimestamps() {
        val wall = LocalDateTime.of(2026, 7, 4, 9, 15, 0)
        val v1 = buildMp4V1(wall)
        val file = temp.newFile("v1.mov").apply { writeBytes(v1) }
        val expected = wall.atZone(ZoneOffset.UTC).toInstant().toEpochMilli()
        assertEquals(expected, CaptureDateParser.parseMp4(file, ZoneOffset.UTC))

        val zero = temp.newFile("zero.mp4").apply { writeBytes(buildMp4V1(wall, zeroTime = true)) }
        assertNull(CaptureDateParser.parseMp4(zero, ZoneOffset.UTC))

        val noMoov = temp.newFile("nomoov.mp4").apply { writeBytes(box("ftyp", "isom".toByteArray() + ByteArray(4))) }
        assertNull(CaptureDateParser.parseMp4(noMoov, ZoneOffset.UTC))
    }

    private fun buildMp4V1(wall: LocalDateTime, zeroTime: Boolean = false): ByteArray {
        val qtSeconds = if (zeroTime) 0L else wall.toEpochSecond(ZoneOffset.UTC) + 2_082_844_800L
        val mvhdPayload = ByteArrayOutputStream().apply {
            write(byteArrayOf(1, 0, 0, 0)) // version 1 + flags
            write(ByteBuffer.allocate(8).order(ByteOrder.BIG_ENDIAN).putLong(qtSeconds).array())
            write(ByteArray(96))
        }.toByteArray()
        val moov = box("moov", box("mvhd", mvhdPayload))
        val ftyp = box("ftyp", "qt  ".toByteArray() + ByteArray(4))
        return ftyp + moov
    }

    private fun buildTiff(date: String, rw2: Boolean = false): ByteArray {
        val dt = (date + "\u0000").toByteArray(StandardCharsets.US_ASCII) // 20 bytes
        val headerSize = 8
        val ifd0Size = 2 + 12 + 4 // one entry, next-IFD offset
        val exifIfdOffset = headerSize + ifd0Size
        val exifIfdSize = 2 + 12 + 4
        val dtOffset = exifIfdOffset + exifIfdSize
        val total = dtOffset + dt.size
        val buf = ByteBuffer.allocate(total).order(ByteOrder.LITTLE_ENDIAN)
        buf.put('I'.code.toByte()).put('I'.code.toByte())
        buf.putShort(if (rw2) 0x55 else 42)
        buf.putInt(headerSize)
        // IFD0: ExifIFDPointer -> exif IFD
        buf.putShort(1)
        buf.putShort(0x8769.toShort())
        buf.putShort(4)
        buf.putInt(1)
        buf.putInt(exifIfdOffset)
        buf.putInt(0)
        // Exif IFD: DateTimeOriginal -> ASCII at dtOffset
        buf.putShort(1)
        buf.putShort(0x9003.toShort())
        buf.putShort(2)
        buf.putInt(dt.size)
        buf.putInt(dtOffset)
        buf.putInt(0)
        buf.put(dt)
        return buf.array()
    }

    private fun buildJpegWithExif(date: String): ByteArray {
        val tiff = buildTiff(date)
        val app1Payload = "Exif\u0000\u0000".toByteArray(StandardCharsets.US_ASCII) + tiff
        val out = ByteArrayOutputStream()
        out.write(byteArrayOf(0xFF.toByte(), 0xD8.toByte()))
        out.write(0xFF)
        out.write(0xE1)
        out.write((app1Payload.size + 2) shr 8)
        out.write((app1Payload.size + 2) and 0xFF)
        out.write(app1Payload)
        out.write(0xFF)
        out.write(0xD9)
        return out.toByteArray()
    }

    private fun buildMp4(wall: LocalDateTime): ByteArray {
        val qtSeconds = wall.toEpochSecond(ZoneOffset.UTC) + 2_082_844_800L
        val mvhdPayload = ByteArrayOutputStream().apply {
            write(byteArrayOf(0, 0, 0, 0)) // version + flags
            write(ByteBuffer.allocate(4).order(ByteOrder.BIG_ENDIAN).putInt(qtSeconds.toInt()).array())
            write(ByteArray(80))
        }.toByteArray()
        val mvhd = box("mvhd", mvhdPayload)
        val moov = box("moov", mvhd)
        val ftyp = box("ftyp", "isom".toByteArray() + ByteArray(4))
        return ftyp + moov
    }

    private fun box(type: String, payload: ByteArray): ByteArray {
        val out = ByteArrayOutputStream()
        out.write(ByteBuffer.allocate(4).order(ByteOrder.BIG_ENDIAN).putInt(8 + payload.size).array())
        out.write(type.toByteArray(StandardCharsets.US_ASCII))
        out.write(payload)
        return out.toByteArray()
    }
}
