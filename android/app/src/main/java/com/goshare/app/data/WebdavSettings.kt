package com.goshare.app.data

/**
 * Configuration settings for the embedded WebDAV Server runtime.
 */
data class WebdavSettings(
    val port: Int = 8080,
    val rootDir: String = "",
    val username: String = "admin",
    val password: String = "123456",
    val readOnly: Boolean = false,
    val enableHttps: Boolean = false
)
