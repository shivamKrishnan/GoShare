package com.goshare.app.ui.viewmodels

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.net.Uri
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.goshare.app.bridge.FtpBridgeWrapper
import com.goshare.app.bridge.FtpFileItem
import com.goshare.app.data.ClientProfile
import com.goshare.app.data.ClientSettings
import com.goshare.app.data.ConflictPolicy
import com.goshare.app.data.RemoteBookmark
import com.goshare.app.data.SettingsRepository
import com.goshare.app.discovery.DeviceDiscoveryManager
import com.goshare.app.discovery.DiscoveredDevice
import com.goshare.app.utils.IncomingSharePayload
import com.goshare.app.utils.LogBufferHelper
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.util.Locale
import java.util.UUID

class FtpClientViewModel : ViewModel() {

    sealed interface ConnectionStatus {
        data object Disconnected : ConnectionStatus
        data object Connecting : ConnectionStatus
        data class Connected(val host: String, val port: Int, val protocol: String = "ftp") : ConnectionStatus
    }

    private var appContext: Context? = null
    private var settingsRepo: SettingsRepository? = null
    private var discoveryManager: DeviceDiscoveryManager? = null

    private val _clientSettings = MutableStateFlow(ClientSettings())
    val clientSettings: StateFlow<ClientSettings> = _clientSettings.asStateFlow()

    private val _clientProfiles = MutableStateFlow<List<ClientProfile>>(emptyList())
    val clientProfiles: StateFlow<List<ClientProfile>> = _clientProfiles.asStateFlow()

    private val _remoteBookmarks = MutableStateFlow<List<RemoteBookmark>>(emptyList())
    val remoteBookmarks: StateFlow<List<RemoteBookmark>> = _remoteBookmarks.asStateFlow()

    private val _discoveredDevices = MutableStateFlow<List<DiscoveredDevice>>(emptyList())
    val discoveredDevices: StateFlow<List<DiscoveredDevice>> = _discoveredDevices.asStateFlow()

    private val _isScanningLan = MutableStateFlow(false)
    val isScanningLan: StateFlow<Boolean> = _isScanningLan.asStateFlow()

    private val _activeProfileId = MutableStateFlow<String?>(null)
    val activeProfileId: StateFlow<String?> = _activeProfileId.asStateFlow()

    private val _connectionStatus = MutableStateFlow<ConnectionStatus>(ConnectionStatus.Disconnected)
    val connectionStatus: StateFlow<ConnectionStatus> = _connectionStatus.asStateFlow()

    private val _protocol = MutableStateFlow("ftp") // "ftp", "sftp", "smb", "webdav"
    val protocol: StateFlow<String> = _protocol.asStateFlow()

    private val _host = MutableStateFlow("")
    val host: StateFlow<String> = _host.asStateFlow()

    private val _port = MutableStateFlow("")
    val port: StateFlow<String> = _port.asStateFlow()

    private val _shareOrPath = MutableStateFlow("")
    val shareOrPath: StateFlow<String> = _shareOrPath.asStateFlow()

    private val _username = MutableStateFlow("")
    val username: StateFlow<String> = _username.asStateFlow()

    private val _password = MutableStateFlow("")
    val password: StateFlow<String> = _password.asStateFlow()

    private val _currentPath = MutableStateFlow("/")
    val currentPath: StateFlow<String> = _currentPath.asStateFlow()

    private val _fileList = MutableStateFlow<List<FtpFileItem>>(emptyList())
    val fileList: StateFlow<List<FtpFileItem>> = _fileList.asStateFlow()

    private val _isLoading = MutableStateFlow(false)
    val isLoading: StateFlow<Boolean> = _isLoading.asStateFlow()

    private val _logs = MutableStateFlow<List<String>>(emptyList())
    val logs: StateFlow<List<String>> = _logs.asStateFlow()

    private val logTimeFormat = ThreadLocal.withInitial {
        java.text.SimpleDateFormat("HH:mm:ss", Locale.getDefault())
    }

    fun addLog(message: String) {
        val formatter = logTimeFormat.get() ?: java.text.SimpleDateFormat("HH:mm:ss", Locale.getDefault())
        val timestamp = formatter.format(java.util.Date())
        val entry = "[$timestamp] $message"
        _logs.update { LogBufferHelper.appendBounded(it, entry) }
    }

    fun clearLogs() {
        _logs.value = emptyList()
    }

    private val _statusMessage = MutableStateFlow<String?>(null)
    val statusMessage: StateFlow<String?> = _statusMessage.asStateFlow()

    private val _errorMessage = MutableStateFlow<String?>(null)
    val errorMessage: StateFlow<String?> = _errorMessage.asStateFlow()

    // Search & Sort state
    private val _searchQuery = MutableStateFlow("")
    val searchQuery: StateFlow<String> = _searchQuery.asStateFlow()

    private val _sortOrder = MutableStateFlow(FileSortOrder.NAME_ASC)
    val sortOrder: StateFlow<FileSortOrder> = _sortOrder.asStateFlow()

    val displayedFiles: StateFlow<List<FtpFileItem>> = combine(
        _fileList,
        _searchQuery,
        _sortOrder,
        _clientSettings
    ) { files, query, sort, settings ->
        filterAndSortList(files, query, sort, settings.showHiddenFiles)
    }.stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())

    val currentServerBookmarks: StateFlow<List<RemoteBookmark>> = combine(
        _remoteBookmarks,
        _connectionStatus,
        _shareOrPath
    ) { bookmarks, status, share ->
        if (status !is ConnectionStatus.Connected) {
            emptyList()
        } else {
            bookmarks.filter { it.matchesConnection(status.protocol, status.host, status.port, share) }
        }
    }.stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())

    val isCurrentPathBookmarked: StateFlow<Boolean> = combine(
        currentServerBookmarks,
        _currentPath
    ) { serverBookmarks, curPath ->
        val norm = curPath.trimEnd('/').ifEmpty { "/" }
        serverBookmarks.any { it.remotePath.trimEnd('/').ifEmpty { "/" } == norm }
    }.stateIn(viewModelScope, SharingStarted.Eagerly, false)

    // Multi-Selection state
    private val _selectedItems = MutableStateFlow<Set<String>>(emptySet())
    val selectedItems: StateFlow<Set<String>> = _selectedItems.asStateFlow()

    private val _isSelectionMode = MutableStateFlow(false)
    val isSelectionMode: StateFlow<Boolean> = _isSelectionMode.asStateFlow()

    // Active Go multi-protocol Client instance
    private var ftpClient: FtpBridgeWrapper.NativeFtpClient? = null
    private val navMutex = Mutex()
    private val maxScanDepth = 32

    private val transferController = ClientTransferController(
        scope = viewModelScope,
        navMutex = navMutex,
        clientProvider = { ftpClient },
        currentPath = _currentPath,
        protocol = _protocol,
        clientSettings = _clientSettings,
        connectionStatus = _connectionStatus,
        onEnsureInitialized = { ctx -> ensureInitialized(ctx) },
        onConnectProfileForShare = { targetProfile -> connectProfileForShareLocked(targetProfile) },
        onRefreshFiles = { refreshFilesInternal() },
        onStatus = { msg -> _statusMessage.value = msg },
        onError = { msg -> _errorMessage.value = msg },
        onLog = { msg -> addLog(msg) }
    )

    private val mediaController = ClientMediaController(
        scope = viewModelScope,
        navMutex = navMutex,
        clientProvider = { ftpClient },
        remotePathForName = { name -> copyRemotePath(name) },
        onError = { msg -> _errorMessage.value = msg },
        onLog = { msg -> addLog(msg) },
        onNavigateInto = { item -> navigateInto(item) },
        onDownloadFallback = { ctx, item -> transferController.downloadItem(ctx, item) }
    )

    // Media Preview / Streaming state
    val imagePreview: StateFlow<ImagePreviewState?> = mediaController.imagePreview
    val textPreview: StateFlow<TextPreviewState?> = mediaController.textPreview
    val audioPlayer: StateFlow<AudioPlayerState?> = mediaController.audioPlayer
    val videoChooser: StateFlow<VideoChooserState?> = mediaController.videoChooser
    val isLoadingPreview: StateFlow<Boolean> = mediaController.isLoadingPreview

    // Transfer Queue & Conflict state
    val currentTransferFileName: StateFlow<String?> = transferController.currentTransferFileName
    val transferProgress: StateFlow<Float?> = transferController.transferProgress
    val transferQueue: StateFlow<List<TransferQueueItem>> = transferController.transferQueue
    val remoteFiles: StateFlow<List<FtpFileItem>> get() = fileList
    val savedProfiles: StateFlow<List<ClientProfile>> get() = clientProfiles
    val conflictPrompt: StateFlow<ConflictPromptState?> = transferController.conflictPrompt
    val selectedQueueFilter: StateFlow<QueueFilter> = transferController.selectedQueueFilter
    val isQueueRunning: StateFlow<Boolean> = transferController.isQueueRunning
    val isDownloading: StateFlow<Boolean> = transferController.isDownloading
    val isUploading: StateFlow<Boolean> = transferController.isUploading

    val isConnected: StateFlow<Boolean> = _connectionStatus.map { it is ConnectionStatus.Connected }
        .stateIn(viewModelScope, SharingStarted.Eagerly, false)
    val isConnecting: StateFlow<Boolean> = _connectionStatus.map { it is ConnectionStatus.Connecting }
        .stateIn(viewModelScope, SharingStarted.Eagerly, false)
    val connectionError: StateFlow<String?> = errorMessage

    val shareName: StateFlow<String> = _shareOrPath.asStateFlow()
    val webdavPath: StateFlow<String> = _shareOrPath.asStateFlow()

    fun setShareName(value: String) {
        setShareOrPath(value)
    }

    fun setWebdavPath(value: String) {
        setShareOrPath(value)
    }

    fun queueUpload(uri: Uri, name: String? = null) {
        appContext?.let { uploadFromUri(it, uri) }
    }

    fun loadProfile(profile: ClientProfile) {
        applyProfile(profile)
    }

    fun refreshCurrentDirectory() = refreshFiles()

    fun changeDirectory(name: String) {
        fileList.value.find { it.name == name }?.let { navigateInto(it) }
    }

    fun setQueueFilter(filter: QueueFilter) {
        transferController.setQueueFilter(filter)
    }

    fun queueDownload(file: FtpFileItem) {
        appContext?.let { downloadItem(it, file) }
    }

    fun startQueue(context: Context? = null) {
        val ctx = context ?: appContext ?: return
        transferController.startQueue(ctx)
    }

    fun pauseQueue() {
        transferController.pauseQueue()
    }

    fun pauseTransferItem(id: String) {
        transferController.pauseTransferItem(id)
    }

    fun resumeTransferItem(context: Context? = null, id: String) {
        val ctx = context ?: appContext ?: return
        transferController.resumeTransferItem(ctx, id)
    }

    fun cancelTransferItem(id: String) {
        transferController.cancelTransferItem(id)
    }

    fun clearFinishedTransfers() {
        transferController.clearFinishedTransfers()
    }

    private var defaultsInitialized = false

    fun ensureInitialized(context: Context) {
        val appCtx = context.applicationContext
        appContext = appCtx
        val repo = SettingsRepository.getInstance(appCtx)
        settingsRepo = repo
        _clientSettings.value = repo.loadClientSettings()
        _clientProfiles.value = repo.loadClientProfiles()
        _remoteBookmarks.value = repo.loadRemoteBookmarks()
    }

    fun initDefaults(context: Context) {
        ensureInitialized(context)
        if (!defaultsInitialized && _connectionStatus.value == ConnectionStatus.Disconnected && _host.value.isEmpty()) {
            _protocol.value = "ftp"
            _host.value = ""
            _port.value = ""
            _shareOrPath.value = ""
            _username.value = ""
            _password.value = ""
        }
        defaultsInitialized = true
    }

    // --- LAN Discovery ---

    fun startLanDiscovery(context: Context) {
        ensureInitialized(context)
        if (discoveryManager == null) {
            val dm = DeviceDiscoveryManager(context.applicationContext)
            discoveryManager = dm
            viewModelScope.launch {
                dm.discoveredDevices.collect { _discoveredDevices.value = it }
            }
            viewModelScope.launch {
                dm.isScanning.collect { _isScanningLan.value = it }
            }
        }
        discoveryManager?.startScanning()
    }

    fun stopLanDiscovery() {
        discoveryManager?.stopScanning()
    }

    fun rescanLanDiscovery(context: Context) {
        startLanDiscovery(context)
        discoveryManager?.rescan()
    }

    fun applyDiscoveredDevice(device: DiscoveredDevice, autoConnect: Boolean = false) {
        _activeProfileId.value = null
        val proto = device.protocol.lowercase()
        val effectivePort = if (device.port > 0) device.port else when (proto) {
            "smb" -> 4450
            "sftp" -> 22
            "webdav" -> 8080
            else -> 21
        }
        val effectiveUser = when {
            device.username.isNotEmpty() -> device.username
            proto == "smb" -> "guest"
            else -> ""
        }
        _protocol.value = proto
        _host.value = device.host
        _port.value = effectivePort.toString()
        _shareOrPath.value = device.shareOrPath
        _username.value = effectiveUser
        _password.value = device.password
        _statusMessage.value = "Selected ${device.deviceName} (${proto.uppercase()}://${device.host}:$effectivePort)"
        if (autoConnect && _connectionStatus.value !is ConnectionStatus.Connected) {
            connect()
        }
    }

    fun updateClientSettings(settings: ClientSettings) {
        _clientSettings.value = settings
        settingsRepo?.updateClientSettings(settings)
    }

    fun setConflictPolicy(policy: ConflictPolicy) {
        updateClientSettings(_clientSettings.value.copy(conflictPolicy = policy))
    }

    fun toggleShowHiddenFiles() {
        val updated = !_clientSettings.value.showHiddenFiles
        updateClientSettings(_clientSettings.value.copy(showHiddenFiles = updated))
    }

    fun setProtocol(proto: String) {
        val lower = proto.lowercase()
        if (_protocol.value != lower) {
            _activeProfileId.value = null
        }
        _protocol.value = lower
        if (_port.value.isEmpty() || _port.value in listOf(
                "21",
                "2121",
                "22",
                "2222",
                "445",
                "4450",
                "80",
                "443",
                "8080",
                "8081"
            )
        ) {
            _port.value = when (lower) {
                "smb" -> "4450"
                "sftp" -> "22"
                "webdav" -> "8080"
                else -> "21"
            }
        }
    }

    fun setShareOrPath(value: String) {
        _shareOrPath.value = value
    }

    fun saveCurrentProfile(name: String, saveAsNew: Boolean = false) {
        val repo = settingsRepo ?: return
        val currentId = if (saveAsNew) null else _activeProfileId.value
        val proto = _protocol.value
        val hostVal = _host.value.trim()
        val defaultPort = when (proto) {
            "smb" -> 4450
            "sftp" -> 22
            "webdav" -> 8080
            else -> 21
        }
        val portVal = _port.value.trim().toIntOrNull() ?: defaultPort
        val userVal = _username.value.trim()
        val passVal = _password.value
        val shareVal = _shareOrPath.value.trim()

        if (hostVal.isEmpty()) {
            _errorMessage.value = "Please enter server Host / IP before saving profile"
            return
        }

        val profile = ClientProfile(
            id = currentId ?: UUID.randomUUID().toString(),
            name = name.trim().ifEmpty { "${proto.uppercase()} - $hostVal:$portVal" },
            protocol = proto,
            host = hostVal,
            port = portVal,
            shareOrPath = shareVal,
            username = userVal,
            password = passVal
        )
        repo.saveClientProfile(profile)
        _clientProfiles.value = repo.loadClientProfiles()
        _activeProfileId.value = profile.id
        _statusMessage.value = "Profile '${profile.name}' saved"
    }

    fun applyProfile(profile: ClientProfile, autoConnect: Boolean = false) {
        _activeProfileId.value = profile.id
        _protocol.value = profile.protocol
        _host.value = profile.host
        _port.value = profile.port.toString()
        _shareOrPath.value = profile.shareOrPath
        _username.value = profile.username
        _password.value = profile.password
        _statusMessage.value = "Selected '${profile.name}'"
        if (autoConnect && _connectionStatus.value !is ConnectionStatus.Connected) {
            connect()
        }
    }

    fun deleteProfile(profileId: String) {
        val repo = settingsRepo ?: return
        repo.deleteClientProfile(profileId)
        _clientProfiles.value = repo.loadClientProfiles()
        if (_activeProfileId.value == profileId) {
            _activeProfileId.value = null
        }
        _statusMessage.value = "Profile removed"
    }

    // --- Remote Folder Bookmarks ---

    fun toggleBookmarkCurrentFolder() {
        val repo = settingsRepo ?: return
        val status = _connectionStatus.value as? ConnectionStatus.Connected ?: return
        val cur = _currentPath.value.trimEnd('/').ifEmpty { "/" }
        val existing = _remoteBookmarks.value.find {
            it.matchesConnection(status.protocol, status.host, status.port, _shareOrPath.value) &&
                    it.remotePath.trimEnd('/').ifEmpty { "/" } == cur
        }
        if (existing != null) {
            repo.deleteRemoteBookmark(existing.id)
            _remoteBookmarks.value = repo.loadRemoteBookmarks()
            _statusMessage.value = "Removed bookmark '$cur'"
        } else {
            val folderLabel = if (cur == "/") {
                "${status.host} /"
            } else {
                cur.substringAfterLast('/').ifEmpty { cur }
            }
            val bookmark = RemoteBookmark(
                label = folderLabel,
                protocol = status.protocol,
                host = status.host,
                port = status.port,
                shareOrPath = _shareOrPath.value,
                username = _username.value,
                password = _password.value,
                remotePath = cur
            )
            repo.saveRemoteBookmark(bookmark)
            _remoteBookmarks.value = repo.loadRemoteBookmarks()
            _statusMessage.value = "Pinned bookmark '$cur'"
        }
    }

    fun deleteBookmark(bookmarkId: String) {
        val repo = settingsRepo ?: return
        repo.deleteRemoteBookmark(bookmarkId)
        _remoteBookmarks.value = repo.loadRemoteBookmarks()
        _statusMessage.value = "Bookmark removed"
    }

    fun jumpToBookmark(bookmark: RemoteBookmark) {
        viewModelScope.launch(Dispatchers.IO) {
            navMutex.withLock {
                _isLoading.value = true
                try {
                    val status = _connectionStatus.value
                    val alreadyConnectedHere = status is ConnectionStatus.Connected &&
                            bookmark.matchesConnection(status.protocol, status.host, status.port, _shareOrPath.value) &&
                            ftpClient != null

                    if (!alreadyConnectedHere) {
                        if (ftpClient != null) {
                            runCatching { ftpClient?.disconnect() }
                            ftpClient = null
                            _connectionStatus.value = ConnectionStatus.Disconnected
                        }
                        _protocol.value = bookmark.protocol
                        _host.value = bookmark.host
                        _port.value = bookmark.port.toString()
                        _shareOrPath.value = bookmark.shareOrPath
                        _username.value = bookmark.username
                        _password.value = bookmark.password

                        val ok = connectAndLoginInternal(
                            proto = bookmark.protocol.lowercase(),
                            hostVal = bookmark.host,
                            portVal = bookmark.port,
                            shareOrPathVal = bookmark.shareOrPath,
                            userVal = bookmark.username,
                            passVal = bookmark.password
                        )
                        if (!ok) return@withLock
                    }

                    val client = ftpClient ?: return@withLock
                    val res = client.changeDir(bookmark.remotePath)
                    if (res.isSuccess) {
                        _searchQuery.value = ""
                        _selectedItems.value = emptySet()
                        _isSelectionMode.value = false
                        refreshFilesInternal()
                        _statusMessage.value = "Opened bookmark ${bookmark.remotePath}"
                    } else {
                        val err = res.exceptionOrNull()?.localizedMessage ?: "Failed to open bookmark"
                        _errorMessage.value = err
                    }
                } finally {
                    _isLoading.value = false
                }
            }
        }
    }

    fun setDownloadDirectory(path: String) {
        val updated = _clientSettings.value.copy(downloadDirectory = path)
        updateClientSettings(updated)
    }

    fun setHost(value: String) {
        if (_host.value != value) {
            _activeProfileId.value = null
        }
        _host.value = value
    }

    fun setPort(value: String) {
        _port.value = value
    }

    fun setUsername(value: String) {
        _username.value = value
    }

    fun setPassword(value: String) {
        _password.value = value
    }

    fun clearMessages() {
        _statusMessage.value = null
        _errorMessage.value = null
    }

    fun setSearchQuery(query: String) {
        _searchQuery.value = query
    }

    fun setSortOrder(order: FileSortOrder) {
        _sortOrder.value = order
    }

    fun toggleSelectionMode(enabled: Boolean? = null) {
        val newMode = enabled ?: !_isSelectionMode.value
        _isSelectionMode.value = newMode
        if (!newMode) {
            _selectedItems.value = emptySet()
        }
    }

    fun toggleSelectItem(itemName: String) {
        val current = _selectedItems.value.toMutableSet()
        if (current.contains(itemName)) {
            current.remove(itemName)
        } else {
            current.add(itemName)
        }
        _selectedItems.value = current
        if (current.isNotEmpty() && !_isSelectionMode.value) {
            _isSelectionMode.value = true
        }
    }

    fun selectAll() {
        val allFiles = getFilteredAndSortedFiles().map { it.name }.toSet()
        _selectedItems.value = allFiles
        if (allFiles.isNotEmpty()) {
            _isSelectionMode.value = true
        }
    }

    fun clearSelection() {
        _selectedItems.value = emptySet()
        _isSelectionMode.value = false
    }

    fun isItemSelected(name: String): Boolean {
        return _selectedItems.value.contains(name)
    }

    fun getFilteredAndSortedFiles(): List<FtpFileItem> {
        return filterAndSortList(
            _fileList.value,
            _searchQuery.value,
            _sortOrder.value,
            _clientSettings.value.showHiddenFiles
        )
    }

    private fun filterAndSortList(
        all: List<FtpFileItem>,
        rawQuery: String,
        order: FileSortOrder,
        showHidden: Boolean
    ): List<FtpFileItem> {
        val query = rawQuery.trim()
        val visibilityFiltered = if (showHidden) all else all.filter { !it.name.startsWith(".") }
        val filtered = if (query.isEmpty()) {
            visibilityFiltered
        } else {
            visibilityFiltered.filter { it.name.contains(query, ignoreCase = true) }
        }

        val folders = filtered.filter { it.isDirectory }
        val files = filtered.filter { !it.isDirectory }

        val sortedFolders = when (order) {
            FileSortOrder.NAME_ASC -> folders.sortedBy { it.name.lowercase() }
            FileSortOrder.NAME_DESC -> folders.sortedByDescending { it.name.lowercase() }
            FileSortOrder.DATE_DESC -> folders.sortedByDescending { it.modified }
            FileSortOrder.DATE_ASC -> folders.sortedBy { it.modified }
            else -> folders.sortedBy { it.name.lowercase() }
        }

        val sortedFiles = when (order) {
            FileSortOrder.NAME_ASC -> files.sortedBy { it.name.lowercase() }
            FileSortOrder.NAME_DESC -> files.sortedByDescending { it.name.lowercase() }
            FileSortOrder.SIZE_DESC -> files.sortedByDescending { it.size }
            FileSortOrder.SIZE_ASC -> files.sortedBy { it.size }
            FileSortOrder.DATE_DESC -> files.sortedByDescending { it.modified }
            FileSortOrder.DATE_ASC -> files.sortedBy { it.modified }
            FileSortOrder.TYPE_ASC -> files.sortedWith(
                compareBy<FtpFileItem> { it.name.substringAfterLast('.', "").lowercase() }
                    .thenBy { it.name.lowercase() }
            )

            FileSortOrder.TYPE_DESC -> files.sortedWith(
                compareByDescending<FtpFileItem> { it.name.substringAfterLast('.', "").lowercase() }
                    .thenBy { it.name.lowercase() }
            )
        }

        return sortedFolders + sortedFiles
    }

    // --- Media Streaming & Previews ---

    fun classifyMediaType(fileName: String): PreviewMediaType =
        mediaController.classifyMediaType(fileName)

    fun openOrPreviewFile(context: Context, item: FtpFileItem) {
        mediaController.openOrPreviewFile(context, item)
    }

    fun toggleAudioPlayPause() {
        mediaController.toggleAudioPlayPause()
    }

    fun seekAudioTo(positionMs: Int) {
        mediaController.seekAudioTo(positionMs)
    }

    fun stopAudioPlayer() {
        mediaController.stopAudioPlayer()
    }

    fun openVideoStream(context: Context, item: FtpFileItem) {
        mediaController.openVideoStream(context, item)
    }

    fun launchExternalVideo(
        context: Context,
        streamUrl: String,
        mimeType: String,
        title: String,
        option: VideoPlayerOption?
    ) {
        mediaController.launchExternalVideo(context, streamUrl, mimeType, title, option)
    }

    fun dismissImagePreview() {
        mediaController.dismissImagePreview()
    }

    fun dismissTextPreview() {
        mediaController.dismissTextPreview()
    }

    fun dismissVideoChooser() {
        mediaController.dismissVideoChooser()
    }

    // --- Connection Lifecycle ---

    fun connect() {
        val proto = _protocol.value
        val hostVal = _host.value.trim()
        val defaultPort = when (proto) {
            "smb" -> 4450
            "sftp" -> 22
            "webdav" -> 8080
            else -> 21
        }
        val portVal = _port.value.trim().toIntOrNull() ?: defaultPort
        val userVal = _username.value.trim()
        val passVal = _password.value
        val shareOrPathVal = _shareOrPath.value.trim()

        if (hostVal.isEmpty()) {
            _errorMessage.value = "Please enter server Host / IP (e.g. 192.168.1.100)"
            return
        }

        viewModelScope.launch(Dispatchers.IO) {
            navMutex.withLock {
                connectAndLoginInternal(proto, hostVal, portVal, shareOrPathVal, userVal, passVal)
            }
        }
    }

    private fun connectProfileForShareLocked(targetProfile: ClientProfile): Boolean {
        if (ftpClient != null) {
            try {
                ftpClient?.disconnect()
            } catch (_: Throwable) {
            }
            ftpClient = null
            _connectionStatus.value = ConnectionStatus.Disconnected
            _fileList.value = emptyList()
            _currentPath.value = "/"
        }
        _activeProfileId.value = targetProfile.id
        _protocol.value = targetProfile.protocol
        _host.value = targetProfile.host
        _port.value = targetProfile.port.toString()
        _shareOrPath.value = targetProfile.shareOrPath
        _username.value = targetProfile.username
        _password.value = targetProfile.password

        return connectAndLoginInternal(
            proto = targetProfile.protocol.lowercase(),
            hostVal = targetProfile.host.trim(),
            portVal = targetProfile.port,
            shareOrPathVal = targetProfile.shareOrPath.trim(),
            userVal = targetProfile.username.trim(),
            passVal = targetProfile.password
        )
    }

    private fun connectAndLoginInternal(
        proto: String,
        hostVal: String,
        portVal: Int,
        shareOrPathVal: String,
        userVal: String,
        passVal: String
    ): Boolean {
        _isLoading.value = true
        try {
            _errorMessage.value = null
            _connectionStatus.value = ConnectionStatus.Connecting
            addLog("🔗 Connecting to ${proto.uppercase()}://$hostVal:$portVal${if (shareOrPathVal.isNotEmpty()) " (Path/Share: $shareOrPathVal)" else ""}...")

            val client = FtpBridgeWrapper.createClient()
            client.setLogListener { msg -> addLog(msg) }
            val connResult = client.connectWithProtocol(
                protocol = proto,
                host = hostVal,
                port = portVal,
                shareOrPath = shareOrPathVal,
                timeoutSeconds = _clientSettings.value.connectionTimeoutSec
            )
            if (connResult.isFailure) {
                val err = connResult.exceptionOrNull()?.localizedMessage ?: "Connection failed"
                addLog("❌ Connection failed: $err")
                _connectionStatus.value = ConnectionStatus.Disconnected
                _errorMessage.value = err
                return false
            }

            val effectiveUser = when (proto) {
                "sftp" -> if (userVal.isEmpty() || userVal.equals(
                        "anonymous",
                        ignoreCase = true
                    )
                ) "goshare" else userVal

                "smb" -> if (userVal.isEmpty()) "guest" else userVal
                else -> if (userVal.isEmpty()) "anonymous" else userVal
            }
            val loginResult = client.login(effectiveUser, passVal)
            if (loginResult.isFailure) {
                val err = loginResult.exceptionOrNull()?.localizedMessage ?: "Login failed"
                addLog("❌ Authentication failed for user '$effectiveUser': $err")
                client.disconnect()
                _connectionStatus.value = ConnectionStatus.Disconnected
                _errorMessage.value = "Login failed: $err"
                return false
            }
            val activeShareOrPath = client.getShareOrPath().ifEmpty { shareOrPathVal }
            val activePort = client.getPort().takeIf { it > 0 } ?: portVal
            if (activeShareOrPath.isNotEmpty() && _shareOrPath.value.isEmpty()) {
                _shareOrPath.value = activeShareOrPath
            }
            if (activePort != portVal) {
                _port.value = activePort.toString()
            }
            ftpClient = client
            _connectionStatus.value = ConnectionStatus.Connected(hostVal, activePort, proto)
            val shareInfo = if (activeShareOrPath.isNotEmpty()) " [$activeShareOrPath]" else ""
            addLog("✅ Connected & authenticated successfully to ${proto.uppercase()}://$hostVal:$activePort$shareInfo")
            _statusMessage.value = "Connected via ${proto.uppercase()} to $hostVal:$activePort$shareInfo"

            refreshFilesInternal()
            return true
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            val err = e.localizedMessage ?: "Unexpected connection error"
            addLog("❌ Connection error: $err")
            _connectionStatus.value = ConnectionStatus.Disconnected
            _errorMessage.value = err
            return false
        } finally {
            _isLoading.value = false
        }
    }

    fun disconnect() {
        viewModelScope.launch(Dispatchers.IO) {
            withContext(Dispatchers.Main) {
                mediaController.dismissAllPreviews()
            }
            navMutex.withLock {
                _isLoading.value = true
                try {
                    addLog("🔌 Disconnected from server")
                    ftpClient?.disconnect()
                    ftpClient = null
                    _connectionStatus.value = ConnectionStatus.Disconnected
                    _fileList.value = emptyList()
                    _selectedItems.value = emptySet()
                    _isSelectionMode.value = false
                    _searchQuery.value = ""
                    _currentPath.value = "/"
                    _statusMessage.value = "Disconnected"
                } finally {
                    _isLoading.value = false
                }
            }
        }
    }

    fun refreshFiles() {
        viewModelScope.launch(Dispatchers.IO) {
            navMutex.withLock {
                _isLoading.value = true
                try {
                    refreshFilesInternal()
                } finally {
                    _isLoading.value = false
                }
            }
        }
    }

    private fun refreshFilesInternal() {
        val client = ftpClient ?: return
        val pwdResult = client.getCurrentDir()
        if (pwdResult.isSuccess) {
            _currentPath.value = pwdResult.getOrDefault("/")
        }

        val listResult = client.listFiles()
        if (listResult.isSuccess) {
            val cleanEntries = listResult.getOrDefault(emptyList())
                .filter { it.name.isNotBlank() && it.name != "." && it.name != ".." }
                .distinctBy { it.isDirectory to it.name }
            _fileList.value = cleanEntries
        } else {
            _errorMessage.value = "Failed to list directory: ${listResult.exceptionOrNull()?.localizedMessage}"
        }
    }

    fun navigateInto(item: FtpFileItem) {
        if (!item.isDirectory) return

        viewModelScope.launch(Dispatchers.IO) {
            navMutex.withLock {
                _isLoading.value = true
                try {
                    val client = ftpClient ?: return@withLock
                    val result = client.changeDir(item.name)
                    if (result.isSuccess) {
                        addLog("[VERBOSE] 📁 Opened folder: ${item.name}")
                        _searchQuery.value = ""
                        _selectedItems.value = emptySet()
                        _isSelectionMode.value = false
                        refreshFilesInternal()
                    } else {
                        val err = result.exceptionOrNull()?.localizedMessage ?: "Unknown error"
                        addLog("❌ Cannot open folder ${item.name}: $err")
                        _errorMessage.value = "Cannot open folder: $err"
                    }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Throwable) {
                    val err = e.localizedMessage ?: "Unknown error"
                    addLog("❌ Cannot open folder ${item.name}: $err")
                    _errorMessage.value = "Cannot open folder: $err"
                } finally {
                    _isLoading.value = false
                }
            }
        }
    }

    fun navigateUp() {
        viewModelScope.launch(Dispatchers.IO) {
            navMutex.withLock {
                _isLoading.value = true
                try {
                    val client = ftpClient ?: return@withLock
                    val result = client.changeDirToParent()
                    if (result.isSuccess) {
                        addLog("[VERBOSE] 📁 Navigated up to parent directory")
                        _searchQuery.value = ""
                        _selectedItems.value = emptySet()
                        _isSelectionMode.value = false
                        refreshFilesInternal()
                    } else {
                        val err = result.exceptionOrNull()?.localizedMessage ?: "Unknown error"
                        addLog("❌ Cannot navigate up: $err")
                        _errorMessage.value = "Cannot navigate up: $err"
                    }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Throwable) {
                    val err = e.localizedMessage ?: "Unknown error"
                    addLog("❌ Cannot navigate up: $err")
                    _errorMessage.value = "Cannot navigate up: $err"
                } finally {
                    _isLoading.value = false
                }
            }
        }
    }

    fun navigateToPath(targetPath: String) {
        val normalized = targetPath.trim().ifEmpty { "/" }
        viewModelScope.launch(Dispatchers.IO) {
            navMutex.withLock {
                _isLoading.value = true
                try {
                    val client = ftpClient ?: return@withLock
                    val result = client.changeDir(normalized)
                    if (result.isSuccess) {
                        addLog("[VERBOSE] 📁 Navigated to: $normalized")
                        _searchQuery.value = ""
                        _selectedItems.value = emptySet()
                        _isSelectionMode.value = false
                        refreshFilesInternal()
                    } else {
                        val err = result.exceptionOrNull()?.localizedMessage ?: "Unknown error"
                        addLog("❌ Cannot open '$normalized': $err")
                        _errorMessage.value = "Cannot open '$normalized': $err"
                    }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Throwable) {
                    val err = e.localizedMessage ?: "Unknown error"
                    addLog("❌ Cannot open '$normalized': $err")
                    _errorMessage.value = "Cannot open '$normalized': $err"
                } finally {
                    _isLoading.value = false
                }
            }
        }
    }

    fun removeFromQueue(id: String) {
        cancelTransferItem(id)
    }

    fun makeDirectory(folderName: String) {
        createFolder(folderName)
    }

    fun createFolder(folderName: String) {
        if (folderName.isBlank()) return

        viewModelScope.launch(Dispatchers.IO) {
            navMutex.withLock {
                _isLoading.value = true
                try {
                    val client = ftpClient ?: return@withLock
                    val result = client.makeDir(folderName.trim())
                    if (result.isSuccess) {
                        addLog("📁 Created directory '${folderName.trim()}'")
                        _statusMessage.value = "Directory '$folderName' created"
                        refreshFilesInternal()
                    } else {
                        val err = result.exceptionOrNull()?.localizedMessage ?: "Unknown error"
                        addLog("❌ Failed to create directory: $err")
                        _errorMessage.value = "Failed to create directory: $err"
                    }
                } finally {
                    _isLoading.value = false
                }
            }
        }
    }

    fun deleteItem(item: FtpFileItem) {
        viewModelScope.launch(Dispatchers.IO) {
            navMutex.withLock {
                _isLoading.value = true
                try {
                    val client = ftpClient ?: return@withLock
                    val result = if (item.isDirectory) {
                        client.deleteDir(item.name)
                    } else {
                        client.deleteFile(item.name)
                    }

                    if (result.isSuccess) {
                        addLog("🗑️ Deleted ${if (item.isDirectory) "directory" else "file"} '${item.name}'")
                        _statusMessage.value = "${if (item.isDirectory) "Directory" else "File"} '${item.name}' deleted"
                        refreshFilesInternal()
                    } else {
                        val err = result.exceptionOrNull()?.localizedMessage ?: "Unknown error"
                        addLog("❌ Delete failed for '${item.name}': $err")
                        _errorMessage.value = "Delete failed: $err"
                    }
                } finally {
                    _isLoading.value = false
                }
            }
        }
    }

    fun deleteSelectedItems() {
        val selected = _selectedItems.value.toList()
        if (selected.isEmpty()) return

        viewModelScope.launch(Dispatchers.IO) {
            navMutex.withLock {
                _isLoading.value = true
                try {
                    val client = ftpClient ?: return@withLock
                    var successCount = 0
                    for (name in selected) {
                        val item = _fileList.value.find { it.name == name }
                        val res = if (item?.isDirectory == true) {
                            client.deleteDir(name)
                        } else {
                            client.deleteFile(name)
                        }
                        if (res.isSuccess) successCount++
                    }

                    addLog("🗑️ Deleted $successCount / ${selected.size} selected item(s)")
                    _selectedItems.value = emptySet()
                    _isSelectionMode.value = false
                    _statusMessage.value = "Deleted $successCount / ${selected.size} items"
                    refreshFilesInternal()
                } finally {
                    _isLoading.value = false
                }
            }
        }
    }

    fun downloadCompleteFolder(folderName: String) {
        fileList.value.find { it.name == folderName }?.let { item ->
            appContext?.let { downloadFolder(it, item) }
        }
    }

    fun downloadFolderAsZip(folderName: String) {
        fileList.value.find { it.name == folderName }?.let { item ->
            appContext?.let { downloadFolderAsZip(it, item) }
        }
    }

    fun queueFilesInFolder(folderName: String) {
        fileList.value.find { it.name == folderName }?.let { item ->
            appContext?.let { queueFilesInFolder(it, item) }
        }
    }

    fun deleteDirectory(name: String) {
        fileList.value.find { it.name == name }?.let { deleteItem(it) }
    }

    fun deleteFile(name: String) {
        fileList.value.find { it.name == name }?.let { deleteItem(it) }
    }

    fun copyRemotePath(fileName: String): String {
        val base = currentPath.value.trimEnd('/')
        return if (base.isEmpty()) "/$fileName" else "$base/$fileName"
    }

    fun downloadFolder(context: Context, item: FtpFileItem) {
        transferController.downloadFolder(context, item)
    }

    fun downloadFolderAsZip(context: Context, item: FtpFileItem) {
        transferController.downloadFolderAsZip(context, item)
    }

    fun fetchFolderProperties(folderName: String, onResult: (FolderProperties) -> Unit) {
        fileList.value.find { it.name == folderName }?.let { item ->
            fetchFolderProperties(item, onResult)
        }
    }

    fun fetchFolderProperties(item: FtpFileItem, onResult: (FolderProperties) -> Unit) {
        viewModelScope.launch(Dispatchers.IO) {
            val client = ftpClient ?: return@launch
            val cur = _currentPath.value
            val remoteFolder = if (cur == "/" || cur.isEmpty()) "/${item.name}" else "${cur.trimEnd('/')}/${item.name}"

            var totalBytes = 0L
            var fileCount = 0
            var dirCount = 0
            val visitedDirs = mutableSetOf<String>()

            suspend fun scanStats(remoteDir: String, depth: Int) {
                if (depth > maxScanDepth) return
                val normDir = remoteDir.trimEnd('/').ifEmpty { "/" }
                if (!visitedDirs.add(normDir)) return

                val res = client.listFiles(remoteDir)
                val entries = res.getOrNull() ?: emptyList()
                for (entry in entries) {
                    if (entry.name.isBlank() || entry.name == "." || entry.name == "..") continue
                    val childRemote =
                        if (remoteDir == "/") "/${entry.name}" else "${remoteDir.trimEnd('/')}/${entry.name}"
                    if (entry.isDirectory) {
                        dirCount++
                        scanStats(childRemote, depth + 1)
                    } else {
                        fileCount++
                        totalBytes += entry.size
                    }
                }
            }

            try {
                scanStats(remoteFolder, 0)
                withContext(Dispatchers.Main) {
                    onResult(
                        FolderProperties(
                            name = item.name,
                            remotePath = remoteFolder,
                            totalSize = totalBytes,
                            fileCount = fileCount,
                            dirCount = dirCount,
                            lastModified = item.modified
                        )
                    )
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                addLog("⚠️ Failed inspecting folder properties: ${e.localizedMessage}")
            }
        }
    }

    fun queueFilesInFolder(context: Context, item: FtpFileItem) {
        transferController.queueFilesInFolder(context, item)
    }

    fun copyRemotePath(context: Context, item: FtpFileItem) {
        val cur = _currentPath.value
        val remoteP = if (cur == "/" || cur.isEmpty()) "/${item.name}" else "${cur.trimEnd('/')}/${item.name}"
        val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        val clip = ClipData.newPlainText("Remote Path", remoteP)
        clipboard.setPrimaryClip(clip)
        addLog("[VERBOSE] 📋 Copied remote path: $remoteP")
        _statusMessage.value = "Copied path: $remoteP"
    }

    fun renameItem(item: FtpFileItem, newName: String) {
        val cleanName = newName.trim()
        if (cleanName.isEmpty() || cleanName == item.name) return
        viewModelScope.launch(Dispatchers.IO) {
            navMutex.withLock {
                val client = ftpClient ?: return@withLock
                val cur = _currentPath.value
                val oldRemote = if (cur == "/" || cur.isEmpty()) "/${item.name}" else "${cur.trimEnd('/')}/${item.name}"
                val newRemote = if (cur == "/" || cur.isEmpty()) "/$cleanName" else "${cur.trimEnd('/')}/$cleanName"

                val res = client.rename(oldRemote, newRemote)
                if (res.isSuccess) {
                    addLog("✏️ Renamed '${item.name}' -> '$cleanName'")
                    _statusMessage.value = "Renamed to '$cleanName'"
                    refreshFilesInternal()
                } else {
                    val err = res.exceptionOrNull()?.localizedMessage ?: "Failed to rename"
                    addLog("❌ Rename failed: $err")
                    _errorMessage.value = "Rename failed: $err"
                }
            }
        }
    }

    fun downloadItem(context: Context, item: FtpFileItem) {
        transferController.downloadItem(context, item)
    }

    fun enqueueSelectedForDownload(context: Context) {
        val selected = _selectedItems.value.toList()
        if (selected.isEmpty()) return

        val itemsToQueue = _fileList.value.filter { it.name in selected }
        _selectedItems.value = emptySet()
        _isSelectionMode.value = false
        transferController.enqueueItemsForDownload(context, itemsToQueue)
    }

    // --- Conflict Resolution & Transfer Queue ---

    fun resolveConflict(resolution: ConflictResolution, applyToAll: Boolean) {
        transferController.resolveConflict(resolution, applyToAll)
    }

    fun startQueueProcessing(context: Context) {
        transferController.startQueueProcessing(context)
    }

    fun clearCompletedQueue() {
        transferController.clearCompletedQueue()
    }

    fun uploadFromUri(context: Context, uri: Uri) {
        transferController.uploadFromUri(context, uri)
    }

    fun uploadFolderFromUri(context: Context, treeUri: Uri) {
        transferController.uploadFolderFromUri(context, treeUri)
    }

    fun cancelQueue() {
        transferController.cancelQueue()
    }

    fun downloadFile(item: FtpFileItem, context: Context) {
        downloadItem(context, item)
    }

    fun uploadFileFromUri(uri: Uri, context: Context) {
        uploadFromUri(context, uri)
    }

    fun downloadSelectedFiles(context: Context) {
        enqueueSelectedForDownload(context)
    }

    fun retryFailedTransfers(context: Context? = null) {
        val ctx = context ?: appContext ?: return
        transferController.retryFailedTransfers(ctx)
    }

    fun removeItemFromQueue(itemId: String) {
        cancelTransferItem(itemId)
    }

    fun queueSharedPayload(
        context: Context,
        payload: IncomingSharePayload,
        targetProfile: ClientProfile? = null,
        onReady: () -> Unit = {}
    ) {
        transferController.queueSharedPayload(context, payload, targetProfile, onReady)
    }

    override fun onCleared() {
        super.onCleared()
        mediaController.releaseMediaPlayer()
        discoveryManager?.cleanup()
        runCatching { ftpClient?.disconnect() }
    }
}
