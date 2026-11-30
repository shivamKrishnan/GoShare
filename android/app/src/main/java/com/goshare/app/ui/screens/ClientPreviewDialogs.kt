package com.goshare.app.ui.screens

import android.graphics.BitmapFactory
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.goshare.app.ui.theme.*
import com.goshare.app.ui.viewmodels.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import java.net.HttpURLConnection
import java.net.URL
import java.util.Locale

@Composable
fun RemoteImagePreviewDialog(
    state: ImagePreviewState,
    onDismiss: () -> Unit,
    onDownload: () -> Unit
) {
    var bitmap by remember(state.streamUrl) { mutableStateOf<ImageBitmap?>(null) }
    var loadError by remember(state.streamUrl) { mutableStateOf<String?>(null) }
    var isLoading by remember(state.streamUrl) { mutableStateOf(true) }

    var scale by remember(state.streamUrl) { mutableFloatStateOf(1f) }
    var offsetX by remember(state.streamUrl) { mutableFloatStateOf(0f) }
    var offsetY by remember(state.streamUrl) { mutableFloatStateOf(0f) }

    LaunchedEffect(state.streamUrl) {
        isLoading = true
        loadError = null
        bitmap = null
        withContext(Dispatchers.IO) {
            try {
                val conn = (URL(state.streamUrl).openConnection() as HttpURLConnection).apply {
                    connectTimeout = 10000
                    readTimeout = 20000
                }
                conn.inputStream.use { input ->
                    val baos = ByteArrayOutputStream()
                    val buf = ByteArray(16 * 1024)
                    var total = 0L
                    while (true) {
                        val n = input.read(buf)
                        if (n <= 0) break
                        total += n
                        if (total > 32L * 1024L * 1024L) {
                            throw IllegalStateException("Image too large for in-app preview (>32 MB); please download")
                        }
                        baos.write(buf, 0, n)
                    }
                    val bytes = baos.toByteArray()
                    val boundsOpts = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                    BitmapFactory.decodeByteArray(bytes, 0, bytes.size, boundsOpts)
                    var sample = 1
                    val maxDim = 2048
                    while ((boundsOpts.outWidth / sample) > maxDim || (boundsOpts.outHeight / sample) > maxDim) {
                        sample *= 2
                    }
                    val decodeOpts = BitmapFactory.Options().apply { inSampleSize = sample }
                    val decoded = BitmapFactory.decodeByteArray(bytes, 0, bytes.size, decodeOpts)
                        ?: throw IllegalStateException("Unsupported image format")
                    bitmap = decoded.asImageBitmap()
                }
            } catch (e: Exception) {
                loadError = e.localizedMessage ?: "Failed to load image"
            } finally {
                isLoading = false
            }
        }
    }

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false)
    ) {
        Surface(
            color = Color(0xFF0A0E12),
            modifier = Modifier.fillMaxSize()
        ) {
            Column(modifier = Modifier.fillMaxSize()) {
                // Top Bar
                Surface(
                    color = TerminalSurface,
                    border = BorderStroke(0.5.dp, TerminalBorder),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 12.dp, vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Column(modifier = Modifier.weight(1f).padding(end = 8.dp)) {
                            Text(
                                text = state.fileName,
                                fontFamily = FontFamily.Monospace,
                                fontWeight = FontWeight.Bold,
                                fontSize = 13.sp,
                                color = TerminalText,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                            Text(
                                text = "${state.fileItem.formattedSize()} • Pinch to zoom, double-tap to reset",
                                fontFamily = FontFamily.Monospace,
                                fontSize = 10.sp,
                                color = TerminalTextDim
                            )
                        }
                        Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                            if (scale > 1.05f) {
                                IconButton(
                                    onClick = {
                                        scale = 1f
                                        offsetX = 0f
                                        offsetY = 0f
                                    },
                                    modifier = Modifier.size(34.dp)
                                ) {
                                    Icon(
                                        Icons.Default.ZoomOutMap,
                                        contentDescription = "Reset Zoom",
                                        tint = TerminalCyan,
                                        modifier = Modifier.size(18.dp)
                                    )
                                }
                            }
                            IconButton(
                                onClick = onDownload,
                                modifier = Modifier.size(34.dp)
                            ) {
                                Icon(
                                    Icons.Default.Download,
                                    contentDescription = "Download",
                                    tint = TerminalGreen,
                                    modifier = Modifier.size(18.dp)
                                )
                            }
                            IconButton(
                                onClick = onDismiss,
                                modifier = Modifier.size(34.dp)
                            ) {
                                Icon(
                                    Icons.Default.Close,
                                    contentDescription = "Close",
                                    tint = TerminalText,
                                    modifier = Modifier.size(20.dp)
                                )
                            }
                        }
                    }
                }

                // Image Canvas
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .pointerInput(state.streamUrl) {
                            detectTapGestures(
                                onDoubleTap = {
                                    if (scale > 1.2f) {
                                        scale = 1f
                                        offsetX = 0f
                                        offsetY = 0f
                                    } else {
                                        scale = 2.5f
                                    }
                                }
                            )
                        }
                        .pointerInput(state.streamUrl) {
                            detectTransformGestures { _, pan, zoom, _ ->
                                val newScale = (scale * zoom).coerceIn(1f, 6f)
                                scale = newScale
                                if (newScale > 1f) {
                                    offsetX += pan.x
                                    offsetY += pan.y
                                } else {
                                    offsetX = 0f
                                    offsetY = 0f
                                }
                            }
                        },
                    contentAlignment = Alignment.Center
                ) {
                    when {
                        isLoading -> {
                            Column(
                                horizontalAlignment = Alignment.CenterHorizontally,
                                verticalArrangement = Arrangement.spacedBy(10.dp)
                            ) {
                                CircularProgressIndicator(color = TerminalCyan, strokeWidth = 2.5.dp)
                                Text(
                                    "Streaming image preview...",
                                    fontFamily = FontFamily.Monospace,
                                    fontSize = 11.sp,
                                    color = TerminalTextDim
                                )
                            }
                        }

                        loadError != null -> {
                            Column(
                                horizontalAlignment = Alignment.CenterHorizontally,
                                verticalArrangement = Arrangement.spacedBy(10.dp),
                                modifier = Modifier.padding(24.dp)
                            ) {
                                Icon(
                                    Icons.Default.BrokenImage,
                                    contentDescription = null,
                                    tint = TerminalRed,
                                    modifier = Modifier.size(40.dp)
                                )
                                Text(
                                    text = loadError ?: "Preview error",
                                    fontFamily = FontFamily.Monospace,
                                    fontSize = 12.sp,
                                    color = TerminalRed
                                )
                                Button(
                                    onClick = onDownload,
                                    colors = ButtonDefaults.buttonColors(
                                        containerColor = TerminalGreen,
                                        contentColor = TerminalOnGreen
                                    )
                                ) {
                                    Text(
                                        "Download Instead",
                                        fontFamily = FontFamily.Monospace,
                                        fontWeight = FontWeight.Bold
                                    )
                                }
                            }
                        }

                        bitmap != null -> {
                            Image(
                                bitmap = bitmap!!,
                                contentDescription = state.fileName,
                                contentScale = ContentScale.Fit,
                                modifier = Modifier
                                    .fillMaxSize()
                                    .graphicsLayer(
                                        scaleX = scale,
                                        scaleY = scale,
                                        translationX = offsetX,
                                        translationY = offsetY
                                    )
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
fun RemoteTextPreviewDialog(
    state: TextPreviewState,
    onDismiss: () -> Unit,
    onDownload: () -> Unit,
    onCopy: () -> Unit
) {
    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false)
    ) {
        Surface(
            color = TerminalBackground,
            shape = RoundedCornerShape(8.dp),
            border = BorderStroke(1.dp, TerminalBorder),
            modifier = Modifier
                .fillMaxSize()
                .padding(14.dp)
        ) {
            Column(modifier = Modifier.fillMaxSize()) {
                Surface(
                    color = TerminalSurface,
                    border = BorderStroke(0.5.dp, TerminalBorder),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 12.dp, vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Column(modifier = Modifier.weight(1f).padding(end = 8.dp)) {
                            Text(
                                text = state.fileName,
                                fontFamily = FontFamily.Monospace,
                                fontWeight = FontWeight.Bold,
                                fontSize = 13.sp,
                                color = TerminalCyan,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                            Text(
                                text = if (state.truncated) "Showing first 256 KB of ${formatBytesHuman(state.totalSize)}"
                                else formatBytesHuman(state.totalSize),
                                fontFamily = FontFamily.Monospace,
                                fontSize = 10.sp,
                                color = if (state.truncated) TerminalAmber else TerminalTextDim
                            )
                        }
                        Row(horizontalArrangement = Arrangement.spacedBy(2.dp)) {
                            IconButton(onClick = onCopy, modifier = Modifier.size(32.dp)) {
                                Icon(
                                    Icons.Default.ContentCopy,
                                    contentDescription = "Copy",
                                    tint = TerminalCyan,
                                    modifier = Modifier.size(16.dp)
                                )
                            }
                            IconButton(onClick = onDownload, modifier = Modifier.size(32.dp)) {
                                Icon(
                                    Icons.Default.Download,
                                    contentDescription = "Download",
                                    tint = TerminalGreen,
                                    modifier = Modifier.size(16.dp)
                                )
                            }
                            IconButton(onClick = onDismiss, modifier = Modifier.size(32.dp)) {
                                Icon(
                                    Icons.Default.Close,
                                    contentDescription = "Close",
                                    tint = TerminalText,
                                    modifier = Modifier.size(18.dp)
                                )
                            }
                        }
                    }
                }

                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .background(TerminalBlack)
                        .verticalScroll(rememberScrollState())
                        .horizontalScroll(rememberScrollState())
                        .padding(12.dp)
                ) {
                    Text(
                        text = state.content,
                        fontFamily = FontFamily.Monospace,
                        fontSize = 11.sp,
                        lineHeight = 16.sp,
                        color = TerminalText
                    )
                }
            }
        }
    }
}

@Composable
fun AudioMiniPlayerBar(
    state: AudioPlayerState,
    onTogglePlay: () -> Unit,
    onSeek: (Int) -> Unit,
    onClose: () -> Unit
) {
    Surface(
        color = TerminalSurface,
        border = BorderStroke(1.dp, TerminalCyan),
        shape = RoundedCornerShape(topStart = 10.dp, topEnd = 10.dp),
        shadowElevation = 8.dp,
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 8.dp)
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
                modifier = Modifier.fillMaxWidth()
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    modifier = Modifier.weight(1f)
                ) {
                    Icon(
                        Icons.Default.MusicNote,
                        contentDescription = null,
                        tint = TerminalCyan,
                        modifier = Modifier.size(18.dp)
                    )
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = state.fileName,
                            fontFamily = FontFamily.Monospace,
                            fontWeight = FontWeight.Bold,
                            fontSize = 12.sp,
                            color = TerminalText,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                        Text(
                            text = if (state.isPreparing) {
                                "Buffering stream..."
                            } else {
                                "${formatAudioTime(state.positionMs)} / ${formatAudioTime(state.durationMs)}"
                            },
                            fontFamily = FontFamily.Monospace,
                            fontSize = 10.sp,
                            color = TerminalTextDim
                        )
                    }
                }

                Row(verticalAlignment = Alignment.CenterVertically) {
                    if (state.isPreparing) {
                        CircularProgressIndicator(
                            modifier = Modifier.size(20.dp),
                            color = TerminalCyan,
                            strokeWidth = 2.dp
                        )
                    } else {
                        IconButton(onClick = onTogglePlay, modifier = Modifier.size(34.dp)) {
                            Icon(
                                imageVector = if (state.isPlaying) Icons.Default.Pause else Icons.Default.PlayArrow,
                                contentDescription = if (state.isPlaying) "Pause" else "Play",
                                tint = TerminalGreen,
                                modifier = Modifier.size(22.dp)
                            )
                        }
                    }
                    IconButton(onClick = onClose, modifier = Modifier.size(30.dp)) {
                        Icon(
                            Icons.Default.Close,
                            contentDescription = "Stop Audio",
                            tint = TerminalTextDim,
                            modifier = Modifier.size(16.dp)
                        )
                    }
                }
            }

            if (!state.isPreparing && state.durationMs > 0) {
                Slider(
                    value = state.positionMs.toFloat().coerceIn(0f, state.durationMs.toFloat()),
                    onValueChange = { onSeek(it.toInt()) },
                    valueRange = 0f..state.durationMs.toFloat(),
                    colors = SliderDefaults.colors(
                        thumbColor = TerminalCyan,
                        activeTrackColor = TerminalGreen,
                        inactiveTrackColor = TerminalBlack
                    ),
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(24.dp)
                )
            }
        }
    }
}

@Composable
fun VideoPlayerChooserDialog(
    state: VideoChooserState,
    onPickPlayer: (VideoPlayerOption) -> Unit,
    onSystemChooser: () -> Unit,
    onDismiss: () -> Unit
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Icon(
                    Icons.Default.Movie,
                    contentDescription = null,
                    tint = TerminalCyan,
                    modifier = Modifier.size(20.dp)
                )
                Text(
                    "Stream Video With",
                    fontFamily = FontFamily.Monospace,
                    fontWeight = FontWeight.Bold,
                    fontSize = 15.sp
                )
            }
        },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(
                    text = state.fileName,
                    fontFamily = FontFamily.Monospace,
                    fontSize = 11.sp,
                    color = TerminalCyan,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis
                )
                state.players.forEach { option ->
                    Surface(
                        color = TerminalBlack,
                        shape = RoundedCornerShape(6.dp),
                        border = BorderStroke(1.dp, if (option.isRecommended) TerminalGreen else TerminalBorder),
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable { onPickPlayer(option) }
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 12.dp, vertical = 10.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = option.label,
                                    fontFamily = FontFamily.Monospace,
                                    fontWeight = FontWeight.Bold,
                                    fontSize = 12.sp,
                                    color = TerminalText
                                )
                                Text(
                                    text = option.packageName,
                                    fontFamily = FontFamily.Monospace,
                                    fontSize = 9.sp,
                                    color = TerminalTextDim
                                )
                            }
                            if (option.isRecommended) {
                                Surface(color = TerminalGreenContainer, shape = RoundedCornerShape(4.dp)) {
                                    Text(
                                        text = "BEST",
                                        fontFamily = FontFamily.Monospace,
                                        fontWeight = FontWeight.Bold,
                                        fontSize = 9.sp,
                                        color = TerminalGreen,
                                        modifier = Modifier.padding(horizontal = 5.dp, vertical = 2.dp)
                                    )
                                }
                            }
                        }
                    }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = onSystemChooser) {
                Text(
                    "System Chooser",
                    fontFamily = FontFamily.Monospace,
                    fontWeight = FontWeight.Bold,
                    color = TerminalCyan
                )
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text("Cancel", fontFamily = FontFamily.Monospace, color = TerminalTextDim)
            }
        }
    )
}

@Composable
fun TransferConflictDialog(
    state: ConflictPromptState,
    onResolve: (ConflictResolution, Boolean) -> Unit
) {
    var applyToAll by remember(state) { mutableStateOf(false) }

    AlertDialog(
        onDismissRequest = { onResolve(ConflictResolution.SKIP, false) },
        title = {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Icon(
                    Icons.Default.Warning,
                    contentDescription = null,
                    tint = TerminalAmber,
                    modifier = Modifier.size(20.dp)
                )
                Text(
                    "File Already Exists",
                    fontFamily = FontFamily.Monospace,
                    fontWeight = FontWeight.Bold,
                    fontSize = 15.sp
                )
            }
        },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(
                    text = state.itemName,
                    fontFamily = FontFamily.Monospace,
                    fontWeight = FontWeight.Bold,
                    fontSize = 12.sp,
                    color = TerminalCyan
                )
                Surface(
                    color = TerminalBlack,
                    shape = RoundedCornerShape(4.dp),
                    border = BorderStroke(0.5.dp, TerminalBorder),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column(modifier = Modifier.padding(10.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Text(
                            text = "Direction: ${if (state.isUpload) "Upload to remote" else "Download to device"}",
                            fontFamily = FontFamily.Monospace,
                            fontSize = 11.sp,
                            color = TerminalTextDim
                        )
                        Text(
                            text = "Existing size: ${formatBytesHuman(state.existingSize)}",
                            fontFamily = FontFamily.Monospace,
                            fontSize = 11.sp,
                            color = TerminalText
                        )
                        Text(
                            text = "Incoming size: ${formatBytesHuman(state.incomingSize)}",
                            fontFamily = FontFamily.Monospace,
                            fontSize = 11.sp,
                            color = TerminalGreen
                        )
                    }
                }
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable { applyToAll = !applyToAll }
                ) {
                    Checkbox(
                        checked = applyToAll,
                        onCheckedChange = { applyToAll = it },
                        colors = CheckboxDefaults.colors(checkedColor = TerminalCyan)
                    )
                    Text(
                        text = "Apply to all remaining conflicts in queue",
                        fontFamily = FontFamily.Monospace,
                        fontSize = 11.sp,
                        color = TerminalText
                    )
                }
            }
        },
        confirmButton = {
            Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                TextButton(onClick = { onResolve(ConflictResolution.SKIP, applyToAll) }) {
                    Text("Skip", fontFamily = FontFamily.Monospace, color = TerminalTextDim)
                }
                TextButton(onClick = { onResolve(ConflictResolution.KEEP_BOTH, applyToAll) }) {
                    Text(
                        "Keep Both",
                        fontFamily = FontFamily.Monospace,
                        fontWeight = FontWeight.Bold,
                        color = TerminalCyan
                    )
                }
                TextButton(onClick = { onResolve(ConflictResolution.OVERWRITE, applyToAll) }) {
                    Text(
                        "Overwrite",
                        fontFamily = FontFamily.Monospace,
                        fontWeight = FontWeight.Bold,
                        color = TerminalAmber
                    )
                }
            }
        }
    )
}

fun formatBytesHuman(bytes: Long): String {
    return when {
        bytes >= 1024L * 1024L * 1024L -> String.format(Locale.US, "%.2f GB", bytes / (1024.0 * 1024.0 * 1024.0))
        bytes >= 1024L * 1024L -> String.format(Locale.US, "%.2f MB", bytes / (1024.0 * 1024.0))
        bytes >= 1024L -> String.format(Locale.US, "%.1f KB", bytes / 1024.0)
        else -> "$bytes B"
    }
}

private fun formatAudioTime(ms: Int): String {
    val totalSec = (ms / 1000).coerceAtLeast(0)
    val min = totalSec / 60
    val sec = totalSec % 60
    return String.format(Locale.US, "%02d:%02d", min, sec)
}
