package net.cheeseverse.shutterlink.data.live

import java.io.ByteArrayOutputStream
import java.io.EOFException
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream

/**
 * HTTP request/chunk parsing for the camera -> phone live upload listener. Kept pure so
 * split chunks, trailers, truncated chunks and Content-Length bodies can be unit tested.
 */
object LiveHttpCodec {
    data class HttpHead(val method: String, val path: String, val headers: Map<String, String>)

    fun readHead(input: InputStream): HttpHead? {
        val headerBytes = readUntilDelimiter(input, "\r\n\r\n".toByteArray(Charsets.US_ASCII), 64 * 1024) ?: return null
        val text = String(headerBytes, Charsets.UTF_8)
        val lines = text.split("\r\n")
        if (lines.isEmpty() || lines[0].isBlank()) return null
        val requestLine = lines[0].split(" ")
        val method = requestLine.getOrNull(0).orEmpty()
        val path = requestLine.getOrNull(1).orEmpty()
        val headers = HashMap<String, String>()
        for (line in lines.drop(1)) {
            val idx = line.indexOf(':')
            if (idx <= 0) continue
            headers[line.substring(0, idx).trim().lowercase()] = line.substring(idx + 1).trim()
        }
        return HttpHead(method, path, headers)
    }

    fun readUntilDelimiter(input: InputStream, delimiter: ByteArray, maxBytes: Int): ByteArray? {
        val out = ByteArrayOutputStream()
        var matched = 0
        while (out.size() <= maxBytes) {
            val b = input.read()
            if (b < 0) return if (out.size() == 0) null else out.toByteArray()
            out.write(b)
            if (b.toByte() == delimiter[matched]) {
                matched++
                if (matched == delimiter.size) return out.toByteArray()
            } else {
                matched = if (b.toByte() == delimiter[0]) 1 else 0
            }
        }
        return null
    }

    fun readExactly(input: InputStream, length: Int): ByteArray {
        require(length >= 0)
        val out = ByteArray(length)
        var read = 0
        while (read < length) {
            val n = input.read(out, read, length - read)
            if (n < 0) throw EOFException("Unexpected end of request")
            read += n
        }
        return out
    }

    fun copyExactly(input: InputStream, output: OutputStream, count: Long, maxBytes: Long) {
        if (count < 0 || count > maxBytes) throw IOException("Upload is too large")
        var remaining = count
        val buffer = ByteArray(64 * 1024)
        while (remaining > 0) {
            val n = input.read(buffer, 0, minOf(buffer.size.toLong(), remaining).toInt())
            if (n < 0) throw EOFException("Upload ended before Content-Length")
            output.write(buffer, 0, n)
            remaining -= n
        }
    }

    fun copyChunkedBody(input: InputStream, output: OutputStream, maxBytes: Long) {
        val buffer = ByteArray(64 * 1024)
        var total = 0L
        while (true) {
            val sizeLine = readAsciiLine(input)
            val hex = sizeLine.substringBefore(';').trim()
            val size = hex.toLongOrNull(16) ?: throw IOException("Malformed upload chunk size")
            if (size == 0L) {
                while (true) {
                    val trailer = readAsciiLine(input)
                    if (trailer.isEmpty()) break
                }
                return
            }
            if (size < 0 || total + size > maxBytes) throw IOException("Upload is too large")
            var remaining = size
            while (remaining > 0) {
                val n = input.read(buffer, 0, minOf(buffer.size.toLong(), remaining).toInt())
                if (n < 0) throw EOFException("Upload ended inside a chunk")
                output.write(buffer, 0, n)
                remaining -= n
                total += n
            }
            val cr = input.read()
            val lf = input.read()
            if (cr != '\r'.code || lf != '\n'.code) throw IOException("Malformed chunk terminator")
        }
    }

    fun readAsciiLine(input: InputStream): String {
        val out = ByteArrayOutputStream()
        var previous = -1
        while (out.size() <= 8192) {
            val b = input.read()
            if (b < 0) throw EOFException("Upload ended while reading a line")
            if (previous == '\r'.code && b == '\n'.code) {
                val bytes = out.toByteArray()
                return String(bytes, 0, bytes.size - 1, Charsets.US_ASCII)
            }
            out.write(b)
            previous = b
        }
        throw IOException("Upload line is too long")
    }
}
