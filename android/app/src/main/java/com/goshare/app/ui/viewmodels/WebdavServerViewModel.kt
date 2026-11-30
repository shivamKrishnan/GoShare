package com.goshare.app.ui.viewmodels

import android.content.Context
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.goshare.app.data.SettingsRepository
import com.goshare.app.data.WebdavSettings
import com.goshare.app.service.WebdavServerService
import com.goshare.app.utils.NetworkUtils
import com.goshare.app.utils.StoragePermissionHelper
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

class WebdavServerViewModel : ViewModel() {

    val serverState: StateFlow<WebdavServerService.Companion.WebdavServerState> =
        WebdavServerService.webdavState.stateIn(
            scope = viewModelScope,
            started = SharingStarted.WhileSubscribed(5000),
            initialValue = WebdavServerService.Companion.WebdavServerState()
        )

    private var settingsRepo: SettingsRepository? = null

    private val _settings = MutableStateFlow(WebdavSettings())
    val settings: StateFlow<WebdavSettings> = _settings.asStateFlow()

    private val _deviceIp = MutableStateFlow("127.0.0.1")
    val deviceIp: StateFlow<String> = _deviceIp.asStateFlow()

    private val _isBatteryOptimized = MutableStateFlow(false)
    val isBatteryOptimized: StateFlow<Boolean> = _isBatteryOptimized.asStateFlow()

    private val _errorMessage = MutableStateFlow<String?>(null)
    val errorMessage: StateFlow<String?> = _errorMessage.asStateFlow()

    fun initDefaults(context: Context) {
        val repo = SettingsRepository.getInstance(context)
        settingsRepo = repo
        _settings.value = repo.loadWebdavSettings()
        NetworkUtils.startMonitoring(context.applicationContext)
        refreshDeviceIp(context)
        checkBatteryOptimizations(context)
        viewModelScope.launch {
            NetworkUtils.deviceIpFlow.collect { ip ->
                _deviceIp.value = ip ?: "127.0.0.1"
            }
        }
    }

    fun checkBatteryOptimizations(context: Context) {
        _isBatteryOptimized.value = StoragePermissionHelper.isIgnoringBatteryOptimizations(context)
    }

    fun refreshDeviceIp(context: Context) {
        _deviceIp.value = NetworkUtils.getLocalIpv4Address(context) ?: "127.0.0.1"
    }

    fun updateSettings(newSettings: WebdavSettings) {
        _settings.value = newSettings
        settingsRepo?.updateWebdavSettings(newSettings)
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

    fun setEnableHttps(enable: Boolean) {
        updateSettings(_settings.value.copy(enableHttps = enable))
    }

    fun clearError() {
        _errorMessage.value = null
    }

    fun clearLogs() {
        WebdavServerService.clearLogs()
    }

    fun toggleServer(context: Context) {
        if (serverState.value.isRunning) {
            WebdavServerService.stop(context)
        } else {
            val cur = _settings.value
            if (cur.port <= 0 || cur.port > 65535) {
                _errorMessage.value = "Invalid Port: must be between 1 and 65535 (default 8080)."
                return
            }
            if (cur.rootDir.isBlank()) {
                _errorMessage.value = "Root directory cannot be empty. Please select a valid folder."
                return
            }
            _errorMessage.value = null
            WebdavServerService.start(context, cur)
        }
    }
}
