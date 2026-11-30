package com.goshare.app.utils

import android.net.Uri
import org.json.JSONObject

data class ScannedServerConfig(
    val protocol: String = "webdav",
    val host: String = "",
    val port: Int = 8080,
    val shareOrPath: String = "",
    val username: String = "",
    val password: String = ""
)

object QrCodeParser {

    /**
     * Parses arbitrary scanned QR string into server connection credentials.
     * Supports:
     * - http/https URL (WebDAV)
     * - ftp://, ftps://, sftp://, smb:// URLs with username:password and share path
     * - Windows UNC paths (e.g. \\192.168.1.10\share)
     * - Host:Port strings (e.g. 192.168.1.10:8080)
     * - JSON strings
     */
    fun parseServerConfig(raw: String): ScannedServerConfig? {
        val input = raw.trim()
        if (input.isBlank()) return null

        // 1. Try JSON format
        if (input.startsWith("{") && input.endsWith("}")) {
            try {
                val json = JSONObject(input)
                val proto = json.optString("protocol", "webdav").lowercase()
                val host = json.optString("host", "")
                val port = json.optInt(
                    "port", when (proto) {
                        "smb" -> 4450
                        "sftp" -> 2222
                        "ftp", "ftps" -> 2121
                        else -> 8080
                    }
                )
                val path = json.optString("path", json.optString("share", ""))
                val user = json.optString("username", json.optString("user", ""))
                val pass = json.optString("password", json.optString("pass", ""))
                if (host.isNotEmpty()) {
                    return ScannedServerConfig(proto, host, port, path, user, pass)
                }
            } catch (_: Exception) {
            }
        }

        // 2. Try Windows UNC format (\\host\share)
        if (input.startsWith("\\\\")) {
            try {
                val clean = input.removePrefix("\\\\").replace('\\', '/')
                val segments = clean.split('/')
                var hostPort = segments[0]
                val share = segments.getOrNull(1)?.ifBlank { "share" } ?: "share"

                var user = ""
                var pass = ""
                if (hostPort.contains("@")) {
                    val atParts = hostPort.split("@")
                    val creds = atParts[0].split(":")
                    user = Uri.decode(creds[0])
                    if (creds.size > 1) pass = Uri.decode(creds.drop(1).joinToString(":"))
                    hostPort = atParts[1]
                }

                val hpParts = hostPort.split(':')
                val host = hpParts[0].trim()
                val port = hpParts.getOrNull(1)?.trim()?.toIntOrNull() ?: 4450
                if (host.isNotEmpty()) {
                    return ScannedServerConfig("smb", host, port, share, user, pass)
                }
            } catch (_: Exception) {
            }
        }

        // 3. Try Standard URI Scheme (protocol://[user:pass@]host[:port]/path)
        if (input.contains("://")) {
            try {
                val uri = Uri.parse(input)
                val scheme = uri.scheme?.lowercase() ?: "http"
                val proto = when (scheme) {
                    "ftp", "ftps" -> "ftp"
                    "sftp" -> "sftp"
                    "smb" -> "smb"
                    "http", "https", "webdav" -> "webdav"
                    else -> "webdav"
                }

                val host = uri.host ?: ""
                var port = uri.port
                if (port <= 0) {
                    port = when (proto) {
                        "smb" -> 4450
                        "sftp" -> 2222
                        "ftp" -> 2121
                        "webdav" -> if (scheme == "https") 8443 else 8080
                        else -> 8080
                    }
                }

                var shareOrPath = uri.path ?: ""
                if (proto == "smb") {
                    shareOrPath = shareOrPath.trim('/').split('/').firstOrNull()?.ifBlank { "share" } ?: "share"
                } else if (proto == "webdav") {
                    shareOrPath = if (shareOrPath == "/") "" else shareOrPath.trim('/')
                }

                var user = ""
                var pass = ""
                val userInfo = uri.userInfo
                if (!userInfo.isNullOrEmpty()) {
                    val parts = userInfo.split(":")
                    user = Uri.decode(parts[0])
                    if (parts.size > 1) {
                        pass = Uri.decode(parts.drop(1).joinToString(":"))
                    }
                }

                if (host.isNotEmpty()) {
                    return ScannedServerConfig(proto, host, port, shareOrPath, user, pass)
                }
            } catch (_: Exception) {
            }
        }

        // 4. Fallback Host or Host:Port (e.g. 192.168.1.10:8080)
        val parts = input.split(":")
        val hostCandidate = parts[0].trim()
        if (hostCandidate.isNotEmpty() && !hostCandidate.contains(" ")) {
            val portCandidate = if (parts.size > 1) parts[1].trim().toIntOrNull() ?: 8080 else 8080
            return ScannedServerConfig(
                protocol = "webdav",
                host = hostCandidate,
                port = portCandidate
            )
        }

        return null
    }
}
