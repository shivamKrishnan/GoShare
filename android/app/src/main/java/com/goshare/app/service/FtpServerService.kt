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
import com.goshare.app.bridge.ConnectedClient
import com.goshare.app.bridge.FtpBridgeWrapper
import com.goshare.app.bridge.ServerEventListener
import com.goshare.app.data.ServerSettings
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
import kotlinx.coroutines.launch

/**
 * Foreground Service hosting the Go FTP Server runtime.
 * Ensures the server continues running indefinitely when the application is backgrounded or phone is locked.
 */
class FtpServerService : Service() {

    private val serviceScope = CoroutineScope(Dispatchers.IO + SupervisorJob())
    private var wakeLock: PowerManager.WakeLock? = null
    private var wifiLock: WifiManager.WifiLock? = null
    private var multicastLock: WifiManager.MulticastLock? = null

    private data class RunningFtpParams(
        val rootDir: String,
        val port: Int,
        val username: String,
        val password: String,
        val readOnly: Boolean,
        val anonymousAllowed: Boolean,
        val enableFTPS: Boolean,
        val bufferSizeKB: Int,
        val idleTimeoutSec: Int,
        val connTimeoutSec: Int,
        val pasvStart: Int,
        val pasvEnd: Int,
        val disableMLSD: Boolean,
        val deflate: Boolean
    )

    private var runningParams: RunningFtpParams? = null
    private var isSeamlessRestarting = false

    private val ipChangeListener = NetworkUtils.OnIpChangeListener { newIp, oldIp ->
        if (!_serverState.value.isRunning) return@OnIpChangeListener
        val params = runningParams ?: return@OnIpChangeListener

        if (newIp != null && !newIp.startsWith("127.")) {
            addLog("⚠️ Network IP changed: ${oldIp ?: "unknown"} ➔ $newIp. Seamlessly restarting FTP server...")
            serviceScope.launch {
                isSeamlessRestarting = true
                FtpBridgeWrapper.stopServer()
                delay(150)
                launchServer(
                    rootDir = params.rootDir,
                    port = params.port,
                    username = params.username,
                    password = params.password,
                    readOnly = params.readOnly,
                    anonymousAllowed = params.anonymousAllowed,
                    enableFTPS = params.enableFTPS,
                    bufferSizeKB = params.bufferSizeKB,
                    idleTimeoutSec = params.idleTimeoutSec,
                    connTimeoutSec = params.connTimeoutSec,
                    pasvStart = params.pasvStart,
                    pasvEnd = params.pasvEnd,
                    disableMLSD = params.disableMLSD,
                    deflate = params.deflate
                )
                isSeamlessRestarting = false
            }
        } else {
            addLog("⚠️ Network disconnected. FTP server waiting for Wi-Fi or Hotspot connection...")
            updateServerState { it.copy(ipAddress = null) }
            updateNotification(params.port, null, _serverState.value.connectedClients, params.enableFTPS)
        }
    }

    companion object {
        private const val TAG = "GoShare"

        const val ACTION_START = "com.goshare.app.action.START_SERVER"
        const val ACTION_STOP = "com.goshare.app.action.STOP_SERVER"

        const val EXTRA_ROOT_DIR = "extra_root_dir"
        const val EXTRA_PORT = "extra_port"
        const val EXTRA_USERNAME = "extra_username"
        const val EXTRA_PASSWORD = "extra_password"
        const val EXTRA_READ_ONLY = "extra_read_only"
        const val EXTRA_ANONYMOUS_ALLOWED = "extra_anonymous_allowed"
        const val EXTRA_ENABLE_FTPS = "extra_enable_ftps"
        const val EXTRA_BUFFER_SIZE_KB = "extra_buffer_size_kb"
        const val EXTRA_IDLE_TIMEOUT_SEC = "extra_idle_timeout_sec"
        const val EXTRA_CONN_TIMEOUT_SEC = "extra_conn_timeout_sec"
        const val EXTRA_PASV_START = "extra_pasv_start"
        const val EXTRA_PASV_END = "extra_pasv_end"
        const val EXTRA_DISABLE_MLSD = "extra_disable_mlsd"
        const val EXTRA_DEFLATE = "extra_deflate"
        const val EXTRA_KEEP_CPU_AWAKE = "extra_keep_cpu_awake"
        const val EXTRA_KEEP_WIFI_HIGH_PERF = "extra_keep_wifi_high_perf"

        private const val NOTIFICATION_ID = 2121
        private const val CHANNEL_ID = "goshare_server_channel"

        data class ServerState(
            val isRunning: Boolean = false,
            val port: Int = 2121,
            val ipAddress: String? = null,
            val rootDir: String = "",
            val connectedClients: Int = 0,
            val connectedClientsList: List<ConnectedClient> = emptyList(),
            val bufferSizeKB: Int = 128,
            val enableFTPS: Boolean = true,
            val logs: List<String> = emptyList()
        ) {
            val clientCount: Int
                get() = connectedClients
            val clientIps: List<String>
                get() = connectedClientsList.map { it.ip.ifEmpty { it.remoteAddr } }
        }

        private val _serverState = MutableStateFlow(ServerState())
        val serverState: StateFlow<ServerState> = _serverState.asStateFlow()

        fun start(
            context: Context,
            settings: ServerSettings
        ) {
            val intent = Intent(context, FtpServerService::class.java).apply {
                action = ACTION_START
                putExtra(EXTRA_ROOT_DIR, settings.rootDir)
                putExtra(EXTRA_PORT, settings.port)
                putExtra(EXTRA_USERNAME, settings.username)
                putExtra(EXTRA_PASSWORD, settings.password)
                putExtra(EXTRA_READ_ONLY, settings.readOnly)
                putExtra(EXTRA_ANONYMOUS_ALLOWED, settings.anonymousAllowed)
                putExtra(EXTRA_ENABLE_FTPS, settings.enableFTPS)
                putExtra(EXTRA_BUFFER_SIZE_KB, settings.bufferSizeKB)
                putExtra(EXTRA_IDLE_TIMEOUT_SEC, settings.idleTimeoutSec)
                putExtra(EXTRA_CONN_TIMEOUT_SEC, settings.connectionTimeoutSec)
                putExtra(EXTRA_PASV_START, settings.pasvPortStart)
                putExtra(EXTRA_PASV_END, settings.pasvPortEnd)
                putExtra(EXTRA_DISABLE_MLSD, settings.disableMLSD)
                putExtra(EXTRA_DEFLATE, settings.deflateCompression)
                putExtra(EXTRA_KEEP_CPU_AWAKE, settings.keepCpuAwake)
                putExtra(EXTRA_KEEP_WIFI_HIGH_PERF, settings.keepWifiHighPerf)
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                context.startForegroundService(intent)
            } else {
                context.startService(intent)
            }
        }

        fun start(
            context: Context,
            rootDir: String,
            port: Int,
            username: String,
            password: String,
            readOnly: Boolean
        ) {
            start(
                context,
                ServerSettings(
                    rootDir = rootDir,
                    port = port,
                    username = username,
                    password = password,
                    readOnly = readOnly
                )
            )
        }

        fun stop(context: Context) {
            val intent = Intent(context, FtpServerService::class.java).apply {
                action = ACTION_STOP
            }
            context.startService(intent)
        }

        fun clearLogs() {
            _serverState.value = _serverState.value.copy(logs = emptyList())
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
                val rootDir = intent.getStringExtra(EXTRA_ROOT_DIR).orEmpty()
                val port = intent.getIntExtra(EXTRA_PORT, 2121)
                val username = intent.getStringExtra(EXTRA_USERNAME).orEmpty()
                val password = intent.getStringExtra(EXTRA_PASSWORD).orEmpty()
                val readOnly = intent.getBooleanExtra(EXTRA_READ_ONLY, false)
                val anonymousAllowed = intent.getBooleanExtra(EXTRA_ANONYMOUS_ALLOWED, false)
                val enableFTPS = intent.getBooleanExtra(EXTRA_ENABLE_FTPS, true)
                val bufferSizeKB = intent.getIntExtra(EXTRA_BUFFER_SIZE_KB, 128)
                val idleTimeoutSec = intent.getIntExtra(EXTRA_IDLE_TIMEOUT_SEC, 300)
                val connTimeoutSec = intent.getIntExtra(EXTRA_CONN_TIMEOUT_SEC, 30)
                val pasvStart = intent.getIntExtra(EXTRA_PASV_START, port + 1)
                val pasvEnd = intent.getIntExtra(EXTRA_PASV_END, port + 20)
                val disableMLSD = intent.getBooleanExtra(EXTRA_DISABLE_MLSD, false)
                val deflate = intent.getBooleanExtra(EXTRA_DEFLATE, false)
                val keepCpuAwake = intent.getBooleanExtra(EXTRA_KEEP_CPU_AWAKE, true)
                val keepWifiHighPerf = intent.getBooleanExtra(EXTRA_KEEP_WIFI_HIGH_PERF, true)

                runningParams = RunningFtpParams(
                    rootDir = rootDir,
                    port = port,
                    username = username,
                    password = password,
                    readOnly = readOnly,
                    anonymousAllowed = anonymousAllowed,
                    enableFTPS = enableFTPS,
                    bufferSizeKB = bufferSizeKB,
                    idleTimeoutSec = idleTimeoutSec,
                    connTimeoutSec = connTimeoutSec,
                    pasvStart = pasvStart,
                    pasvEnd = pasvEnd,
                    disableMLSD = disableMLSD,
                    deflate = deflate
                )

                acquireLocks(keepCpuAwake, keepWifiHighPerf)
                startForegroundServiceNotification(port, enableFTPS)
                launchServer(
                    rootDir = rootDir,
                    port = port,
                    username = username,
                    password = password,
                    readOnly = readOnly,
                    anonymousAllowed = anonymousAllowed,
                    enableFTPS = enableFTPS,
                    bufferSizeKB = bufferSizeKB,
                    idleTimeoutSec = idleTimeoutSec,
                    connTimeoutSec = connTimeoutSec,
                    pasvStart = pasvStart,
                    pasvEnd = pasvEnd,
                    disableMLSD = disableMLSD,
                    deflate = deflate
                )
            }

            ACTION_STOP -> {
                runningParams = null
                stopServer()
                stopForeground(STOP_FOREGROUND_REMOVE)
                stopSelf()
            }
        }
        return START_STICKY
    }

    private fun launchServer(
        rootDir: String,
        port: Int,
        username: String,
        password: String,
        readOnly: Boolean,
        anonymousAllowed: Boolean,
        enableFTPS: Boolean,
        bufferSizeKB: Int,
        idleTimeoutSec: Int,
        connTimeoutSec: Int,
        pasvStart: Int,
        pasvEnd: Int,
        disableMLSD: Boolean,
        deflate: Boolean
    ) {
        serviceScope.launch {
            val ip = NetworkUtils.getLocalIpv4Address(applicationContext)

            val listener = object : ServerEventListener {
                override fun onStatusChanged(running: Boolean, message: String) {
                    addLog(if (running) "🚀 $message" else "🛑 $message")
                    updateServerState {
                        it.copy(
                            isRunning = running,
                            port = port,
                            ipAddress = ip,
                            rootDir = rootDir,
                            bufferSizeKB = bufferSizeKB,
                            enableFTPS = enableFTPS
                        )
                    }
                    if (!running) {
                        if (!isSeamlessRestarting) {
                            stopForeground(STOP_FOREGROUND_REMOVE)
                            stopSelf()
                        }
                    } else {
                        updateNotification(port, ip, _serverState.value.connectedClients, enableFTPS)
                    }
                }

                override fun onClientConnected(remoteAddr: String) {
                    addLog("🔗 Client connected: $remoteAddr")
                    val clientList = fetchClients()
                    val uniqueIpCount = clientList.map { it.ip }.filter { it.isNotBlank() }.distinct().size
                    val count = maxOf(uniqueIpCount, 1)
                    updateServerState { it.copy(connectedClients = count, connectedClientsList = clientList) }
                }

                override fun onClientDisconnected(remoteAddr: String) {
                    addLog("🔌 Client disconnected: $remoteAddr")
                    val clientList = fetchClients()
                    val uniqueIpCount = clientList.map { it.ip }.filter { it.isNotBlank() }.distinct().size
                    updateServerState { it.copy(connectedClients = uniqueIpCount, connectedClientsList = clientList) }
                }

                override fun onTransferEvent(event: String) {
                    addLog(event)
                }

                override fun onLogError(errMessage: String) {
                    addLog("❌ $errMessage")
                }
            }

            val modeStr = if (enableFTPS) "FTPS (TLS enabled)" else "Plain FTP"
            addLog("[VERBOSE] Starting $modeStr Server on port $port (Root: $rootDir)...")
            val result = FtpBridgeWrapper.startServer(
                rootDir = rootDir,
                port = port,
                username = username,
                password = password,
                readOnly = readOnly,
                anonymousAllowed = anonymousAllowed,
                enableFTPS = enableFTPS,
                bufferSizeKB = bufferSizeKB,
                idleTimeoutSec = idleTimeoutSec,
                connectionTimeoutSec = connTimeoutSec,
                pasvPortStart = pasvStart,
                pasvPortEnd = pasvEnd,
                disableMLSD = disableMLSD,
                deflateCompression = deflate,
                listener = listener
            )

            result.onSuccess {
                serviceScope.launch {
                    val probe = NetworkDiagnosticsHelper.nudgeGatewayOnStartup(applicationContext)
                    addLog(probe.summaryLog)
                }
            }.onFailure { error ->
                addLog("❌ Failed to start FTP server: ${error.localizedMessage}")
                updateServerState { it.copy(isRunning = false, connectedClientsList = emptyList()) }
                if (!isSeamlessRestarting) {
                    stopForeground(STOP_FOREGROUND_REMOVE)
                    stopSelf()
                }
            }
        }
    }

    private fun fetchClients(): List<ConnectedClient> {
        return FtpBridgeWrapper.getConnectedClients()
    }

    private fun stopServer() {
        addLog("[VERBOSE] Stopping FTP Server...")
        FtpBridgeWrapper.stopServer()
        updateServerState {
            it.copy(
                isRunning = false,
                connectedClients = 0,
                connectedClientsList = emptyList()
            )
        }
        releaseLocks()
    }

    private fun addLog(message: String) {
        Log.i(TAG, message)
        val timestamp = java.text.SimpleDateFormat("HH:mm:ss", java.util.Locale.getDefault())
            .format(java.util.Date())
        val entry = "[$timestamp] $message"
        updateServerState { state ->
            val updatedLogs = LogBufferHelper.appendBounded(state.logs, entry)
            state.copy(logs = updatedLogs)
        }
    }

    private fun updateServerState(update: (ServerState) -> ServerState) {
        val prev = _serverState.value
        val next = update(prev)
        _serverState.value = next
        if (prev.isRunning != next.isRunning || prev.ipAddress != next.ipAddress || prev.port != next.port) {
            GoShareTileService.requestTileUpdate(applicationContext)
        }
    }

    private fun createNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(
                CHANNEL_ID,
                "GoShare Server Service",
                NotificationManager.IMPORTANCE_LOW
            ).apply {
                description = "Shows persistent status while file server is running"
                setShowBadge(false)
            }
            val manager = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            manager.createNotificationChannel(channel)
        }
    }

    private fun buildNotification(port: Int, ip: String?, clients: Int, enableFTPS: Boolean): Notification {
        val openAppIntent = Intent(this, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_SINGLE_TOP
        }
        val openPendingIntent = PendingIntent.getActivity(
            this,
            0,
            openAppIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val stopIntent = Intent(this, FtpServerService::class.java).apply {
            action = ACTION_STOP
        }
        val stopPendingIntent = PendingIntent.getService(
            this,
            1,
            stopIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val url =
            if (ip != null) NetworkUtils.getFormattedFtpUrl(ip, port) else "Waiting for Wi-Fi or Hotspot network..."
        val mode = if (enableFTPS) "FTPS (TLS)" else "Plain FTP"
        val contentText = "$url • $mode | Active Clients: $clients"

        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_notification_server)
            .setContentTitle(if (enableFTPS) "FTPS Server Running (TLS)" else "FTP Server Running (Plain)")
            .setContentText(contentText)
            .setContentIntent(openPendingIntent)
            .setOngoing(true)
            .addAction(android.R.drawable.ic_menu_close_clear_cancel, "Stop Server", stopPendingIntent)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .build()
    }

    private fun startForegroundServiceNotification(port: Int, enableFTPS: Boolean) {
        val ip = NetworkUtils.getLocalIpv4Address(applicationContext)
        val notification = buildNotification(port, ip, 0, enableFTPS)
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

    private fun updateNotification(port: Int, ip: String?, clients: Int, enableFTPS: Boolean) {
        val notification = buildNotification(port, ip, clients, enableFTPS)
        val manager = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        manager.notify(NOTIFICATION_ID, notification)
    }

    /**
     * Acquires indefinite WakeLock, HighPerf WifiLock, and MulticastLock to prevent
     * background sleep, socket kill, and Wi-Fi ARP/multicast packet drops when the screen turns off.
     */
    private fun acquireLocks(keepCpuAwake: Boolean, keepWifiHighPerf: Boolean) {
        try {
            if (keepCpuAwake) {
                if (wakeLock?.isHeld != true) {
                    val powerManager = getSystemService(Context.POWER_SERVICE) as PowerManager
                    wakeLock = powerManager.newWakeLock(
                        PowerManager.PARTIAL_WAKE_LOCK,
                        "GoShare::FtpCpuLock"
                    ).apply {
                        setReferenceCounted(false)
                        acquire(24 * 60 * 60 * 1000L)
                    }
                    Log.i(TAG, "Acquired indefinite 24h partial WakeLock")
                }
            }

            if (keepWifiHighPerf) {
                val wifiManager = applicationContext.getSystemService(Context.WIFI_SERVICE) as WifiManager
                if (wifiLock?.isHeld != true) {
                    val mode = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                        WifiManager.WIFI_MODE_FULL_LOW_LATENCY
                    } else {
                        @Suppress("DEPRECATION")
                        WifiManager.WIFI_MODE_FULL_HIGH_PERF
                    }
                    wifiLock = wifiManager.createWifiLock(mode, "GoShare::FtpWifiLock").apply {
                        setReferenceCounted(false)
                        acquire()
                    }
                    Log.i(TAG, "Acquired Wi-Fi Low-Latency / High-Performance Lock")
                }
                if (multicastLock?.isHeld != true) {
                    multicastLock = wifiManager.createMulticastLock("GoShare::FtpMulticastLock").apply {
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

            Log.i(TAG, "Released WakeLock, WifiLock, and MulticastLock")
        } catch (_: Exception) {
        }
    }

    override fun onDestroy() {
        super.onDestroy()
        NetworkUtils.removeIpChangeListener(ipChangeListener)
        serviceScope.cancel()
        releaseLocks()
        FtpBridgeWrapper.stopServer()
    }

    override fun onBind(intent: Intent?): IBinder? = null
}
