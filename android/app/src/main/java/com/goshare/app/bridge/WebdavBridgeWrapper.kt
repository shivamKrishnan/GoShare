package com.goshare.app.bridge

import java.io.File

/**
 * High-level Kotlin wrapper for the embedded WebDAV HTTP/HTTPS server runtime in sharebridge.aar.
 */
object WebdavBridgeWrapper {

    /**
     * Sets or unregisters the real-time event listener for WebDAV server logs.
     */
    fun setEventListener(listener: sharebridge.WebdavEventListener?) {
        try {
            sharebridge.Sharebridge.setWebDAVEventListener(listener)
        } catch (_: Throwable) {
        }
    }

    /**
     * Starts the embedded WebDAV server on the specified port.
     */
    fun startServer(
        rootDir: String,
        port: Int = 8080,
        username: String = "",
        password: String = "",
        readOnly: Boolean = false,
        enableHttps: Boolean = false
    ): Result<Unit> {
        val dir = File(rootDir)
        if (!dir.exists()) {
            dir.mkdirs()
        }

        return try {
            sharebridge.Sharebridge.startWebDAVServerAdvanced(
                rootDir,
                port.toLong(),
                username,
                password,
                readOnly,
                enableHttps
            )
            Result.success(Unit)
        } catch (e: Throwable) {
            Result.failure(e)
        }
    }

    /**
     * Stops the embedded WebDAV server cleanly.
     */
    fun stopServer(): Result<Unit> {
        return try {
            sharebridge.Sharebridge.stopWebDAVServer()
            Result.success(Unit)
        } catch (e: Throwable) {
            Result.failure(e)
        }
    }

    /**
     * Reports whether the WebDAV server is currently running.
     */
    fun isServerRunning(): Boolean {
        return try {
            sharebridge.Sharebridge.isWebDAVServerRunning()
        } catch (_: Throwable) {
            false
        }
    }

    /**
     * Reports whether the running WebDAV server has HTTPS enabled.
     */
    fun isHTTPS(): Boolean {
        return try {
            sharebridge.Sharebridge.isWebDAVServerHTTPS()
        } catch (_: Throwable) {
            false
        }
    }

    /**
     * Returns the listening port of the WebDAV server.
     */
    fun getPort(): Int {
        return try {
            sharebridge.Sharebridge.getWebDAVServerPort().toInt()
        } catch (_: Throwable) {
            8080
        }
    }

    /**
     * Returns the count of active unique WebDAV client IPs.
     */
    fun getActiveClientsCount(): Int {
        return try {
            sharebridge.Sharebridge.getWebDAVActiveClientsCount().toInt()
        } catch (_: Throwable) {
            0
        }
    }
}
