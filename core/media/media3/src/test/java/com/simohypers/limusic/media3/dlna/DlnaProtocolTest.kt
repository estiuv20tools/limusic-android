package com.simohypers.limusic.media3.dlna

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class DlnaProtocolTest {
    @Test
    fun readsTheLocationOfASearchAnswer() {
        val answer = "HTTP/1.1 200 OK\r\nLocation: http://10.0.0.2:49152/description.xml\r\n\r\n"
        assertEquals("http://10.0.0.2:49152/description.xml", DlnaProtocol.locationOf(answer))
        assertNull(DlnaProtocol.locationOf("HTTP/1.1 200 OK\r\n\r\n"))
    }

    @Test
    fun findsTheAvTransportControlUrl() {
        val xml =
            "<root><device><friendlyName>Sala</friendlyName><UDN>uuid:1</UDN><serviceList>" +
                "<service><serviceType>urn:schemas-upnp-org:service:RenderingControl:1</serviceType>" +
                "<controlURL>/rc</controlURL></service>" +
                "<service><serviceType>urn:schemas-upnp-org:service:AVTransport:1</serviceType>" +
                "<controlURL>/upnp/control/rendertransport1</controlURL></service>" +
                "</serviceList></device></root>"
        assertEquals(
            DlnaDevice(
                "uuid:1",
                "Sala",
                "http://10.0.0.2:49152/upnp/control/rendertransport1",
                "http://10.0.0.2:49152/rc",
            ),
            DlnaProtocol.parseDescription("http://10.0.0.2:49152/description.xml", xml),
        )
    }

    @Test
    fun convertsUpnpTimes() {
        assertEquals(228_000, DlnaProtocol.parseTime("0:03:48"))
        assertEquals(0, DlnaProtocol.parseTime("NOT_IMPLEMENTED"))
        assertEquals("1:02:05", DlnaProtocol.formatTime(3_725_400))
    }

    @Test
    fun escapesMetadata() {
        val didl = DlnaProtocol.didl("http://h/a?x=1&y=2", "Tom & <Jerry>", "A", null)
        assertEquals("http://h/a?x=1&y=2", DlnaProtocol.value(didl, "res"))
        assertEquals("Tom & <Jerry>", DlnaProtocol.value(didl, "dc:title"))
    }

    @Test
    fun tellsTelevisionsStreamersAndSpeakersApart() {
        assertEquals(DlnaKind.TV, DlnaProtocol.kindOf("Samsung TV DMR UN50AU9000KXZL Samsung AU9000 50 TV"))
        assertEquals(DlnaKind.STREAMER, DlnaProtocol.kindOf("WiiM Pro Receiver WiiM Pro-064A"))
        assertEquals(DlnaKind.SPEAKER, DlnaProtocol.kindOf("WiiM Sound Speaker WiiM Sound Lite-8B02 - L"))
    }
}
