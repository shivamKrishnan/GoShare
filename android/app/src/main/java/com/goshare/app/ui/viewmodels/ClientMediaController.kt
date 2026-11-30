package com.goshare.app.ui.viewmodels

import android.content.Context
import android.content.Intent
import android.media.AudioAttributes
import android.media.MediaPlayer
import android.net.Uri
import com.goshare.app.bridge.FtpBridgeWrapper
import com.goshare.app.bridge.FtpFileItem
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.util.Locale

internal class ClientMediaController(
    private val scope: CoroutineScope,
    private val navMutex: Mutex,
    private val clientProvider: () -> FtpBridgeWrapper.NativeFtpClient?,
    private val remotePathForName: (String) -> String,
    private val onError: (String) -> Unit,
    private val onLog: (String) -> Unit,
    private val onNavigateInto: (FtpFileItem) -> Unit,
    private val onDownloadFallback: (Context, FtpFileItem) -> Unit
) {
    private val _imagePreview = MutableStateFlow<ImagePreviewState?>(null)
    val imagePreview: StateFlow<ImagePreviewState?> = _imagePreview.asStateFlow()

    private val _textPreview = MutableStateFlow<TextPreviewState?>(null)
    val textPreview: StateFlow<TextPreviewState?> = _textPreview.asStateFlow()

    private val _audioPlayer = MutableStateFlow<AudioPlayerState?>(null)
    val audioPlayer: StateFlow<AudioPlayerState?> = _audioPlayer.asStateFlow()

    private val _videoChooser = MutableStateFlow<VideoChooserState?>(null)
    val videoChooser: StateFlow<VideoChooserState?> = _videoChooser.asStateFlow()

    private val _isLoadingPreview = MutableStateFlow(false)
    val isLoadingPreview: StateFlow<Boolean> = _isLoadingPreview.asStateFlow()

    private var mediaPlayer: MediaPlayer? = null
    private var audioProgressJob: Job? = null

    fun classifyMediaType(fileName: String): PreviewMediaType {
        val ext = fileName.substringAfterLast('.', "").lowercase(Locale.US)
        return when (ext) {
            "jpg", "jpeg", "png", "webp", "gif", "bmp" -> PreviewMediaType.IMAGE
            "mp3", "flac", "wav", "ogg", "oga", "opus", "m4a", "aac", "wma" -> PreviewMediaType.AUDIO
            "mp4", "mkv", "webm", "avi", "mov", "m4v", "ts", "m2ts", "flv", "3gp", "wmv" -> PreviewMediaType.VIDEO
            "txt", "log", "md", "json", "xml", "csv", "kt", "java", "go", "py", "js", "sh", "yaml", "yml", "toml", "ini", "conf", "html", "htm" -> PreviewMediaType.TEXT
            else -> PreviewMediaType.OTHER
        }
    }

    private fun detectVideoMimeType(fileName: String): String {
        return when (fileName.substringAfterLast('.', "").lowercase(Locale.US)) {
            "mp4", "m4v" -> "video/mp4"
            "mkv" -> "video/x-matroska"
            "webm" -> "video/webm"
            "avi" -> "video/x-msvideo"
            "mov" -> "video/quicktime"
            "ts", "m2ts" -> "video/mp2t"
            "flv" -> "video/x-flv"
            "3gp" -> "video/3gpp"
            else -> "video/*"
        }
    }

    fun openOrPreviewFile(context: Context, item: FtpFileItem) {
        if (item.isDirectory) {
            onNavigateInto(item)
            return
        }
        when (classifyMediaType(item.name)) {
            PreviewMediaType.IMAGE -> previewImage(item)
            PreviewMediaType.AUDIO -> playAudioStream(context, item)
            PreviewMediaType.VIDEO -> openVideoStream(context, item)
            PreviewMediaType.TEXT -> previewTextFile(item)
            PreviewMediaType.OTHER -> onDownloadFallback(context, item)
        }
    }

    private fun previewImage(item: FtpFileItem) {
        val client = clientProvider() ?: return
        val remotePath = remotePathForName(item.name)
        scope.launch(Dispatchers.IO) {
            _isLoadingPreview.value = true
            try {
                val urlRes = client.getStreamUrl(remotePath)
                if (urlRes.isSuccess) {
                    _imagePreview.value = ImagePreviewState(
                        fileName = item.name,
                        remotePath = remotePath,
                        streamUrl = urlRes.getOrThrow(),
                        fileItem = item
                    )
                } else {
                    onError("Image preview unavailable: ${urlRes.exceptionOrNull()?.localizedMessage}")
                }
            } finally {
                _isLoadingPreview.value = false
            }
        }
    }

    private fun previewTextFile(item: FtpFileItem) {
        val client = clientProvider() ?: return
        val remotePath = remotePathForName(item.name)
        scope.launch(Dispatchers.IO) {
            _isLoadingPreview.value = true
            try {
                val res = navMutex.withLock {
                    client.readPreviewText(remotePath, 256 * 1024L)
                }
                if (res.isSuccess) {
                    val payload = res.getOrThrow()
                    _textPreview.value = TextPreviewState(
                        fileName = item.name,
                        remotePath = remotePath,
                        content = payload.content,
                        totalSize = payload.totalSize,
                        truncated = payload.truncated,
                        fileItem = item
                    )
                } else {
                    onError("Text preview failed: ${res.exceptionOrNull()?.localizedMessage}")
                }
            } finally {
                _isLoadingPreview.value = false
            }
        }
    }

    private fun playAudioStream(context: Context, item: FtpFileItem) {
        val client = clientProvider() ?: return
        val remotePath = remotePathForName(item.name)
        scope.launch(Dispatchers.IO) {
            val urlRes = client.getStreamUrl(remotePath)
            if (urlRes.isFailure) {
                onError("Audio stream failed: ${urlRes.exceptionOrNull()?.localizedMessage}")
                return@launch
            }
            val url = urlRes.getOrThrow()
            withContext(Dispatchers.Main) {
                releaseMediaPlayer()
                _audioPlayer.value = AudioPlayerState(
                    fileName = item.name,
                    remotePath = remotePath,
                    streamUrl = url,
                    isPreparing = true,
                    isPlaying = false,
                    fileItem = item
                )
                try {
                    val mp = MediaPlayer().apply {
                        setAudioAttributes(
                            AudioAttributes.Builder()
                                .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC)
                                .setUsage(AudioAttributes.USAGE_MEDIA)
                                .build()
                        )
                        setDataSource(context.applicationContext, Uri.parse(url))
                        setOnPreparedListener { player ->
                            player.start()
                            _audioPlayer.update { cur ->
                                cur?.copy(
                                    isPreparing = false,
                                    isPlaying = true,
                                    durationMs = player.duration.coerceAtLeast(0),
                                    positionMs = 0
                                )
                            }
                            startAudioProgressTicker()
                        }
                        setOnCompletionListener {
                            audioProgressJob?.cancel()
                            _audioPlayer.update { cur ->
                                cur?.copy(isPlaying = false, positionMs = cur.durationMs)
                            }
                        }
                        setOnErrorListener { _, what, extra ->
                            audioProgressJob?.cancel()
                            _audioPlayer.value = null
                            onError("Audio playback error ($what/$extra)")
                            true
                        }
                        prepareAsync()
                    }
                    mediaPlayer = mp
                    onLog("🎵 Streaming audio '${item.name}'")
                } catch (e: Exception) {
                    _audioPlayer.value = null
                    onError("Failed to start audio stream: ${e.localizedMessage}")
                }
            }
        }
    }

    private fun startAudioProgressTicker() {
        audioProgressJob?.cancel()
        audioProgressJob = scope.launch(Dispatchers.Main) {
            while (isActive) {
                val mp = mediaPlayer ?: break
                runCatching {
                    _audioPlayer.update { cur ->
                        cur?.copy(
                            isPlaying = mp.isPlaying,
                            positionMs = mp.currentPosition.coerceAtLeast(0),
                            durationMs = mp.duration.coerceAtLeast(cur.durationMs)
                        )
                    }
                }
                delay(400L)
            }
        }
    }

    fun toggleAudioPlayPause() {
        val mp = mediaPlayer ?: return
        runCatching {
            if (mp.isPlaying) {
                mp.pause()
                _audioPlayer.update { it?.copy(isPlaying = false) }
            } else {
                mp.start()
                _audioPlayer.update { it?.copy(isPlaying = true) }
                startAudioProgressTicker()
            }
        }
    }

    fun seekAudioTo(positionMs: Int) {
        val mp = mediaPlayer ?: return
        runCatching {
            mp.seekTo(positionMs)
            _audioPlayer.update { it?.copy(positionMs = positionMs) }
        }
    }

    fun stopAudioPlayer() {
        releaseMediaPlayer()
        _audioPlayer.value = null
    }

    fun releaseMediaPlayer() {
        audioProgressJob?.cancel()
        audioProgressJob = null
        runCatching {
            mediaPlayer?.stop()
        }
        runCatching {
            mediaPlayer?.release()
        }
        mediaPlayer = null
    }

    fun openVideoStream(context: Context, item: FtpFileItem) {
        val client = clientProvider() ?: return
        val remotePath = remotePathForName(item.name)
        scope.launch(Dispatchers.IO) {
            _isLoadingPreview.value = true
            try {
                val urlRes = client.getStreamUrl(remotePath)
                if (urlRes.isFailure) {
                    onError("Video stream failed: ${urlRes.exceptionOrNull()?.localizedMessage}")
                    return@launch
                }
                val streamUrl = urlRes.getOrThrow()
                val mimeType = detectVideoMimeType(item.name)

                val queryIntent = Intent(Intent.ACTION_VIEW).apply {
                    setDataAndType(Uri.parse(streamUrl), mimeType)
                }
                val pm = context.packageManager

                @Suppress("DEPRECATION")
                val resolved = pm.queryIntentActivities(queryIntent, 0)
                val players = resolved.map { ri ->
                    val pkg = ri.activityInfo.packageName
                    val act = ri.activityInfo.name
                    val label = ri.loadLabel(pm).toString()
                    val recommended = pkg == "org.videolan.vlc" || pkg == "is.xyz.mpv"
                    VideoPlayerOption(pkg, act, label, recommended)
                }.sortedByDescending { it.isRecommended }

                withContext(Dispatchers.Main) {
                    if (players.size == 1) {
                        launchExternalVideo(context, streamUrl, mimeType, item.name, players.first())
                    } else if (players.isNotEmpty()) {
                        _videoChooser.value = VideoChooserState(
                            fileName = item.name,
                            streamUrl = streamUrl,
                            mimeType = mimeType,
                            players = players,
                            fileItem = item
                        )
                    } else {
                        // Fallback generic chooser
                        launchExternalVideo(context, streamUrl, mimeType, item.name, null)
                    }
                }
            } finally {
                _isLoadingPreview.value = false
            }
        }
    }

    fun launchExternalVideo(
        context: Context,
        streamUrl: String,
        mimeType: String,
        title: String,
        option: VideoPlayerOption?
    ) {
        _videoChooser.value = null
        try {
            val intent = Intent(Intent.ACTION_VIEW).apply {
                setDataAndType(Uri.parse(streamUrl), mimeType)
                putExtra(Intent.EXTRA_TITLE, title)
                putExtra("title", title)
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                if (option != null) {
                    setClassName(option.packageName, option.activityName)
                }
            }
            if (option != null) {
                context.startActivity(intent)
            } else {
                val chooser = Intent.createChooser(intent, "Stream '$title' with").apply {
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                }
                context.startActivity(chooser)
            }
            onLog("🎬 Streaming video '$title' via ${option?.label ?: "external player"}")
        } catch (e: Exception) {
            onError("No video player found (install VLC or mpv): ${e.localizedMessage}")
        }
    }

    fun dismissImagePreview() {
        _imagePreview.value = null
    }

    fun dismissTextPreview() {
        _textPreview.value = null
    }

    fun dismissVideoChooser() {
        _videoChooser.value = null
    }

    fun dismissAllPreviews() {
        stopAudioPlayer()
        dismissImagePreview()
        dismissTextPreview()
        dismissVideoChooser()
    }
}
