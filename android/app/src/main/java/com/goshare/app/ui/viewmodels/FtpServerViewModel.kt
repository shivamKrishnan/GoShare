package com.goshare.app.ui.viewmodels

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.LinkProperties
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.goshare.app.data.ServerSettings
import com.goshare.app.data.SettingsRepository
import com.goshare.app.bridge.FtpBridgeWrapper
import com.goshare.app.service.FtpServerService
import com.goshare.app.utils.NetworkUtils
import com.goshare.app.utils.StoragePermissionHelper
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

class FtpServerViewModel : ViewModel() {

    // Mirror foreground service state
    val serverState: StateFlow<FtpServerService.Companion.ServerState> =
        FtpServerService.serverState.stateIn(
            scope = viewModelScope,
            started = SharingStarted.WhileSubscribed(5000),
            initialValue = FtpServerService.Companion.ServerState()
        )

    private var settingsRepo: SettingsRepository? = null

    private val _settings = MutableStateFlow(ServerSettings())
    val settings: StateFlow<ServerSettings> = _settings.asStateFlow()

    private val _deviceIp = MutableStateFlow<String?>(null)
    val deviceIp: StateFlow<String?> = _deviceIp.asStateFlow()

    private var networkCallback: ConnectivityManager.NetworkCallback? = null
    private var connectivityManager: ConnectivityManager? = null

    private val _isBatteryOptimizationIgnored = MutableStateFlow(true)
    val isBatteryOptimizationIgnored: StateFlow<Boolean> = _isBatteryOptimizationIgnored.asStateFlow()
    val isBatteryOptimized: StateFlow<Boolean> get() = isBatteryOptimizationIgnored

    private val _errorMessage = MutableStateFlow<String?>(null)
    val errorMessage: StateFlow<String?> = _errorMessage.asStateFlow()

    fun initDefaults(context: Context) {
        val repo = SettingsRepository.getInstance(context)
        settingsRepo = repo
        _settings.value = repo.loadServerSettings()
        checkBatteryOptimizations(context)
        NetworkUtils.startMonitoring(context.applicationContext)
        refreshDeviceIp(context)
        registerNetworkCallback(context)
        viewModelScope.launch {
            NetworkUtils.deviceIpFlow.collect { ip ->
                _deviceIp.value = ip
            }
        }
    }

    fun refreshDeviceIp(context: Context) {
        val ip = NetworkUtils.getLocalIpv4Address(context)
        _deviceIp.value = ip
    }

    private fun registerNetworkCallback(context: Context) {
        if (networkCallback != null) return
        try {
            val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
            connectivityManager = cm
            val callback = object : ConnectivityManager.NetworkCallback() {
                override fun onAvailable(network: Network) {
                    refreshDeviceIp(context)
                }

                override fun onLost(network: Network) {
                    refreshDeviceIp(context)
                }

                override fun onCapabilitiesChanged(network: Network, networkCapabilities: NetworkCapabilities) {
                    refreshDeviceIp(context)
                }

                override fun onLinkPropertiesChanged(network: Network, linkProperties: LinkProperties) {
                    refreshDeviceIp(context)
                }
            }
            cm?.registerDefaultNetworkCallback(callback)
            networkCallback = callback
        } catch (_: Exception) {
            // Ignore restricted environment callback failures
        }
    }

    fun checkBatteryOptimizations(context: Context) {
        _isBatteryOptimizationIgnored.value =
            StoragePermissionHelper.isIgnoringBatteryOptimizations(context)
    }

    fun updateSettings(newSettings: ServerSettings) {
        _settings.value = newSettings
        settingsRepo?.updateServerSettings(newSettings)
    }

    fun setPort(port: Int) {
        updateSettings(_settings.value.copy(port = port))
    }

    fun setPort(value: String) {
        value.toIntOrNull()?.let { setPort(it) }
    }

    fun setConnectionTimeoutSec(seconds: Int) {
        updateSettings(_settings.value.copy(connectionTimeoutSec = seconds))
    }

    fun setUsername(value: String) {
        updateSettings(_settings.value.copy(username = value))
    }

    fun setPassword(value: String) {
        updateSettings(_settings.value.copy(password = value))
    }

    fun setRootDir(value: String) {
        updateSettings(_settings.value.copy(rootDir = value))
    }

    fun setReadOnly(value: Boolean) {
        updateSettings(_settings.value.copy(readOnly = value))
    }

    fun setAnonymousAllowed(value: Boolean) {
        updateSettings(_settings.value.copy(anonymousAllowed = value))
    }

    fun setEnableFTPS(value: Boolean) {
        updateSettings(_settings.value.copy(enableFTPS = value))
    }

    fun setEnableFtps(value: Boolean) = setEnableFTPS(value)

    fun setAnonymousLogin(value: Boolean) = setAnonymousAllowed(value)

    fun setBufferSizeKb(value: Int) {
        updateSettings(_settings.value.copy(bufferSizeKB = value))
    }

    fun setPassivePortRange(start: Int, end: Int) {
        updateSettings(_settings.value.copy(pasvPortStart = start, pasvPortEnd = end))
    }

    fun setInactivityTimeoutSec(seconds: Int) {
        updateSettings(_settings.value.copy(idleTimeoutSec = seconds))
    }

    fun setKeepCpuAwake(enabled: Boolean) {
        updateSettings(_settings.value.copy(keepCpuAwake = enabled))
    }

    fun setKeepWifiHighPerf(enabled: Boolean) {
        updateSettings(_settings.value.copy(keepWifiHighPerf = enabled))
    }

    fun setEnableMlsd(enabled: Boolean) {
        updateSettings(_settings.value.copy(disableMLSD = !enabled))
    }

    fun setEnableDeflate(enabled: Boolean) {
        updateSettings(_settings.value.copy(deflateCompression = enabled))
    }

    fun resetSettingsToDefaults() {
        settingsRepo?.resetServerSettings()
        settingsRepo?.loadServerSettings()?.let {
            _settings.value = it
        }
    }

    fun clearError() {
        _errorMessage.value = null
    }

    fun clearLogs() {
        FtpServerService.clearLogs()
    }

    fun disconnectClient(id: Long) {
        FtpBridgeWrapper.disconnectClient(id)
    }

    fun disconnectAllClients() {
        FtpBridgeWrapper.disconnectAllClients()
    }

    fun toggleServer(context: Context) {
        if (serverState.value.isRunning) {
            FtpServerService.stop(context)
        } else {
            val currentSettings = _settings.value
            val portInt = currentSettings.port
            if (portInt <= 1024 || portInt > 65535) {
                _errorMessage.value = "Invalid Port: Android requires ports > 1024 (e.g. 2121, 8080) without root."
                return
            }

            if (currentSettings.rootDir.isEmpty()) {
                _errorMessage.value = "Root directory path cannot be empty."
                return
            }

            _errorMessage.value = null
            FtpServerService.start(
                context = context,
                settings = currentSettings
            )
        }
    }

    override fun onCleared() {
        super.onCleared()
        try {
            networkCallback?.let { connectivityManager?.unregisterNetworkCallback(it) }
        } catch (_: Exception) {
        }
    }
}
