package com.simohypers.limusic.media3.dlna

import java.io.StringReader
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.HttpURLConnection
import java.net.InetAddress
import java.net.SocketTimeoutException
import java.net.URL
import javax.xml.parsers.DocumentBuilderFactory
import org.w3c.dom.Element
import org.xml.sax.InputSource

/** A UPnP MediaRenderer found on the local network. */
/** What a renderer says it is, for its icon. */
enum class DlnaKind { SPEAKER, TV, STREAMER }

data class DlnaDevice(
    val id: String,
    val name: String,
    val controlUrl: String,
    /** RenderingControl, where the speaker's volume lives; null when the renderer has none. */
    val renderingUrl: String? = null,
    val kind: DlnaKind = DlnaKind.SPEAKER,
)

/** The few pieces of UPnP AV this app speaks: SSDP search, device description, AVTransport SOAP. */
internal object DlnaProtocol {
    private const val SERVICE = "urn:schemas-upnp-org:service:AVTransport:1"
    private const val RENDERING = "urn:schemas-upnp-org:service:RenderingControl:1"
    private const val TARGET = "urn:schemas-upnp-org:device:MediaRenderer:1"

    /** Blocking. Returns the description URLs that answered within [listenMs]. */
    fun search(listenMs: Int = 3000): Set<String> {
        val request =
            (
                "M-SEARCH * HTTP/1.1\r\nHOST: 239.255.255.250:1900\r\nMAN: \"ssdp:discover\"\r\n" +
                    "MX: 2\r\nST: $TARGET\r\n\r\n"
            ).toByteArray()
        val found = linkedSetOf<String>()
        DatagramSocket().use { socket ->
            socket.soTimeout = 500
            val group = InetAddress.getByName("239.255.255.250")
            repeat(2) { socket.send(DatagramPacket(request, request.size, group, 1900)) }
            val buffer = ByteArray(2048)
            val end = System.nanoTime() + listenMs * 1_000_000L
            while (System.nanoTime() < end) {
                val packet = DatagramPacket(buffer, buffer.size)
                try {
                    socket.receive(packet)
                } catch (_: SocketTimeoutException) {
                    continue
                }
                locationOf(String(packet.data, 0, packet.length))?.let(found::add)
            }
        }
        return found
    }

    fun locationOf(response: String): String? =
        response
            .lineSequence()
            .firstOrNull { it.startsWith("location:", ignoreCase = true) }
            ?.substringAfter(':')
            ?.trim()
            ?.takeIf { it.startsWith("http://") }

    fun describe(location: String): DlnaDevice? = parseDescription(location, request(URL(location), null, null))

    fun parseDescription(
        location: String,
        xml: String,
    ): DlnaDevice? {
        val root = parse(xml)
        val name = root.text("friendlyName") ?: return null
        val services = root.getElementsByTagName("service")
        val controls = mutableMapOf<String, String>()
        for (i in 0 until services.length) {
            val service = services.item(i) as Element
            val type = service.text("serviceType") ?: continue
            val control = service.text("controlURL") ?: continue
            controls[type] = URL(URL(location), control).toString()
        }
        val transport = controls[SERVICE] ?: return null
        val kind = kindOf(listOfNotNull(root.text("modelDescription"), root.text("modelName"), name).joinToString(" "))
        return DlnaDevice(root.text("UDN") ?: location, name, transport, controls[RENDERING], kind)
    }

    /** From the renderer's own words, e.g. "Samsung TV DMR" or "WiiM Pro Receiver". */
    fun kindOf(description: String): DlnaKind =
        when {
            Regex("\\b(tv|television)\\b", RegexOption.IGNORE_CASE).containsMatchIn(description) -> DlnaKind.TV
            Regex("\\b(receiver|amp|amplifier|streamer)\\b", RegexOption.IGNORE_CASE).containsMatchIn(description) -> DlnaKind.STREAMER
            else -> DlnaKind.SPEAKER
        }

    /** Blocking. The speaker's volume, 0..100. */
    fun volume(device: DlnaDevice): Int? {
        val url = device.renderingUrl ?: return null
        val answer = call(url, RENDERING, "GetVolume", "<Channel>Master</Channel>")
        return value(answer, "CurrentVolume")?.toIntOrNull()
    }

    /** Blocking. */
    fun setVolume(
        device: DlnaDevice,
        volume: Int,
    ) {
        val url = device.renderingUrl ?: return
        call(url, RENDERING, "SetVolume", "<Channel>Master</Channel><DesiredVolume>${volume.coerceIn(0, 100)}</DesiredVolume>")
    }

    /** Blocking SOAP call on AVTransport; returns the response body, throws on an HTTP error. */
    fun action(
        device: DlnaDevice,
        name: String,
        arguments: String = "",
    ): String = call(device.controlUrl, SERVICE, name, arguments)

    private fun call(
        controlUrl: String,
        service: String,
        name: String,
        arguments: String,
    ): String {
        val body =
            "<?xml version=\"1.0\"?><s:Envelope xmlns:s=\"http://schemas.xmlsoap.org/soap/envelope/\" " +
                "s:encodingStyle=\"http://schemas.xmlsoap.org/soap/encoding/\"><s:Body>" +
                "<u:$name xmlns:u=\"$service\"><InstanceID>0</InstanceID>$arguments</u:$name></s:Body></s:Envelope>"
        return request(URL(controlUrl), body, "\"$service#$name\"")
    }

    private fun request(
        url: URL,
        body: String?,
        soapAction: String?,
    ): String {
        val connection = url.openConnection() as HttpURLConnection
        connection.connectTimeout = 4000
        connection.readTimeout = 8000
        try {
            if (body != null) {
                connection.requestMethod = "POST"
                connection.doOutput = true
                connection.setRequestProperty("Content-Type", "text/xml; charset=\"utf-8\"")
                connection.setRequestProperty("SOAPACTION", soapAction)
                connection.outputStream.use { it.write(body.toByteArray()) }
            }
            return connection.inputStream.use { it.readBytes().decodeToString() }
        } finally {
            connection.disconnect()
        }
    }

    fun value(
        xml: String,
        tag: String,
    ): String? = parse(xml).text(tag)

    private fun parse(xml: String): Element {
        val factory = DocumentBuilderFactory.newInstance()
        return factory.newDocumentBuilder().parse(InputSource(StringReader(xml))).documentElement
    }

    private fun Element.text(tag: String): String? = getElementsByTagName(tag).item(0)?.textContent?.trim()

    fun escape(text: String): String =
        text.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;").replace("\"", "&quot;")

    fun didl(
        url: String,
        title: String,
        artist: String,
        artworkUrl: String?,
    ): String =
        "<DIDL-Lite xmlns=\"urn:schemas-upnp-org:metadata-1-0/DIDL-Lite/\" " +
            "xmlns:dc=\"http://purl.org/dc/elements/1.1/\" xmlns:upnp=\"urn:schemas-upnp-org:metadata-1-0/upnp/\">" +
            "<item id=\"0\" parentID=\"-1\" restricted=\"1\"><dc:title>${escape(title)}</dc:title>" +
            "<upnp:artist>${escape(artist)}</upnp:artist>" +
            (artworkUrl?.let { "<upnp:albumArtURI>${escape(it)}</upnp:albumArtURI>" } ?: "") +
            "<upnp:class>object.item.audioItem.musicTrack</upnp:class>" +
            "<res protocolInfo=\"http-get:*:audio/mp4:*\">${escape(url)}</res></item></DIDL-Lite>"

    /** "H:MM:SS" as UPnP writes times; anything else (NOT_IMPLEMENTED) is 0. */
    fun parseTime(text: String?): Long {
        val parts = text?.substringBefore('.')?.split(':')?.map { it.toLongOrNull() ?: return 0 } ?: return 0
        return parts.fold(0L) { total, part -> total * 60 + part } * 1000
    }

    fun formatTime(ms: Long): String {
        val s = ms.coerceAtLeast(0) / 1000
        return "%d:%02d:%02d".format(java.util.Locale.ROOT, s / 3600, s / 60 % 60, s % 60)
    }
}
