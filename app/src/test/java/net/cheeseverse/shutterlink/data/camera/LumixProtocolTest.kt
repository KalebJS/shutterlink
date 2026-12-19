package net.cheeseverse.shutterlink.data.camera

import net.cheeseverse.shutterlink.data.model.MediaKind
import net.cheeseverse.shutterlink.data.model.ResourceRole
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class LumixProtocolTest {

    private val sampleDidl = """
        <DIDL-Lite xmlns="urn:schemas-upnp-org:metadata-1-0/DIDL-Lite/"
          xmlns:dc="http://purl.org/dc/elements/1.1/"
          xmlns:upnp="urn:schemas-upnp-org:metadata-1-0/upnp/">
          <item id="619" parentID="0" restricted="0">
            <dc:title>135-0619</dc:title>
            <upnp:class name="imageItem">object.item.imageItem</upnp:class>
            <res protocolInfo="http-get:*:application/octet-stream;PANASONIC.COM_PN=CAM_RAW">http://192.0.2.1:50001/DO1350619.RW2</res>
            <res protocolInfo="http-get:*:image/jpeg:DLNA.ORG_PN=JPEG_TN;PANASONIC.COM_PN=CAM_TN">http://192.0.2.1:50001/DT1350619.JPG</res>
            <res protocolInfo="http-get:*:image/jpeg:DLNA.ORG_PN=JPEG_MED;PANASONIC.COM_PN=CAM_LRGTN">http://192.0.2.1:50001/DL1350619.JPG</res>
            <res protocolInfo="http-get:*:application/octet-stream;PANASONIC.COM_PN=CAM_RAW_JPG">http://192.0.2.1:50001/DO1350619.JPG</res>
          </item>
          <item id="617" parentID="0" restricted="0">
            <dc:title>135-0617</dc:title>
            <res protocolInfo="http-get:*:application/octet-stream;PANASONIC.COM_PN=CAM_RAW">http://192.0.2.1:50001/DO1350617.RAW</res>
            <res protocolInfo="http-get:*:image/jpeg:DLNA.ORG_PN=JPEG_TN;PANASONIC.COM_PN=CAM_TN">http://192.0.2.1:50001/DT1350617.JPG</res>
            <res protocolInfo="http-get:*:image/jpeg:DLNA.ORG_PN=JPEG_MED;PANASONIC.COM_PN=CAM_LRGTN">http://192.0.2.1:50001/DL1350617.JPG</res>
          </item>
          <item id="700" parentID="0" restricted="0">
            <dc:title>P1000700</dc:title>
            <res protocolInfo="http-get:*:image/jpeg:DLNA.ORG_PN=JPEG_TN;PANASONIC.COM_PN=CAM_TN">http://192.0.2.1:50001/DT1000700.JPG</res>
            <res protocolInfo="http-get:*:video/mp4:DLNA.ORG_PN=AVC_MP4_HP_HD_AAC;PANASONIC.COM_PN=CAM_AVC_MP4_HP_HD_AAC">http://192.0.2.1:50001/DO1000700.MP4</res>
          </item>
        </DIDL-Lite>
    """.trimIndent()

    @Test
    fun browseEnvelopeHasRequiredNamespaceOrderAndFromCpHint() {
        val xml = LumixProtocol.browseEnvelope(start = 82, count = 50)
        val u = xml.indexOf("xmlns:u=")
        val pana = xml.indexOf("xmlns:pana=")
        assertTrue("xmlns:u must come before xmlns:pana", u in 0 until pana)
        assertTrue(xml.contains("<pana:X_FromCP>${LumixProtocol.X_FROM_CP}</pana:X_FromCP>"))
        assertTrue(xml.contains("<StartingIndex>82</StartingIndex>"))
        assertTrue(xml.contains("<RequestedCount>50</RequestedCount>"))
        assertTrue(xml.contains("<ObjectID>0</ObjectID>"))
    }

    @Test
    fun didlResourcesAreSelectedByPanasonicRoleNotFilenameGuessing() {
        val items = LumixProtocol.parseDidl(sampleDidl)
        assertEquals(3, items.size)

        val rawPlusJpeg = items[0]
        assertEquals("135-0619", rawPlusJpeg.title)
        assertEquals(ResourceRole.JPEG, rawPlusJpeg.primaryOriginal?.role)
        assertEquals("DO1350619.JPG", LumixProtocol.fileNameFor(rawPlusJpeg))
        assertEquals(MediaKind.PHOTO, rawPlusJpeg.kind)
        assertEquals(2, rawPlusJpeg.originals.size)
        assertEquals(ResourceRole.JPEG, rawPlusJpeg.originals[0].role)
        assertEquals(ResourceRole.RAW, rawPlusJpeg.originals[1].role)
        assertEquals("http://192.0.2.1:50001/DT1350619.JPG", rawPlusJpeg.thumbUrl)
        assertEquals("http://192.0.2.1:50001/DL1350619.JPG", rawPlusJpeg.previewUrl)

        val rawOnly = items[1]
        assertEquals(MediaKind.RAW, rawOnly.kind)
        assertEquals(ResourceRole.RAW, rawOnly.primaryOriginal?.role)
        assertEquals("DO1350617.RAW", LumixProtocol.fileNameFor(rawOnly))
        assertEquals("image/x-panasonic-rw2", LumixProtocol.mimeFor(rawOnly.primaryOriginal!!, rawOnly.kind))

        val video = items[2]
        assertEquals(MediaKind.VIDEO, video.kind)
        assertEquals(ResourceRole.VIDEO, video.primaryOriginal?.role)
        assertEquals("DO1000700.MP4", LumixProtocol.fileNameFor(video))
        assertEquals("video/mp4", LumixProtocol.mimeFor(video.primaryOriginal!!, video.kind))
        assertEquals("DT1000700.JPG", LumixProtocol.fileNameFromUrl(video.thumbUrl!!))
    }

    @Test
    fun parseBrowseResponseReadsEscapedDidlAndCounts() {
        val didl = """<DIDL-Lite xmlns="urn:schemas-upnp-org:metadata-1-0/DIDL-Lite/" xmlns:dc="http://purl.org/dc/elements/1.1/"><item id="1" parentID="0"><dc:title>P1</dc:title><res protocolInfo="http-get:*:image/jpeg:DLNA.ORG_PN=JPEG_TN;PANASONIC.COM_PN=CAM_TN">http://192.0.2.1:50001/DT1.JPG</res><res protocolInfo="http-get:*:image/jpeg:DLNA.ORG_PN=JPEG_LRG;PANASONIC.COM_PN=CAM_ORG">http://192.0.2.1:50001/DO1.JPG</res></item></DIDL-Lite>"""
        val escaped = didl.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;").replace("\"", "&quot;")
        val soap = """<?xml version="1.0"?><s:Envelope xmlns:s="http://schemas.xmlsoap.org/soap/envelope/"><s:Body><u:BrowseResponse xmlns:u="urn:schemas-upnp-org:service:ContentDirectory:1"><Result>$escaped</Result><NumberReturned>1</NumberReturned><TotalMatches>133</TotalMatches><UpdateID>1</UpdateID></u:BrowseResponse></s:Body></s:Envelope>"""
        val result = LumixProtocol.parseBrowseResponse(soap)
        assertEquals(133, result.totalMatches)
        assertEquals(1, result.numberReturned)
        assertEquals(1, result.items.size)
        assertEquals("DO1.JPG", LumixProtocol.fileNameFor(result.items[0]))
    }

    @Test
    fun parsesCsvAndXmlCamReplies() {
        val csv = LumixProtocol.parseReply("ok,GX7MK2-000001,remote,encrypted\r\n")
        assertTrue(csv.ok)
        assertEquals("ok", csv.result)
        assertEquals("GX7MK2-000001", csv.fields[1])
        assertFalse(csv.needsCameraPrompt)

        val waiting = LumixProtocol.parseReply("ok_under_research,GX80-137EDA,remote,open")
        assertTrue(waiting.ok)
        assertTrue(waiting.needsCameraPrompt)

        val xml = LumixProtocol.parseReply("<camrply><result>ok</result><state><cammode>play</cammode><sd_access>off</sd_access><batt>2/3</batt></state></camrply>")
        assertTrue(xml.ok)
        assertEquals("play", xml.state["cammode"])
        assertEquals("off", xml.state["sd_access"])

        val rejected = LumixProtocol.parseReply("<camrply><result>err_already_connected</result></camrply>")
        assertFalse(rejected.ok)
        assertEquals("err_already_connected", rejected.result)
        assertEquals("no_reply", LumixProtocol.parseReply(null).result)
    }

    @Test
    fun deviceDescriptionResolvesControlUrl() {
        val ddd = """<?xml version="1.0"?><root xmlns="urn:schemas-upnp-org:device-1-0"><device><serviceList><service><serviceType>urn:schemas-upnp-org:service:ContentDirectory:1</serviceType><controlURL>/Lumix/Server0/CDS_control</controlURL></service></serviceList></device></root>"""
        assertEquals(
            "http://192.168.54.1:60606/Lumix/Server0/CDS_control",
            LumixProtocol.parseDeviceDescription(ddd, "http://192.168.54.1:60606"),
        )
        assertNull(LumixProtocol.parseDeviceDescription("<not-xml", "http://x"))
    }

    @Test
    fun pageWindowsNeverGoNegativeAndCoverEveryItemExactlyOnce() {
        assertNull(LumixProtocol.pageWindow(0, 0))
        assertEquals(0, LumixProtocol.totalPages(0))

        val one = LumixProtocol.pageWindow(1, 0)!!
        assertEquals(0, one.start)
        assertEquals(1, one.endExclusive)
        assertEquals(1, LumixProtocol.totalPages(1))
        assertNull(LumixProtocol.pageWindow(1, 1))

        val twenty = LumixProtocol.pageWindow(20, 0)!!
        assertEquals(0, twenty.start)
        assertEquals(20, twenty.endExclusive)
        assertEquals(1, LumixProtocol.totalPages(20))

        val twentyOne = LumixProtocol.pageWindow(21, 0)!!
        assertEquals(0, twentyOne.start)
        assertEquals(21, twentyOne.endExclusive)
        assertEquals(1, LumixProtocol.totalPages(21))

        val first22 = LumixProtocol.pageWindow(22, 0)!!
        assertEquals(1, first22.start)
        assertEquals(22, first22.endExclusive)
        val second22 = LumixProtocol.pageWindow(22, 1)!!
        assertEquals(0, second22.start)
        assertEquals(1, second22.endExclusive)
        assertEquals(2, LumixProtocol.totalPages(22))
        assertNull(LumixProtocol.pageWindow(22, 2))

        val total = 100
        assertEquals(5, LumixProtocol.totalPages(total))
        val seen = mutableListOf<Int>()
        for (index in 0 until LumixProtocol.totalPages(total)) {
            val w = LumixProtocol.pageWindow(total, index)!!
            for (i in w.start until w.endExclusive) seen += i
        }
        assertEquals((0 until total).toList(), seen.sorted())
        assertEquals("${LumixProtocol.pageWindow(100, 0)!!.let { "${it.start}-${it.endExclusive}" }}", "79-100")
        assertEquals("${LumixProtocol.pageWindow(100, 4)!!.let { "${it.start}-${it.endExclusive}" }}", "0-16")
    }

    @Test
    fun importPageSizeCovers132ItemsInThreeWindows() {
        val pages = LumixProtocol.totalPages(132, LumixProtocol.IMPORT_PAGE_SIZE)
        assertEquals(3, pages)
        assertEquals(82, LumixProtocol.pageWindow(132, 0, 50)!!.start)
        assertEquals(132, LumixProtocol.pageWindow(132, 0, 50)!!.endExclusive)
        assertEquals(32, LumixProtocol.pageWindow(132, 1, 50)!!.start)
        assertEquals(32, LumixProtocol.pageWindow(132, 2, 50)!!.endExclusive)
        assertEquals(0, LumixProtocol.pageWindow(132, 2, 50)!!.start)
        assertNull(LumixProtocol.pageWindow(132, 3, 50))
    }

    @Test
    fun didlParsingToleratesMissingNamespacesAndFallsBackByExtension() {
        val didl = """
            <DIDL-Lite>
              <item id="1"><title>RAW-ONLY</title>
                <res protocolInfo="http-get:*:application/octet-stream;PANASONIC.COM_PN=CAM_TN">http://192.0.2.1:50001/DT1.JPG</res>
                <res protocolInfo="http-get:*:application/octet-stream;PANASONIC.COM_PN=CAM_RAW">http://192.0.2.1:50001/DO1.RW2</res>
              </item>
              <item id="2"><title>CLIP</title>
                <res protocolInfo="http-get:*:application/octet-stream">http://192.0.2.1:50001/DO2.MP4</res>
              </item>
            </DIDL-Lite>
        """.trimIndent()
        val items = LumixProtocol.parseDidl(didl)
        assertEquals(2, items.size)
        assertEquals(ResourceRole.RAW, items[0].primaryOriginal?.role)
        assertEquals(MediaKind.RAW, items[0].kind)
        assertEquals(ResourceRole.VIDEO, items[1].primaryOriginal?.role)
        assertEquals(MediaKind.VIDEO, items[1].kind)
        assertEquals("video/mp4", LumixProtocol.mimeFor(items[1].primaryOriginal!!, MediaKind.VIDEO))
        assertTrue(LumixProtocol.parseDidl("").isEmpty())
        assertTrue(LumixProtocol.roleFor("image/jpeg", "CAM_UNKNOWN", "http://x/DT.JPG") == ResourceRole.JPEG)
        assertTrue(LumixProtocol.roleFor("application/octet-stream", "", "http://x/DO.RAW") == ResourceRole.RAW)
        assertTrue(LumixProtocol.roleFor("application/octet-stream", "", "http://x/other.bin") == ResourceRole.OTHER)
    }

    @Test
    fun invalidXmlIsRejectedExplicitly() {
        var threw = false
        try {
            LumixProtocol.parseDidl("<DIDL-Lite><item>")
        } catch (_: ProtocolException) {
            threw = true
        }
        assertTrue(threw)
        threw = false
        try {
            LumixProtocol.parseBrowseResponse("<not-a-browse-response")
        } catch (_: ProtocolException) {
            threw = true
        }
        assertTrue(threw)
    }

    @Test
    fun manualHostNormalizationAcceptsCommonPasteForms() {
        assertEquals("192.168.54.1", LumixProtocol.normalizeManualHost(" 192.168.54.1 "))
        assertEquals("192.168.54.1", LumixProtocol.normalizeManualHost("http://192.168.54.1:80/cam.cgi?x=1"))
        assertEquals("192.168.1.44", LumixProtocol.normalizeManualHost("192.168.1.44:8080"))
        assertEquals("fe80::1", LumixProtocol.normalizeManualHost("[fe80::1]"))
        assertNull(LumixProtocol.normalizeManualHost("   "))
    }
}
