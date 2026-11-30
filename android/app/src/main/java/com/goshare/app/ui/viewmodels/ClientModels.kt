package com.goshare.app.ui.viewmodels

import com.goshare.app.bridge.FtpFileItem
import java.util.Locale
import java.util.UUID

enum class FileSortOrder(val label: String) {
    NAME_ASC("Name (A to Z)"),
    NAME_DESC("Name (Z to A)"),
    SIZE_DESC("Size (Largest)"),
    SIZE_ASC("Size (Smallest)"),
    DATE_DESC("Date (Newest)"),
    DATE_ASC("Date (Oldest)"),
    TYPE_ASC("Type (A to Z)"),
    TYPE_DESC("Type (Z to A)")
}

enum class PreviewMediaType {
    IMAGE, AUDIO, VIDEO, TEXT, OTHER
}

data class ImagePreviewState(
    val fileName: String,
    val remotePath: String,
    val streamUrl: String,
    val fileItem: FtpFileItem
)

data class TextPreviewState(
    val fileName: String,
    val remotePath: String,
    val content: String,
    val totalSize: Long,
    val truncated: Boolean,
    val fileItem: FtpFileItem
)

data class AudioPlayerState(
    val fileName: String,
    val remotePath: String,
    val streamUrl: String,
    val isPreparing: Boolean = true,
    val isPlaying: Boolean = false,
    val positionMs: Int = 0,
    val durationMs: Int = 0,
    val fileItem: FtpFileItem
)

data class VideoPlayerOption(
    val packageName: String,
    val activityName: String,
    val label: String,
    val isRecommended: Boolean = false
)

data class VideoChooserState(
    val fileName: String,
    val streamUrl: String,
    val mimeType: String,
    val players: List<VideoPlayerOption>,
    val fileItem: FtpFileItem
)

enum class ConflictResolution {
    OVERWRITE, SKIP, KEEP_BOTH
}

data class ConflictPromptState(
    val itemName: String,
    val isUpload: Boolean,
    val existingSize: Long,
    val incomingSize: Long,
    val remotePath: String,
    val localPath: String
)

data class FolderProperties(
    val name: String,
    val remotePath: String,
    val totalSize: Long,
    val fileCount: Int,
    val dirCount: Int,
    val lastModified: Long
) {
    val path: String get() = remotePath
    val modTime: String
        get() {
            if (lastModified <= 0) return ""
            val sdf = java.text.SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.getDefault())
            return sdf.format(java.util.Date(lastModified))
        }

    fun formattedSize(): String {
        val b = totalSize
        return when {
            b >= 1024 * 1024 * 1024 -> String.format(Locale.US, "%.2f GB", b / (1024.0 * 1024.0 * 1024.0))
            b >= 1024 * 1024 -> String.format(Locale.US, "%.2f MB", b / (1024.0 * 1024.0))
            b >= 1024 -> String.format(Locale.US, "%.1f KB", b / 1024.0)
            else -> "$b B"
        }
    }
}

enum class QueueFilter {
    ALL, QUEUED, PAUSED, DOWNLOADING, UPLOADING, COMPLETED, FAILED, UPLOADS, DOWNLOADS
}

enum class QueueStatus {
    QUEUED, DOWNLOADING, UPLOADING, PAUSED, COMPLETED, FAILED
}

data class TransferQueueItem(
    val id: String = UUID.randomUUID().toString(),
    val item: FtpFileItem,
    val isUpload: Boolean = false,
    val status: QueueStatus = QueueStatus.QUEUED,
    val errorMessage: String? = null,
    val remotePath: String = "",
    val localPath: String = "",
    val bytesTransferred: Long = 0L,
    val totalBytes: Long = item.size
)
