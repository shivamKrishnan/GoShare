package com.goshare.app.utils

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.OpenableColumns
import android.webkit.MimeTypeMap
import androidx.core.content.IntentCompat
import java.io.File
import java.io.FileOutputStream
import java.util.Locale
import java.util.UUID

data class SharedUriItem(
    val uri: Uri,
    val displayName: String,
    val sizeBytes: Long,
    val mimeType: String?
)

data class IncomingSharePayload(
    val id: String = UUID.randomUUID().toString(),
    val items: List<SharedUriItem>,
    val sharedText: String?,
    val subject: String?
) {
    val itemCount: Int
        get() = items.size + if (!sharedText.isNullOrBlank()) 1 else 0

    val totalBytes: Long
        get() = items.sumOf { it.sizeBytes.coerceAtLeast(0L) } +
                (sharedText?.toByteArray(Charsets.UTF_8)?.size?.toLong() ?: 0L)
}

object ShareIntentHelper {

    fun parseIncomingShareIntent(context: Context, intent: Intent?): IncomingSharePayload? {
        if (intent == null) return null
        val action = intent.action ?: return null
        if (action != Intent.ACTION_SEND && action != Intent.ACTION_SEND_MULTIPLE) return null

        val sharedText = intent.getCharSequenceExtra(Intent.EXTRA_TEXT)
            ?.toString()
            ?.takeIf { it.isNotBlank() }
        val subject = intent.getCharSequenceExtra(Intent.EXTRA_SUBJECT)
            ?.toString()
            ?.takeIf { it.isNotBlank() }

        val rawUris = mutableListOf<Uri>()
        when (action) {
            Intent.ACTION_SEND -> {
                IntentCompat.getParcelableExtra(intent, Intent.EXTRA_STREAM, Uri::class.java)?.let {
                    rawUris.add(it)
                }
            }

            Intent.ACTION_SEND_MULTIPLE -> {
                IntentCompat.getParcelableArrayListExtra(intent, Intent.EXTRA_STREAM, Uri::class.java)?.let {
                    rawUris.addAll(it)
                }
            }
        }

        // Fallback to ClipData if EXTRA_STREAM wasn't populated
        if (rawUris.isEmpty()) {
            intent.clipData?.let { clip ->
                for (i in 0 until clip.itemCount) {
                    clip.getItemAt(i)?.uri?.let { rawUris.add(it) }
                }
            }
        }

        val items = rawUris.distinct().mapIndexed { index, uri ->
            resolveUriMetadata(context, uri, index + 1)
        }

        if (items.isEmpty() && sharedText == null) return null

        return IncomingSharePayload(
            items = items,
            sharedText = sharedText,
            subject = subject
        )
    }

    private fun resolveUriMetadata(context: Context, uri: Uri, fallbackIndex: Int): SharedUriItem {
        val resolver = context.contentResolver
        val mimeType = try {
            resolver.getType(uri)
        } catch (_: Exception) {
            null
        }

        var queriedName: String? = null
        var queriedSize = -1L

        try {
            resolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE), null, null, null)
                ?.use { cursor ->
                    if (cursor.moveToFirst()) {
                        val nameIdx = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                        if (nameIdx != -1) {
                            queriedName = cursor.getString(nameIdx)
                        }
                        val sizeIdx = cursor.getColumnIndex(OpenableColumns.SIZE)
                        if (sizeIdx != -1 && !cursor.isNull(sizeIdx)) {
                            queriedSize = cursor.getLong(sizeIdx)
                        }
                    }
                }
        } catch (_: Exception) {
        }

        val rawFallbackName = queriedName?.takeIf { it.isNotBlank() }
            ?: uri.lastPathSegment?.substringAfterLast('/')?.takeIf { it.isNotBlank() }
            ?: run {
                val ext = mimeType?.let { MimeTypeMap.getSingleton().getExtensionFromMimeType(it) }
                if (!ext.isNullOrBlank()) "shared_${fallbackIndex}.$ext" else "shared_file_$fallbackIndex"
            }

        val sanitized = sanitizeFileName(rawFallbackName)
        return SharedUriItem(
            uri = uri,
            displayName = sanitized,
            sizeBytes = queriedSize,
            mimeType = mimeType
        )
    }

    fun sanitizeFileName(raw: String): String {
        val cleaned = raw
            .replace('/', '_')
            .replace('\\', '_')
            .replace("..", "_")
            .replace(Regex("[\\x00-\\x1F\\x7F]"), "")
            .trim()
            .trimStart('.')
        return cleaned.ifBlank { "shared_${System.currentTimeMillis()}" }
    }

    fun resolveUniqueFile(dir: File, desiredName: String): File {
        val safeName = sanitizeFileName(desiredName)
        var candidate = File(dir, safeName)
        if (!candidate.exists()) return candidate

        val dotIdx = safeName.lastIndexOf('.')
        val base = if (dotIdx > 0) safeName.substring(0, dotIdx) else safeName
        val ext = if (dotIdx > 0) safeName.substring(dotIdx) else ""
        var counter = 1
        while (candidate.exists()) {
            candidate = File(dir, "${base}_$counter$ext")
            counter++
        }
        return candidate
    }

    fun stagePayloadToDirectory(
        context: Context,
        payload: IncomingSharePayload,
        targetDir: File,
        prefixWithTimestamp: Boolean = false
    ): List<File> {
        if (!targetDir.exists()) {
            targetDir.mkdirs()
        }
        val stagedFiles = mutableListOf<File>()
        val resolver = context.contentResolver

        for (item in payload.items) {
            val baseName = if (prefixWithTimestamp) {
                "share_${System.currentTimeMillis()}_${item.displayName}"
            } else {
                item.displayName
            }
            val destFile = resolveUniqueFile(targetDir, baseName)
            resolver.openInputStream(item.uri)?.use { input ->
                FileOutputStream(destFile).use { output ->
                    input.copyTo(output, bufferSize = 64 * 1024)
                }
            } ?: throw IllegalStateException("Cannot read shared item: ${item.displayName}")
            stagedFiles.add(destFile)
        }

        if (!payload.sharedText.isNullOrBlank()) {
            val textBaseName = if (prefixWithTimestamp) {
                "share_${System.currentTimeMillis()}_shared_text.txt"
            } else {
                "shared_text.txt"
            }
            val textFile = resolveUniqueFile(targetDir, textBaseName)
            textFile.writeText(payload.sharedText, Charsets.UTF_8)
            stagedFiles.add(textFile)
        }

        return stagedFiles
    }

    fun cleanupOldDrops(dropsRoot: File, keepDirName: String? = null) {
        if (!dropsRoot.exists() || !dropsRoot.isDirectory) return
        dropsRoot.listFiles()?.forEach { child ->
            if (child.isDirectory && child.name.startsWith("drop_") && child.name != keepDirName) {
                child.deleteRecursively()
            }
        }
    }

    fun formatBytes(bytes: Long): String {
        if (bytes < 0) return "Unknown size"
        return when {
            bytes >= 1024L * 1024L * 1024L -> String.format(Locale.US, "%.2f GB", bytes / (1024.0 * 1024.0 * 1024.0))
            bytes >= 1024L * 1024L -> String.format(Locale.US, "%.2f MB", bytes / (1024.0 * 1024.0))
            bytes >= 1024L -> String.format(Locale.US, "%.1f KB", bytes / 1024.0)
            else -> "$bytes B"
        }
    }
}
