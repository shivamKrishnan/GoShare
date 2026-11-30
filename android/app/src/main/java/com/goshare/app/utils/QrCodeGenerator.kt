package com.goshare.app.utils

import android.graphics.Bitmap
import android.graphics.Color
import android.net.Uri
import com.google.zxing.BarcodeFormat
import com.google.zxing.EncodeHintType
import com.google.zxing.qrcode.QRCodeWriter
import java.util.EnumMap

object QrCodeGenerator {

    /**
     * Encodes arbitrary text into an Android Bitmap QR Code.
     */
    fun generateQrBitmap(content: String, sizePx: Int = 512): Bitmap? {
        if (content.isBlank()) return null
        return try {
            val hints = EnumMap<EncodeHintType, Any>(EncodeHintType::class.java).apply {
                put(EncodeHintType.MARGIN, 1)
                put(EncodeHintType.CHARACTER_SET, "UTF-8")
            }
            val writer = QRCodeWriter()
            val bitMatrix = writer.encode(content, BarcodeFormat.QR_CODE, sizePx, sizePx, hints)
            val width = bitMatrix.width
            val height = bitMatrix.height
            val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
            for (x in 0 until width) {
                for (y in 0 until height) {
                    bitmap.setPixel(x, y, if (bitMatrix[x, y]) Color.BLACK else Color.WHITE)
                }
            }
            bitmap
        } catch (_: Exception) {
            null
        }
    }

    /**
     * Standard Wi-Fi configuration format readable by all Android, iOS, and PC camera scanners:
     * WIFI:S:SSID;T:WPA;P:PASSWORD;;
     */
    fun buildWifiQrString(ssid: String, password: String, security: String = "WPA"): String {
        val cleanSsid = ssid.trim()
        val cleanPass = password.trim()
        val cleanSec = if (cleanPass.isEmpty()) "nopass" else security
        return "WIFI:S:$cleanSsid;T:$cleanSec;P:$cleanPass;;"
    }

    /**
     * Builds standard connection URI with optional encoded credentials and share path.
     * Special characters in username/password are RFC 3986 URL-encoded.
     */
    fun buildServerUri(
        protocol: String,
        host: String,
        port: Int,
        shareOrPath: String = "",
        username: String = "",
        password: String = "",
        includeCredentials: Boolean = true
    ): String {
        val cleanProto = protocol.lowercase().trim()
        val cleanHost = host.trim()
        val cleanUser = username.trim()
        val cleanPass = password
        val cleanPath = shareOrPath.trim()

        val authPart = if (includeCredentials && cleanUser.isNotEmpty()) {
            val encUser = Uri.encode(cleanUser)
            if (cleanPass.isNotEmpty()) {
                val encPass = Uri.encode(cleanPass)
                "$encUser:$encPass@"
            } else {
                "$encUser@"
            }
        } else {
            ""
        }

        val pathPart = when (cleanProto) {
            "smb" -> if (cleanPath.isNotEmpty()) "/${cleanPath.trim('/')}" else "/share"
            "webdav", "http", "https" -> if (cleanPath.isNotEmpty()) "/${cleanPath.trim('/')}" else "/"
            else -> "/"
        }

        return "$cleanProto://$authPart$cleanHost:$port$pathPart"
    }

    /**
     * Returns a visually masked version of a server URI where password is shown as bullet points
     * (e.g. smb://admin:••••••@192.168.1.10:4450/share).
     */
    fun maskCredentialsInUri(uriString: String): String {
        return try {
            val atIndex = uriString.indexOf('@')
            val schemeEnd = uriString.indexOf("://")
            if (atIndex > 0 && schemeEnd > 0 && atIndex > schemeEnd + 3) {
                val prefix = uriString.substring(0, schemeEnd + 3)
                val userPass = uriString.substring(schemeEnd + 3, atIndex)
                val suffix = uriString.substring(atIndex)
                val colonIndex = userPass.indexOf(':')
                if (colonIndex >= 0) {
                    val user = userPass.substring(0, colonIndex)
                    "$prefix$user:••••••$suffix"
                } else {
                    uriString
                }
            } else {
                uriString
            }
        } catch (_: Exception) {
            uriString
        }
    }
}
