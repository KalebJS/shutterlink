package net.cheeseverse.shutterlink.data.immich

import net.cheeseverse.shutterlink.data.model.ImmichConnectionInfo
import net.cheeseverse.shutterlink.data.model.ImmichUploadResult
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.MediaType.Companion.toMediaTypeOrNull
import okhttp3.MultipartBody
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody
import okhttp3.RequestBody.Companion.toRequestBody
import okio.BufferedSink
import okio.source
import org.json.JSONObject
import java.io.IOException
import java.io.InputStream
import java.time.Instant
import java.util.Locale
import java.util.concurrent.TimeUnit

class ImmichValidationException(message: String) : Exception(message)
class ImmichAuthException(message: String) : IOException(message)
class ImmichPermanentException(message: String) : IOException(message)

data class UploadSource(
    val filename: String,
    val mimeType: String,
    val length: Long,
    val open: () -> InputStream,
)

class ImmichClient(
    private val http: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(10, TimeUnit.SECONDS)
        .readTimeout(60, TimeUnit.SECONDS)
        .writeTimeout(60, TimeUnit.SECONDS)
        .build(),
) {
    /** Normalizes user input to the server origin (optionally with a reverse-proxy path), without /api. */
    fun normalizeBaseUrl(input: String): String {
        var text = input.trim()
        if (text.isEmpty()) throw ImmichValidationException("Enter your Immich server URL.")
        if (!text.contains("://")) {
            // LAN users often type just "192.168.1.20:2283"; pick HTTP for private hosts
            // and HTTPS for everything public.
            val authority = text.substringBefore('/').substringBefore('?').substringBefore('#')
            val host = if (authority.startsWith("[")) {
                authority.substringAfter('[').substringBefore(']')
            } else {
                authority.substringBefore(':')
            }
            text = (if (isPrivateHttpHost(host)) "http://" else "https://") + text
        }
        val url = text.toHttpUrlOrNull() ?: throw ImmichValidationException("That does not look like a valid server URL.")
        if (url.username.isNotEmpty() || url.password.isNotEmpty()) throw ImmichValidationException("Do not put a username or password in the server URL.")
        if (url.query != null || url.fragment != null) throw ImmichValidationException("The server URL must not contain a query string or fragment.")
        val scheme = url.scheme.lowercase(Locale.US)
        if (scheme != "http" && scheme != "https") throw ImmichValidationException("Only http:// and https:// are supported.")
        if (scheme == "http" && !isPrivateHttpHost(url.host)) {
            throw ImmichValidationException("Use HTTPS for a public Immich server. HTTP is only allowed for a private LAN/localhost address.")
        }
        var path = url.encodedPath.trimEnd('/')
        if (path.equals("/api", ignoreCase = true)) path = ""
        if (path.endsWith("/api", ignoreCase = true)) path = path.removeSuffix("/api").removeSuffix("/API")
        val normalized = url.newBuilder()
            .encodedPath(if (path.isBlank()) "/" else path)
            .query(null)
            .fragment(null)
            .build()
            .toString()
            .trimEnd('/')
        return normalized
    }

    fun testConnection(serverUrl: String, apiKey: String): ImmichConnectionInfo {
        val base = normalizeBaseUrl(serverUrl)
        if (apiKey.isBlank()) throw ImmichValidationException("Enter an Immich API key.")
        val api = "$base/api"
        val ping = execute("GET", "$api/server/ping", null, null)
        if (ping.code !in 200..299) throw IOException("Immich ping failed (HTTP ${ping.code}). Check the server URL.")
        val version = runCatching {
            val response = execute("GET", "$api/server/version", null, null)
            if (response.code in 200..299) {
                val json = JSONObject(response.body)
                listOf("major", "minor", "patch").mapNotNull { json.optInt(it).takeIf { n -> json.has(it) }?.toString() }.joinToString(".").ifBlank { null }
            } else null
        }.getOrNull()
        val me = execute("GET", "$api/users/me", apiKey, null)
        if (me.code == 401 || me.code == 403) {
            throw ImmichAuthException("Immich rejected the API key. Check the key and its user.read + asset.upload permissions.")
        }
        if (me.code !in 200..299) throw IOException("Could not read the Immich user (HTTP ${me.code}).")
        val json = JSONObject(me.body)
        return ImmichConnectionInfo(
            serverUrl = base,
            serverVersion = version,
            email = json.optString("email").takeIf { it.isNotBlank() },
            name = json.optString("name").takeIf { it.isNotBlank() },
        )
    }

    fun upload(
        serverUrl: String,
        apiKey: String,
        source: UploadSource,
        createdEpochMs: Long,
        modifiedEpochMs: Long,
        durationMs: Long? = null,
        sha1Hex: String,
    ): ImmichUploadResult {
        val base = normalizeBaseUrl(serverUrl)
        val api = "$base/api"
        val body = MultipartBody.Builder()
            .setType(MultipartBody.FORM)
            .addFormDataPart("assetData", source.filename, StreamRequestBody(source))
            .addFormDataPart("filename", source.filename)
            .addFormDataPart("fileCreatedAt", isoUtc(createdEpochMs))
            .addFormDataPart("fileModifiedAt", isoUtc(modifiedEpochMs))
            .apply { if (durationMs != null && durationMs > 0) addFormDataPart("duration", durationMs.toString()) }
            .build()
        val request = Request.Builder()
            .url("$api/assets")
            .header("x-api-key", apiKey)
            .header("x-immich-checksum", sha1Hex.lowercase(Locale.US))
            .post(body)
            .build()
        val response = try {
            http.newCall(request).execute()
        } catch (e: IOException) {
            throw IOException(describeNetworkError(e), e)
        }
        response.use {
            val text = it.body?.string().orEmpty()
            return when (it.code) {
                200, 201 -> {
                    val json = JSONObject(text)
                    val id = json.optString("id")
                    val status = json.optString("status")
                    val duplicate = status == "duplicate" || json.optBoolean("duplicate", false)
                    if (id.isBlank()) throw IOException("Immich returned an unexpected upload response.")
                    ImmichUploadResult(assetId = id, duplicate = duplicate)
                }
                401, 403 -> throw ImmichAuthException("Immich rejected the API key (HTTP ${it.code}).")
                408, 429 -> throw IOException("Immich is busy (HTTP ${it.code}); will retry.")
                in 400..499 -> throw ImmichPermanentException("Immich rejected ${source.filename} (HTTP ${it.code}): ${text.take(200)}")
                else -> throw IOException("Immich server error (HTTP ${it.code}); will retry.")
            }
        }
    }

    private data class RawResponse(val code: Int, val body: String)

    private fun execute(method: String, url: String, apiKey: String?, body: String?): RawResponse {
        val builder = Request.Builder().url(url)
        if (apiKey != null) builder.header("x-api-key", apiKey)
        when (method) {
            "GET" -> builder.get()
            else -> builder.method(method, body?.toRequestBody("application/json".toMediaTypeOrNull()) ?: ByteArray(0).toRequestBody())
        }
        val response = try {
            http.newCall(builder.build()).execute()
        } catch (e: IOException) {
            throw IOException(describeNetworkError(e), e)
        }
        response.use { return RawResponse(it.code, it.body?.string().orEmpty()) }
    }

    internal fun describeNetworkError(e: IOException): String {
        val detail = e.message ?: "network error"
        val lower = detail.lowercase(Locale.US)
        val hint = if ("tls packet header" in lower || "wrong_version_number" in lower) {
            " If this Immich server uses plain HTTP (the default on port 2283), change https:// to http://."
        } else {
            ""
        }
        return "Could not reach Immich: $detail$hint"
    }

    private class StreamRequestBody(private val source: UploadSource) : RequestBody() {
        override fun contentType() = source.mimeType.toMediaTypeOrNull()
        override fun contentLength(): Long = source.length
        override fun writeTo(sink: BufferedSink) {
            source.open().use { input -> sink.writeAll(input.source()) }
        }
    }

    companion object {
        fun isoUtc(epochMs: Long): String = Instant.ofEpochMilli(epochMs).toString()

        fun isPrivateHttpHost(rawHost: String): Boolean {
            val host = rawHost.lowercase(Locale.US).trim('[', ']')
            if (host == "localhost" || host.endsWith(".local") || host.endsWith(".ts.net") || host == "::1") return true
            if (host.contains(':')) {
                return host.startsWith("fc") || host.startsWith("fd") || host.startsWith("fe8") ||
                    host.startsWith("fe9") || host.startsWith("fea") || host.startsWith("feb")
            }
            val parts = host.split('.').mapNotNull { it.toIntOrNull() }
            if (parts.size != 4 || parts.any { it !in 0..255 }) return false
            val (a, b) = parts
            // 100.64.0.0/10 is used by Tailscale; traffic there is encrypted by the tunnel.
            return a == 10 || a == 127 || (a == 100 && b in 64..127) ||
                (a == 172 && b in 16..31) || (a == 192 && b == 168) || (a == 169 && b == 254)
        }
    }
}
