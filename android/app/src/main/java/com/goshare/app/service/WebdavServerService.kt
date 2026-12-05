package com.goshare.app.service

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.net.wifi.WifiManager
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import android.util.Log
import androidx.core.app.NotificationCompat
import com.goshare.app.MainActivity
import com.goshare.app.R
import com.goshare.app.bridge.WebdavBridgeWrapper
import com.goshare.app.data.WebdavSettings
import com.goshare.app.utils.LogBufferHelper
import com.goshare.app.utils.NetworkDiagnosticsHelper
import com.goshare.app.utils.NetworkUtils
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/**
 * Foreground Service hosting the embedded WebDAV HTTP/HTTPS server daemon.
 * Holds optional WakeLock, WifiLock, and MulticastLock to prevent Android OS from sleeping the server.
 */
class WebdavServerService : Service() {

    private val serviceJob = SupervisorJob()
    private val serviceScope = CoroutineScope(Dispatchers.IO + serviceJob)

    private var wakeLock: PowerManager.WakeLock? = null
    private var wifiLock: WifiManager.WifiLock? = null
    private var multicastLock: WifiManager.MulticastLock? = null
    private var runningSettings: WebdavSettings? = null

    private val ipChangeListener = NetworkUtils.OnIpChangeListener { newIp, oldIp ->
        if (!_webdavState.value.isRunning) return@OnIpChangeListener
        val settings = runningSettings ?: return@OnIpChangeListener

        if (newIp != null && !newIp.startsWith("127.")) {
            addLog("⚠️ Network IP changed: ${oldIp ?: "unknown"} ➔ $newIp. Seamlessly restarting WebDAV server...")
            serviceScope.launch {
                WebdavBridgeWrapper.stopServer()
                delay(150)
                val result = WebdavBridgeWrapper.startServer(
                    rootDir = settings.rootDir,
                    port = settings.port,
                    username = settings.username,
                    password = settings.password,
                    readOnly = settings.readOnly,
                    enableHttps = settings.enableHttps
                )
                result.onSuccess {
                    val proto = if (settings.enableHttps) "HTTPS" else "HTTP"
                    addLog("✅ WebDAV server seamlessly restarted on $newIp:${settings.port} ($proto)")
                    updateState {
                        it.copy(
                            isRunning = true,
                            port = settings.port,
                            ipAddress = newIp,
                            rootDir = settings.rootDir,
                            username = settings.username,
                            readOnly = settings.readOnly,
                            enableHttps = settings.enableHttps
                        )
                    }
                    updateNotification(settings.port, newIp, settings.username, settings.enableHttps)
                    serviceScope.launch {
                        val probe = NetworkDiagnosticsHelper.nudgeGatewayOnStartup(applicationContext)
                        addLog(probe.summaryLog)
                    }
                }.onFailure { err ->
                    addLog("❌ Failed to restart WebDAV server on new IP: ${err.localizedMessage}")
                }
            }
        } else {
            addLog("⚠️ Network disconnected. WebDAV server waiting for Wi-Fi or Hotspot connection...")
            updateState { it.copy(ipAddress = null) }
            updateNotification(settings.port, null, settings.username, settings.enableHttps)
        }
    }

    companion object {
        private const val TAG = "WebdavServerService"

        const val ACTION_START = "com.goshare.app.action.START_WEBDAV_SERVER"
        const val ACTION_STOP = "com.goshare.app.action.STOP_WEBDAV_SERVER"

        const val EXTRA_PORT = "extra_webdav_port"
        const val EXTRA_DIR = "extra_webdav_dir"
        const val EXTRA_USER = "extra_webdav_user"
        const val EXTRA_PASS = "extra_webdav_pass"
        const val EXTRA_READ_ONLY = "extra_webdav_read_only"
        const val EXTRA_ENABLE_HTTPS = "extra_webdav_enable_https"
        const val EXTRA_KEEP_CPU_AWAKE = "extra_webdav_keep_cpu_awake"
        const val EXTRA_KEEP_WIFI_HIGH_PERF = "extra_webdav_keep_wifi_high_perf"

        private const val NOTIFICATION_ID = 8080
        private const val CHANNEL_ID = "gowebdav_server_channel"

        data class WebdavServerState(
            val isRunning: Boolean = false,
            val port: Int = 8080,
            val ipAddress: String? = null,
            val rootDir: String = "",
            val username: String = "",
            val readOnly: Boolean = false,
            val enableHttps: Boolean = false,
            val activeClientsCount: Int = 0,
            val logs: List<String> = emptyList()
        )

        private val _webdavState = MutableStateFlow(WebdavServerState())
        val webdavState: StateFlow<WebdavServerState> = _webdavState.asStateFlow()

        fun start(context: Context, settings: WebdavSettings) {
            val general = com.goshare.app.data.SettingsRepository.getInstance(context).loadServerSettings()
            val intent = Intent(context, WebdavServerService::class.java).apply {
                action = ACTION_START
                putExtra(EXTRA_PORT, settings.port)
                putExtra(EXTRA_DIR, settings.rootDir)
                putExtra(EXTRA_USER, settings.username)
                putExtra(EXTRA_PASS, settings.password)
                putExtra(EXTRA_READ_ONLY, settings.readOnly)
                putExtra(EXTRA_ENABLE_HTTPS, settings.enableHttps)
                putExtra(EXTRA_KEEP_CPU_AWAKE, general.keepCpuAwake)
                putExtra(EXTRA_KEEP_WIFI_HIGH_PERF, general.keepWifiHighPerf)
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                context.startForegroundService(intent)
            } else {
                context.startService(intent)
            }
        }

        fun stop(context: Context) {
            val intent = Intent(context, WebdavServerService::class.java).apply {
                action = ACTION_STOP
            }
            context.startService(intent)
        }

        fun clearLogs() {
            _webdavState.update { it.copy(logs = emptyList()) }
        }
    }

    override fun onCreate() {
        super.onCreate()
        createNotificationChannel()
        NetworkUtils.startMonitoring(applicationContext)
        NetworkUtils.addIpChangeListener(ipChangeListener)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_START -> {
                val port = intent.getIntExtra(EXTRA_PORT, 8080)
                val rawDir = intent.getStringExtra(EXTRA_DIR).orEmpty()
                val dir = if (rawDir.isBlank()) {
                    com.goshare.app.utils.StoragePermissionHelper.getDefaultRootDirectory(applicationContext)
                } else {
                    rawDir
                }
                val user = intent.getStringExtra(EXTRA_USER).orEmpty()
                val pass = intent.getStringExtra(EXTRA_PASS).orEmpty()
                val readOnly = intent.getBooleanExtra(EXTRA_READ_ONLY, false)
                val enableHttps = intent.getBooleanExtra(EXTRA_ENABLE_HTTPS, false)
                val keepCpuAwake = intent.getBooleanExtra(EXTRA_KEEP_CPU_AWAKE, true)
                val keepWifiHighPerf = intent.getBooleanExtra(EXTRA_KEEP_WIFI_HIGH_PERF, true)

                runningSettings = WebdavSettings(
                    port = port,
                    rootDir = dir,
                    username = user,
                    password = pass,
                    readOnly = readOnly,
                    enableHttps = enableHttps
                )

                acquireLocks(keepCpuAwake, keepWifiHighPerf)
                startForegroundNotification(port, user, enableHttps)
                launchServer(port, dir, user, pass, readOnly, enableHttps)
            }

            ACTION_STOP -> {
                runningSettings = null
                stopServer()
                stopForeground(STOP_FOREGROUND_REMOVE)
                stopSelf()
            }
        }
        return START_STICKY
    }

    private fun launchServer(
        port: Int,
        dir: String,
        user: String,
        pass: String,
        readOnly: Boolean,
        enableHttps: Boolean
    ) {
        serviceScope.launch {
            val ip = NetworkUtils.getLocalIpv4Address(applicationContext)
            val proto = if (enableHttps) "HTTPS" else "HTTP"
            addLog("[VERBOSE] Starting WebDAV $proto Server on port $port (Root: $dir, Read-Only: $readOnly)...")

            WebdavBridgeWrapper.setEventListener(webdavEventListener)

            val result = WebdavBridgeWrapper.startServer(
                rootDir = dir,
                port = port,
                username = user,
                password = pass,
                readOnly = readOnly,
                enableHttps = enableHttps
            )
            result.onSuccess {
                addLog("[VERBOSE] WebDAV Server service ready on port $port ($proto)")
                updateState {
                    it.copy(
                        isRunning = true,
                        port = port,
                        ipAddress = ip,
                        rootDir = dir,
                        username = user,
                        readOnly = readOnly,
                        enableHttps = enableHttps
                    )
                }
                updateNotification(port, ip, user, enableHttps)
                serviceScope.launch {
                    val probe = NetworkDiagnosticsHelper.nudgeGatewayOnStartup(applicationContext)
                    addLog(probe.summaryLog)
                }
            }.onFailure { err ->
                addLog("❌ Failed to start WebDAV server: ${err.localizedMessage}")
                WebdavBridgeWrapper.setEventListener(null)
                updateState { it.copy(isRunning = false) }
                stopForeground(STOP_FOREGROUND_REMOVE)
                stopSelf()
            }
        }
    }

    private fun stopServer() {
        addLog("🛑 WebDAV Server stopped")
        WebdavBridgeWrapper.setEventListener(null)
        WebdavBridgeWrapper.stopServer()
        updateState { it.copy(isRunning = false) }
        releaseLocks()
    }

    private fun addLog(message: String) {
        Log.i(TAG, message)
        val timestamp = java.text.SimpleDateFormat("HH:mm:ss", java.util.Locale.getDefault())
            .format(java.util.Date())
        val entry = "[$timestamp] $message"
        _webdavState.update { state ->
            val updatedLogs = LogBufferHelper.appendBounded(state.logs, entry)
            val clientCount = try {
                WebdavBridgeWrapper.getActiveClientsCount()
            } catch (_: Throwable) {
                0
            }
            state.copy(
                logs = updatedLogs,
                activeClientsCount = clientCount
            )
        }
    }

    private fun updateState(update: (WebdavServerState) -> WebdavServerState) {
        var shouldNotifyTile = false
        _webdavState.update { cur ->
            val next = update(cur)
            shouldNotifyTile =
                (cur.isRunning != next.isRunning || cur.ipAddress != next.ipAddress || cur.port != next.port)
            next
        }
        if (shouldNotifyTile) {
            GoShareTileService.requestTileUpdate(applicationContext)
        }
    }

    private fun startForegroundNotification(port: Int, username: String, enableHttps: Boolean) {
        val userLabel = if (username.isNotBlank()) "User: $username" else "Anonymous"
        val proto = if (enableHttps) "HTTPS" else "HTTP"
        val notification = buildNotification(
            "WebDAV Server Starting...",
            "$proto Port: $port | $userLabel"
        )
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            startForeground(
                NOTIFICATION_ID,
                notification,
                ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC
            )
        } else {
            startForeground(NOTIFICATION_ID, notification)
        }
    }

    private fun updateNotification(port: Int, ip: String?, username: String, enableHttps: Boolean) {
        val userLabel = if (username.isNotBlank()) "User: $username" else "Anonymous"
        val scheme = if (enableHttps) "https" else "http"
        val subtitle = if (ip != null) {
            "$scheme://$ip:$port/ | $userLabel"
        } else {
            "Waiting for Wi-Fi or Hotspot network..."
        }
        val notification = buildNotification(
            "WebDAV Server Running",
            subtitle
        )
        val notificationManager = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        notificationManager.notify(NOTIFICATION_ID, notification)
    }

    private fun buildNotification(title: String, text: String): Notification {
        val intent = Intent(this, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
        }
        val pendingIntent = PendingIntent.getActivity(
            this,
            0,
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setContentTitle(title)
            .setContentText(text)
            .setSmallIcon(R.drawable.ic_notification_webdav)
            .setContentIntent(pendingIntent)
            .setOngoing(true)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .setCategory(NotificationCompat.CATEGORY_SERVICE)
            .build()
    }

    private fun createNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(
                CHANNEL_ID,
                "GoShare WebDAV Server",
                NotificationManager.IMPORTANCE_LOW
            ).apply {
                description = "Shows notifications when the WebDAV server daemon is running"
                setShowBadge(false)
            }
            val manager = getSystemService(NotificationManager::class.java)
            manager.createNotificationChannel(channel)
        }
    }

    private fun acquireLocks(keepCpuAwake: Boolean, keepWifiHighPerf: Boolean) {
        try {
            if (keepCpuAwake && wakeLock?.isHeld != true) {
                val powerManager = getSystemService(Context.POWER_SERVICE) as PowerManager
                wakeLock = powerManager.newWakeLock(
                    PowerManager.PARTIAL_WAKE_LOCK,
                    "GoShare:WebdavServerCpuLock"
                ).apply {
                    setReferenceCounted(false)
                    acquire(12 * 60 * 60 * 1000L)
                }
            }

            if (keepWifiHighPerf) {
                val wifiManager = applicationContext.getSystemService(Context.WIFI_SERVICE) as WifiManager
                if (wifiLock?.isHeld != true) {
                    val lockMode = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                        WifiManager.WIFI_MODE_FULL_LOW_LATENCY
                    } else {
                        @Suppress("DEPRECATION")
                        WifiManager.WIFI_MODE_FULL_HIGH_PERF
                    }
                    wifiLock = wifiManager.createWifiLock(lockMode, "GoShare:WebdavServerWifiLock").apply {
                        setReferenceCounted(false)
                        acquire()
                    }
                }
                if (multicastLock?.isHeld != true) {
                    multicastLock = wifiManager.createMulticastLock("GoShare:WebdavMulticastLock").apply {
                        setReferenceCounted(false)
                        acquire()
                    }
                }
            }
        } catch (e: Exception) {
            Log.w(TAG, "Failed to acquire locks: ${e.message}")
        }
    }

    private fun releaseLocks() {
        try {
            wakeLock?.let { if (it.isHeld) it.release() }
            wakeLock = null

            wifiLock?.let { if (it.isHeld) it.release() }
            wifiLock = null

            multicastLock?.let { if (it.isHeld) it.release() }
            multicastLock = null
        } catch (_: Exception) {
        }
    }

    private val webdavEventListener = object : sharebridge.WebdavEventListener {
        override fun onWebdavLog(message: String) {
            addLog(message)
        }
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onDestroy() {
        super.onDestroy()
        NetworkUtils.removeIpChangeListener(ipChangeListener)
        stopServer()
        serviceScope.cancel()
    }
}
