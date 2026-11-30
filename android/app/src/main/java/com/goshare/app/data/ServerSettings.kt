package com.goshare.app.data

/**
 * Normal and Advanced configuration settings for the Go FTP Server runtime.
 */
data class ServerSettings(
    // Normal Settings
    val port: Int = 2121,
    val rootDir: String = "",
    val username: String = "admin",
    val password: String = "123456",
    val readOnly: Boolean = false,
    val anonymousAllowed: Boolean = false,
    val enableFTPS: Boolean = true,           // FTP over TLS/SSL (Explicit TLS with auto-generated certificate)

    // Advanced FTP Settings
    val bufferSizeKB: Int = 128,              // Streaming buffer size (e.g. 32, 64, 128, 256, 512, 1024 KB)
    val idleTimeoutSec: Int = 300,            // Inactivity disconnect timeout in seconds
    val connectionTimeoutSec: Int = 30,       // Handshake/transfer connection timeout
    val pasvPortStart: Int = 2122,            // Passive mode starting port
    val pasvPortEnd: Int = 2140,              // Passive mode ending port
    val disableMLSD: Boolean = false,         // Default: false (MLSD enabled by default, standardized RFC 3659)
    val deflateCompression: Boolean = false,  // MODE Z on-the-fly zlib deflate compression
    val keepCpuAwake: Boolean = true,         // Indefinite PARTIAL_WAKE_LOCK to prevent sleep when phone is put down
    val keepWifiHighPerf: Boolean = true      // WIFI_MODE_FULL_HIGH_PERF to keep Wi-Fi awake in background
) {
    val inactivityTimeoutSec: Int get() = idleTimeoutSec
    val enableMlsd: Boolean get() = !disableMLSD
    val enableDeflate: Boolean get() = deflateCompression
    val enableFtps: Boolean get() = enableFTPS
    val bufferSizeKb: Int get() = bufferSizeKB
    val anonymousLogin: Boolean get() = anonymousAllowed
    val passivePortStart: Int get() = pasvPortStart
    val passivePortEnd: Int get() = pasvPortEnd

    companion object {
        val BUFFER_SIZE_OPTIONS = listOf(32, 64, 128, 256, 512, 1024)
        val IDLE_TIMEOUT_OPTIONS = listOf(60, 300, 600, 1800, 3600)
        val CONNECTION_TIMEOUT_OPTIONS = listOf(15, 30, 60, 120)
    }
}
