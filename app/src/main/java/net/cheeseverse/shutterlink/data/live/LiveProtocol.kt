package net.cheeseverse.shutterlink.data.live

import java.time.LocalDateTime
import java.time.format.DateTimeFormatter

/**
 * Pure SOAP/XML/name helpers for the phone-side DLNA upload receiver. Keeping these out of
 * the socket server makes the live-transfer wire format unit-testable without Android.
 */
object LiveProtocol {
    const val PORT_SSDP = 1900
    const val PORT_CONTROL = 49152
    const val PORT_MEDIA = 49153

    fun soapActionName(headers: Map<String, String>): String =
        headers["soapaction"].orEmpty().trim().trim('"').substringAfterLast('#')

    fun extractCreateObjectTitle(body: String): String? {
        val escapedTitle = Regex("&lt;dc:title&gt;(.*?)&lt;/dc:title&gt;").find(body)?.groupValues?.get(1)
        val plainTitle = Regex("<dc:title>(.*?)</dc:title>").find(body)?.groupValues?.get(1)
        val raw = unescapeXml(escapedTitle ?: plainTitle)?.trim()
        return raw?.takeIf { it.isNotBlank() }
    }

    fun unescapeXml(value: String?): String = value.orEmpty()
        .replace("&lt;", "<")
        .replace("&gt;", ">")
        .replace("&quot;", "\"")
        .replace("&apos;", "'")
        .replace("&amp;", "&")

    fun sanitizeFilename(value: String): String {
        val cleaned = value.trim().replace(Regex("[^A-Za-z0-9._-]"), "_").take(100).ifBlank { "LIVE.JPG" }
        return if (cleaned.startsWith(".")) "_$cleaned" else cleaned
    }

    fun defaultLiveName(now: LocalDateTime = LocalDateTime.now()): String =
        "LIVE_${now.format(DateTimeFormatter.ofPattern("yyyyMMdd_HHmmss"))}.JPG"

    fun isAllowedMediaPeer(
        remoteIp: String?,
        remoteIsSiteLocal: Boolean,
        remoteIsLoopback: Boolean,
        knownCameraIp: String?,
    ): Boolean {
        if (remoteIsSiteLocal) return true
        if (knownCameraIp != null && remoteIp == knownCameraIp) return true
        return knownCameraIp == null && remoteIsLoopback
    }

    fun deviceDescriptionXml(uuid: String): String = "<?xml version=\"1.0\"?>\r\n" +
        "  <root xmlns=\"urn:schemas-upnp-org:device-1-0\" xmlns:vli=\"urn:schemas-panasonic-com:vli\">\r\n" +
        "  <specVersion><major>1</major><minor>0</minor></specVersion>\r\n" +
        "  <device>\r\n" +
        "    <deviceType>urn:schemas-upnp-org:device:MediaServer:1</deviceType>\r\n" +
        "    <friendlyName>Shutterlink</friendlyName>\r\n" +
        "    <manufacturer>Panasonic</manufacturer>\r\n" +
        "    <modelName>LUMIX_UP_SERVER_SMP</modelName>\r\n" +
        "    <modelNumber>1.00</modelNumber>\r\n" +
        "    <UDN>uuid:$uuid</UDN>\r\n" +
        "    <dlna:X_DLNADOC xmlns:dlna=\"urn:schemas-dlna-org:device-1-0\">DMS-1.50</dlna:X_DLNADOC>\r\n" +
        "    <dlna:X_DLNACAP xmlns:dlna=\"urn:schemas-dlna-org:device-1-0\">image-upload</dlna:X_DLNACAP>\r\n" +
        "    <serviceList>\r\n" +
        "      <service>\r\n" +
        "        <serviceType>urn:schemas-upnp-org:service:ContentDirectory:1</serviceType>\r\n" +
        "        <serviceId>urn:upnp-org:serviceId:ContentDirectory</serviceId>\r\n" +
        "        <SCPDURL>/dms/sdd_0.xml</SCPDURL>\r\n" +
        "        <controlURL>/dms/control_0</controlURL>\r\n" +
        "        <eventSubURL>/dms/event_0</eventSubURL>\r\n" +
        "      </service>\r\n" +
        "    </serviceList>\r\n" +
        "  </device>\r\n" +
        "</root>"

    fun uploadProfilesXml(): String = "<?xml version=\"1.0\" encoding=\"utf-8\"?>\r\n" +
        "<s:Envelope xmlns:s=\"http://schemas.xmlsoap.org/soap/envelope/\" s:encodingStyle=\"http://schemas.xmlsoap.org/soap/encoding/\">\r\n" +
        " <s:Body>\r\n" +
        "  <u:X_GetDLNAUploadProfilesResponse xmlns:u=\"urn:schemas-upnp-org:service:ContentDirectory:1\">\r\n" +
        "   <SupportedUploadProfiles>JPEG_LRG</SupportedUploadProfiles>\r\n" +
        "  </u:X_GetDLNAUploadProfilesResponse>\r\n" +
        " </s:Body>\r\n" +
        "</s:Envelope>"

    fun createObjectXml(deviceIp: String, mediaPort: Int, imageName: String): String = "<?xml version=\"1.0\" encoding=\"utf-8\"?>\r\n" +
        "<s:Envelope xmlns:s=\"http://schemas.xmlsoap.org/soap/envelope/\" s:encodingStyle=\"http://schemas.xmlsoap.org/soap/encoding/\">\r\n" +
        " <s:Body>\r\n" +
        "  <u:CreateObjectResponse xmlns:u=\"urn:schemas-upnp-org:service:ContentDirectory:1\">\r\n" +
        "   <ObjectID>1-media-i</ObjectID>\r\n" +
        "   <Result>&lt;DIDL-Lite xmlns:dc=&quot;http://purl.org/dc/elements/1.1/&quot; xmlns:upnp=&quot;urn:schemas-upnp-org:metadata-1-0/upnp/&quot; xmlns=&quot;urn:schemas-upnporg:metadata-1-0/DIDL-Lite&quot;&gt;&lt;item id=&quot;1-media-i&quot; parentID=&quot;i&quot; restricted=&quot;0&quot;&gt;&lt;dc:title&gt;$imageName&lt;/dc:title&gt;&lt;res importUri=&quot;http://$deviceIp:$mediaPort/MEDIA-027-i-1&quot; protocolInfo=&quot;*:*:image/jpeg:DLNA.ORG_PN=JPEG_LRG;DLNA.ORG_CI=0&quot;/&gt;&lt;upnp:class&gt;object.item.imageItem&lt;/upnp:class&gt;&lt;/item&gt;&lt;/DIDL-Lite&gt;</Result>\r\n" +
        "  </u:CreateObjectResponse>\r\n" +
        " </s:Body>\r\n" +
        "</s:Envelope>"

    fun emptySoapXml(): String = "<?xml version=\"1.0\" encoding=\"utf-8\"?><s:Envelope xmlns:s=\"http://schemas.xmlsoap.org/soap/envelope/\"><s:Body/></s:Envelope>"
}
