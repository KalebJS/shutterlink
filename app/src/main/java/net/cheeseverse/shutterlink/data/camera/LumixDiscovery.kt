package net.cheeseverse.shutterlink.data.camera

import android.net.Network
import net.cheeseverse.shutterlink.data.model.DiscoveredCamera
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.net.URI

/** SSDP M-SEARCH for LUMIX MediaServer devices. Returns an empty list instead of throwing. */
class LumixDiscovery(private val wifiNetwork: () -> Network? = { null }) {
    fun discover(timeoutMs: Long = 3500): List<DiscoveredCamera> {
        val socket = runCatching { DatagramSocket() }.getOrNull() ?: return emptyList()
        val found = LinkedHashMap<String, DiscoveredCamera>()
        try {
            socket.soTimeout = 350
            wifiNetwork()?.let { network -> runCatching { network.bindSocket(socket) } }
            val message = (
                "M-SEARCH * HTTP/1.1\r\n" +
                    "HOST: 239.255.255.250:1900\r\n" +
                    "MAN: \"ssdp:discover\"\r\n" +
                    "MX: 2\r\n" +
                    "ST: urn:schemas-upnp-org:device:MediaServer:1\r\n" +
                    "\r\n"
                ).toByteArray(Charsets.UTF_8)
            val target = InetAddress.getByName("239.255.255.250")
            repeat(2) { socket.send(DatagramPacket(message, message.size, target, 1900)) }
            val deadline = System.currentTimeMillis() + timeoutMs
            while (System.currentTimeMillis() < deadline) {
                val buffer = ByteArray(8192)
                val packet = DatagramPacket(buffer, buffer.size)
                try {
                    socket.receive(packet)
                } catch (_: java.net.SocketTimeoutException) {
                    continue
                }
                val text = String(packet.data, 0, packet.length, Charsets.UTF_8)
                val lines = text.split("\r\n")
                if (lines.isEmpty() || !lines[0].startsWith("HTTP/1.", ignoreCase = true)) continue
                val headers = HashMap<String, String>()
                for (line in lines.drop(1)) {
                    val idx = line.indexOf(':')
                    if (idx <= 0) continue
                    headers[line.substring(0, idx).trim().lowercase()] = line.substring(idx + 1).trim()
                }
                val server = headers["server"].orEmpty()
                val location = headers["location"].orEmpty()
                val usn = headers["usn"].orEmpty()
                val panasonic = server.contains("panasonic", ignoreCase = true) ||
                    location.contains("/Server0/ddd", ignoreCase = true) ||
                    usn.contains("panasonic", ignoreCase = true)
                if (!panasonic) continue
                val host = packet.address?.hostAddress ?: continue
                val path = runCatching { URI(location).path }.getOrNull()?.takeIf { it.isNotBlank() }
                if (!found.containsKey(host)) {
                    found[host] = DiscoveredCamera(host = host, descriptionPath = path, location = location.ifBlank { null }, server = server.ifBlank { null })
                }
            }
        } catch (_: Exception) {
            // No Wi-Fi, multicast denied, or local-network permission missing.
        } finally {
            runCatching { socket.close() }
        }
        return found.values.toList()
    }
}
