package com.goshare.app.ui.viewmodels

import android.content.Context
import android.os.Environment
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.goshare.app.data.ServerSettings
import com.goshare.app.data.SettingsRepository
import com.goshare.app.data.SftpSettings
import com.goshare.app.data.SmbSettings
import com.goshare.app.data.WebdavSettings
import com.goshare.app.discovery.DeviceDiscoveryManager
import com.goshare.app.discovery.DiscoveredDevice
import com.goshare.app.service.FtpServerService
import com.goshare.app.service.SftpServerService
import com.goshare.app.service.SmbServerService
import com.goshare.app.service.WebdavServerService
import com.goshare.app.utils.IncomingSharePayload
import com.goshare.app.utils.NetworkUtils
import com.goshare.app.utils.ShareIntentHelper
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

class ShareViewModel : ViewModel() {

    private var discoveryManager: DeviceDiscoveryManager? = null
    private var ipFlowCollected = false

    private val _discoveredDevices = MutableStateFlow<List<DiscoveredDevice>>(emptyList())
    val discoveredDevices: StateFlow<List<DiscoveredDevice>> = _discoveredDevices.asStateFlow()

    private val _isScanning = MutableStateFlow(false)
    val isScanning: StateFlow<Boolean> = _isScanning.asStateFlow()

    private val _isBroadcasting = MutableStateFlow(false)
    val isBroadcasting: StateFlow<Boolean> = _isBroadcasting.asStateFlow()

    private val _isPreparingShare = MutableStateFlow(false)
    val isPreparingShare: StateFlow<Boolean> = _isPreparingShare.asStateFlow()

    private val _openBroadcastTabRequest = MutableStateFlow(false)
    val openBroadcastTabRequest: StateFlow<Boolean> = _openBroadcastTabRequest.asStateFlow()

    private val _selectedProtocol = MutableStateFlow("ftp") // "ftp", "webdav", "smb", "sftp"
    val selectedProtocol: StateFlow<String> = _selectedProtocol.asStateFlow()

    private val _sharedDirectory = MutableStateFlow("")
    val sharedDirectory: StateFlow<String> = _sharedDirectory.asStateFlow()

    private val _serverPort = MutableStateFlow("2121")
    val serverPort: StateFlow<String> = _serverPort.asStateFlow()

    private val _deviceIp = MutableStateFlow<String?>(null)
    val deviceIp: StateFlow<String?> = _deviceIp.asStateFlow()

    private val _activeHostedProtocol = MutableStateFlow<String?>(null)
    val activeHostedProtocol: StateFlow<String?> = _activeHostedProtocol.asStateFlow()

    private val _activeHostedUrl = MutableStateFlow<String?>(null)
    val activeHostedUrl: StateFlow<String?> = _activeHostedUrl.asStateFlow()

    private val _errorMessage = MutableStateFlow<String?>(null)
    val errorMessage: StateFlow<String?> = _errorMessage.asStateFlow()

    private val _statusMessage = MutableStateFlow<String?>(null)
    val statusMessage: StateFlow<String?> = _statusMessage.asStateFlow()

    fun initDefaults(context: Context) {
        val repo = SettingsRepository.getInstance(context)
        val sSettings = repo.loadServerSettings()

        if (_sharedDirectory.value.isEmpty()) {
            val downloadDir = Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS)
            _sharedDirectory.value = if (downloadDir.exists()) downloadDir.absolutePath else sSettings.rootDir
        }

        refreshDeviceIp(context)
        NetworkUtils.startMonitoring(context.applicationContext)

        if (!ipFlowCollected) {
            ipFlowCollected = true
            viewModelScope.launch {
                NetworkUtils.deviceIpFlow.collect { ip ->
                    _deviceIp.value = ip
                    if (ip != null && _activeHostedUrl.value != null) {
                        val proto = _activeHostedProtocol.value
                        val port = _serverPort.value
                        if (proto != null) {
                            _activeHostedUrl.value = when (proto.lowercase()) {
                                "webdav" -> "http://$ip:$port"
                                "smb" -> "smb://$ip:$port/share"
                                "sftp" -> "sftp://goshare@$ip:$port"
                                else -> "ftp://$ip:$port"
                            }
                        }
                    }
                }
            }
        }

        if (discoveryManager == null) {
            val dm = DeviceDiscoveryManager(context.applicationContext)
            discoveryManager = dm

            viewModelScope.launch {
                dm.discoveredDevices.collect { _discoveredDevices.value = it }
            }
            viewModelScope.launch {
                dm.isScanning.collect { _isScanning.value = it }
            }
            viewModelScope.launch {
                dm.isBroadcasting.collect { _isBroadcasting.value = it }
            }

            // Start discovery automatically in background
            dm.startScanning()
        }
    }

    fun consumeOpenBroadcastTabRequest() {
        _openBroadcastTabRequest.value = false
    }

    fun refreshDeviceIp(context: Context) {
        _deviceIp.value = NetworkUtils.getLocalIpv4Address(context)
    }

    fun setSelectedProtocol(proto: String) {
        _selectedProtocol.value = proto
        _serverPort.value = when (proto.lowercase()) {
            "ftp" -> "2121"
            "webdav" -> "8080"
            "smb" -> "4450"
            "sftp" -> "2222"
            else -> "2121"
        }
    }

    fun setSharedDirectory(path: String) {
        _sharedDirectory.value = path
    }

    fun setServerPort(port: String) {
        _serverPort.value = port
    }

    fun toggleScanning() {
        discoveryManager?.let {
            if (_isScanning.value) {
                it.stopScanning()
            } else {
                it.startScanning()
            }
        }
    }

    fun rescan() {
        discoveryManager?.rescan()
    }

    fun hostSharedPayload(
        context: Context,
        payload: IncomingSharePayload,
        protocol: String = "webdav",
        onReady: (String) -> Unit = {}
    ) {
        initDefaults(context)
        if (_isPreparingShare.value) return

        viewModelScope.launch {
            _isPreparingShare.value = true
            try {
                val hadActiveHost = _activeHostedProtocol.value != null
                if (hadActiveHost) {
                    stopHosting(context)
                    delay(180)
                }

                val dropDir = withContext(Dispatchers.IO) {
                    val dropsRoot = File(context.filesDir, "GoShareDrops")
                    val targetDir = File(dropsRoot, "drop_${System.currentTimeMillis()}")
                    ShareIntentHelper.cleanupOldDrops(dropsRoot, keepDirName = targetDir.name)
                    val staged = ShareIntentHelper.stagePayloadToDirectory(
                        context = context,
                        payload = payload,
                        targetDir = targetDir,
                        prefixWithTimestamp = false
                    )
                    if (staged.isEmpty()) {
                        throw IllegalStateException("No readable files or text found in share")
                    }
                    targetDir
                }

                setSelectedProtocol(protocol.lowercase())
                setSharedDirectory(dropDir.absolutePath)
                _openBroadcastTabRequest.value = true
                startHosting(context)

                val hostedUrl = _activeHostedUrl.value
                if (!hostedUrl.isNullOrBlank()) {
                    _statusMessage.value = "Hosting ${payload.itemCount} shared item(s) via ${protocol.uppercase()}"
                    onReady(hostedUrl)
                }
            } catch (e: Exception) {
                _errorMessage.value = "Failed to stage shared files: ${e.localizedMessage ?: "Unknown error"}"
            } finally {
                _isPreparingShare.value = false
            }
        }
    }

    fun startHosting(context: Context) {
        val proto = _selectedProtocol.value.lowercase()
        val port = _serverPort.value.toIntOrNull() ?: when (proto) {
            "smb" -> 4450
            "sftp" -> 2222
            "webdav" -> 8080
            else -> 2121
        }
        val dir = _sharedDirectory.value.ifEmpty {
            Environment.getExternalStorageDirectory().absolutePath
        }

        refreshDeviceIp(context)
        val ip = _deviceIp.value ?: "127.0.0.1"

        try {
            when (proto) {
                "ftp" -> {
                    val settings = ServerSettings(
                        port = port,
                        rootDir = dir,
                        username = "anonymous",
                        password = "",
                        anonymousAllowed = true,
                        readOnly = false
                    )
                    FtpServerService.start(context, settings)
                    _activeHostedUrl.value = "ftp://$ip:$port"
                }

                "webdav" -> {
                    val settings = WebdavSettings(
                        port = port,
                        rootDir = dir,
                        username = "",
                        password = "",
                        readOnly = false
                    )
                    WebdavServerService.start(context, settings)
                    _activeHostedUrl.value = "http://$ip:$port"
                }

                "smb" -> {
                    val settings = SmbSettings(
                        port = port,
                        shareDir = dir,
                        shareName = "share",
                        username = "guest",
                        password = "",
                        discoveryEnabled = true
                    )
                    SmbServerService.start(context, settings)
                    _activeHostedUrl.value = "smb://$ip:$port/share"
                }

                "sftp" -> {
                    val settings = SftpSettings(
                        port = port,
                        rootDir = dir,
                        username = "goshare",
                        password = ""
                    )
                    SftpServerService.start(context, settings)
                    _activeHostedUrl.value = "sftp://goshare@$ip:$port"
                }
            }

            _activeHostedProtocol.value = proto
            val hostUser = when (proto) {
                "sftp" -> "goshare"
                "smb" -> "guest"
                else -> "anonymous"
            }
            discoveryManager?.startBroadcasting(
                protocol = proto,
                port = port,
                shareOrPath = if (proto == "smb") "share" else "",
                username = hostUser,
                password = ""
            )
            _statusMessage.value = "Sharing $proto server on port $port"
        } catch (e: Exception) {
            _errorMessage.value = "Failed to start sharing: ${e.message}"
        }
    }

    fun stopHosting(context: Context) {
        val proto = _activeHostedProtocol.value ?: _selectedProtocol.value
        when (proto.lowercase()) {
            "ftp" -> FtpServerService.stop(context)
            "webdav" -> WebdavServerService.stop(context)
            "smb" -> SmbServerService.stop(context)
            "sftp" -> SftpServerService.stop(context)
        }
        discoveryManager?.stopBroadcasting()
        _activeHostedProtocol.value = null
        _activeHostedUrl.value = null
        _statusMessage.value = "Sharing stopped"
    }

    fun connectToDevice(
        device: DiscoveredDevice,
        clientViewModel: FtpClientViewModel,
        onNavigateToClient: () -> Unit
    ) {
        val effectivePort =
            if (device.protocol.lowercase() == "smb" && device.port <= 0) 4450 else device.port
        val effectiveUser =
            if (device.protocol.lowercase() == "sftp" && (device.username.isEmpty() || device.username.equals(
                    "anonymous",
                    ignoreCase = true
                ))
            ) {
                "goshare"
            } else {
                device.username
            }
        clientViewModel.setProtocol(device.protocol)
        clientViewModel.setHost(device.host)
        clientViewModel.setPort(effectivePort.toString())
        clientViewModel.setUsername(effectiveUser)
        clientViewModel.setPassword(device.password)
        clientViewModel.setShareOrPath(device.shareOrPath)
        clientViewModel.connect()
        onNavigateToClient()
    }

    fun clearMessages() {
        _errorMessage.value = null
        _statusMessage.value = null
    }

    override fun onCleared() {
        super.onCleared()
        discoveryManager?.cleanup()
    }
}
