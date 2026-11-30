package com.goshare.app.ui.viewmodels

import android.content.Context
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.goshare.app.data.SettingsRepository
import com.goshare.app.data.SftpSettings
import com.goshare.app.service.SftpServerService
import com.goshare.app.utils.NetworkUtils
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

class SftpServerViewModel : ViewModel() {

    val serverState: StateFlow<SftpServerService.Companion.SftpServerState> =
        SftpServerService.sftpState.stateIn(
            scope = viewModelScope,
            started = SharingStarted.WhileSubscribed(5000),
            initialValue = SftpServerService.Companion.SftpServerState()
        )

    private var settingsRepo: SettingsRepository? = null

    private val _settings = MutableStateFlow(SftpSettings())
    val settings: StateFlow<SftpSettings> = _settings.asStateFlow()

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
        _settings.value = repo.loadSftpSettings()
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

    fun updateSettings(newSettings: SftpSettings) {
        _settings.value = newSettings
        settingsRepo?.updateSftpSettings(newSettings)
    }

    fun setPort(port: Int) {
        updateSettings(_settings.value.copy(port = port))
    }

    fun setPort(value: String) {
        value.toIntOrNull()?.let { setPort(it) }
    }

    fun setRootDir(path: String) {
        updateSettings(_settings.value.copy(rootDir = path))
    }

    fun setUsername(user: String) {
        updateSettings(_settings.value.copy(username = user))
    }

    fun setPassword(pass: String) {
        updateSettings(_settings.value.copy(password = pass))
    }

    fun setReadOnly(readOnly: Boolean) {
        updateSettings(_settings.value.copy(readOnly = readOnly))
    }

    fun clearError() {
        _errorMessage.value = null
    }

    fun clearLogs() {
        SftpServerService.clearLogs()
    }

    fun toggleServer(context: Context) {
        if (serverState.value.isRunning) {
            SftpServerService.stop(context)
        } else {
            val cur = _settings.value
            if (cur.port <= 0 || cur.port > 65535) {
                _errorMessage.value = "Invalid Port: must be between 1 and 65535 (default 2222)."
                return
            }
            if (cur.rootDir.isEmpty()) {
                _errorMessage.value = "Root directory path cannot be empty."
                return
            }

            _errorMessage.value = null
            SftpServerService.start(context, cur)
        }
    }
}
