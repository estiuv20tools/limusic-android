package com.simohypers.limusic.domain.repository

/** Entry point for surfaces that have no phone ViewModel, including Android Auto. */
fun interface InPersonHost {
    suspend fun open(): String?
}
