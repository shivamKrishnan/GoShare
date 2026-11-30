package com.goshare.app.bridge

/**
 * Represents an active client currently connected to the Go FTP Server runtime.
 */
data class ConnectedClient(
    val id: Long = 0,
    val remoteAddr: String = "",
    val ip: String = "",
    val port: String = "",
    val user: String = "",
    val connectedAt: Long = 0
)
