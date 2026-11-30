package com.goshare.app.bridge

/**
 * Data model for a file or directory entry returned by the FTP Client.
 */
data class FtpFileItem(
    val name: String,
    val type: String, // "file" or "dir"
    val size: Long,
    val modified: Long // Unix epoch timestamp (seconds)
) {
    val isDirectory: Boolean get() = type == "dir"

    fun formattedSize(): String {
        if (isDirectory) return "<DIR>"
        if (size < 1024) return "$size B"
        val kb = size / 1024.0
        if (kb < 1024) return String.format("%.1f KB", kb)
        val mb = kb / 1024.0
        if (mb < 1024) return String.format("%.1f MB", mb)
        val gb = mb / 1024.0
        return String.format("%.2f GB", gb)
    }

    val formattedDate: String
        get() {
            if (modified <= 0) return ""
            val sdf = java.text.SimpleDateFormat("yyyy-MM-dd HH:mm", java.util.Locale.getDefault())
            return sdf.format(java.util.Date(if (modified < 10000000000L) modified * 1000 else modified))
        }

    fun formattedDate(): String = formattedDate
}

/**
 * Listener interface for receiving real-time callbacks from the Go FTP Server.
 */
interface ServerEventListener {
    fun onStatusChanged(running: Boolean, message: String)
    fun onClientConnected(remoteAddr: String)
    fun onClientDisconnected(remoteAddr: String)
    fun onTransferEvent(event: String)
    fun onLogError(errMessage: String)
}
