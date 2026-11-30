package com.goshare.app.ui.viewmodels

import android.content.Context
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.goshare.app.data.SettingsRepository
import com.goshare.app.data.SmbSettings
import com.goshare.app.service.SmbServerService
import com.goshare.app.utils.NetworkUtils
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

class SmbServerViewModel : ViewModel() {

    val serverState: StateFlow<SmbServerService.Companion.SmbServerState> =
        SmbServerService.smbState.stateIn(
            scope = viewModelScope,
            started = SharingStarted.WhileSubscribed(5000),
            initialValue = SmbServerService.Companion.SmbServerState()
        )

    private var settingsRepo: SettingsRepository? = null

    private val _settings = MutableStateFlow(SmbSettings())
    val settings: StateFlow<SmbSettings> = _settings.asStateFlow()

    private val _deviceIp = MutableStateFlow<String?>(null)
    val deviceIp: StateFlow<String?> = _deviceIp.asStateFlow()

    private val _errorMessage = MutableStateFlow<String?>(null)
    val errorMessage: StateFlow<String?> = _errorMessage.asStateFlow()

    private val _isBatteryOptimizationIgnored = MutableStateFlow(true)
    val isBatteryOptimizationIgnored: StateFlow<Boolean> = _isBatteryOptimizationIgnored.asStateFlow()
    val isBatteryOptimized: StateFlow<Boolean> get() = isBatteryOptimizationIgnored

    fun initDefaults(context: Context) {
        val repo = SettingsRepository.getInstance(context)
        settingsRepo = repo
        _settings.value = repo.loadSmbSettings()
        NetworkUtils.startMonitoring(context.applicationContext)
        refreshDeviceIp(context)
        checkBatteryOptimizations(context)
        viewModelScope.launch {
            NetworkUtils.deviceIpFlow.collect { ip ->
                _deviceIp.value = ip
            }
        }
    }

    fun checkBatteryOptimizations(context: Context) {
        _isBatteryOptimizationIgnored.value =
            com.goshare.app.utils.StoragePermissionHelper.isIgnoringBatteryOptimizations(context)
    }

    fun refreshDeviceIp(context: Context) {
        _deviceIp.value = NetworkUtils.getLocalIpv4Address(context)
    }

    fun updateSettings(newSettings: SmbSettings) {
        _settings.value = newSettings
        settingsRepo?.updateSmbSettings(newSettings)
    }

    fun setPort(port: Int) {
        updateSettings(_settings.value.copy(port = port))
    }

    fun setPort(value: String) {
        value.toIntOrNull()?.let { setPort(it) }
    }

    fun setShareDir(path: String) {
        updateSettings(_settings.value.copy(shareDir = path))
    }

    fun setUsername(user: String) {
        updateSettings(_settings.value.copy(username = user))
    }

    fun setPassword(pass: String) {
        updateSettings(_settings.value.copy(password = pass))
    }

    fun setShareName(name: String) {
        updateSettings(_settings.value.copy(shareName = name))
    }

    fun setServerName(name: String) {
        updateSettings(_settings.value.copy(serverName = name))
    }

    fun setWorkgroup(workgroup: String) {
        updateSettings(_settings.value.copy(workgroup = workgroup))
    }

    fun setDiscoveryEnabled(enabled: Boolean) {
        updateSettings(_settings.value.copy(discoveryEnabled = enabled))
    }

    fun clearError() {
        _errorMessage.value = null
    }

    fun clearLogs() {
        SmbServerService.clearLogs()
    }

    fun toggleServer(context: Context) {
        if (serverState.value.isRunning) {
            SmbServerService.stop(context)
        } else {
            val cur = _settings.value
            if (cur.port <= 0 || cur.port > 65535) {
                _errorMessage.value = "Invalid Port: must be between 1 and 65535 (default 4450)."
                return
            }
            if (cur.shareDir.isEmpty()) {
                _errorMessage.value = "Share directory path cannot be empty."
                return
            }

            _errorMessage.value = null
            SmbServerService.start(context, cur)
        }
    }
}
