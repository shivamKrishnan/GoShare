package com.goshare.app.bridge

import java.io.File

/**
 * High-level Kotlin wrapper for the embedded SFTP server runtime in sharebridge.aar.
 */
object SftpBridgeWrapper {

    /**
     * Sets or unregisters the real-time event listener for SFTP verbose logs.
     */
    fun setEventListener(listener: sharebridge.SftpEventListener?) {
        try {
            sharebridge.Sharebridge.setSFTPEventListener(listener)
        } catch (_: Throwable) {
        }
    }

    /**
     * Sets the persistent directory for SSH host keys.
     */
    fun setHostKeysDir(dir: String) {
        try {
            sharebridge.Sharebridge.setSFTPHostKeysDir(dir)
        } catch (_: Throwable) {
        }
    }

    /**
     * Starts the embedded SFTP server.
     * Android requires non-root ports (e.g. 2222) unless running with root privileges.
     */
    fun startServer(
        rootDir: String,
        port: Int = 2222,
        username: String = "",
        password: String = "",
        readOnly: Boolean = false,
        keysDir: String = ""
    ): Result<Unit> {
        val dir = File(rootDir)
        if (!dir.exists()) {
            dir.mkdirs()
        }

        if (keysDir.isNotBlank()) {
            setHostKeysDir(keysDir)
        }

        return try {
            if (keysDir.isNotBlank()) {
                sharebridge.Sharebridge.startSFTPServerWithKeysDir(
                    rootDir,
                    port.toLong(),
                    username,
                    password,
                    readOnly,
                    keysDir
                )
            } else {
                sharebridge.Sharebridge.startSFTPServer(
                    rootDir,
                    port.toLong(),
                    username,
                    password,
                    readOnly
                )
            }
            Result.success(Unit)
        } catch (e: Throwable) {
            Result.failure(e)
        }
    }

    /**
     * Cleanly terminates the running SFTP server.
     */
    fun stopServer(): Result<Unit> {
        return try {
            sharebridge.Sharebridge.stopSFTPServer()
            Result.success(Unit)
        } catch (e: Throwable) {
            Result.failure(e)
        }
    }

    /**
     * Checks if the SFTP server is currently active.
     */
    fun isServerRunning(): Boolean {
        return try {
            sharebridge.Sharebridge.isSFTPServerRunning()
        } catch (_: Throwable) {
            false
        }
    }

    /**
     * Returns the port the SFTP server is bound to.
     */
    fun getServerPort(): Int {
        return try {
            sharebridge.Sharebridge.getSFTPServerPort().toInt()
        } catch (_: Throwable) {
            0
        }
    }

    /**
     * Returns the number of connected SFTP clients.
     */
    fun getActiveClientsCount(): Int {
        return try {
            sharebridge.Sharebridge.getSFTPActiveClientsCount().toInt()
        } catch (_: Throwable) {
            0
        }
    }
}
