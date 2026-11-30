package com.goshare.app.data

import org.json.JSONObject
import java.util.UUID

/**
 * Saved client connection profile supporting FTP, SFTP, SMB, and WebDAV.
 */
data class ClientProfile(
    val id: String = UUID.randomUUID().toString(),
    val name: String,
    val protocol: String = "ftp", // "ftp", "sftp", "smb", "webdav"
    val host: String = "",
    val port: Int = 2121,
    val shareOrPath: String = "", // SMB share name (e.g. "share") or WebDAV path (e.g. "/webdav")
    val username: String = "",
    val password: String = "",
    val createdAt: Long = System.currentTimeMillis()
) {
    val shareName: String get() = shareOrPath
    val webdavPath: String get() = shareOrPath

    fun toJson(): JSONObject {
        return JSONObject().apply {
            put("id", id)
            put("name", name)
            put("protocol", protocol)
            put("host", host)
            put("port", port)
            put("shareOrPath", shareOrPath)
            put("username", username)
            put("password", password)
            put("createdAt", createdAt)
        }
    }

    companion object {
        fun fromJson(obj: JSONObject): ClientProfile {
            val proto = obj.optString("protocol", "ftp")
            val defaultPort = when (proto.lowercase()) {
                "smb" -> 4450
                "sftp" -> 22
                "webdav" -> 8080
                else -> 2121
            }
            val legacyShareOrPath = obj.optString("shareOrPath", "").ifEmpty {
                if (proto.equals("smb", ignoreCase = true)) obj.optString("shareName", "")
                else obj.optString("webdavPath", "")
            }
            return ClientProfile(
                id = obj.optString("id", UUID.randomUUID().toString()),
                name = obj.optString("name", "Unnamed Profile"),
                protocol = proto,
                host = obj.optString("host", ""),
                port = obj.optInt("port", defaultPort),
                shareOrPath = legacyShareOrPath,
                username = obj.optString("username", ""),
                password = obj.optString("password", ""),
                createdAt = obj.optLong("createdAt", System.currentTimeMillis())
            )
        }
    }
}

typealias ServerProfile = ClientProfile

/**
 * Pinned bookmark pointing directly to a remote folder on a server.
 */
data class RemoteBookmark(
    val id: String = UUID.randomUUID().toString(),
    val label: String,
    val protocol: String,
    val host: String,
    val port: Int,
    val shareOrPath: String = "",
    val username: String = "",
    val password: String = "",
    val remotePath: String = "/",
    val createdAt: Long = System.currentTimeMillis()
) {
    fun matchesConnection(proto: String, targetHost: String, targetPort: Int, targetShareOrPath: String): Boolean {
        return protocol.equals(proto, ignoreCase = true) &&
                host.equals(targetHost, ignoreCase = true) &&
                port == targetPort &&
                shareOrPath.trim('/') == targetShareOrPath.trim('/')
    }

    fun toJson(): JSONObject {
        return JSONObject().apply {
            put("id", id)
            put("label", label)
            put("protocol", protocol)
            put("host", host)
            put("port", port)
            put("shareOrPath", shareOrPath)
            put("username", username)
            put("password", password)
            put("remotePath", remotePath)
            put("createdAt", createdAt)
        }
    }

    companion object {
        fun fromJson(obj: JSONObject): RemoteBookmark {
            return RemoteBookmark(
                id = obj.optString("id", UUID.randomUUID().toString()),
                label = obj.optString("label", "/"),
                protocol = obj.optString("protocol", "ftp"),
                host = obj.optString("host", ""),
                port = obj.optInt("port", 21),
                shareOrPath = obj.optString("shareOrPath", ""),
                username = obj.optString("username", ""),
                password = obj.optString("password", ""),
                remotePath = obj.optString("remotePath", "/").ifEmpty { "/" },
                createdAt = obj.optLong("createdAt", System.currentTimeMillis())
            )
        }
    }
}
