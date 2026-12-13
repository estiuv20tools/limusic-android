package com.simohypers.limusic.domain.data.model.listentogether

object RoomInvite {
    /** What a guest has to be sent: the bare code on the default server, else `CODE@host`. */
    fun makeInvite(
        server: String,
        code: String,
    ): String = if (server.isEmpty()) code else code + "@" + server.removePrefix("wss://").removeSuffix("/ws")

    /** The deep link host a room's QR code points at. */
    const val LINK_HOST = "listen"

    /**
     * What a room's QR code holds: `limusic://listen?room=CODE`, plus `&server=` with the same
     * host part a `CODE@host` invite carries when the room is not on the default server. A
     * camera app opens it as a deep link, the in-app scanner reads it with [inviteOfLink].
     */
    fun makeLink(
        server: String,
        code: String,
    ): String {
        val link = "limusic://$LINK_HOST?room=$code"
        if (server.isEmpty()) return link
        return link + "&server=" + percentEncode(makeInvite(server, code).substringAfter('@'))
    }

    /** Everything but RFC 3986's unreserved characters as %XX, so `ws://host:port/ws` survives a query. */
    private fun percentEncode(s: String): String =
        buildString {
            s.encodeToByteArray().forEach { b ->
                val c = b.toInt().toChar()
                if (c in 'A'..'Z' || c in 'a'..'z' || c in '0'..'9' || c in "-._~") {
                    append(c)
                } else {
                    append('%').append(HEX[(b.toInt() shr 4) and 0xF]).append(HEX[b.toInt() and 0xF])
                }
            }
        }

    private const val HEX = "0123456789ABCDEF"
}
