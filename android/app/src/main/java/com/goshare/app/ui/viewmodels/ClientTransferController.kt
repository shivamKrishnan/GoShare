package com.goshare.app.ui.viewmodels

import android.content.Context
import android.net.Uri
import com.goshare.app.bridge.FtpBridgeWrapper
import com.goshare.app.bridge.FtpFileItem
import com.goshare.app.data.ClientProfile
import com.goshare.app.data.ClientSettings
import com.goshare.app.data.ConflictPolicy
import com.goshare.app.utils.IncomingSharePayload
import com.goshare.app.utils.ShareIntentHelper
import com.goshare.app.utils.StoragePermissionHelper
import com.goshare.app.utils.TransferNotificationHelper
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileOutputStream
import java.util.Locale
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

internal class ClientTransferController(
    private val scope: CoroutineScope,
    private val navMutex: Mutex,
    private val clientProvider: () -> FtpBridgeWrapper.NativeFtpClient?,
    private val currentPath: StateFlow<String>,
    private val protocol: StateFlow<String>,
    private val clientSettings: StateFlow<ClientSettings>,
    private val connectionStatus: StateFlow<FtpClientViewModel.ConnectionStatus>,
    private val onEnsureInitialized: (Context) -> Unit,
    private val onConnectProfileForShare: suspend (ClientProfile) -> Boolean,
    private val onRefreshFiles: () -> Unit,
    private val onStatus: (String) -> Unit,
    private val onError: (String) -> Unit,
    private val onLog: (String) -> Unit
) {
    private val maxScanDepth = 32

    private val _currentTransferFileName = MutableStateFlow<String?>(null)
    val currentTransferFileName: StateFlow<String?> = _currentTransferFileName.asStateFlow()

    private val _transferProgress = MutableStateFlow<Float?>(null)
    val transferProgress: StateFlow<Float?> = _transferProgress.asStateFlow()

    private val _transferQueue = MutableStateFlow<List<TransferQueueItem>>(emptyList())
    val transferQueue: StateFlow<List<TransferQueueItem>> = _transferQueue.asStateFlow()

    private val _conflictPrompt = MutableStateFlow<ConflictPromptState?>(null)
    val conflictPrompt: StateFlow<ConflictPromptState?> = _conflictPrompt.asStateFlow()
    private var conflictDeferred: CompletableDeferred<Pair<ConflictResolution, Boolean>>? = null

    private val _selectedQueueFilter = MutableStateFlow(QueueFilter.ALL)
    val selectedQueueFilter: StateFlow<QueueFilter> = _selectedQueueFilter.asStateFlow()

    private val _isQueueRunning = MutableStateFlow(false)
    val isQueueRunning: StateFlow<Boolean> = _isQueueRunning.asStateFlow()

    val isDownloading: StateFlow<Boolean> = _transferQueue.map { q -> q.any { it.status == QueueStatus.DOWNLOADING } }
        .stateIn(scope, SharingStarted.Eagerly, false)
    val isUploading: StateFlow<Boolean> = _transferQueue.map { q -> q.any { it.status == QueueStatus.UPLOADING } }
        .stateIn(scope, SharingStarted.Eagerly, false)

    private var queueJob: Job? = null

    @Volatile
    private var pauseRequestedForId: String? = null

    @Volatile
    private var cancelRequestedForId: String? = null

    @Volatile
    private var pauseQueueRequested: Boolean = false

    fun setQueueFilter(filter: QueueFilter) {
        _selectedQueueFilter.value = filter
    }

    fun startQueue(context: Context) {
        // Resume any paused items when user taps Start/Resume Queue
        _transferQueue.update { q ->
            q.map { if (it.status == QueueStatus.PAUSED) it.copy(status = QueueStatus.QUEUED) else it }
        }
        startQueueProcessing(context)
    }

    fun pauseQueue() {
        pauseQueueRequested = true
        _isQueueRunning.value = false
        val active = _transferQueue.value.firstOrNull {
            it.status == QueueStatus.DOWNLOADING || it.status == QueueStatus.UPLOADING
        }
        if (active != null) {
            pauseRequestedForId = active.id
            clientProvider()?.cancelActiveTransfer()
        }
    }

    fun pauseTransferItem(id: String) {
        val item = _transferQueue.value.find { it.id == id } ?: return
        when (item.status) {
            QueueStatus.DOWNLOADING, QueueStatus.UPLOADING -> {
                pauseRequestedForId = id
                clientProvider()?.cancelActiveTransfer()
            }

            QueueStatus.QUEUED -> {
                _transferQueue.update { list ->
                    list.map { if (it.id == id) it.copy(status = QueueStatus.PAUSED) else it }
                }
            }

            else -> {}
        }
    }

    fun resumeTransferItem(context: Context, id: String) {
        _transferQueue.update { list ->
            list.map {
                if (it.id == id && (it.status == QueueStatus.PAUSED || it.status == QueueStatus.FAILED)) {
                    it.copy(status = QueueStatus.QUEUED, errorMessage = null)
                } else it
            }
        }
        startQueueProcessing(context)
    }

    fun cancelTransferItem(id: String) {
        val item = _transferQueue.value.find { it.id == id }
        if (item != null && (item.status == QueueStatus.DOWNLOADING || item.status == QueueStatus.UPLOADING)) {
            cancelRequestedForId = id
            clientProvider()?.cancelActiveTransfer()
        }
        if (item != null && !item.isUpload && item.localPath.isNotEmpty()) {
            runCatching { File("${item.localPath}.part").delete() }
        }
        _transferQueue.update { it.filterNot { q -> q.id == id } }
    }

    fun clearFinishedTransfers() {
        _transferQueue.value = _transferQueue.value.filter { it.status != QueueStatus.COMPLETED }
    }

    fun clearCompletedQueue() {
        _transferQueue.value = _transferQueue.value.filter {
            it.status == QueueStatus.QUEUED ||
                    it.status == QueueStatus.PAUSED ||
                    it.status == QueueStatus.DOWNLOADING ||
                    it.status == QueueStatus.UPLOADING
        }
    }

    fun cancelQueue() {
        pauseQueueRequested = true
        _isQueueRunning.value = false
        clientProvider()?.cancelActiveTransfer()
        _transferQueue.value.forEach {
            if (!it.isUpload && it.localPath.isNotEmpty()) {
                runCatching { File("${it.localPath}.part").delete() }
            }
        }
        _transferQueue.value = emptyList()
        _currentTransferFileName.value = null
        _transferProgress.value = null
    }

    fun retryFailedTransfers(context: Context) {
        val currentQueue = _transferQueue.value
        if (currentQueue.none { it.status == QueueStatus.FAILED }) return
        _transferQueue.value = currentQueue.map {
            if (it.status == QueueStatus.FAILED) it.copy(status = QueueStatus.QUEUED, errorMessage = null) else it
        }
        startQueueProcessing(context)
    }

    fun downloadFolder(context: Context, item: FtpFileItem) {
        scope.launch(Dispatchers.IO) {
            val client = clientProvider()
            if (client == null) {
                onError("Cannot download folder: Client disconnected")
                return@launch
            }

            val baseDir = clientSettings.value.downloadDirectory.ifEmpty {
                context.getExternalFilesDir(null)?.absolutePath ?: context.filesDir.absolutePath
            }
            val localFolder = File(baseDir, item.name)
            localFolder.mkdirs()

            val cur = currentPath.value
            val remoteFolder = if (cur == "/" || cur.isEmpty()) "/${item.name}" else "${cur.trimEnd('/')}/${item.name}"

            onStatus("Scanning folder '${item.name}'...")
            onLog("📁 Scanning folder '$remoteFolder' recursively for download...")

            val collectedQueue = mutableListOf<TransferQueueItem>()
            val visitedDirs = mutableSetOf<String>()

            suspend fun scanRecursive(remoteDir: String, localDir: File, depth: Int) {
                if (depth > maxScanDepth) return
                val normDir = remoteDir.trimEnd('/').ifEmpty { "/" }
                if (!visitedDirs.add(normDir)) return

                localDir.mkdirs()
                val res = client.listFiles(remoteDir)
                val entries = res.getOrNull() ?: emptyList()
                for (entry in entries) {
                    if (entry.name.isBlank() || entry.name == "." || entry.name == "..") continue
                    val childRemote =
                        if (remoteDir == "/") "/${entry.name}" else "${remoteDir.trimEnd('/')}/${entry.name}"
                    val childLocal = File(localDir, entry.name)
                    if (entry.isDirectory) {
                        childLocal.mkdirs()
                        scanRecursive(childRemote, childLocal, depth + 1)
                    } else {
                        collectedQueue.add(
                            TransferQueueItem(
                                item = entry,
                                isUpload = false,
                                status = QueueStatus.QUEUED,
                                remotePath = childRemote,
                                localPath = childLocal.absolutePath,
                                totalBytes = entry.size
                            )
                        )
                    }
                }
            }

            try {
                scanRecursive(remoteFolder, localFolder, 0)
                if (collectedQueue.isEmpty()) {
                    onLog("📁 Folder '${item.name}' is empty (created local folder at ${localFolder.absolutePath})")
                    onStatus("Folder '${item.name}' is empty")
                } else {
                    onLog("📋 Added ${collectedQueue.size} files from folder '${item.name}' to download queue")
                    onStatus("Queued ${collectedQueue.size} files from folder '${item.name}'")
                    _transferQueue.value = _transferQueue.value + collectedQueue
                    startQueueProcessing(context)
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                onLog("❌ Failed scanning folder '${item.name}': ${e.localizedMessage}")
                onError("Folder scan failed: ${e.localizedMessage}")
            }
        }
    }

    fun downloadFolderAsZip(context: Context, item: FtpFileItem) {
        scope.launch(Dispatchers.IO) {
            val client = clientProvider()
            if (client == null) {
                onError("Cannot download folder: Client disconnected")
                return@launch
            }

            val baseDir = clientSettings.value.downloadDirectory.ifEmpty {
                context.getExternalFilesDir(null)?.absolutePath ?: context.filesDir.absolutePath
            }
            val zipFile = File(baseDir, "${item.name}.zip")
            val cur = currentPath.value
            val remoteFolder = if (cur == "/" || cur.isEmpty()) "/${item.name}" else "${cur.trimEnd('/')}/${item.name}"

            onStatus("Preparing ZIP for '${item.name}'...")
            onLog("📦 Scanning folder '$remoteFolder' recursively to build ZIP...")

            data class ZipItem(val remotePath: String, val entryPath: String)

            val filesToZip = mutableListOf<ZipItem>()
            val visitedDirs = mutableSetOf<String>()

            suspend fun scanZip(remoteDir: String, prefix: String, depth: Int) {
                if (depth > maxScanDepth) return
                val normDir = remoteDir.trimEnd('/').ifEmpty { "/" }
                if (!visitedDirs.add(normDir)) return

                val res = client.listFiles(remoteDir)
                val entries = res.getOrNull() ?: emptyList()
                for (entry in entries) {
                    if (entry.name.isBlank() || entry.name == "." || entry.name == "..") continue
                    val childRemote =
                        if (remoteDir == "/") "/${entry.name}" else "${remoteDir.trimEnd('/')}/${entry.name}"
                    val childRelative = if (prefix.isEmpty()) entry.name else "$prefix/${entry.name}"
                    if (entry.isDirectory) {
                        scanZip(childRemote, childRelative, depth + 1)
                    } else {
                        filesToZip.add(ZipItem(childRemote, childRelative))
                    }
                }
            }

            try {
                scanZip(remoteFolder, item.name, 0)
                if (filesToZip.isEmpty()) {
                    onLog("📁 Folder '${item.name}' is empty. Nothing to zip.")
                    onStatus("Folder '${item.name}' is empty")
                    return@launch
                }

                onLog("📦 Creating '${zipFile.name}' (${filesToZip.size} files)...")
                _currentTransferFileName.value = zipFile.name
                _isQueueRunning.value = true

                val startTime = System.currentTimeMillis()
                var totalBytes = 0L
                val tempDir = File(context.cacheDir, "zip_temp_${System.currentTimeMillis()}").apply { mkdirs() }

                ZipOutputStream(FileOutputStream(zipFile)).use { zos ->
                    for ((index, fileItem) in filesToZip.withIndex()) {
                        val tempChunk = File(tempDir, "entry_$index.tmp")
                        val dlRes = client.downloadFile(fileItem.remotePath, tempChunk.absolutePath, null)
                        if (dlRes.isSuccess && tempChunk.exists()) {
                            val entry = ZipEntry(fileItem.entryPath)
                            zos.putNextEntry(entry)
                            tempChunk.inputStream().use { input ->
                                input.copyTo(zos)
                            }
                            zos.closeEntry()
                            totalBytes += tempChunk.length()
                            tempChunk.delete()
                        }
                        val frac = (index + 1).toFloat() / filesToZip.size.toFloat()
                        _transferProgress.value = frac
                        val percent = (frac * 100).toInt()
                        TransferNotificationHelper.showProgressNotification(context, zipFile.name, percent, false)
                    }
                }
                tempDir.deleteRecursively()

                val elapsedSec = (System.currentTimeMillis() - startTime) / 1000.0
                val speedMB = if (elapsedSec > 0.05 && totalBytes > 0) {
                    (totalBytes.toDouble() / (1024.0 * 1024.0)) / elapsedSec
                } else 0.0

                onLog(
                    "✅ Downloaded folder '${item.name}' as '${zipFile.name}' within ${
                        String.format(
                            Locale.US,
                            "%.2f",
                            elapsedSec
                        )
                    }s (${String.format(Locale.US, "%.2f MB/s", speedMB)}, $totalBytes bytes)"
                )
                onStatus("Created ${zipFile.name}")
                TransferNotificationHelper.showCompletionNotification(context, zipFile.name, true, null, false)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                onLog("❌ Failed creating ZIP for '${item.name}': ${e.localizedMessage}")
                onError("ZIP download failed: ${e.localizedMessage}")
            } finally {
                _currentTransferFileName.value = null
                _transferProgress.value = null
                _isQueueRunning.value = false
            }
        }
    }

    fun queueFilesInFolder(context: Context, item: FtpFileItem) {
        scope.launch(Dispatchers.IO) {
            val client = clientProvider() ?: return@launch
            val cur = currentPath.value
            val remoteFolder = if (cur == "/" || cur.isEmpty()) "/${item.name}" else "${cur.trimEnd('/')}/${item.name}"
            val baseDir = clientSettings.value.downloadDirectory.ifEmpty {
                context.getExternalFilesDir(null)?.absolutePath ?: context.filesDir.absolutePath
            }
            val targetDir = File(baseDir, item.name).apply { mkdirs() }

            val res = client.listFiles(remoteFolder)
            val entries = res.getOrNull() ?: emptyList()
            val fileEntries = entries.filter { !it.isDirectory && it.name != "." && it.name != ".." }

            if (fileEntries.isEmpty()) {
                onLog("ℹ️ No immediate files inside folder '${item.name}' to queue")
                onStatus("No files in '${item.name}'")
                return@launch
            }

            val queueItems = fileEntries.map { entry ->
                val childRemote = if (remoteFolder == "/") "/${entry.name}" else "$remoteFolder/${entry.name}"
                TransferQueueItem(
                    item = entry,
                    isUpload = false,
                    status = QueueStatus.QUEUED,
                    remotePath = childRemote,
                    localPath = File(targetDir, entry.name).absolutePath,
                    totalBytes = entry.size
                )
            }
            _transferQueue.value = _transferQueue.value + queueItems
            onLog("📋 Added ${queueItems.size} files from folder '${item.name}' to download queue")
            onStatus("Queued ${queueItems.size} files from '${item.name}'")
            startQueueProcessing(context)
        }
    }

    fun downloadItem(context: Context, item: FtpFileItem) {
        if (item.isDirectory) {
            downloadFolder(context, item)
            return
        }

        val baseDir = clientSettings.value.downloadDirectory.ifEmpty {
            context.getExternalFilesDir(null)?.absolutePath ?: context.filesDir.absolutePath
        }
        val cur = currentPath.value
        val remoteP = if (cur == "/" || cur.isEmpty()) "/${item.name}" else "${cur.trimEnd('/')}/${item.name}"
        val targetFile = File(baseDir, item.name)

        val queueItem = TransferQueueItem(
            item = item,
            isUpload = false,
            status = QueueStatus.QUEUED,
            remotePath = remoteP,
            localPath = targetFile.absolutePath,
            totalBytes = item.size
        )
        _transferQueue.value = _transferQueue.value + queueItem
        onStatus("Added '${item.name}' to download queue")
        startQueueProcessing(context)
    }

    fun enqueueItemsForDownload(context: Context, itemsToQueue: List<FtpFileItem>) {
        if (itemsToQueue.isEmpty()) return

        val filesOnly = itemsToQueue.filter { !it.isDirectory }
        val foldersOnly = itemsToQueue.filter { it.isDirectory }

        val baseDir = clientSettings.value.downloadDirectory.ifEmpty {
            context.getExternalFilesDir(null)?.absolutePath ?: context.filesDir.absolutePath
        }
        val cur = currentPath.value

        val fileEntries = filesOnly.map { fileItem ->
            val remoteP =
                if (cur == "/" || cur.isEmpty()) "/${fileItem.name}" else "${cur.trimEnd('/')}/${fileItem.name}"
            val localF = File(baseDir, fileItem.name)
            TransferQueueItem(
                item = fileItem,
                isUpload = false,
                status = QueueStatus.QUEUED,
                remotePath = remoteP,
                localPath = localF.absolutePath,
                totalBytes = fileItem.size
            )
        }

        if (fileEntries.isNotEmpty()) {
            _transferQueue.value = _transferQueue.value + fileEntries
        }

        for (folder in foldersOnly) {
            downloadFolder(context, folder)
        }

        if (fileEntries.isNotEmpty()) {
            onStatus("Added ${fileEntries.size} files to transfer queue")
            startQueueProcessing(context)
        }
    }

    // --- Conflict Resolution Helpers ---

    fun resolveConflict(resolution: ConflictResolution, applyToAll: Boolean) {
        _conflictPrompt.value = null
        conflictDeferred?.complete(resolution to applyToAll)
        conflictDeferred = null
    }

    private suspend fun askConflictResolution(
        itemName: String,
        isUpload: Boolean,
        existingSize: Long,
        incomingSize: Long,
        remotePath: String,
        localPath: String
    ): Pair<ConflictResolution, Boolean> {
        val deferred = CompletableDeferred<Pair<ConflictResolution, Boolean>>()
        conflictDeferred = deferred
        _conflictPrompt.value = ConflictPromptState(
            itemName = itemName,
            isUpload = isUpload,
            existingSize = existingSize,
            incomingSize = incomingSize,
            remotePath = remotePath,
            localPath = localPath
        )
        return deferred.await()
    }

    private fun generateUniqueLocalFile(file: File): File {
        val parent = file.parentFile ?: return file
        val name = file.name
        val dotIdx = name.lastIndexOf('.')
        val base = if (dotIdx > 0) name.substring(0, dotIdx) else name
        val ext = if (dotIdx > 0) name.substring(dotIdx) else ""
        for (i in 1..999) {
            val candidate = File(parent, "$base ($i)$ext")
            val partCandidate = File("${candidate.absolutePath}.part")
            if (!candidate.exists() && !partCandidate.exists()) {
                return candidate
            }
        }
        return File(parent, "${base}_${System.currentTimeMillis()}$ext")
    }

    private fun generateUniqueRemotePath(client: FtpBridgeWrapper.NativeFtpClient, remotePath: String): String {
        val slashIdx = remotePath.lastIndexOf('/')
        val dir = if (slashIdx >= 0) remotePath.substring(0, slashIdx) else ""
        val name = if (slashIdx >= 0) remotePath.substring(slashIdx + 1) else remotePath
        val dotIdx = name.lastIndexOf('.')
        val base = if (dotIdx > 0) name.substring(0, dotIdx) else name
        val ext = if (dotIdx > 0) name.substring(dotIdx) else ""
        for (i in 1..999) {
            val candidateName = "$base ($i)$ext"
            val candidate = if (dir.isEmpty()) "/$candidateName" else "$dir/$candidateName"
            val stat = client.remoteStat(candidate).getOrNull()
            if (stat == null || !stat.exists) {
                return candidate
            }
        }
        return if (dir.isEmpty()) "/${base}_${System.currentTimeMillis()}$ext" else "$dir/${base}_${System.currentTimeMillis()}$ext"
    }

    fun startQueueProcessing(context: Context) {
        if (queueJob?.isActive == true) return
        pauseQueueRequested = false

        queueJob = scope.launch(Dispatchers.IO) {
            _isQueueRunning.value = true
            val baseDir = clientSettings.value.downloadDirectory.ifEmpty {
                context.getExternalFilesDir(null)?.absolutePath ?: context.filesDir.absolutePath
            }
            var sessionConflictOverride: ConflictResolution? = null

            try {
                while (isActive && !pauseQueueRequested) {
                    val queue = _transferQueue.value
                    val nextIndex = queue.indexOfFirst { it.status == QueueStatus.QUEUED }
                    if (nextIndex == -1) break

                    val current = queue[nextIndex]
                    val currentId = current.id

                    val client = clientProvider()
                    if (client == null) {
                        _transferQueue.update { list ->
                            list.map {
                                if (it.id == currentId) it.copy(
                                    status = QueueStatus.FAILED,
                                    errorMessage = "Disconnected"
                                ) else it
                            }
                        }
                        TransferNotificationHelper.showCompletionNotification(
                            context,
                            current.item.name,
                            false,
                            "Disconnected",
                            current.isUpload
                        )
                        break
                    }

                    val curDir = currentPath.value
                    var effectiveRemotePath = current.remotePath.ifEmpty {
                        if (curDir == "/" || curDir.isEmpty()) "/${current.item.name}" else "${curDir.trimEnd('/')}/${current.item.name}"
                    }
                    var effectiveLocalFile = if (current.localPath.isNotEmpty()) {
                        File(current.localPath)
                    } else {
                        File(baseDir, current.item.name)
                    }
                    effectiveLocalFile.parentFile?.mkdirs()

                    var resumeFrom = 0L
                    val partFile = File("${effectiveLocalFile.absolutePath}.part")

                    if (!current.isUpload) {
                        if (partFile.exists() && partFile.length() > 0) {
                            resumeFrom = partFile.length()
                        } else if (effectiveLocalFile.exists()) {
                            val policy = clientSettings.value.conflictPolicy
                            val resolution = sessionConflictOverride ?: when (policy) {
                                ConflictPolicy.OVERWRITE -> ConflictResolution.OVERWRITE
                                ConflictPolicy.SKIP -> ConflictResolution.SKIP
                                ConflictPolicy.KEEP_BOTH -> ConflictResolution.KEEP_BOTH
                                ConflictPolicy.ASK -> {
                                    val (chosen, applyAll) = askConflictResolution(
                                        itemName = current.item.name,
                                        isUpload = false,
                                        existingSize = effectiveLocalFile.length(),
                                        incomingSize = current.item.size,
                                        remotePath = effectiveRemotePath,
                                        localPath = effectiveLocalFile.absolutePath
                                    )
                                    if (applyAll) sessionConflictOverride = chosen
                                    chosen
                                }
                            }
                            when (resolution) {
                                ConflictResolution.SKIP -> {
                                    onLog("⏭️ Skipped existing local file '${effectiveLocalFile.name}'")
                                    _transferQueue.update { list ->
                                        list.map {
                                            if (it.id == currentId) it.copy(
                                                status = QueueStatus.COMPLETED,
                                                errorMessage = "Skipped (exists)"
                                            ) else it
                                        }
                                    }
                                    continue
                                }

                                ConflictResolution.KEEP_BOTH -> {
                                    effectiveLocalFile = generateUniqueLocalFile(effectiveLocalFile)
                                    _transferQueue.update { list ->
                                        list.map {
                                            if (it.id == currentId) it.copy(localPath = effectiveLocalFile.absolutePath) else it
                                        }
                                    }
                                }

                                ConflictResolution.OVERWRITE -> {}
                            }
                        }
                    } else {
                        val remoteStat = client.remoteStat(effectiveRemotePath).getOrNull()
                        val localLen = effectiveLocalFile.length()
                        if (current.bytesTransferred > 0 && remoteStat != null && remoteStat.exists && !remoteStat.isDir && remoteStat.size in 1 until localLen) {
                            resumeFrom = remoteStat.size
                        } else if (remoteStat != null && remoteStat.exists && !remoteStat.isDir) {
                            val policy = clientSettings.value.conflictPolicy
                            val resolution = sessionConflictOverride ?: when (policy) {
                                ConflictPolicy.OVERWRITE -> ConflictResolution.OVERWRITE
                                ConflictPolicy.SKIP -> ConflictResolution.SKIP
                                ConflictPolicy.KEEP_BOTH -> ConflictResolution.KEEP_BOTH
                                ConflictPolicy.ASK -> {
                                    val (chosen, applyAll) = askConflictResolution(
                                        itemName = current.item.name,
                                        isUpload = true,
                                        existingSize = remoteStat.size,
                                        incomingSize = localLen,
                                        remotePath = effectiveRemotePath,
                                        localPath = effectiveLocalFile.absolutePath
                                    )
                                    if (applyAll) sessionConflictOverride = chosen
                                    chosen
                                }
                            }
                            when (resolution) {
                                ConflictResolution.SKIP -> {
                                    onLog("⏭️ Skipped existing remote file '${current.item.name}'")
                                    _transferQueue.update { list ->
                                        list.map {
                                            if (it.id == currentId) it.copy(
                                                status = QueueStatus.COMPLETED,
                                                errorMessage = "Skipped (exists)"
                                            ) else it
                                        }
                                    }
                                    continue
                                }

                                ConflictResolution.KEEP_BOTH -> {
                                    effectiveRemotePath = generateUniqueRemotePath(client, effectiveRemotePath)
                                    _transferQueue.update { list ->
                                        list.map {
                                            if (it.id == currentId) it.copy(remotePath = effectiveRemotePath) else it
                                        }
                                    }
                                }

                                ConflictResolution.OVERWRITE -> {}
                            }
                        }
                    }

                    val activePartFile = File("${effectiveLocalFile.absolutePath}.part")
                    val activeStatus = if (current.isUpload) QueueStatus.UPLOADING else QueueStatus.DOWNLOADING
                    _transferQueue.update { list ->
                        list.map {
                            if (it.id == currentId) it.copy(
                                status = activeStatus,
                                errorMessage = null,
                                bytesTransferred = resumeFrom
                            ) else it
                        }
                    }

                    _currentTransferFileName.value = effectiveLocalFile.name
                    val expectedTotal = if (current.isUpload) effectiveLocalFile.length() else current.item.size
                    _transferProgress.value =
                        if (expectedTotal > 0) (resumeFrom.toFloat() / expectedTotal.toFloat()).coerceIn(0f, 1f) else 0f
                    TransferNotificationHelper.showProgressNotification(
                        context,
                        effectiveLocalFile.name,
                        0,
                        current.isUpload
                    )

                    var lastQueueProgressUpdate = 0L
                    val progressCallback: (Long, Long) -> Unit = { transferred, total ->
                        if (total > 0) {
                            val frac = (transferred.toFloat() / total.toFloat()).coerceIn(0f, 1f)
                            _transferProgress.value = frac
                            val percent = (frac * 100).toInt()
                            TransferNotificationHelper.showProgressNotification(
                                context,
                                effectiveLocalFile.name,
                                percent,
                                current.isUpload
                            )
                        } else {
                            _transferProgress.value = null
                            TransferNotificationHelper.showProgressNotification(
                                context,
                                effectiveLocalFile.name,
                                0,
                                current.isUpload
                            )
                        }
                        val now = System.currentTimeMillis()
                        if (now - lastQueueProgressUpdate >= 350L || (total > 0 && transferred >= total)) {
                            lastQueueProgressUpdate = now
                            _transferQueue.update { list ->
                                list.map {
                                    if (it.id == currentId) {
                                        it.copy(
                                            bytesTransferred = transferred,
                                            totalBytes = if (total > 0) total else it.totalBytes
                                        )
                                    } else it
                                }
                            }
                        }
                    }

                    val protoUpper = protocol.value.uppercase()
                    val actionCapital = if (current.isUpload) "File upload" else "File download"
                    val startTime = System.currentTimeMillis()
                    val resumeNote = if (resumeFrom > 0) " (resuming from $resumeFrom bytes)" else ""
                    onLog("▶️ [$protoUpper] $actionCapital '${effectiveLocalFile.name}' started$resumeNote")

                    val result = if (current.isUpload) {
                        client.uploadFileFrom(
                            effectiveLocalFile.absolutePath,
                            effectiveRemotePath,
                            resumeFrom,
                            progressCallback
                        )
                    } else {
                        client.downloadFileFrom(
                            effectiveRemotePath,
                            activePartFile.absolutePath,
                            resumeFrom,
                            progressCallback
                        )
                    }

                    val elapsedMs = System.currentTimeMillis() - startTime
                    val elapsedSec = elapsedMs / 1000.0
                    val fileBytes = if (current.isUpload) effectiveLocalFile.length() else current.item.size
                    val transferredDelta = (fileBytes - resumeFrom).coerceAtLeast(0L)
                    val speedMB = if (elapsedSec > 0.05 && transferredDelta > 0) {
                        (transferredDelta.toDouble() / (1024.0 * 1024.0)) / elapsedSec
                    } else 0.0
                    val speedStr = String.format(Locale.US, "%.2f MB/s", speedMB)

                    val wasPaused = pauseRequestedForId == currentId || pauseQueueRequested
                    val wasCanceled = cancelRequestedForId == currentId
                    if (pauseRequestedForId == currentId) pauseRequestedForId = null
                    if (cancelRequestedForId == currentId) cancelRequestedForId = null

                    if (result.isSuccess) {
                        if (!current.isUpload && activePartFile.exists()) {
                            if (effectiveLocalFile.exists()) {
                                effectiveLocalFile.delete()
                            }
                            if (!activePartFile.renameTo(effectiveLocalFile)) {
                                activePartFile.copyTo(effectiveLocalFile, overwrite = true)
                                activePartFile.delete()
                            }
                        }
                        onLog(
                            "✅ [$protoUpper] $actionCapital '${effectiveLocalFile.name}' completed within ${
                                String.format(
                                    Locale.US,
                                    "%.2f",
                                    elapsedSec
                                )
                            }s ($speedStr, $fileBytes bytes)"
                        )
                        _transferQueue.update { list ->
                            list.map {
                                if (it.id == currentId) {
                                    it.copy(
                                        status = QueueStatus.COMPLETED,
                                        bytesTransferred = if (fileBytes > 0) fileBytes else it.bytesTransferred,
                                        totalBytes = if (fileBytes > 0) fileBytes else it.totalBytes,
                                        errorMessage = null
                                    )
                                } else it
                            }
                        }
                        TransferNotificationHelper.showCompletionNotification(
                            context,
                            effectiveLocalFile.name,
                            true,
                            null,
                            current.isUpload
                        )
                        if (current.isUpload) {
                            if (current.localPath.startsWith(context.cacheDir.absolutePath)) {
                                val cachedFile = File(current.localPath)
                                val parent = cachedFile.parentFile
                                cachedFile.delete()
                                if (parent != null && parent.name.startsWith("share_upload_") && parent.list()
                                        ?.isEmpty() == true
                                ) {
                                    parent.delete()
                                }
                            }
                            onRefreshFiles()
                        }
                    } else if (wasCanceled) {
                        if (!current.isUpload) {
                            runCatching { activePartFile.delete() }
                        }
                        _transferQueue.update { list -> list.filterNot { it.id == currentId } }
                    } else if (wasPaused) {
                        val savedOffset = if (!current.isUpload && activePartFile.exists()) {
                            activePartFile.length()
                        } else if (current.isUpload) {
                            client.remoteStat(effectiveRemotePath).getOrNull()?.size ?: current.bytesTransferred
                        } else {
                            current.bytesTransferred
                        }
                        onLog("⏸️ [$protoUpper] Paused '${effectiveLocalFile.name}' at $savedOffset bytes")
                        _transferQueue.update { list ->
                            list.map {
                                if (it.id == currentId) it.copy(
                                    status = QueueStatus.PAUSED,
                                    bytesTransferred = savedOffset,
                                    errorMessage = null
                                ) else it
                            }
                        }
                    } else {
                        val err = result.exceptionOrNull()?.localizedMessage ?: "Unknown error"
                        val savedOffset =
                            if (!current.isUpload && activePartFile.exists()) activePartFile.length() else current.bytesTransferred
                        onLog(
                            "❌ [$protoUpper] $actionCapital '${effectiveLocalFile.name}' failed after ${
                                String.format(
                                    Locale.US,
                                    "%.2f",
                                    elapsedSec
                                )
                            }s: $err"
                        )
                        _transferQueue.update { list ->
                            list.map {
                                if (it.id == currentId) it.copy(
                                    status = QueueStatus.FAILED,
                                    bytesTransferred = savedOffset,
                                    errorMessage = err
                                ) else it
                            }
                        }
                        TransferNotificationHelper.showCompletionNotification(
                            context,
                            effectiveLocalFile.name,
                            false,
                            err,
                            current.isUpload
                        )
                    }
                }
            } finally {
                _currentTransferFileName.value = null
                _transferProgress.value = null
                _isQueueRunning.value = false
                pauseQueueRequested = false
                queueJob = null
            }
        }
    }

    fun uploadFromUri(context: Context, uri: Uri) {
        scope.launch(Dispatchers.IO) {
            val client = clientProvider()
            if (client == null) {
                onError("Client disconnected")
                return@launch
            }

            var fileName = "upload_${System.currentTimeMillis()}"
            context.contentResolver.query(uri, null, null, null, null)?.use { cursor ->
                val nameIndex = cursor.getColumnIndex(android.provider.OpenableColumns.DISPLAY_NAME)
                if (nameIndex != -1 && cursor.moveToFirst()) {
                    fileName = cursor.getString(nameIndex)
                }
            }

            val tempFile = File(context.cacheDir, "up_${System.currentTimeMillis()}_$fileName")
            try {
                context.contentResolver.openInputStream(uri)?.use { input ->
                    FileOutputStream(tempFile).use { output ->
                        input.copyTo(output)
                    }
                }
            } catch (e: Exception) {
                onError("Failed to read local file: ${e.localizedMessage}")
                return@launch
            }

            val curDir = currentPath.value
            val remotePath = if (curDir == "/" || curDir.isEmpty()) "/$fileName" else "${curDir.trimEnd('/')}/$fileName"

            val queueItem = TransferQueueItem(
                item = FtpFileItem(
                    name = fileName,
                    type = "file",
                    size = tempFile.length(),
                    modified = System.currentTimeMillis() / 1000
                ),
                isUpload = true,
                status = QueueStatus.QUEUED,
                remotePath = remotePath,
                localPath = tempFile.absolutePath,
                totalBytes = tempFile.length()
            )

            _transferQueue.value = _transferQueue.value + queueItem
            onStatus("Added '$fileName' to upload queue")
            onLog("[VERBOSE] 📋 Added '$fileName' to upload queue")
            startQueueProcessing(context)
        }
    }

    fun uploadFolderFromUri(context: Context, treeUri: Uri) {
        scope.launch(Dispatchers.IO) {
            val client = clientProvider()
            if (client == null) {
                onError("Cannot upload folder: Client disconnected")
                return@launch
            }

            val realPath = StoragePermissionHelper.getRealPathFromTreeUri(treeUri)
            val folder = if (realPath != null) File(realPath) else null

            if (folder != null && folder.exists() && folder.isDirectory) {
                val folderName = folder.name
                val curDir = currentPath.value
                val targetRemoteBase =
                    if (curDir == "/" || curDir.isEmpty()) "/$folderName" else "${curDir.trimEnd('/')}/$folderName"

                onStatus("Scanning folder '$folderName'...")
                onLog("📁 Scanning local folder '${folder.absolutePath}' for upload...")

                val uploadItems = mutableListOf<TransferQueueItem>()

                fun scanLocalDir(localDir: File, remoteDir: String) {
                    try {
                        client.makeDir(remoteDir)
                    } catch (_: Exception) {
                    }
                    val children = localDir.listFiles() ?: return
                    for (file in children) {
                        val childRemote = "$remoteDir/${file.name}"
                        if (file.isDirectory) {
                            scanLocalDir(file, childRemote)
                        } else if (file.isFile) {
                            uploadItems.add(
                                TransferQueueItem(
                                    item = FtpFileItem(
                                        name = file.name,
                                        type = "file",
                                        size = file.length(),
                                        modified = file.lastModified() / 1000
                                    ),
                                    isUpload = true,
                                    status = QueueStatus.QUEUED,
                                    remotePath = childRemote,
                                    localPath = file.absolutePath,
                                    totalBytes = file.length()
                                )
                            )
                        }
                    }
                }

                scanLocalDir(folder, targetRemoteBase)

                if (uploadItems.isEmpty()) {
                    onLog("📁 Folder '$folderName' is empty (created remote folder at $targetRemoteBase)")
                    onStatus("Folder '$folderName' is empty")
                    onRefreshFiles()
                } else {
                    onLog("📋 Added ${uploadItems.size} files from folder '$folderName' to upload queue")
                    onStatus("Queued ${uploadItems.size} files for upload")
                    _transferQueue.value = _transferQueue.value + uploadItems
                    startQueueProcessing(context)
                }
            } else {
                onError("Could not resolve selected folder")
            }
        }
    }

    fun queueSharedPayload(
        context: Context,
        payload: IncomingSharePayload,
        targetProfile: ClientProfile? = null,
        onReady: () -> Unit = {}
    ) {
        onEnsureInitialized(context)
        val appCtx = context.applicationContext
        scope.launch(Dispatchers.IO) {
            val stagingDir = File(appCtx.cacheDir, "share_upload_${System.currentTimeMillis()}")
            val stagedFiles = try {
                ShareIntentHelper.stagePayloadToDirectory(
                    context = appCtx,
                    payload = payload,
                    targetDir = stagingDir,
                    prefixWithTimestamp = false
                )
            } catch (e: Exception) {
                stagingDir.deleteRecursively()
                onError("Failed to stage shared files: ${e.localizedMessage ?: "Unknown error"}")
                return@launch
            }

            if (stagedFiles.isEmpty()) {
                stagingDir.deleteRecursively()
                onError("No readable items found in share")
                return@launch
            }

            withContext(Dispatchers.Main) {
                onReady()
            }

            val readyToQueue = navMutex.withLock {
                if (targetProfile != null) {
                    val connected = onConnectProfileForShare(targetProfile)
                    if (!connected) {
                        stagingDir.deleteRecursively()
                        return@withLock false
                    }
                } else if (clientProvider() == null || connectionStatus.value !is FtpClientViewModel.ConnectionStatus.Connected) {
                    stagingDir.deleteRecursively()
                    onError("Client disconnected — connect or pick a saved profile")
                    return@withLock false
                }

                val curDir = currentPath.value
                val nowSec = System.currentTimeMillis() / 1000
                val newItems = stagedFiles.map { file ->
                    val remotePath = if (curDir == "/" || curDir.isEmpty()) {
                        "/${file.name}"
                    } else {
                        "${curDir.trimEnd('/')}/${file.name}"
                    }
                    TransferQueueItem(
                        item = FtpFileItem(
                            name = file.name,
                            type = "file",
                            size = file.length(),
                            modified = nowSec
                        ),
                        isUpload = true,
                        status = QueueStatus.QUEUED,
                        remotePath = remotePath,
                        localPath = file.absolutePath,
                        totalBytes = file.length()
                    )
                }

                _transferQueue.update { it + newItems }
                onStatus("Queued ${newItems.size} shared item(s) for upload")
                onLog("📋 Queued ${newItems.size} shared item(s) for upload")
                true
            }

            if (readyToQueue) {
                startQueueProcessing(appCtx)
            }
        }
    }
}
