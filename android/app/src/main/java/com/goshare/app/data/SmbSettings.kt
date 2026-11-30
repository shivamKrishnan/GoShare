package com.goshare.app.data

/**
 * Configuration settings for the embedded SMB2/3 Server runtime.
 */
data class SmbSettings(
    val port: Int = 4450,
    val shareDir: String = "",
    val username: String = "admin",
    val password: String = "123456",
    val shareName: String = "share",
    val serverName: String = "GOSHARE-SMB",
    val workgroup: String = "WORKGROUP",
    val discoveryEnabled: Boolean = true
) {
    val rootDir: String get() = shareDir
}
