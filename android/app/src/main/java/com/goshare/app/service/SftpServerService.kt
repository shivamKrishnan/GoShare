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
import com.goshare.app.bridge.SftpBridgeWrapper
import com.goshare.app.data.SftpSettings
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
import java.io.File

/**
 * Foreground Service hosting the embedded SFTP (SSH File Transfer Protocol) daemon.
 * Ensures the SSH/SFTP server remains active when backgrounded or locked.
 */
class SftpServerService : Service() {

    private val serviceJob = SupervisorJob()
    private val serviceScope = CoroutineScope(Dispatchers.IO + serviceJob)

    private var wakeLock: PowerManager.WakeLock? = null
    private var wifiLock: WifiManager.WifiLock? = null
    private var multicastLock: WifiManager.MulticastLock? = null
    private var runningSettings: SftpSettings? = null

    private val ipChangeListener = NetworkUtils.OnIpChangeListener { newIp, oldIp ->
        if (!_sftpState.value.isRunning) return@OnIpChangeListener
        val settings = runningSettings ?: return@OnIpChangeListener

        if (newIp != null && !newIp.startsWith("127.")) {
            addLog("⚠️ Network IP changed: ${oldIp ?: "unknown"} ➔ $newIp. Seamlessly restarting SFTP server...")
            serviceScope.launch {
                SftpBridgeWrapper.stopServer()
                delay(150)
                val keysDir = File(applicationContext.filesDir, "sftp_keys").apply { mkdirs() }.absolutePath
                val result = SftpBridgeWrapper.startServer(
                    rootDir = settings.rootDir,
                    port = settings.port,
                    username = settings.username,
                    password = settings.password,
                    readOnly = settings.readOnly,
                    keysDir = keysDir
                )
                result.onSuccess {
                    addLog("✅ SFTP server seamlessly restarted on sftp://${settings.username}@$newIp:${settings.port}")
                    updateState {
                        it.copy(
                            isRunning = true,
                            port = settings.port,
                            ipAddress = newIp,
                            rootDir = settings.rootDir,
                            username = settings.username,
                            readOnly = settings.readOnly
                        )
                    }
                    updateNotification(settings.port, newIp, settings.username)
                    serviceScope.launch {
                        val probe = NetworkDiagnosticsHelper.nudgeGatewayOnStartup(applicationContext)
                        addLog(probe.summaryLog)
                    }
                }.onFailure { err ->
                    addLog("❌ Failed to restart SFTP server on new IP: ${err.localizedMessage}")
                }
            }
        } else {
            addLog("⚠️ Network disconnected. SFTP server waiting for Wi-Fi or Hotspot connection...")
            updateState { it.copy(ipAddress = null) }
            updateNotification(settings.port, null, settings.username)
        }
    }

    companion object {
        private const val TAG = "SftpServerService"

        const val ACTION_START = "com.goshare.app.action.START_SFTP_SERVER"
        const val ACTION_STOP = "com.goshare.app.action.STOP_SFTP_SERVER"

        const val EXTRA_PORT = "extra_sftp_port"
        const val EXTRA_DIR = "extra_sftp_dir"
        const val EXTRA_USER = "extra_sftp_user"
        const val EXTRA_PASS = "extra_sftp_pass"
        const val EXTRA_READ_ONLY = "extra_sftp_read_only"
        const val EXTRA_KEEP_CPU_AWAKE = "extra_sftp_keep_cpu_awake"
        const val EXTRA_KEEP_WIFI_HIGH_PERF = "extra_sftp_keep_wifi_high_perf"

        private const val NOTIFICATION_ID = 2222
        private const val CHANNEL_ID = "gosftp_server_channel"

        data class SftpServerState(
            val isRunning: Boolean = false,
            val port: Int = 2222,
            val ipAddress: String? = null,
            val rootDir: String = "",
            val username: String = "",
            val readOnly: Boolean = false,
            val activeClientsCount: Int = 0,
            val logs: List<String> = emptyList()
        )

        private val _sftpState = MutableStateFlow(SftpServerState())
        val sftpState: StateFlow<SftpServerState> = _sftpState.asStateFlow()

        fun start(context: Context, settings: SftpSettings) {
            val general = com.goshare.app.data.SettingsRepository.getInstance(context).loadServerSettings()
            val intent = Intent(context, SftpServerService::class.java).apply {
                action = ACTION_START
                putExtra(EXTRA_PORT, settings.port)
                putExtra(EXTRA_DIR, settings.rootDir)
                putExtra(EXTRA_USER, settings.username)
                putExtra(EXTRA_PASS, settings.password)
                putExtra(EXTRA_READ_ONLY, settings.readOnly)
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
            val intent = Intent(context, SftpServerService::class.java).apply {
                action = ACTION_STOP
            }
            context.startService(intent)
        }

        fun clearLogs() {
            _sftpState.update { it.copy(logs = emptyList()) }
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
                val port = intent.getIntExtra(EXTRA_PORT, 2222)
                val dir = intent.getStringExtra(EXTRA_DIR).orEmpty()
                val user = intent.getStringExtra(EXTRA_USER).orEmpty()
                val pass = intent.getStringExtra(EXTRA_PASS).orEmpty()
                val readOnly = intent.getBooleanExtra(EXTRA_READ_ONLY, false)
                val keepCpuAwake = intent.getBooleanExtra(EXTRA_KEEP_CPU_AWAKE, true)
                val keepWifiHighPerf = intent.getBooleanExtra(EXTRA_KEEP_WIFI_HIGH_PERF, true)

                runningSettings = SftpSettings(
                    port = port,
                    rootDir = dir,
                    username = user,
                    password = pass,
                    readOnly = readOnly
                )

                acquireLocks(keepCpuAwake, keepWifiHighPerf)
                startForegroundNotification(port, user)
                launchServer(port, dir, user, pass, readOnly)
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
        readOnly: Boolean
    ) {
        serviceScope.launch {
            val ip = NetworkUtils.getLocalIpv4Address(applicationContext)
            addLog("[VERBOSE] Starting SFTP (SSH File Transfer) Server on port $port (Root: $dir, Read-Only: $readOnly)...")

            // Register real-time log listener before starting
            SftpBridgeWrapper.setEventListener(sftpEventListener)

            // Dedicated private app internal storage for SSH host keys so they remain 100% persistent
            val keysDir = File(applicationContext.filesDir, "sftp_keys").apply { mkdirs() }.absolutePath

            val result = SftpBridgeWrapper.startServer(
                rootDir = dir,
                port = port,
                username = user,
                password = pass,
                readOnly = readOnly,
                keysDir = keysDir
            )
            result.onSuccess {
                addLog("[VERBOSE] SFTP Server service ready on port $port")
                updateState {
                    it.copy(
                        isRunning = true,
                        port = port,
                        ipAddress = ip,
                        rootDir = dir,
                        username = user,
                        readOnly = readOnly
                    )
                }
                updateNotification(port, ip, user)
                serviceScope.launch {
                    val probe = NetworkDiagnosticsHelper.nudgeGatewayOnStartup(applicationContext)
                    addLog(probe.summaryLog)
                }
            }.onFailure { err ->
                addLog("❌ Failed to start SFTP server: ${err.localizedMessage}")
                SftpBridgeWrapper.setEventListener(null)
                updateState { it.copy(isRunning = false) }
                stopForeground(STOP_FOREGROUND_REMOVE)
                stopSelf()
            }
        }
    }

    private fun stopServer() {
        addLog("🛑 SFTP Server stopped")
        SftpBridgeWrapper.setEventListener(null)
        SftpBridgeWrapper.stopServer()
        updateState { it.copy(isRunning = false) }
        releaseLocks()
    }

    private fun addLog(message: String) {
        Log.i(TAG, message)
        val timestamp = java.text.SimpleDateFormat("HH:mm:ss", java.util.Locale.getDefault())
            .format(java.util.Date())
        val entry = "[$timestamp] $message"
        _sftpState.update { state ->
            val updatedLogs = LogBufferHelper.appendBounded(state.logs, entry)
            state.copy(
                logs = updatedLogs,
                activeClientsCount = SftpBridgeWrapper.getActiveClientsCount()
            )
        }
    }

    private fun updateState(update: (SftpServerState) -> SftpServerState) {
        val prev = _sftpState.value
        var shouldNotifyTile = false
        _sftpState.update { cur ->
            val next = update(cur)
            shouldNotifyTile =
                (cur.isRunning != next.isRunning || cur.ipAddress != next.ipAddress || cur.port != next.port)
            next
        }
        if (shouldNotifyTile || prev.isRunning != _sftpState.value.isRunning) {
            GoShareTileService.requestTileUpdate(applicationContext)
        }
    }

    private fun startForegroundNotification(port: Int, username: String) {
        val userLabel = if (username.isNotBlank()) "User: $username" else "Anonymous"
        val notification = buildNotification(
            "SFTP Server Starting...",
            "Port: $port | $userLabel"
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

    private fun updateNotification(port: Int, ip: String?, username: String) {
        val userLabel = if (username.isNotBlank()) "User: $username" else "Anonymous"
        val subtitle = if (ip != null) {
            "sftp://$ip:$port/ | $userLabel"
        } else {
            "Waiting for Wi-Fi or Hotspot network..."
        }
        val notification = buildNotification(
            "SFTP Server Running",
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
            .setSmallIcon(R.drawable.ic_notification_sftp)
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
                "GoSFTP Server Service",
                NotificationManager.IMPORTANCE_LOW
            ).apply {
                description = "Background service hosting the embedded Go SFTP server"
                setShowBadge(false)
            }
            val manager = getSystemService(NotificationManager::class.java)
            manager?.createNotificationChannel(channel)
        }
    }

    private fun acquireLocks(keepCpuAwake: Boolean, keepWifiHighPerf: Boolean) {
        try {
            if (keepCpuAwake && wakeLock?.isHeld != true) {
                val pm = getSystemService(Context.POWER_SERVICE) as PowerManager
                wakeLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "GoSFTP:ServerWakeLock").apply {
                    setReferenceCounted(false)
                    acquire(12 * 60 * 60 * 1000L)
                }
            }
            if (keepWifiHighPerf) {
                val wm = applicationContext.getSystemService(Context.WIFI_SERVICE) as WifiManager
                if (wifiLock?.isHeld != true) {
                    wifiLock = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                        wm.createWifiLock(WifiManager.WIFI_MODE_FULL_LOW_LATENCY, "GoSFTP:WifiLock")
                    } else {
                        @Suppress("DEPRECATION")
                        wm.createWifiLock(WifiManager.WIFI_MODE_FULL_HIGH_PERF, "GoSFTP:WifiLock")
                    }.apply {
                        setReferenceCounted(false)
                        acquire()
                    }
                }
                if (multicastLock?.isHeld != true) {
                    multicastLock = wm.createMulticastLock("GoSFTP:MulticastLock").apply {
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

    private val sftpEventListener = object : sharebridge.SftpEventListener {
        override fun onSftpLog(message: String) {
            addLog(message)
        }
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onDestroy() {
        NetworkUtils.removeIpChangeListener(ipChangeListener)
        stopServer()
        serviceScope.cancel()
        super.onDestroy()
    }
}
