package net.cheeseverse.shutterlink.data.live

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDateTime

class LiveProtocolTest {

    @Test
    fun soapActionHandlesQuotedAndBareHeaders() {
        assertEquals(
            "X_GetDLNAUploadProfiles",
            LiveProtocol.soapActionName(mapOf("soapaction" to "\"urn:schemas-upnp-org:service:ContentDirectory:1#X_GetDLNAUploadProfiles\"")),
        )
        assertEquals(
            "CreateObject",
            LiveProtocol.soapActionName(mapOf("soapaction" to "urn:schemas-upnp-org:service:ContentDirectory:1#CreateObject")),
        )
        assertEquals("", LiveProtocol.soapActionName(emptyMap()))
    }

    @Test
    fun extractsCreateObjectTitleFromEscapedAndPlainDidl() {
        val escaped = "&lt;DIDL-Lite&gt;&lt;item&gt;&lt;dc:title&gt;P1000123.JPG&lt;/dc:title&gt;&lt;/item&gt;&lt;/DIDL-Lite&gt;"
        assertEquals("P1000123.JPG", LiveProtocol.extractCreateObjectTitle(escaped))
        assertEquals("P1000124.JPG", LiveProtocol.extractCreateObjectTitle("<DIDL-Lite><item><dc:title>P1000124.JPG</dc:title></item></DIDL-Lite>"))
        assertEquals("A & B.JPG", LiveProtocol.extractCreateObjectTitle("&lt;dc:title&gt;A &amp; B.JPG&lt;/dc:title&gt;"))
        assertNull(LiveProtocol.extractCreateObjectTitle("<DIDL-Lite/>"))
        assertNull(LiveProtocol.extractCreateObjectTitle("&lt;dc:title&gt;   &lt;/dc:title&gt;"))
    }

    @Test
    fun sanitizeFilenameProtectsPathsAndBlankNames() {
        assertEquals("P1000123.JPG", LiveProtocol.sanitizeFilename("P1000123.JPG"))
        assertEquals("_.._evil.JPG", LiveProtocol.sanitizeFilename("../evil.JPG"))
        assertEquals("_.hidden.JPG", LiveProtocol.sanitizeFilename(".hidden.JPG"))
        assertEquals("LIVE.JPG", LiveProtocol.sanitizeFilename("   "))
        assertEquals(100, LiveProtocol.sanitizeFilename("a".repeat(300)).length)
        assertEquals("LIVE_20261218_123456.JPG", LiveProtocol.defaultLiveName(LocalDateTime.of(2026, 12, 18, 12, 34, 56)))
    }

    @Test
    fun mediaPeerPolicyAllowsCameraAndLoopbackTestingOnly() {
        assertTrue(LiveProtocol.isAllowedMediaPeer("192.168.54.1", remoteIsSiteLocal = true, remoteIsLoopback = false, knownCameraIp = null))
        assertTrue(LiveProtocol.isAllowedMediaPeer("127.0.0.1", remoteIsSiteLocal = false, remoteIsLoopback = true, knownCameraIp = "127.0.0.1"))
        assertTrue(LiveProtocol.isAllowedMediaPeer("127.0.0.1", remoteIsSiteLocal = false, remoteIsLoopback = true, knownCameraIp = null))
        assertFalse(LiveProtocol.isAllowedMediaPeer("127.0.0.1", remoteIsSiteLocal = false, remoteIsLoopback = true, knownCameraIp = "192.168.54.1"))
        assertFalse(LiveProtocol.isAllowedMediaPeer("203.0.113.9", remoteIsSiteLocal = false, remoteIsLoopback = false, knownCameraIp = null))
    }

    @Test
    fun soapXmlBodiesAdvertiseTheExpectedDlnaReceiver() {
        val ddd = LiveProtocol.deviceDescriptionXml("uuid-123")
        assertTrue(ddd.contains("<UDN>uuid:uuid-123</UDN>"))
        assertTrue(ddd.contains("<friendlyName>Shutterlink</friendlyName>"))
        assertTrue(ddd.contains("<controlURL>/dms/control_0</controlURL>"))
        assertTrue(ddd.contains("MediaServer:1"))

        assertTrue(LiveProtocol.uploadProfilesXml().contains("<SupportedUploadProfiles>JPEG_LRG</SupportedUploadProfiles>"))
        val created = LiveProtocol.createObjectXml("192.168.54.2", 49153, "LIVE3000001.JPG")
        assertTrue(created.contains("CreateObjectResponse"))
        assertTrue(created.contains("http://192.168.54.2:49153/MEDIA-027-i-1"))
        assertTrue(created.contains("LIVE3000001.JPG"))
        assertTrue(LiveProtocol.emptySoapXml().contains("<s:Body/>"))
    }
}
