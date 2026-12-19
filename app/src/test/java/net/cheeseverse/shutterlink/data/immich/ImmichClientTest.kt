package net.cheeseverse.shutterlink.data.immich

import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.IOException

class ImmichClientTest {
    private lateinit var server: MockWebServer
    private lateinit var client: ImmichClient

    @Before
    fun setUp() {
        server = MockWebServer()
        server.start()
        client = ImmichClient()
    }

    @After
    fun tearDown() {
        server.shutdown()
    }

    @Test
    fun normalizeBaseUrlHandlesApiSuffixSchemeAndHttpPolicy() {
        assertEquals("https://photos.example.com", client.normalizeBaseUrl("https://photos.example.com/"))
        assertEquals("https://photos.example.com", client.normalizeBaseUrl("photos.example.com"))
        assertEquals("https://photos.example.com", client.normalizeBaseUrl("https://photos.example.com/api/"))
        assertEquals("https://example.com/immich", client.normalizeBaseUrl("https://example.com/immich/api"))
        assertEquals("http://192.168.1.20:2283", client.normalizeBaseUrl("http://192.168.1.20:2283/api"))
        assertEquals("http://192.168.1.20:2283", client.normalizeBaseUrl("192.168.1.20:2283"))
        assertEquals("http://immich.local:2283", client.normalizeBaseUrl("immich.local:2283"))
        assertEquals("https://photos.example.com", client.normalizeBaseUrl("photos.example.com"))
        assertThrows(ImmichValidationException::class.java) { client.normalizeBaseUrl("http://photos.example.com") }
        assertThrows(ImmichValidationException::class.java) { client.normalizeBaseUrl("ftp://photos.example.com") }
        assertThrows(ImmichValidationException::class.java) { client.normalizeBaseUrl("") }
    }

    @Test
    fun testConnectionPingsChecksVersionAndValidatesKey() {
        server.enqueue(MockResponse().setBody("""{"res":"pong"}"""))
        server.enqueue(MockResponse().setBody("""{"major":3,"minor":0,"patch":2}"""))
        server.enqueue(MockResponse().setBody("""{"email":"kaleb@example.com","name":"Kaleb"}"""))
        val base = "http://127.0.0.1:${server.port}/api"
        val info = client.testConnection(base, "secret-key")
        assertEquals("http://127.0.0.1:${server.port}", info.serverUrl)
        assertEquals("3.0.2", info.serverVersion)
        assertEquals("kaleb@example.com", info.email)
        assertEquals("Kaleb", info.name)

        val ping = server.takeRequest()
        assertEquals("/api/server/ping", ping.requestUrl?.encodedPath)
        assertEquals("GET", ping.method)
        val version = server.takeRequest()
        assertEquals("/api/server/version", version.requestUrl?.encodedPath)
        val me = server.takeRequest()
        assertEquals("/api/users/me", me.requestUrl?.encodedPath)
        assertEquals("secret-key", me.getHeader("x-api-key"))
    }

    @Test
    fun testConnectionTreatsRejectedKeyAsAuthError() {
        server.enqueue(MockResponse().setBody("""{"res":"pong"}"""))
        server.enqueue(MockResponse().setBody("""{"major":3,"minor":0,"patch":2}"""))
        server.enqueue(MockResponse().setResponseCode(401).setBody("""{"message":"Invalid API key"}"""))
        val error = assertThrows(ImmichAuthException::class.java) {
            client.testConnection("http://127.0.0.1:${server.port}", "bad-key")
        }
        assertTrue(error.message.orEmpty().contains("rejected"))
        repeat(3) { server.takeRequest() }
    }

    @Test
    fun uploadSendsV3MultipartFieldsChecksumAndAuth() {
        server.enqueue(MockResponse().setResponseCode(201).setBody("""{"id":"asset-123","status":"created"}"""))
        val bytes = "hello-jpeg-data".toByteArray()
        val result = client.upload(
            serverUrl = "http://127.0.0.1:${server.port}",
            apiKey = "secret-key",
            source = UploadSource("DO1000001.JPG", "image/jpeg", bytes.size.toLong()) { ByteArrayInputStream(bytes) },
            createdEpochMs = 1_700_000_000_000,
            modifiedEpochMs = 1_700_000_000_000,
            sha1Hex = "ABCDEF0123456789",
        )
        assertEquals("asset-123", result.assetId)
        assertFalse(result.duplicate)

        val request = server.takeRequest()
        assertEquals("POST", request.method)
        assertEquals("/api/assets", request.requestUrl?.encodedPath)
        assertEquals("secret-key", request.getHeader("x-api-key"))
        assertEquals("abcdef0123456789", request.getHeader("x-immich-checksum"))
        assertTrue(request.getHeader("content-type").orEmpty().startsWith("multipart/form-data"))
        val body = request.body.readUtf8()
        assertTrue(body.contains("""name="assetData"; filename="DO1000001.JPG""""))
        assertTrue(body.contains("hello-jpeg-data"))
        assertTrue(body.contains("name=\"filename\""))
        assertTrue(body.contains("DO1000001.JPG"))
        assertTrue(body.contains("name=\"fileCreatedAt\""))
        assertTrue(body.contains("2023-11-14T22:13:20Z"))
        assertTrue(body.contains("name=\"fileModifiedAt\""))
        assertFalse(body.contains("deviceAssetId"))
        assertFalse(body.contains("deviceId"))
    }

    @Test
    fun uploadTreatsDuplicateAsSuccessWithExistingId() {
        server.enqueue(MockResponse().setResponseCode(200).setBody("""{"id":"existing-1","status":"duplicate"}"""))
        val bytes = byteArrayOf(1, 2, 3)
        val result = client.upload(
            serverUrl = "http://127.0.0.1:${server.port}",
            apiKey = "k",
            source = UploadSource("clip.mp4", "video/mp4", bytes.size.toLong()) { ByteArrayInputStream(bytes) },
            createdEpochMs = 0,
            modifiedEpochMs = 0,
            durationMs = 1234,
            sha1Hex = "aa",
        )
        assertEquals("existing-1", result.assetId)
        assertTrue(result.duplicate)
        val body = server.takeRequest().body.readUtf8()
        assertTrue(body.contains("name=\"duration\""))
        assertTrue(body.contains("1234"))
    }

    @Test
    fun uploadClassifiesAuthPermanentAndTransientFailures() {
        val bytes = byteArrayOf(1)
        fun source() = UploadSource("a.jpg", "image/jpeg", 1) { ByteArrayInputStream(bytes) }

        server.enqueue(MockResponse().setResponseCode(401))
        assertThrows(ImmichAuthException::class.java) { client.upload("http://127.0.0.1:${server.port}", "k", source(), 0, 0, sha1Hex = "aa") }
        server.takeRequest()

        server.enqueue(MockResponse().setResponseCode(415).setBody("unsupported"))
        assertThrows(ImmichPermanentException::class.java) { client.upload("http://127.0.0.1:${server.port}", "k", source(), 0, 0, sha1Hex = "aa") }
        server.takeRequest()

        server.enqueue(MockResponse().setResponseCode(503))
        assertThrows(IOException::class.java) { client.upload("http://127.0.0.1:${server.port}", "k", source(), 0, 0, sha1Hex = "aa") }
        server.takeRequest()
    }

    @Test
    fun uploadAcceptsLegacyDuplicateFlagAndRejectsMissingId() {
        server.enqueue(MockResponse().setResponseCode(200).setBody("""{"id":"old-id","duplicate":true}"""))
        val bytes = byteArrayOf(1, 2)
        val duplicate = client.upload(
            "http://127.0.0.1:${server.port}", "k",
            UploadSource("a.jpg", "image/jpeg", 2) { ByteArrayInputStream(bytes) },
            0, 0, sha1Hex = "aa",
        )
        assertTrue(duplicate.duplicate)
        assertEquals("old-id", duplicate.assetId)

        server.enqueue(MockResponse().setResponseCode(201).setBody("""{"status":"created"}"""))
        assertThrows(IOException::class.java) {
            client.upload(
                "http://127.0.0.1:${server.port}", "k",
                UploadSource("a.jpg", "image/jpeg", 2) { ByteArrayInputStream(bytes) },
                0, 0, sha1Hex = "aa",
            )
        }
    }

    @Test
    fun uploadRetriesRateLimitAndServerErrors() {
        val bytes = byteArrayOf(1)
        fun source() = UploadSource("a.jpg", "image/jpeg", 1) { ByteArrayInputStream(bytes) }
        server.enqueue(MockResponse().setResponseCode(429))
        assertThrows(IOException::class.java) { client.upload("http://127.0.0.1:${server.port}", "k", source(), 0, 0, sha1Hex = "aa") }
        server.takeRequest()
        server.enqueue(MockResponse().setResponseCode(400).setBody("bad"))
        assertThrows(ImmichPermanentException::class.java) { client.upload("http://127.0.0.1:${server.port}", "k", source(), 0, 0, sha1Hex = "aa") }
        server.takeRequest()
    }

    @Test
    fun testConnectionRejectsInvalidUrlPiecesAndPingFailures() {
        assertThrows(ImmichValidationException::class.java) { client.normalizeBaseUrl("https://user:pass@photos.example.com") }
        assertThrows(ImmichValidationException::class.java) { client.normalizeBaseUrl("https://photos.example.com/?x=1") }
        assertThrows(ImmichValidationException::class.java) { client.normalizeBaseUrl("https://photos.example.com/#frag") }
        server.enqueue(MockResponse().setResponseCode(500))
        assertThrows(IOException::class.java) { client.testConnection("http://127.0.0.1:${server.port}", "k") }
        server.takeRequest()
        server.enqueue(MockResponse().setBody("""{"res":"pong"}"""))
        server.enqueue(MockResponse().setResponseCode(404))
        server.enqueue(MockResponse().setBody("""{"email":"a@b.c"}"""))
        val info = client.testConnection("http://127.0.0.1:${server.port}", "k")
        assertTrue(info.serverVersion == null)
        assertEquals("a@b.c", info.email)
        repeat(3) { server.takeRequest() }
    }

    @Test
    fun privateHostCheckIsConservative() {
        assertTrue(ImmichClient.isPrivateHttpHost("192.168.1.5"))
        assertTrue(ImmichClient.isPrivateHttpHost("10.0.0.7"))
        assertTrue(ImmichClient.isPrivateHttpHost("172.20.1.2"))
        assertTrue(ImmichClient.isPrivateHttpHost("127.0.0.1"))
        assertTrue(ImmichClient.isPrivateHttpHost("localhost"))
        assertTrue(ImmichClient.isPrivateHttpHost("immich.local"))
        assertTrue(ImmichClient.isPrivateHttpHost("alderaan.meteor-rockhopper.ts.net"))
        assertTrue(ImmichClient.isPrivateHttpHost("100.107.162.2"))
        assertFalse(ImmichClient.isPrivateHttpHost("8.8.8.8"))
        assertFalse(ImmichClient.isPrivateHttpHost("photos.example.com"))
        assertFalse(ImmichClient.isPrivateHttpHost("172.32.0.1"))
        assertFalse(ImmichClient.isPrivateHttpHost("100.63.255.255"))
        assertFalse(ImmichClient.isPrivateHttpHost("100.128.0.1"))
    }

    @Test
    fun normalizeBaseUrlAllowsHttpForTailnetAndExplainsTlsFailure() {
        assertEquals(
            "http://alderaan.meteor-rockhopper.ts.net:2283",
            client.normalizeBaseUrl("http://alderaan.meteor-rockhopper.ts.net:2283/api"),
        )
        assertEquals("http://100.107.162.2:2283", client.normalizeBaseUrl("100.107.162.2:2283"))
        val tls = client.describeNetworkError(IOException("Unable to parse TLS packet header"))
        assertTrue(tls.contains("change https:// to http://"))
        assertEquals("Could not reach Immich: timeout", client.describeNetworkError(IOException("timeout")))
        assertEquals("Could not reach Immich: network error", client.describeNetworkError(IOException()))
    }
}
