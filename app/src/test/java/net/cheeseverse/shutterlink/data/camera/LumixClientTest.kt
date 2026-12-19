package net.cheeseverse.shutterlink.data.camera

import kotlinx.coroutines.CancellationException
import net.cheeseverse.shutterlink.data.model.CameraEndpoint
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import okio.Buffer
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.IOException
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

class LumixClientTest {
    @get:Rule
    val temp = TemporaryFolder()

    private lateinit var server: MockWebServer
    private lateinit var client: LumixClient

    @Before
    fun setUp() {
        server = MockWebServer()
        server.start()
        client = LumixClient(
            endpoint = CameraEndpoint(host = "127.0.0.1", httpPort = server.port, upnpPort = server.port, filePort = server.port),
            appUuid = "4D454930-0100-1000-8001-TESTUUID000001",
        )
    }

    @After
    fun tearDown() {
        client.close()
        server.shutdown()
    }

    @Test
    fun accessAndStateUseCamCgiWithExpectedParameters() {
        server.enqueue(MockResponse().setBody("ok,GX7MK2-000001,remote,encrypted"))
        server.enqueue(MockResponse().setBody("<camrply><result>ok</result><state><cammode>play</cammode><sd_access>off</sd_access></state></camrply>"))

        val access = client.requestAccess()
        assertTrue(access.ok)
        assertEquals("GX7MK2-000001", access.fields[1])
        val first = server.takeRequest()
        assertEquals("GET", first.method)
        assertEquals("/cam.cgi", first.requestUrl?.encodedPath)
        assertEquals("accctrl", first.requestUrl?.queryParameter("mode"))
        assertEquals("req_acc", first.requestUrl?.queryParameter("type"))
        assertEquals("4D454930-0100-1000-8001-TESTUUID000001", first.requestUrl?.queryParameter("value"))
        assertEquals("Shutterlink", first.requestUrl?.queryParameter("value2"))

        val state = client.getState()
        assertTrue(state.ok)
        assertEquals("play", state.state["cammode"])
        val second = server.takeRequest()
        assertEquals("getstate", second.requestUrl?.queryParameter("mode"))
    }

    @Test
    fun browsePostsSoapEnvelopeAndParsesDidl() {
        server.enqueue(MockResponse().setBody(browseSoap(133)))
        val result = client.browse(start = 82, count = 50)
        assertEquals(133, result.totalMatches)
        assertEquals(1, result.items.size)
        assertEquals("DO1.JPG", LumixProtocol.fileNameFor(result.items[0]))
        val request = server.takeRequest()
        assertEquals("POST", request.method)
        assertEquals("/Server0/CDS_control", request.requestUrl?.encodedPath)
        assertEquals("\"urn:schemas-upnp-org:service:ContentDirectory:1#Browse\"", request.getHeader("SOAPACTION"))
        val body = request.body.readUtf8()
        assertTrue(body.contains("<StartingIndex>82</StartingIndex>"))
        assertTrue(body.contains("<RequestedCount>50</RequestedCount>"))
        assertTrue(body.indexOf("xmlns:u=") < body.indexOf("xmlns:pana="))
    }

    @Test
    fun discoversControlUrlFromDeviceDescription() {
        server.enqueue(
            MockResponse().setBody(
                """<?xml version="1.0"?><root xmlns="urn:schemas-upnp-org:device-1-0"><device><serviceList><service><serviceType>urn:schemas-upnp-org:service:ContentDirectory:1</serviceType><controlURL>/Lumix/Server0/CDS_control</controlURL></service></serviceList></device></root>"""
            )
        )
        client.discoverControlUrl("/020000000001/Server0/ddd")
        assertEquals("http://127.0.0.1:${server.port}/Lumix/Server0/CDS_control", client.controlUrl)
        assertEquals("/020000000001/Server0/ddd", server.takeRequest().requestUrl?.encodedPath)
        server.enqueue(MockResponse().setBody(browseSoap(1)))
        client.browse(0, 1)
        assertEquals("/Lumix/Server0/CDS_control", server.takeRequest().requestUrl?.encodedPath)
    }

    @Test
    fun downloadResumesPartialFileWithRange() {
        val body = ByteArray(200_000) { (it % 251).toByte() }
        val half = body.size / 2
        val part = temp.newFile("resume.part").apply { writeBytes(body.copyOfRange(0, half)) }
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                assertEquals("bytes=$half-", request.getHeader("Range"))
                val remaining = body.copyOfRange(half, body.size)
                return MockResponse()
                    .setResponseCode(206)
                    .setHeader("Content-Range", "bytes $half-${body.size - 1}/${body.size}")
                    .setHeader("Content-Length", remaining.size.toString())
                    .setHeader("X-FILE_SIZE", body.size.toString())
                    .setHeader("X-REC_DATE_TIME", "2026-10-22T12:40:20")
                    .setBody(Buffer().write(remaining))
            }
        }
        val progress = mutableListOf<Long>()
        val result = client.download(
            resourceUrl = "http://192.0.2.1:50001/DO1.JPG",
            partFile = part,
            expectedSize = body.size.toLong(),
            onProgress = { done, _ -> progress += done },
            attempts = 1,
        )
        assertEquals(body.size.toLong(), result.bytes)
        assertEquals(1, result.attempts)
        assertEquals("2026-10-22T12:40:20", result.recDateTime)
        assertArrayEquals(body, part.readBytes())
        assertTrue(progress.last() == body.size.toLong())
        server.takeRequest()
    }

    @Test
    fun downloadRestartsWhenCameraIgnoresRange() {
        val body = ByteArray(12_345) { (it % 200).toByte() }
        val part = temp.newFile("restart.part").apply { writeBytes(ByteArray(500) { 7 }) }
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                // Server ignores Range and sends the whole file.
                return MockResponse()
                    .setResponseCode(200)
                    .setHeader("Content-Length", body.size.toString())
                    .setHeader("X-FILE_SIZE", body.size.toString())
                    .setBody(Buffer().write(body))
            }
        }
        val result = client.download("http://192.0.2.1:50001/DO2.JPG", part, expectedSize = body.size.toLong(), attempts = 1)
        assertEquals(body.size.toLong(), result.bytes)
        assertArrayEquals(body, part.readBytes())
        val request = server.takeRequest()
        assertEquals("bytes=500-", request.getHeader("Range"))
    }

    @Test
    fun downloadRejectsMalformedContentRangeWithoutCorruptingPartialBytes() {
        val body = ByteArray(1000) { it.toByte() }
        val half = 400
        val original = body.copyOfRange(0, half)
        val part = temp.newFile("badrange.part").apply { writeBytes(original) }
        server.enqueue(
            MockResponse()
                .setResponseCode(206)
                .setHeader("Content-Range", "bytes 0-999/1000")
                .setBody(Buffer().write(body))
        )
        try {
            client.download("http://192.0.2.1:50001/DO3.JPG", part, expectedSize = 1000, attempts = 1)
            fail("Expected malformed Content-Range to fail")
        } catch (_: IOException) {
            // expected
        }
        assertArrayEquals(original, part.readBytes())
    }

    @Test
    fun downloadDoesNotFollowRedirects() {
        server.enqueue(MockResponse().setResponseCode(302).setHeader("Location", "http://192.0.2.1:50001/elsewhere.JPG"))
        val part = temp.newFile("redirect.part")
        try {
            client.download("http://192.0.2.1:50001/DO4.JPG", part, attempts = 1)
            fail("Expected redirect to be rejected")
        } catch (e: CameraHttpException) {
            assertEquals(302, e.code)
        }
        assertEquals(1, server.requestCount)
        assertFalse(part.exists() && part.length() > 0)
    }

    @Test
    fun downloadRetriesServerErrorThenSucceeds() {
        val body = ByteArray(4096) { (it % 100).toByte() }
        var calls = 0
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                calls++
                return if (calls == 1) {
                    MockResponse().setResponseCode(500)
                } else {
                    MockResponse().setResponseCode(200).setHeader("Content-Length", body.size.toString()).setBody(Buffer().write(body))
                }
            }
        }
        val part = temp.newFile("retry.part")
        val result = client.download("http://192.0.2.1:50001/DO5.JPG", part, expectedSize = body.size.toLong(), attempts = 3)
        assertEquals(2, result.attempts)
        assertEquals(2, calls)
        assertArrayEquals(body, part.readBytes())
    }

    @Test
    fun downloadRejectsSizeChange() {
        val body = ByteArray(100) { 1 }
        server.enqueue(MockResponse().setBody(Buffer().write(body)).setHeader("Content-Length", "100"))
        val part = temp.newFile("size.part")
        try {
            client.download("http://192.0.2.1:50001/DO6.JPG", part, expectedSize = 200, attempts = 1)
            fail("Expected size mismatch to fail")
        } catch (_: IOException) {
            // expected
        }
    }

    @Test
    fun browseRangeLoopsWhenCameraCapsEachResponse() {
        val requested = mutableListOf<Pair<Int, Int>>()
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val body = request.body.readUtf8()
                val start = Regex("<StartingIndex>(\\d+)</StartingIndex>").find(body)!!.groupValues[1].toInt()
                val count = Regex("<RequestedCount>(\\d+)</RequestedCount>").find(body)!!.groupValues[1].toInt()
                requested += start to count
                // Simulate the observed 15-item cap on a 25-item card.
                val returned = minOf(count, 15, 25 - start).coerceAtLeast(0)
                val indices = (start until start + returned).toList()
                return MockResponse().setBody(browseSoapRange(indices, total = 25))
            }
        }
        val result = client.browseRange(start = 0, count = 21)
        assertEquals(21, result.numberReturned)
        assertEquals(21, result.items.size)
        assertEquals(25, result.totalMatches)
        assertEquals(listOf(0 to 21, 15 to 6), requested)
        assertEquals((0 until 21).map { "P$it" }, result.items.map { it.title })
    }

    @Test
    fun browseRangeStopsWhenCameraRepeatsItems() {
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                return MockResponse().setBody(browseSoapRange(listOf(0), total = 25))
            }
        }
        val result = client.browseRange(start = 0, count = 10)
        assertEquals(1, result.items.size)
        assertEquals(1, result.numberReturned)
        assertEquals(2, server.requestCount)
    }

    @Test
    fun browseRangeStopsAtTotalMatches() {
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                return MockResponse().setBody(browseSoapRange(listOf(0, 1, 2, 3, 4), total = 5))
            }
        }
        val result = client.browseRange(start = 0, count = 21)
        assertEquals(5, result.items.size)
        assertEquals(1, server.requestCount)
    }

    @Test
    fun browseStopsWhenCancelled() {
        try {
            client.browse(0, 1, isCancelled = { true })
            fail("Expected cancelled browse to stop")
        } catch (_: CancellationException) {
            // expected
        }
        assertEquals(0, server.requestCount)
        try {
            client.browseRange(0, 5, isCancelled = { true })
            fail("Expected cancelled browse range to stop")
        } catch (_: CancellationException) {
            // expected
        }
        assertEquals(0, server.requestCount)
    }

    @Test
    fun downloadStopsWhenCancelledBeforeStarting() {
        val part = temp.newFile("cancelled.part")
        try {
            client.download(
                resourceUrl = "http://192.0.2.1:50001/DO7.JPG",
                partFile = part,
                attempts = 2,
                isCancelled = { true },
            )
            fail("Expected cancelled download to stop")
        } catch (_: CancellationException) {
            // expected
        }
        assertEquals(0, server.requestCount)
    }

    @Test
    fun cancelActiveRequestsAbortsInFlightDownload() {
        val body = ByteArray(200_000) { (it % 251).toByte() }
        val cancelled = AtomicBoolean(false)
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                return MockResponse()
                    .setHeader("Content-Length", body.size.toString())
                    .setBody(Buffer().write(body))
                    .throttleBody(1024, 50, TimeUnit.MILLISECONDS)
            }
        }
        val part = temp.newFile("cancel-active.part")
        val canceller = Thread {
            val deadline = System.currentTimeMillis() + 5000
            while (server.requestCount == 0 && System.currentTimeMillis() < deadline) {
                Thread.sleep(10)
            }
            cancelled.set(true)
            client.cancelActiveRequests()
        }
        canceller.start()
        try {
            client.download(
                resourceUrl = "http://192.0.2.1:50001/DO8.JPG",
                partFile = part,
                expectedSize = body.size.toLong(),
                attempts = 3,
                isCancelled = { cancelled.get() },
            )
            fail("Expected cancelled download to abort")
        } catch (_: CancellationException) {
            // expected
        } finally {
            canceller.join(1000)
        }
    }

    @Test
    fun retriesBusyCamCommandThenSucceeds() {
        server.enqueue(MockResponse().setBody("<camrply><result>err_busy</result></camrply>"))
        server.enqueue(MockResponse().setBody("<camrply><result>ok</result></camrply>"))
        val reply = client.playMode()
        assertTrue(reply.ok)
        assertEquals(2, server.requestCount)
        repeat(2) { assertEquals("playmode", server.takeRequest().requestUrl?.queryParameter("value")) }
    }

    @Test
    fun capturePressesReleasesAndConfirms() {
        repeat(3) { server.enqueue(MockResponse().setBody("<camrply><result>ok</result></camrply>")) }
        val result = client.capture()
        assertTrue(result.ok)
        val values = (0 until 3).map { server.takeRequest().requestUrl?.queryParameter("value") }
        assertEquals(listOf("recmode", "capture", "capture_cancel"), values)
    }

    private fun browseSoapRange(indices: List<Int>, total: Int): String {
        val items = indices.joinToString("") { index ->
            """<item id="${index + 1}" parentID="0"><dc:title>P$index</dc:title><res protocolInfo="http-get:*:image/jpeg:DLNA.ORG_PN=JPEG_TN;PANASONIC.COM_PN=CAM_TN">http://192.0.2.1:50001/DT${index + 1000001}.JPG</res><res protocolInfo="http-get:*:image/jpeg:DLNA.ORG_PN=JPEG_LRG;PANASONIC.COM_PN=CAM_ORG">http://192.0.2.1:50001/DO${index + 1000001}.JPG</res></item>"""
        }
        val didl = """<DIDL-Lite xmlns="urn:schemas-upnp-org:metadata-1-0/DIDL-Lite/" xmlns:dc="http://purl.org/dc/elements/1.1/">$items</DIDL-Lite>"""
        val escaped = didl.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;").replace("\"", "&quot;")
        return """<?xml version="1.0"?><s:Envelope xmlns:s="http://schemas.xmlsoap.org/soap/envelope/"><s:Body><u:BrowseResponse xmlns:u="urn:schemas-upnp-org:service:ContentDirectory:1"><Result>$escaped</Result><NumberReturned>${indices.size}</NumberReturned><TotalMatches>$total</TotalMatches></u:BrowseResponse></s:Body></s:Envelope>"""
    }

    private fun browseSoap(total: Int): String {
        val didl = """<DIDL-Lite xmlns="urn:schemas-upnp-org:metadata-1-0/DIDL-Lite/" xmlns:dc="http://purl.org/dc/elements/1.1/"><item id="1" parentID="0"><dc:title>P1</dc:title><res protocolInfo="http-get:*:image/jpeg:DLNA.ORG_PN=JPEG_TN;PANASONIC.COM_PN=CAM_TN">http://192.0.2.1:50001/DT1.JPG</res><res protocolInfo="http-get:*:image/jpeg:DLNA.ORG_PN=JPEG_LRG;PANASONIC.COM_PN=CAM_ORG">http://192.0.2.1:50001/DO1.JPG</res></item></DIDL-Lite>"""
        val escaped = didl.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;").replace("\"", "&quot;")
        return """<?xml version="1.0"?><s:Envelope xmlns:s="http://schemas.xmlsoap.org/soap/envelope/"><s:Body><u:BrowseResponse xmlns:u="urn:schemas-upnp-org:service:ContentDirectory:1"><Result>$escaped</Result><NumberReturned>1</NumberReturned><TotalMatches>$total</TotalMatches></u:BrowseResponse></s:Body></s:Envelope>"""
    }
}
