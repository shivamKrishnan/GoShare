package com.goshare.app.bridge

import org.json.JSONArray
import org.json.JSONObject
import java.io.File

data class RemoteStatResult(
    val exists: Boolean,
    val isDir: Boolean,
    val size: Long,
    val modified: Long
)

data class PreviewTextResult(
    val content: String,
    val totalSize: Long,
    val truncated: Boolean
)

/**
 * High-level Kotlin wrapper around the Gomobile-generated Go core (sharebridge.aar).
 * Bridges Go primitives and callbacks to Kotlin-idiomatic types and Coroutines.
 */
object FtpBridgeWrapper {

    private var activeListener: ServerEventListener? = null
    private var activeGomobileListener: sharebridge.ServerEventListener? = null

    /**
     * Start the embedded Go FTP Server with normal and advanced parameters.
     * Enforces port > 1024 requirement for Android non-root permissions.
     */
    fun startServer(
        rootDir: String,
        port: Int,
        username: String = "",
        password: String = "",
        readOnly: Boolean = false,
        anonymousAllowed: Boolean = false,
        enableFTPS: Boolean = true,
        bufferSizeKB: Int = 128,
        idleTimeoutSec: Int = 300,
        connectionTimeoutSec: Int = 30,
        pasvPortStart: Int = port + 1,
        pasvPortEnd: Int = port + 20,
        disableMLSD: Boolean = false,
        deflateCompression: Boolean = false,
        listener: ServerEventListener? = null
    ): Result<Unit> {
        if (port <= 1024) {
            return Result.failure(
                IllegalArgumentException("Port $port is invalid. Android restricts ports <= 1024 without root privileges. Please choose a port > 1024 (e.g., 2121).")
            )
        }

        val dir = File(rootDir)
        if (!dir.exists()) {
            dir.mkdirs()
        }

        activeListener = listener

        return try {
            val gomobileListener = object : sharebridge.ServerEventListener {
                override fun onStatusChanged(running: Boolean, message: String?) {
                    activeListener?.onStatusChanged(running, message.orEmpty())
                }

                override fun onClientConnected(remoteAddr: String?) {
                    activeListener?.onClientConnected(remoteAddr.orEmpty())
                }

                override fun onClientDisconnected(remoteAddr: String?) {
                    activeListener?.onClientDisconnected(remoteAddr.orEmpty())
                }

                override fun onTransferEvent(event: String?) {
                    activeListener?.onTransferEvent(event.orEmpty())
                }

                override fun onLogError(errMessage: String?) {
                    activeListener?.onLogError(errMessage.orEmpty())
                }
            }

            sharebridge.Sharebridge.startServerAdvanced(
                rootDir,
                port.toLong(),
                username,
                password,
                readOnly,
                anonymousAllowed,
                enableFTPS,
                bufferSizeKB.toLong(),
                idleTimeoutSec.toLong(),
                connectionTimeoutSec.toLong(),
                pasvPortStart.toLong(),
                pasvPortEnd.toLong(),
                disableMLSD,
                deflateCompression,
                gomobileListener
            )
            Result.success(Unit)
        } catch (e: Throwable) {
            Result.failure(e)
        }
    }

    /**
     * Stop the running FTP Server.
     */
    fun stopServer(): Result<Unit> {
        return try {
            sharebridge.Sharebridge.stopServer()
            activeListener = null
            activeGomobileListener = null
            Result.success(Unit)
        } catch (e: Throwable) {
            Result.failure(e)
        }
    }

    fun isServerRunning(): Boolean {
        return try {
            sharebridge.Sharebridge.isServerRunning()
        } catch (_: Throwable) {
            false
        }
    }

    fun getServerPort(): Int {
        return try {
            sharebridge.Sharebridge.getServerPort().toInt()
        } catch (_: Throwable) {
            0
        }
    }

    fun getActiveClientsCount(): Int {
        return try {
            maxOf(0, sharebridge.Sharebridge.getActiveClientsCount().toInt())
        } catch (_: Throwable) {
            0
        }
    }

    fun getConnectedClients(): List<ConnectedClient> {
        return parseClientsJson(sharebridge.Sharebridge.getConnectedClientsJSON())
    }

    /**
     * Forcibly disconnects a specific client by session ID and aborts any active transfer.
     */
    fun disconnectClient(id: Long): Boolean {
        return try {
            sharebridge.Sharebridge.disconnectClient(id)
        } catch (_: Throwable) {
            false
        }
    }

    /**
     * Forcibly disconnects all connected clients and aborts all active transfers.
     */
    fun disconnectAllClients() {
        try {
            sharebridge.Sharebridge.disconnectAllClients()
        } catch (_: Throwable) {
        }
    }

    private fun parseClientsJson(jsonStr: String?): List<ConnectedClient> {
        if (jsonStr.isNullOrEmpty()) return emptyList()
        return try {
            val array = JSONArray(jsonStr)
            val list = mutableListOf<ConnectedClient>()
            for (i in 0 until array.length()) {
                val obj = array.getJSONObject(i)
                list.add(
                    ConnectedClient(
                        id = obj.optLong("id"),
                        remoteAddr = obj.optString("remoteAddr"),
                        ip = obj.optString("ip"),
                        port = obj.optString("port"),
                        user = obj.optString("user"),
                        connectedAt = obj.optLong("connectedAt")
                    )
                )
            }
            list.sortedByDescending { it.connectedAt }
        } catch (_: Throwable) {
            emptyList()
        }
    }

    /**
     * Create a new Go multi-protocol Client instance (FTP, SMB, WebDAV, SFTP).
     */
    fun createClient(): NativeFtpClient {
        val rawClient = sharebridge.Sharebridge.newClient()
        return NativeFtpClient(rawClient)
    }

    /**
     * Wrapper for Gomobile sharebridge.Client supporting FTP, SMB, WebDAV, and SFTP.
     */
    class NativeFtpClient(private val client: sharebridge.Client) {

        fun connect(host: String, port: Int, timeoutSeconds: Int = 15): Result<Unit> {
            return connectWithProtocol("ftp", host, port, "", timeoutSeconds)
        }

        fun connectWithProtocol(
            protocol: String,
            host: String,
            port: Int,
            shareOrPath: String = "",
            timeoutSeconds: Int = 15
        ): Result<Unit> {
            return runCatching {
                client.connectWithProtocol(
                    protocol,
                    host,
                    port.toLong(),
                    shareOrPath,
                    timeoutSeconds.toLong()
                )
            }
        }

        fun login(username: String, password: String): Result<Unit> {
            return runCatching {
                client.login(username, password)
            }
        }

        fun disconnect(): Result<Unit> {
            return runCatching {
                client.disconnect()
            }
        }

        fun isConnected(): Boolean {
            return runCatching { client.isConnected }.getOrDefault(false)
        }

        fun getShareOrPath(): String {
            return runCatching { client.shareOrPath.orEmpty() }.getOrDefault("")
        }

        fun getPort(): Int {
            return runCatching { client.port.toInt() }.getOrDefault(0)
        }

        fun getCurrentDir(): Result<String> {
            return runCatching {
                client.currentDir
            }
        }

        fun changeDir(path: String): Result<Unit> {
            return runCatching {
                client.changeDir(path)
            }
        }

        fun changeDirToParent(): Result<Unit> {
            return runCatching {
                client.changeDirToParent()
            }
        }

        fun makeDir(path: String): Result<Unit> {
            return runCatching {
                client.makeDir(path)
            }
        }

        fun deleteFile(path: String): Result<Unit> {
            return runCatching {
                client.deleteFile(path)
            }
        }

        fun deleteDir(path: String): Result<Unit> {
            return runCatching {
                client.deleteDir(path)
            }
        }

        fun rename(oldPath: String, newPath: String): Result<Unit> {
            return runCatching {
                client.rename(oldPath, newPath)
            }
        }

        fun remoteStat(remotePath: String): Result<RemoteStatResult> {
            return runCatching {
                val jsonStr = client.remoteStatJSON(remotePath)
                val obj = JSONObject(jsonStr)
                RemoteStatResult(
                    exists = obj.optBoolean("exists", false),
                    isDir = obj.optBoolean("isDir", false),
                    size = obj.optLong("size", 0L),
                    modified = obj.optLong("modified", 0L)
                )
            }
        }

        fun getStreamUrl(remotePath: String): Result<String> {
            return runCatching {
                client.getStreamURL(remotePath)
            }
        }

        fun stopMediaProxy() {
            runCatching { client.stopMediaProxy() }
        }

        fun readPreviewText(remotePath: String, maxBytes: Long = 256 * 1024L): Result<PreviewTextResult> {
            return runCatching {
                val jsonStr = client.readPreviewTextJSON(remotePath, maxBytes)
                val obj = JSONObject(jsonStr)
                PreviewTextResult(
                    content = obj.optString("content", ""),
                    totalSize = obj.optLong("totalSize", 0L),
                    truncated = obj.optBoolean("truncated", false)
                )
            }
        }

        fun cancelActiveTransfer() {
            runCatching { client.cancelTransfer() }
        }

        fun listFiles(path: String = ""): Result<List<FtpFileItem>> {
            return runCatching {
                val jsonString = client.listFilesJSON(path)
                val jsonArray = JSONArray(jsonString)
                val items = mutableListOf<FtpFileItem>()
                for (i in 0 until jsonArray.length()) {
                    val obj = jsonArray.getJSONObject(i)
                    items.add(
                        FtpFileItem(
                            name = obj.getString("name"),
                            type = obj.getString("type"),
                            size = obj.getLong("size"),
                            modified = obj.getLong("modified")
                        )
                    )
                }
                // Sort directories first, then alphabetical
                items.sortedWith(compareBy<FtpFileItem> { !it.isDirectory }.thenBy { it.name.lowercase() })
            }
        }

        fun setLogListener(listener: ((String) -> Unit)?) {
            if (listener == null) {
                client.setLogListener(null)
            } else {
                client.setLogListener(object : sharebridge.ClientLogListener {
                    override fun onClientLog(message: String?) {
                        if (!message.isNullOrBlank()) {
                            listener(message)
                        }
                    }
                })
            }
        }

        fun setProgressListener(listener: ((bytesTransferred: Long, totalBytes: Long) -> Unit)?) {
            if (listener == null) {
                client.setProgressListener(null)
            } else {
                client.setProgressListener(object : sharebridge.ClientProgressListener {
                    override fun onProgress(bytesTransferred: Long, totalBytes: Long) {
                        listener(bytesTransferred, totalBytes)
                    }
                })
            }
        }

        fun uploadFile(
            localPath: String,
            remotePath: String,
            onProgress: ((bytesTransferred: Long, totalBytes: Long) -> Unit)? = null
        ): Result<Unit> = uploadFileFrom(localPath, remotePath, 0L, onProgress)

        fun uploadFileFrom(
            localPath: String,
            remotePath: String,
            resumeFrom: Long = 0L,
            onProgress: ((bytesTransferred: Long, totalBytes: Long) -> Unit)? = null
        ): Result<Unit> {
            return runCatching {
                if (onProgress != null) {
                    setProgressListener(onProgress)
                }
                try {
                    client.uploadFileFrom(localPath, remotePath, resumeFrom)
                } finally {
                    if (onProgress != null) {
                        setProgressListener(null)
                    }
                }
            }
        }

        fun downloadFile(
            remotePath: String,
            localPath: String,
            onProgress: ((bytesTransferred: Long, totalBytes: Long) -> Unit)? = null
        ): Result<Unit> = downloadFileFrom(remotePath, localPath, 0L, onProgress)

        fun downloadFileFrom(
            remotePath: String,
            localPath: String,
            resumeFrom: Long = 0L,
            onProgress: ((bytesTransferred: Long, totalBytes: Long) -> Unit)? = null
        ): Result<Unit> {
            return runCatching {
                if (onProgress != null) {
                    setProgressListener(onProgress)
                }
                try {
                    client.downloadFileFrom(remotePath, localPath, resumeFrom)
                } finally {
                    if (onProgress != null) {
                        setProgressListener(null)
                    }
                }
            }
        }
    }
}
