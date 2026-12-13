package com.simohypers.limusic.listentogether

/**
 * Existing relays store the room owner's name and forward it in JoinApproved.
 * Mark only in-person participants, so an unmodified client with a raw code is
 * rejected before auto-admission. This is a compatibility hint, not authentication.
 */
internal object InPersonRoom {
    private const val PREFIX = "[LT-P1] "
    private const val ESCAPE = "[LT-N] "

    fun participant(name: String, inPerson: Boolean): String =
        when {
            inPerson -> PREFIX + name
            compatible(name) || name.startsWith(ESCAPE) -> ESCAPE + name
            else -> name
        }

    fun compatible(name: String): Boolean = name.startsWith(PREFIX)

    fun hasCompatibleHost(state: RoomState?): Boolean =
        state?.users?.any { it.isHost && compatible(it.username) } == true

    fun displayName(name: String): String = if (compatible(name)) name.removePrefix(PREFIX) else name.removePrefix(ESCAPE)
}
