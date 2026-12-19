package net.cheeseverse.shutterlink.data.live

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.EOFException
import java.io.IOException

class LiveHttpCodecTest {

    @Test
    fun parsesRequestHeadWithLowercaseHeaders() {
        val raw = "PUT /MEDIA-027-i-1 HTTP/1.1\r\nHost: 192.168.54.2:49153\r\nTransfer-Encoding: chunked\r\nX-Custom: A:B\r\n\r\nBODY"
        val input = ByteArrayInputStream(raw.toByteArray())
        val head = LiveHttpCodec.readHead(input)!!
        assertEquals("PUT", head.method)
        assertEquals("/MEDIA-027-i-1", head.path)
        assertEquals("chunked", head.headers["transfer-encoding"])
        assertEquals("192.168.54.2:49153", head.headers["host"])
        assertEquals("A:B", head.headers["x-custom"])
        // The body is still untouched after the head.
        assertEquals("BODY", input.readBytes().decodeToString())
    }

    @Test
    fun decodesChunkedUploadWithExtensionsTrailersAndBinaryData() {
        val first = ByteArray(1000) { (it % 251).toByte() }
        val second = byteArrayOf(0, 13, 10, 0, 255.toByte(), 1, 2)
        val wire = ByteArrayOutputStream().apply {
            write("${first.size.toString(16)};ext=1\r\n".toByteArray())
            write(first)
            write("\r\n".toByteArray())
            write("${second.size.toString(16)}\r\n".toByteArray())
            write(second)
            write("\r\n".toByteArray())
            write("0\r\nX-Trailer: yes\r\n\r\n".toByteArray())
        }.toByteArray()
        val out = ByteArrayOutputStream()
        LiveHttpCodec.copyChunkedBody(ByteArrayInputStream(wire), out, 1_000_000)
        assertArrayEquals(first + second, out.toByteArray())
        // Everything including trailers was consumed.
        assertEquals(-1, ByteArrayInputStream(wire).let { it.skip(it.available().toLong()); it.read() })
    }

    @Test
    fun decodesChunkedUploadEvenWhenOneByteAtATime() {
        val payload = ByteArray(5000) { (it * 31 % 256).toByte() }
        val wire = ByteArrayOutputStream().apply {
            var offset = 0
            while (offset < payload.size) {
                val size = minOf(333, payload.size - offset)
                write("${size.toString(16)}\r\n".toByteArray())
                write(payload, offset, size)
                write("\r\n".toByteArray())
                offset += size
            }
            write("0\r\n\r\n".toByteArray())
        }.toByteArray()
        val slow = object : java.io.InputStream() {
            var index = 0
            override fun read(): Int = if (index < wire.size) wire[index++].toInt() and 0xFF else -1
        }
        val out = ByteArrayOutputStream()
        LiveHttpCodec.copyChunkedBody(slow, out, 1_000_000)
        assertArrayEquals(payload, out.toByteArray())
    }

    @Test
    fun rejectsTruncatedChunkAndOversizedUpload() {
        val truncated = "10\r\nshort".toByteArray()
        assertThrows(EOFException::class.java) {
            LiveHttpCodec.copyChunkedBody(ByteArrayInputStream(truncated), ByteArrayOutputStream(), 1_000_000)
        }

        val oversized = "10\r\n0123456789abcdef\r\n0\r\n\r\n".toByteArray()
        assertThrows(IOException::class.java) {
            LiveHttpCodec.copyChunkedBody(ByteArrayInputStream(oversized), ByteArrayOutputStream(), 8)
        }
    }

    @Test
    fun contentLengthBodyCopiesExactBytesAndRejectsShortRead() {
        val out = ByteArrayOutputStream()
        LiveHttpCodec.copyExactly(ByteArrayInputStream("hello".toByteArray()), out, 5, 100)
        assertEquals("hello", out.toString())
        assertThrows(EOFException::class.java) {
            LiveHttpCodec.copyExactly(ByteArrayInputStream("hi".toByteArray()), ByteArrayOutputStream(), 5, 100)
        }
        assertThrows(IOException::class.java) {
            LiveHttpCodec.copyExactly(ByteArrayInputStream("hello".toByteArray()), ByteArrayOutputStream(), 5, 4)
        }
    }

    @Test
    fun readHeadReturnsNullOnEmptyInputAndCapsHugeHeaders() {
        assertNull(LiveHttpCodec.readHead(ByteArrayInputStream(ByteArray(0))))
        val huge = "GET / HTTP/1.1\r\nX: " + "a".repeat(100_000) + "\r\n\r\n"
        assertNull(LiveHttpCodec.readHead(ByteArrayInputStream(huge.toByteArray())))
    }
}
