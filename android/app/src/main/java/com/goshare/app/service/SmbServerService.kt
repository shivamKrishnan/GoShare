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
import com.goshare.app.bridge.SmbBridgeWrapper
import com.goshare.app.data.SmbSettings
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
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/**
 * Foreground service hosting the embedded Go SMB2/3 server runtime
 * and mDNS/WS-Discovery network discovery responders.
 */
class SmbServerService : Service() {

    private val serviceScope = CoroutineScope(Dispatchers.IO + SupervisorJob())
    private val lifecycleMutex = Mutex()
    private var wakeLock: PowerManager.WakeLock? = null
    private var wifiLock: WifiManager.WifiLock? = null
    private var multicastLock: WifiManager.MulticastLock? = null

    @Volatile
    private var runningSettings: SmbSettings? = null

    @Volatile
    private var shouldBeRunning: Boolean = false

    private val smbEventListener = object : sharebridge.SmbEventListener {
        override fun onSmbLog(message: String) {
            addLog(message)
        }
    }

    private val ipChangeListener = NetworkUtils.OnIpChangeListener { newIp, oldIp ->
        if (!shouldBeRunning || !_smbState.value.isRunning) return@OnIpChangeListener

        if (newIp != null && !newIp.startsWith("127.")) {
            serviceScope.launch {
                lifecycleMutex.withLock {
                    if (!shouldBeRunning) return@withLock
                    val settings = runningSettings ?: return@withLock
                    val localAddressesCsv = NetworkUtils.getLocalLanAddresses(applicationContext).joinToString(",")

                    if (SmbBridgeWrapper.isServerRunning()) {
                        SmbBridgeWrapper.refreshNetwork(localAddressesCsv)
                        addLog("🔄 Network IP changed: ${oldIp ?: "unknown"} ➔ $newIp. Refreshed SMB discovery seamlessly (smb://$newIp:${settings.port}/${settings.shareName})")
                        updateState {
                            it.copy(
                                isRunning = true,
                                port = settings.port,
                                ipAddress = newIp,
                                shareDir = settings.shareDir,
                                shareName = settings.shareName,
                                serverName = settings.serverName,
                                workgroup = settings.workgroup,
                                discoveryEnabled = settings.discoveryEnabled
                            )
                        }
                        updateNotification(settings.port, newIp, settings.shareName, settings.serverName)
                        serviceScope.launch {
                            val probe = NetworkDiagnosticsHelper.nudgeGatewayOnStartup(applicationContext)
                            addLog(probe.summaryLog)
                        }
                    } else {
                        addLog("⚠️ Network IP changed: ${oldIp ?: "unknown"} ➔ $newIp. Restarting SMB server...")
                        val result = SmbBridgeWrapper.startServer(
                            port = settings.port,
                            localPath = settings.shareDir,
                            username = settings.username,
                            password = settings.password,
                            shareName = settings.shareName,
                            serverName = settings.serverName,
                            workgroup = settings.workgroup,
                            discoveryEnabled = settings.discoveryEnabled,
                            localAddressesCsv = localAddressesCsv
                        )
                        result.onSuccess {
                            addLog("✅ SMB server started on smb://$newIp:${settings.port}/${settings.shareName}")
                            updateState {
                                it.copy(
                                    isRunning = true,
                                    port = settings.port,
                                    ipAddress = newIp,
                                    shareDir = settings.shareDir,
                                    shareName = settings.shareName,
                                    serverName = settings.serverName,
                                    workgroup = settings.workgroup,
                                    discoveryEnabled = settings.discoveryEnabled
                                )
                            }
                            updateNotification(settings.port, newIp, settings.shareName, settings.serverName)
                            serviceScope.launch {
                                val probe = NetworkDiagnosticsHelper.nudgeGatewayOnStartup(applicationContext)
                                addLog(probe.summaryLog)
                            }
                        }.onFailure { err ->
                            addLog("❌ Failed to restart SMB server on new IP: ${err.localizedMessage}")
                        }
                    }
                }
            }
        } else {
            val settings = runningSettings ?: return@OnIpChangeListener
            addLog("⚠️ Network disconnected. SMB server waiting for Wi-Fi or Hotspot connection...")
            updateState { it.copy(ipAddress = null) }
            updateNotification(settings.port, null, settings.shareName, settings.serverName)
        }
    }

    companion object {
        private const val TAG = "GoSMB"

        const val ACTION_START = "com.goshare.app.action.START_SMB_SERVER"
        const val ACTION_STOP = "com.goshare.app.action.STOP_SMB_SERVER"

        const val EXTRA_PORT = "extra_smb_port"
        const val EXTRA_DIR = "extra_smb_dir"
        const val EXTRA_USER = "extra_smb_user"
        const val EXTRA_PASS = "extra_smb_pass"
        const val EXTRA_SHARE_NAME = "extra_smb_share_name"
        const val EXTRA_SERVER_NAME = "extra_smb_server_name"
        const val EXTRA_WORKGROUP = "extra_smb_workgroup"
        const val EXTRA_DISCOVERY = "extra_smb_discovery"
        const val EXTRA_KEEP_CPU_AWAKE = "extra_smb_keep_cpu_awake"
        const val EXTRA_KEEP_WIFI_HIGH_PERF = "extra_keep_wifi_high_perf"

        private const val NOTIFICATION_ID = 4450
        private const val CHANNEL_ID = "gosmb_server_channel"

        data class SmbServerState(
            val isRunning: Boolean = false,
            val port: Int = 4450,
            val ipAddress: String? = null,
            val shareDir: String = "",
            val shareName: String = "share",
            val serverName: String = "GOSHARE-SMB",
            val workgroup: String = "WORKGROUP",
            val discoveryEnabled: Boolean = true,
            val logs: List<String> = emptyList()
        )

        private val _smbState = MutableStateFlow(SmbServerState())
        val smbState: StateFlow<SmbServerState> = _smbState.asStateFlow()

        fun start(context: Context, settings: SmbSettings) {
            val general = com.goshare.app.data.SettingsRepository.getInstance(context).loadServerSettings()
            val intent = Intent(context, SmbServerService::class.java).apply {
                action = ACTION_START
                putExtra(EXTRA_PORT, settings.port)
                putExtra(EXTRA_DIR, settings.shareDir)
                putExtra(EXTRA_USER, settings.username)
                putExtra(EXTRA_PASS, settings.password)
                putExtra(EXTRA_SHARE_NAME, settings.shareName)
                putExtra(EXTRA_SERVER_NAME, settings.serverName)
                putExtra(EXTRA_WORKGROUP, settings.workgroup)
                putExtra(EXTRA_DISCOVERY, settings.discoveryEnabled)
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
            val intent = Intent(context, SmbServerService::class.java).apply {
                action = ACTION_STOP
            }
            context.startService(intent)
        }

        fun clearLogs() {
            _smbState.update { it.copy(logs = emptyList()) }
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
                val port = intent.getIntExtra(EXTRA_PORT, 4450)
                val dir = intent.getStringExtra(EXTRA_DIR).orEmpty()
                val user = intent.getStringExtra(EXTRA_USER).orEmpty()
                val pass = intent.getStringExtra(EXTRA_PASS).orEmpty()
                val share = intent.getStringExtra(EXTRA_SHARE_NAME).orEmpty().ifEmpty { "share" }
                val serverName = intent.getStringExtra(EXTRA_SERVER_NAME).orEmpty().ifEmpty { "GOSHARE-SMB" }
                val workgroup = intent.getStringExtra(EXTRA_WORKGROUP).orEmpty().ifEmpty { "WORKGROUP" }
                val discovery = intent.getBooleanExtra(EXTRA_DISCOVERY, true)
                val keepCpuAwake = intent.getBooleanExtra(EXTRA_KEEP_CPU_AWAKE, true)
                val keepWifiHighPerf = intent.getBooleanExtra(EXTRA_KEEP_WIFI_HIGH_PERF, true)

                val settings = SmbSettings(
                    port = port,
                    shareDir = dir,
                    shareName = share,
                    serverName = serverName,
                    workgroup = workgroup,
                    username = user,
                    password = pass,
                    discoveryEnabled = discovery
                )
                runningSettings = settings
                shouldBeRunning = true

                startForegroundNotification(port, share, serverName)
                launchServer(settings, keepCpuAwake, keepWifiHighPerf)
            }

            ACTION_STOP -> {
                shouldBeRunning = false
                runningSettings = null
                serviceScope.launch {
                    lifecycleMutex.withLock {
                        stopServerInternal()
                    }
                    withContext(Dispatchers.Main) {
                        if (!shouldBeRunning) {
                            stopForeground(STOP_FOREGROUND_REMOVE)
                            stopSelf()
                        }
                    }
                }
            }
        }
        return START_STICKY
    }

    private fun launchServer(
        settings: SmbSettings,
        keepCpuAwake: Boolean,
        keepWifiHighPerf: Boolean
    ) {
        serviceScope.launch {
            lifecycleMutex.withLock {
                if (!shouldBeRunning) return@withLock

                if (SmbBridgeWrapper.isServerRunning()) {
                    SmbBridgeWrapper.stopServer()
                    delay(100)
                }

                if (!shouldBeRunning) return@withLock

                acquireLocks(keepCpuAwake, keepWifiHighPerf, settings.discoveryEnabled)

                val ip = NetworkUtils.getLocalIpv4Address(applicationContext)
                val localAddressesCsv = NetworkUtils.getLocalLanAddresses(applicationContext).joinToString(",")
                addLog("[VERBOSE] Starting SMB2/3 Server on port ${settings.port} (Share: \\\\${ip ?: "0.0.0.0"}\\${settings.shareName} -> ${settings.shareDir}, Name: ${settings.serverName}, Discovery: ${settings.discoveryEnabled})...")

                // Connect real-time log listener before starting
                SmbBridgeWrapper.setEventListener(smbEventListener)

                val result = SmbBridgeWrapper.startServer(
                    port = settings.port,
                    localPath = settings.shareDir,
                    username = settings.username,
                    password = settings.password,
                    shareName = settings.shareName,
                    serverName = settings.serverName,
                    workgroup = settings.workgroup,
                    discoveryEnabled = settings.discoveryEnabled,
                    localAddressesCsv = localAddressesCsv
                )
                result.onSuccess {
                    addLog("[VERBOSE] SMB Server service ready on port ${settings.port}")
                    updateState {
                        it.copy(
                            isRunning = true,
                            port = settings.port,
                            ipAddress = ip,
                            shareDir = settings.shareDir,
                            shareName = settings.shareName,
                            serverName = settings.serverName,
                            workgroup = settings.workgroup,
                            discoveryEnabled = settings.discoveryEnabled
                        )
                    }
                    updateNotification(settings.port, ip, settings.shareName, settings.serverName)
                    serviceScope.launch {
                        val probe = NetworkDiagnosticsHelper.nudgeGatewayOnStartup(applicationContext)
                        addLog(probe.summaryLog)
                    }
                }.onFailure { err ->
                    addLog("❌ Failed to start SMB server: ${err.localizedMessage}")
                    shouldBeRunning = false
                    runningSettings = null
                    SmbBridgeWrapper.setEventListener(null)
                    updateState { it.copy(isRunning = false) }
                    releaseLocks()
                    withContext(Dispatchers.Main) {
                        stopForeground(STOP_FOREGROUND_REMOVE)
                        stopSelf()
                    }
                }
            }
        }
    }

    private fun stopServerInternal() {
        val wasRunning = SmbBridgeWrapper.isServerRunning() || _smbState.value.isRunning
        if (wasRunning) {
            addLog("🛑 SMB Server stopped")
        }
        SmbBridgeWrapper.stopServer()
        SmbBridgeWrapper.setEventListener(null)
        updateState { it.copy(isRunning = false) }
        releaseLocks()
    }

    private val logTimeFormatter = ThreadLocal.withInitial {
        java.text.SimpleDateFormat("HH:mm:ss", java.util.Locale.getDefault())
    }

    private fun addLog(message: String) {
        Log.i(TAG, message)
        val timestamp =
            (logTimeFormatter.get() ?: java.text.SimpleDateFormat("HH:mm:ss", java.util.Locale.getDefault()))
                .format(java.util.Date())
        val entry = "[$timestamp] $message"
        _smbState.update { state ->
            val updatedLogs = LogBufferHelper.appendBounded(state.logs, entry)
            state.copy(logs = updatedLogs)
        }
    }

    private fun updateState(update: (SmbServerState) -> SmbServerState) {
        var shouldNotifyTile = false
        _smbState.update { cur ->
            val next = update(cur)
            shouldNotifyTile =
                (cur.isRunning != next.isRunning || cur.ipAddress != next.ipAddress || cur.port != next.port)
            next
        }
        if (shouldNotifyTile) {
            GoShareTileService.requestTileUpdate(applicationContext)
        }
    }

    private fun createNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(
                CHANNEL_ID,
                "GoSMB Server Service",
                NotificationManager.IMPORTANCE_LOW
            ).apply {
                description = "Background service hosting the embedded Go SMB2/3 file server"
                setShowBadge(false)
            }
            val manager = getSystemService(NotificationManager::class.java)
            manager?.createNotificationChannel(channel)
        }
    }

    private fun startForegroundNotification(port: Int, share: String, serverName: String) {
        val notification = buildNotification(port, null, share, serverName)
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

    private fun updateNotification(port: Int, ip: String?, share: String, serverName: String) {
        val notification = buildNotification(port, ip, share, serverName)
        val notificationManager = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        notificationManager.notify(NOTIFICATION_ID, notification)
    }

    private fun buildNotification(port: Int, ip: String?, share: String, serverName: String): Notification {
        val intent = Intent(this, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
        }
        val pendingIntent = PendingIntent.getActivity(
            this,
            0,
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val subtitle = if (ip != null) {
            "\\\\$ip\\$share (Port: $port)"
        } else {
            "Waiting for Wi-Fi or Hotspot network..."
        }

        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setContentTitle("SMB Server Running ($serverName)")
            .setContentText(subtitle)
            .setSmallIcon(R.drawable.ic_notification_smb)
            .setContentIntent(pendingIntent)
            .setOngoing(true)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .setCategory(NotificationCompat.CATEGORY_SERVICE)
            .build()
    }

    private fun acquireLocks(keepCpuAwake: Boolean, keepWifiHighPerf: Boolean, discoveryEnabled: Boolean) {
        try {
            val powerManager = getSystemService(Context.POWER_SERVICE) as? PowerManager
            if (keepCpuAwake && wakeLock == null) {
                wakeLock = powerManager?.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "GoSMB::WakeLock")?.apply {
                    setReferenceCounted(false)
                    acquire(24 * 60 * 60 * 1000L)
                }
            }

            val wm = applicationContext.getSystemService(Context.WIFI_SERVICE) as? WifiManager
            if (keepWifiHighPerf && wifiLock == null) {
                val wifiMode = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    WifiManager.WIFI_MODE_FULL_LOW_LATENCY
                } else {
                    @Suppress("DEPRECATION")
                    WifiManager.WIFI_MODE_FULL_HIGH_PERF
                }
                wifiLock = wm?.createWifiLock(wifiMode, "GoSMB::WifiLock")?.apply {
                    setReferenceCounted(false)
                    acquire()
                }
            }

            // CRITICAL: Android drops multicast/broadcast frames by default.
            // Acquire MulticastLock when discovery is enabled or keepWifiHighPerf is active
            // so mDNS/WSD/LLMNR/ARP packets are reliably delivered.
            if (discoveryEnabled || keepWifiHighPerf) {
                if (multicastLock == null) {
                    multicastLock = wm?.createMulticastLock("SmbDiscoveryMulticastLock")?.apply {
                        setReferenceCounted(false)
                        acquire()
                    }
                } else if (multicastLock?.isHeld == false) {
                    multicastLock?.acquire()
                }
            } else {
                multicastLock?.let { if (it.isHeld) it.release() }
                multicastLock = null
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

    override fun onDestroy() {
        NetworkUtils.removeIpChangeListener(ipChangeListener)
        shouldBeRunning = false
        runningSettings = null
        serviceScope.cancel()
        // Stop Go server & release locks off the Main Thread to avoid NetworkOnMainThreadException / ANR
        CoroutineScope(Dispatchers.IO).launch {
            lifecycleMutex.withLock {
                stopServerInternal()
            }
        }
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null
}
