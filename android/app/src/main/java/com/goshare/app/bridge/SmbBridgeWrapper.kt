package com.goshare.app.bridge

import java.io.File

/**
 * High-level Kotlin wrapper for the embedded SMB2/3 server runtime in sharebridge.aar.
 */
object SmbBridgeWrapper {

    /**
     * Sets or unregisters the real-time event listener for SMB verbose logs.
     */
    fun setEventListener(listener: sharebridge.SmbEventListener?) {
        try {
            sharebridge.Sharebridge.setSMBEventListener(listener)
        } catch (_: Throwable) {
        }
    }

    /**
     * Configures the broadcast network server name (e.g., "GOSHARE-SMB").
     */
    fun setServerName(name: String) {
        try {
            sharebridge.Sharebridge.setSMBServerName(name)
        } catch (_: Throwable) {
        }
    }

    /**
     * Configures the primary SMB share name (e.g., "share").
     */
    fun setShareName(shareName: String) {
        try {
            sharebridge.Sharebridge.setSMBShareName(shareName)
        } catch (_: Throwable) {
        }
    }

    /**
     * Configures the workgroup name (e.g., "WORKGROUP").
     */
    fun setWorkgroup(workgroup: String) {
        try {
            sharebridge.Sharebridge.setSMBWorkgroup(workgroup)
        } catch (_: Throwable) {
        }
    }

    /**
     * Enables or disables automatic network discovery (mDNS & WS-Discovery).
     */
    fun setDiscoveryEnabled(enabled: Boolean) {
        try {
            sharebridge.Sharebridge.setSMBDiscoveryEnabled(enabled)
        } catch (_: Throwable) {
        }
    }

    /**
     * Supplies platform-discovered LAN IPv4/CIDR strings (e.g., "wlan0=192.168.1.13/24")
     * so Go discovery works on Android 11+ where Go's net.Interfaces() is restricted.
     */
    fun setLocalAddresses(addrsCsv: String) {
        try {
            sharebridge.Sharebridge.setSMBLocalAddresses(addrsCsv)
        } catch (_: Throwable) {
        }
    }

    /**
     * Updates LAN IP addresses and re-announces SMB discovery without restarting the SMB TCP server.
     */
    fun refreshNetwork(addrsCsv: String) {
        try {
            sharebridge.Sharebridge.refreshSMBDiscovery(addrsCsv)
        } catch (_: Throwable) {
        }
    }

    /**
     * Starts the embedded SMB2/3 server.
     * Port is typically 4450 for unprivileged Android sockets, or 445 if root/redirected.
     */
    fun startServer(
        port: Int,
        localPath: String,
        username: String = "",
        password: String = "",
        shareName: String = "share",
        serverName: String = "GOSHARE-SMB",
        workgroup: String = "WORKGROUP",
        discoveryEnabled: Boolean = true,
        localAddressesCsv: String = ""
    ): Result<Unit> {
        val dir = File(localPath)
        if (!dir.exists()) {
            dir.mkdirs()
        }

        return try {
            setLocalAddresses(localAddressesCsv)
            setDiscoveryEnabled(discoveryEnabled)
            if (shareName.isNotBlank()) {
                setShareName(shareName.trim())
            }
            if (serverName.isNotBlank()) {
                setServerName(serverName.trim())
            }
            if (workgroup.isNotBlank()) {
                setWorkgroup(workgroup.trim())
            }
            sharebridge.Sharebridge.startSMBServer(port.toLong(), localPath, username, password)
            Result.success(Unit)
        } catch (e: Throwable) {
            Result.failure(e)
        }
    }

    /**
     * Cleanly terminates the running SMB2/3 server.
     */
    fun stopServer(): Result<Unit> {
        return try {
            sharebridge.Sharebridge.stopSMBServer()
            Result.success(Unit)
        } catch (e: Throwable) {
            Result.failure(e)
        }
    }

    /**
     * Checks if the SMB2/3 server is currently active.
     */
    fun isServerRunning(): Boolean {
        return try {
            sharebridge.Sharebridge.isSMBServerRunning()
        } catch (_: Throwable) {
            false
        }
    }
}
