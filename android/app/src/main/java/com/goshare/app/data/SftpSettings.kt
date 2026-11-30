package com.goshare.app.data

/**
 * Configuration settings for the embedded SFTP (SSH File Transfer Protocol) Server runtime.
 */
data class SftpSettings(
    val port: Int = 2222,
    val rootDir: String = "",
    val username: String = "admin",
    val password: String = "123456",
    val readOnly: Boolean = false
)
