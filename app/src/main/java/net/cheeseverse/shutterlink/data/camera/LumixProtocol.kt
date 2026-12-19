package net.cheeseverse.shutterlink.data.camera

import net.cheeseverse.shutterlink.data.model.BrowseResult
import net.cheeseverse.shutterlink.data.model.CamReply
import net.cheeseverse.shutterlink.data.model.DidlResource
import net.cheeseverse.shutterlink.data.model.LumixItem
import net.cheeseverse.shutterlink.data.model.MediaKind
import net.cheeseverse.shutterlink.data.model.ResourceRole
import org.w3c.dom.Document
import org.w3c.dom.Element
import org.w3c.dom.Node
import org.xml.sax.InputSource
import java.io.StringReader
import java.net.URI
import java.time.LocalDateTime
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale
import javax.xml.parsers.DocumentBuilderFactory
import kotlin.math.max

data class PageWindow(val pageIndex: Int, val start: Int, val endExclusive: Int) {
    val count: Int get() = endExclusive - start
}

/**
 * Pure helpers for the Panasonic LUMIX Wi-Fi protocol (GX85/GX80 verified dialect).
 *
 * References used while writing this:
 *  - github.com/laurentmmeyer/lumix-gx80
 *  - github.com/abichinger/pylumix
 *  - github.com/SahajJain01/lumix-local (PROTOCOL.md)
 *  - github.com/sapoepsilon/lumix-remote
 */
object LumixProtocol {
    const val PAGE_SIZE = 21
    const val IMPORT_PAGE_SIZE = 50
    const val BROWSE_ACTION = "urn:schemas-upnp-org:service:ContentDirectory:1#Browse"
    const val X_FROM_CP = "LumixLink2.0"

    private const val DIDL_NS = "urn:schemas-upnp-org:metadata-1-0/DIDL-Lite/"
    private const val DC_NS = "http://purl.org/dc/elements/1.1/"
    private const val UPNP_NS = "urn:schemas-upnp-org:metadata-1-0/upnp/"

    private val recDateFormatter: DateTimeFormatter = DateTimeFormatter.ofPattern("yyyy-MM-dd'T'HH:mm:ss", Locale.US)

    /**
     * Namespace order matters: xmlns:u must be declared before xmlns:pana, otherwise some
     * bodies answer "UPnP 401 Invalid Action". X_FromCP=LumixLink2.0 exposes RAW resources.
     */
    fun browseEnvelope(objectId: String = "0", start: Int, count: Int): String = buildString {
        append("""<?xml version="1.0" encoding="utf-8"?>""")
        append("""<s:Envelope xmlns:s="http://schemas.xmlsoap.org/soap/envelope/" s:encodingStyle="http://schemas.xmlsoap.org/soap/encoding/">""")
        append("<s:Body>")
        append("""<u:Browse xmlns:u="urn:schemas-upnp-org:service:ContentDirectory:1" xmlns:pana="urn:schemas-panasonic-com:pana">""")
        append("<ObjectID>").append(escapeXml(objectId)).append("</ObjectID>")
        append("<BrowseFlag>BrowseDirectChildren</BrowseFlag>")
        append("<Filter>*</Filter>")
        append("<StartingIndex>").append(max(0, start)).append("</StartingIndex>")
        append("<RequestedCount>").append(max(0, count)).append("</RequestedCount>")
        append("<SortCriteria></SortCriteria>")
        append("<pana:X_FromCP>").append(X_FROM_CP).append("</pana:X_FromCP>")
        append("</u:Browse></s:Body></s:Envelope>")
    }

    fun parseReply(raw: String?): CamReply {
        if (raw == null) return CamReply(result = "no_reply", raw = "")
        val text = raw.trim().trimStart('\uFEFF')
        if (text.startsWith("<")) {
            val doc = parseXml(text)
            if (doc == null) {
                val m = Regex("<result>([^<]*)</result>").find(text)
                return CamReply(result = m?.groupValues?.get(1)?.trim() ?: "bad_xml", raw = raw)
            }
            val result = doc.getElementsByTagNameNS("*", "result").item(0)?.textContent?.trim().orEmpty().ifEmpty { "ok" }
            val stateNodes = doc.getElementsByTagName("state")
            val state = mutableMapOf<String, String>()
            if (stateNodes.length > 0) {
                val children = stateNodes.item(0).childNodes
                for (i in 0 until children.length) {
                    val node = children.item(i)
                    if (node.nodeType == Node.ELEMENT_NODE) {
                        state[node.nodeName] = node.textContent?.trim().orEmpty()
                    }
                }
            }
            return CamReply(result = result, state = state, raw = raw)
        }
        val parts = text.split(",").map { it.trim() }
        return CamReply(result = parts.firstOrNull().orEmpty().ifEmpty { "no_reply" }, fields = parts, raw = raw)
    }

    fun parseBrowseResponse(soapXml: String): BrowseResult {
        val doc = parseXml(soapXml) ?: throw ProtocolException("Camera returned an unreadable DLNA response.")
        val resultText = doc.getElementsByTagNameNS("*", "Result").item(0)?.textContent.orEmpty()
        val returned = doc.getElementsByTagNameNS("*", "NumberReturned").item(0)?.textContent?.trim()?.toIntOrNull() ?: 0
        val total = doc.getElementsByTagNameNS("*", "TotalMatches").item(0)?.textContent?.trim()?.toIntOrNull() ?: 0
        val items = parseDidl(resultText)
        return BrowseResult(items = items, numberReturned = returned, totalMatches = total)
    }

    fun parseDidl(didlXml: String): List<LumixItem> {
        if (didlXml.isBlank()) return emptyList()
        val doc = parseXml(didlXml) ?: throw ProtocolException("Camera returned an unreadable media list.")
        // Match by local name so camera namespace quirks (or a missing namespace on res)
        // cannot make the whole card look empty.
        val itemNodes = doc.getElementsByTagNameNS("*", "item")
        val out = ArrayList<LumixItem>(itemNodes.length)
        for (i in 0 until itemNodes.length) {
            val item = itemNodes.item(i) as? Element ?: continue
            var title = ""
            val resources = ArrayList<DidlResource>()
            val children = item.childNodes
            for (j in 0 until children.length) {
                val child = children.item(j) as? Element ?: continue
                when {
                    child.localName == "title" -> title = child.textContent?.trim().orEmpty()
                    child.localName == "res" -> {
                        val url = child.textContent?.trim().orEmpty()
                        if (url.isEmpty()) continue
                        val (mime, pn) = parseProtocolInfo(child.getAttribute("protocolInfo"))
                        val size = child.getAttribute("size").toLongOrNull()
                        resources += DidlResource(
                            url = url,
                            mime = mime,
                            pn = pn,
                            size = size,
                            role = roleFor(mime, pn, url),
                        )
                    }
                }
            }
            out += LumixItem(id = item.getAttribute("id"), title = title, resources = resources)
        }
        return out
    }

    fun parseProtocolInfo(protocolInfo: String): Pair<String, String> {
        val parts = protocolInfo.split(":", limit = 4)
        val content = parts.getOrNull(2).orEmpty()
        val mime = content.substringBefore(';').trim().lowercase(Locale.US)
        val extra = buildString {
            append(content.substringAfter(';', ""))
            append(';')
            append(parts.getOrNull(3).orEmpty())
        }
        val fields = extra.split(';').mapNotNull { entry ->
            if (!entry.contains('=')) return@mapNotNull null
            val key = entry.substringBefore('=').trim().uppercase(Locale.US)
            val value = entry.substringAfter('=').trim()
            key to value
        }.toMap()
        val pn = fields["PANASONIC.COM_PN"] ?: fields["DLNA.ORG_PN"] ?: ""
        return mime to pn
    }

    fun roleFor(mime: String, pn: String, url: String): ResourceRole = when (pn.uppercase(Locale.US)) {
        "CAM_TN" -> ResourceRole.THUMB
        "CAM_LRGTN" -> ResourceRole.PREVIEW
        "CAM_ORG", "CAM_RAW_JPG", "CAM_MPO_JPG" -> ResourceRole.JPEG
        "CAM_RAW", "CAM_MPO" -> ResourceRole.RAW
        else -> {
            val path = safeUrlPath(url).lowercase(Locale.US)
            val pnUpper = pn.uppercase(Locale.US)
            when {
                path.endsWith(".rw2") || path.endsWith(".raw") -> ResourceRole.RAW
                pnUpper.startsWith("CAM_AVC") || mime.startsWith("video/") || path.endsWith(".mp4") || path.endsWith(".mov") || path.endsWith(".mts") -> ResourceRole.VIDEO
                mime == "image/jpeg" -> ResourceRole.JPEG
                else -> ResourceRole.OTHER
            }
        }
    }

    fun parseDeviceDescription(xml: String, baseUrl: String): String? {
        val doc = parseXml(xml) ?: return null
        val services = doc.getElementsByTagNameNS("*", "service")
        for (i in 0 until services.length) {
            val service = services.item(i) as? Element ?: continue
            val type = service.getElementsByTagNameNS("*", "serviceType").item(0)?.textContent.orEmpty()
            if (!type.contains("ContentDirectory")) continue
            val control = service.getElementsByTagNameNS("*", "controlURL").item(0)?.textContent?.trim().orEmpty()
            if (control.isEmpty()) continue
            return if (control.startsWith("http://") || control.startsWith("https://")) {
                control
            } else {
                baseUrl.trimEnd('/') + "/" + control.trimStart('/')
            }
        }
        return null
    }

    /** Window for a page counted from the newest item. Page 0 is the newest 21 items. */
    fun pageWindow(total: Int, pageIndex: Int, pageSize: Int = PAGE_SIZE): PageWindow? {
        if (total <= 0 || pageIndex < 0 || pageSize <= 0) return null
        val end = max(0, total - pageIndex * pageSize)
        if (end <= 0) return null
        val start = max(0, end - pageSize)
        return PageWindow(pageIndex = pageIndex, start = start, endExclusive = end)
    }

    fun totalPages(total: Int, pageSize: Int = PAGE_SIZE): Int {
        if (total <= 0 || pageSize <= 0) return 0
        return (total + pageSize - 1) / pageSize
    }

    fun fileNameFromUrl(url: String): String? {
        val path = safeUrlPath(url)
        val raw = path.substringAfterLast('/').trim()
        if (raw.isEmpty()) return null
        return runCatching { java.net.URLDecoder.decode(raw, "UTF-8") }.getOrDefault(raw)
            .replace(Regex("[^A-Za-z0-9._-]"), "_")
    }

    fun fileNameFor(item: LumixItem): String {
        val original = item.primaryOriginal
        val fromUrl = original?.url?.let(::fileNameFromUrl)
        if (!fromUrl.isNullOrBlank()) return fromUrl
        val ext = when (original?.role) {
            ResourceRole.VIDEO -> ".MP4"
            ResourceRole.RAW -> ".RW2"
            else -> ".JPG"
        }
        val base = item.title.ifBlank { item.id.ifBlank { "LUMIX" } }.replace(Regex("[^A-Za-z0-9._-]"), "_")
        return if (base.contains('.')) base else base + ext
    }

    fun mimeFor(resource: DidlResource, kind: MediaKind): String {
        val raw = if (kind == MediaKind.RAW && (resource.mime.isBlank() || resource.mime == "application/octet-stream")) {
            "image/x-panasonic-rw2"
        } else {
            resource.mime
        }
        return when {
            raw.isNotBlank() && raw != "application/octet-stream" -> raw
            kind == MediaKind.VIDEO -> "video/mp4"
            kind == MediaKind.RAW -> "image/x-panasonic-rw2"
            else -> "image/jpeg"
        }
    }

    fun parseRecDateTime(value: String?, zone: ZoneId = ZoneId.systemDefault()): Long? {
        if (value.isNullOrBlank()) return null
        val trimmed = value.trim().let { if (it.length > 19) it.substring(0, 19) else it }
        return runCatching {
            LocalDateTime.parse(trimmed, recDateFormatter).atZone(zone).toInstant().toEpochMilli()
        }.getOrNull()
    }

    fun normalizeManualHost(input: String): String? {
        var text = input.trim()
        if (text.isEmpty()) return null
        text = text.removePrefix("http://").removePrefix("https://")
        text = text.substringBefore('/').substringBefore('?').substringBefore('#')
        if (text.contains('@')) text = text.substringAfterLast('@')
        if (text.startsWith("[")) {
            val end = text.indexOf(']')
            if (end <= 0) return null
            text = text.substring(1, end)
        } else if (text.count { it == ':' } == 1) {
            text = text.substringBefore(':')
        }
        text = text.trim()
        return text.takeIf { it.isNotEmpty() && it.all { ch -> ch.isLetterOrDigit() || ch == '.' || ch == '-' || ch == ':' } }
    }

    private fun safeUrlPath(url: String): String = runCatching { URI(url).path.orEmpty() }.getOrDefault("")

    private fun escapeXml(value: String): String = value
        .replace("&", "&amp;")
        .replace("<", "&lt;")
        .replace(">", "&gt;")
        .replace("\"", "&quot;")

    internal fun parseXml(xml: String): Document? {
        if (xml.isBlank()) return null
        return runCatching {
            val factory = DocumentBuilderFactory.newInstance()
            factory.isNamespaceAware = true
            factory.isExpandEntityReferences = false
            listOf(
                "http://apache.org/xml/features/disallow-doctype-decl" to true,
                "http://xml.org/sax/features/external-general-entities" to false,
                "http://xml.org/sax/features/external-parameter-entities" to false,
                "http://apache.org/xml/features/nonvalidating/load-external-dtd" to false,
            ).forEach { (feature, value) -> runCatching { factory.setFeature(feature, value) } }
            val builder = factory.newDocumentBuilder()
            builder.setEntityResolver { _, _ -> InputSource(StringReader("")) }
            builder.parse(InputSource(StringReader(xml.trim().trimStart('\uFEFF'))))
        }.getOrNull()
    }
}

class ProtocolException(message: String) : Exception(message)
