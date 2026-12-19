package net.cheeseverse.shutterlink.data.camera

import net.cheeseverse.shutterlink.data.model.MediaKind
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class TransferValidatorTest {
    @get:Rule
    val temp = TemporaryFolder()

    @Test
    fun jpegAcceptsSectorPaddingAfterEoiButRejectsTruncatedData() {
        val padded = temp.newFile("padded.jpg").apply {
            writeBytes(byteArrayOf(0xFF.toByte(), 0xD8.toByte()) + "image-data".toByteArray() + byteArrayOf(0xFF.toByte(), 0xD9.toByte()) + ByteArray(33) { 0xFF.toByte() })
        }
        val cameraTrailer = temp.newFile("trailer.jpg").apply {
            val trailer = ByteArray(413) { index -> (index * 37 + 11).toByte() }.also { it[0] = 0xFF.toByte() }
            writeBytes(byteArrayOf(0xFF.toByte(), 0xD8.toByte()) + "image-data".toByteArray() + byteArrayOf(0xFF.toByte(), 0xD9.toByte()) + trailer)
        }
        val clean = temp.newFile("clean.jpg").apply {
            writeBytes(byteArrayOf(0xFF.toByte(), 0xD8.toByte()) + "image-data".toByteArray() + byteArrayOf(0xFF.toByte(), 0xD9.toByte()))
        }
        val truncated = temp.newFile("trunc.jpg").apply {
            writeBytes(byteArrayOf(0xFF.toByte(), 0xD8.toByte()) + "image-data".toByteArray())
        }
        val eoiTooFarFromEnd = temp.newFile("far.jpg").apply {
            writeBytes(byteArrayOf(0xFF.toByte(), 0xD8.toByte()) + "image-data".toByteArray() + byteArrayOf(0xFF.toByte(), 0xD9.toByte()) + ByteArray(10_000) { 1 })
        }
        val notJpeg = temp.newFile("not.jpg").apply { writeBytes("hello world".toByteArray()) }
        assertTrue(TransferValidator.validate(padded, MediaKind.PHOTO))
        assertTrue(TransferValidator.validate(cameraTrailer, MediaKind.PHOTO))
        assertTrue(TransferValidator.validate(clean, MediaKind.PHOTO))
        assertFalse(TransferValidator.validate(truncated, MediaKind.PHOTO))
        assertFalse(TransferValidator.validate(eoiTooFarFromEnd, MediaKind.PHOTO))
        assertFalse(TransferValidator.validate(notJpeg, MediaKind.PHOTO))
    }

    @Test
    fun rawRequiresPanasonicOrTiffHeader() {
        val rw2 = temp.newFile("ok.rw2").apply { writeBytes(byteArrayOf('I'.code.toByte(), 'I'.code.toByte(), 'U'.code.toByte(), 0, 0x18, 0, 0, 0) + ByteArray(64)) }
        val tiff = temp.newFile("ok.raw").apply { writeBytes(byteArrayOf('I'.code.toByte(), 'I'.code.toByte(), 42, 0, 8, 0, 0, 0)) }
        val bad = temp.newFile("bad.rw2").apply { writeBytes("not raw bytes at all".toByteArray()) }
        assertTrue(TransferValidator.validate(rw2, MediaKind.RAW))
        assertTrue(TransferValidator.validate(tiff, MediaKind.RAW))
        assertFalse(TransferValidator.validate(bad, MediaKind.RAW))
    }

    @Test
    fun mp4RequiresIsoBmffFtypBox() {
        val mp4 = temp.newFile("ok.mp4").apply { writeBytes(byteArrayOf(0, 0, 0, 16) + "ftypisom".toByteArray() + ByteArray(8)) }
        val freeFirst = temp.newFile("free.mp4").apply { writeBytes(byteArrayOf(0, 0, 0, 12) + "free".toByteArray() + ByteArray(4)) }
        val bad = temp.newFile("bad.mp4").apply { writeBytes("not a video".toByteArray()) }
        assertTrue(TransferValidator.validate(mp4, MediaKind.VIDEO))
        assertTrue(TransferValidator.validate(freeFirst, MediaKind.VIDEO))
        assertFalse(TransferValidator.validate(bad, MediaKind.VIDEO))
    }

    @Test
    fun emptyMissingAndShortFilesFailValidation() {
        val empty = temp.newFile("empty")
        val missing = temp.newFile("missing").apply { delete() }
        val shortRaw = temp.newFile("short.rw2").apply { writeBytes(byteArrayOf('I'.code.toByte(), 'I'.code.toByte(), 'U'.code.toByte())) }
        assertFalse(TransferValidator.validate(empty, MediaKind.PHOTO))
        assertFalse(TransferValidator.validate(empty, MediaKind.RAW))
        assertFalse(TransferValidator.validate(empty, MediaKind.VIDEO))
        assertFalse(TransferValidator.validate(missing, MediaKind.PHOTO))
        assertFalse(TransferValidator.validate(shortRaw, MediaKind.RAW))
    }
}
