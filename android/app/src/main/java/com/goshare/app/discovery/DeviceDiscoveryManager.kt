package com.goshare.app.discovery

import android.content.Context
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import android.net.wifi.WifiManager
import android.os.Build
import android.util.Log
import com.goshare.app.utils.NetworkUtils
import kotlinx.coroutines.*
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.json.JSONObject
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.Inet4Address
import java.net.InetAddress
import java.net.InetSocketAddress
import java.util.UUID

data class DiscoveredDevice(
    val id: String,
    val deviceName: String,
    val host: String,
    val port: Int,
    val protocol: String, // "ftp", "webdav", "smb", "sftp"
    val shareOrPath: String = "",
    val username: String = "anonymous",
    val password: String = "",
    val isGoShare: Boolean = true,
    val source: String = "GoShare", // "GoShare", "mDNS", "WSD"
    val lastSeen: Long = System.currentTimeMillis()
)

class DeviceDiscoveryManager(private val context: Context) {

    companion object {
        private const val TAG = "GoShareDiscovery"
        private const val UDP_DISCOVERY_PORT = 52424
        private const val WSD_MULTICAST_ADDR = "239.255.255.250"
        private const val WSD_PORT = 3702
        private const val SERVICE_TYPE_GOSHARE = "_goshare._tcp."
        private const val BROADCAST_INTERVAL_MS = 2500L
        private const val DEVICE_TIMEOUT_MS = 18000L

        private val MDNS_SERVICES = listOf(
            SERVICE_TYPE_GOSHARE to "goshare",
            "_smb._tcp." to "smb",
            "_sftp-ssh._tcp." to "sftp",
            "_ftp._tcp." to "ftp",
            "_webdav._tcp." to "webdav",
            "_webdavs._tcp." to "webdav"
        )
    }

    private val nsdManager = context.getSystemService(Context.NSD_SERVICE) as? NsdManager
    private val wifiManager = context.applicationContext.getSystemService(Context.WIFI_SERVICE) as? WifiManager
    private var multicastLock: WifiManager.MulticastLock? = null

    private val scope = CoroutineScope(Dispatchers.IO + SupervisorJob())

    private val _discoveredDevices = MutableStateFlow<List<DiscoveredDevice>>(emptyList())
    val discoveredDevices: StateFlow<List<DiscoveredDevice>> = _discoveredDevices.asStateFlow()

    private val _isScanning = MutableStateFlow(false)
    val isScanning: StateFlow<Boolean> = _isScanning.asStateFlow()

    private val _isBroadcasting = MutableStateFlow(false)
    val isBroadcasting: StateFlow<Boolean> = _isBroadcasting.asStateFlow()

    private var broadcastJob: Job? = null
    private var registrationListener: NsdManager.RegistrationListener? = null
    private var registeredServiceName: String? = null

    private var listenerJob: Job? = null
    private var wsdProbeJob: Job? = null
    private var pruneJob: Job? = null
    private var resolveWorkerJob: Job? = null
    private var resolveChannel: Channel<Pair<NsdServiceInfo, String>>? = null
    private val discoveryListeners = mutableListOf<NsdManager.DiscoveryListener>()
    private var udpSocket: DatagramSocket? = null

    private val myDeviceId = UUID.randomUUID().toString().take(8)
    private val devicesLock = Any()

    fun startBroadcasting(
        protocol: String,
        port: Int,
        shareOrPath: String = "",
        username: String = "anonymous",
        password: String = ""
    ) {
        if (_isBroadcasting.value) {
            stopBroadcasting()
        }
        _isBroadcasting.value = true

        val deviceName = Build.MODEL

        // 1. Android NsdManager Registration
        try {
            val serviceInfo = NsdServiceInfo().apply {
                serviceName = "GoShare_${deviceName.replace(" ", "_")}_$port"
                serviceType = SERVICE_TYPE_GOSHARE
                this.port = port
                setAttribute("protocol", protocol)
                setAttribute("device", deviceName)
                setAttribute("share", shareOrPath)
                setAttribute("user", username)
                setAttribute("pass", password)
                setAttribute("id", myDeviceId)
            }

            registrationListener = object : NsdManager.RegistrationListener {
                override fun onServiceRegistered(nsdInfo: NsdServiceInfo) {
                    registeredServiceName = nsdInfo.serviceName
                    Log.d(TAG, "NSD registered: $registeredServiceName on port $port")
                }

                override fun onRegistrationFailed(serviceInfo: NsdServiceInfo, errorCode: Int) {
                    Log.w(TAG, "NSD registration failed: $errorCode")
                }

                override fun onServiceUnregistered(arg0: NsdServiceInfo) {
                    Log.d(TAG, "NSD unregistered")
                }

                override fun onUnregistrationFailed(serviceInfo: NsdServiceInfo, errorCode: Int) {
                    Log.w(TAG, "NSD unregister failed: $errorCode")
                }
            }

            nsdManager?.registerService(serviceInfo, NsdManager.PROTOCOL_DNS_SD, registrationListener)
        } catch (e: Exception) {
            Log.e(TAG, "Failed to register NSD service", e)
        }

        // 2. Periodic UDP Broadcast Beacon
        broadcastJob = scope.launch {
            var socket: DatagramSocket? = null
            try {
                socket = DatagramSocket()
                socket.broadcast = true

                val broadcastAddr = InetAddress.getByName("255.255.255.255")

                while (isActive) {
                    val currentIp = NetworkUtils.getLocalIpv4Address(context) ?: "127.0.0.1"
                    val beaconJson = JSONObject().apply {
                        put("app", "GoShare")
                        put("id", myDeviceId)
                        put("device", deviceName)
                        put("protocol", protocol)
                        put("port", port)
                        put("host", currentIp)
                        put("share", shareOrPath)
                        put("user", username)
                        put("pass", password)
                    }.toString()

                    val beaconBytes = beaconJson.toByteArray(Charsets.UTF_8)
                    val packet = DatagramPacket(beaconBytes, beaconBytes.size, broadcastAddr, UDP_DISCOVERY_PORT)

                    try {
                        socket.send(packet)
                    } catch (e: Exception) {
                        Log.w(TAG, "UDP broadcast send error: ${e.message}")
                    }
                    delay(BROADCAST_INTERVAL_MS)
                }
            } catch (e: Exception) {
                Log.e(TAG, "Broadcast beacon loop failed", e)
            } finally {
                socket?.close()
            }
        }
    }

    fun stopBroadcasting() {
        _isBroadcasting.value = false
        broadcastJob?.cancel()
        broadcastJob = null

        try {
            if (registrationListener != null) {
                nsdManager?.unregisterService(registrationListener)
                registrationListener = null
            }
        } catch (e: Exception) {
            Log.w(TAG, "Error unregistering NSD: ${e.message}")
        }
    }

    fun startScanning() {
        if (_isScanning.value) return
        _isScanning.value = true

        acquireMulticastLock()

        val channel = Channel<Pair<NsdServiceInfo, String>>(capacity = Channel.UNLIMITED)
        resolveChannel = channel

        // Serialized NSD Resolve Worker (Android NsdManager rejects concurrent resolveService calls)
        resolveWorkerJob = scope.launch {
            for ((serviceInfo, hintProto) in channel) {
                if (!isActive) break
                resolveServiceSequential(serviceInfo, hintProto)
            }
        }

        // 1. GoShare UDP Broadcast Listener
        listenerJob = scope.launch {
            try {
                val socket = DatagramSocket(null).apply {
                    reuseAddress = true
                    broadcast = true
                    bind(InetSocketAddress(UDP_DISCOVERY_PORT))
                }
                udpSocket = socket
                val buffer = ByteArray(2048)
                val packet = DatagramPacket(buffer, buffer.size)

                // Send a quick ping so active hosts reply immediately
                launch {
                    try {
                        val pingBytes = "GOSHARE_PING".toByteArray()
                        val pingPacket = DatagramPacket(
                            pingBytes,
                            pingBytes.size,
                            InetAddress.getByName("255.255.255.255"),
                            UDP_DISCOVERY_PORT
                        )
                        socket.send(pingPacket)
                    } catch (_: Exception) {
                    }
                }

                while (isActive && !socket.isClosed) {
                    try {
                        socket.receive(packet)
                        val rawStr = String(packet.data, 0, packet.length, Charsets.UTF_8)
                        if (rawStr.startsWith("{") && rawStr.contains("\"app\":\"GoShare\"")) {
                            val json = JSONObject(rawStr)
                            val senderId = json.optString("id")
                            if (senderId != myDeviceId) {
                                val hostIp = json.optString("host", packet.address.hostAddress ?: "")
                                val device = DiscoveredDevice(
                                    id = senderId.ifEmpty { "goshare_${hostIp}:${json.getInt("port")}" },
                                    deviceName = json.optString("device", "GoShare Device"),
                                    host = hostIp,
                                    port = json.getInt("port"),
                                    protocol = json.optString("protocol", "ftp"),
                                    shareOrPath = json.optString("share", ""),
                                    username = json.optString("user", "anonymous"),
                                    password = json.optString("pass", ""),
                                    isGoShare = true,
                                    source = "GoShare",
                                    lastSeen = System.currentTimeMillis()
                                )
                                addOrUpdateDevice(device)
                            }
                        }
                    } catch (e: Exception) {
                        if (e is CancellationException) break
                    }
                }
            } catch (e: Exception) {
                Log.e(TAG, "UDP discovery listener error", e)
            }
        }

        // 2. Multi-Service NsdManager Discovery (GoShare + standard LAN SMB/SFTP/FTP/WebDAV)
        discoveryListeners.clear()
        val myLocalIp = NetworkUtils.getLocalIpv4Address(context)
        MDNS_SERVICES.forEach { (serviceType, hintProto) ->
            try {
                val listener = object : NsdManager.DiscoveryListener {
                    override fun onStartDiscoveryFailed(type: String, errorCode: Int) {
                        Log.w(TAG, "NSD discovery start failed for $type: $errorCode")
                    }

                    override fun onStopDiscoveryFailed(type: String, errorCode: Int) {
                        Log.w(TAG, "NSD discovery stop failed for $type: $errorCode")
                    }

                    override fun onDiscoveryStarted(type: String) {
                        Log.d(TAG, "NSD discovery started for $type")
                    }

                    override fun onDiscoveryStopped(type: String) {
                        Log.d(TAG, "NSD discovery stopped for $type")
                    }

                    override fun onServiceFound(serviceInfo: NsdServiceInfo) {
                        // Skip self-advertisement
                        if (registeredServiceName != null && serviceInfo.serviceName == registeredServiceName) {
                            return
                        }
                        channel.trySend(serviceInfo to hintProto)
                    }

                    override fun onServiceLost(serviceInfo: NsdServiceInfo) {
                        // Ignore instantaneous mDNS goodbye blips; periodic prune cleans stale entries cleanly
                    }
                }
                discoveryListeners.add(listener)
                nsdManager?.discoverServices(serviceType, NsdManager.PROTOCOL_DNS_SD, listener)
            } catch (e: Exception) {
                Log.w(TAG, "Error starting NSD discovery for $serviceType: ${e.message}")
            }
        }

        // 3. Lightweight WS-Discovery Probe for Windows / Samba LAN SMB hosts
        wsdProbeJob = scope.launch {
            sendWsdProbeLoop(myLocalIp)
        }

        // 4. Periodic Prune of Inactive Devices
        pruneJob = scope.launch {
            while (isActive) {
                delay(4000L)
                val now = System.currentTimeMillis()
                synchronized(devicesLock) {
                    _discoveredDevices.value = _discoveredDevices.value.filter {
                        now - it.lastSeen < DEVICE_TIMEOUT_MS
                    }
                }
            }
        }
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    private suspend fun resolveServiceSequential(serviceInfo: NsdServiceInfo, hintProto: String) {
        val manager = nsdManager ?: return
        val localIp = NetworkUtils.getLocalIpv4Address(context)
        withTimeoutOrNull(3500L) {
            suspendCancellableCoroutine<Unit> { cont ->
                try {
                    @Suppress("DEPRECATION")
                    manager.resolveService(serviceInfo, object : NsdManager.ResolveListener {
                        override fun onResolveFailed(info: NsdServiceInfo, errorCode: Int) {
                            if (cont.isActive) cont.resume(Unit) {}
                        }

                        override fun onServiceResolved(resolvedInfo: NsdServiceInfo) {
                            try {
                                val resolvedHost = pickBestHostAddress(resolvedInfo) ?: return
                                if (localIp != null && resolvedHost == localIp) {
                                    // Filter out self unless it's a different port? Even on self it's rarely desired in client
                                    val devIdAttr = resolvedInfo.attributes["id"]?.let { String(it) }
                                    if (devIdAttr == myDeviceId) return
                                }
                                val port = resolvedInfo.port
                                if (port <= 0) return

                                val isGoShareSvc = hintProto == "goshare" ||
                                        resolvedInfo.serviceType.contains("_goshare._tcp")
                                val attrs = resolvedInfo.attributes

                                if (isGoShareSvc) {
                                    val proto = attrs["protocol"]?.let { String(it) } ?: "ftp"
                                    val devName = attrs["device"]?.let { String(it) } ?: resolvedInfo.serviceName
                                    val share = attrs["share"]?.let { String(it) } ?: ""
                                    val user = attrs["user"]?.let { String(it) } ?: "anonymous"
                                    val pass = attrs["pass"]?.let { String(it) } ?: ""
                                    val devId = attrs["id"]?.let { String(it) } ?: "goshare_${resolvedHost}:$port"

                                    if (devId != myDeviceId) {
                                        addOrUpdateDevice(
                                            DiscoveredDevice(
                                                id = devId,
                                                deviceName = devName,
                                                host = resolvedHost,
                                                port = port,
                                                protocol = proto,
                                                shareOrPath = share,
                                                username = user,
                                                password = pass,
                                                isGoShare = true,
                                                source = "GoShare",
                                                lastSeen = System.currentTimeMillis()
                                            )
                                        )
                                    }
                                } else {
                                    val isHttpsWebDav = resolvedInfo.serviceType.contains("_webdavs._tcp")
                                    val rawPath = attrs["path"]?.let { String(it) }.orEmpty()
                                    val shareOrPath = if (hintProto == "webdav") rawPath else ""
                                    val hostPrefix = if (isHttpsWebDav && hintProto == "webdav") {
                                        "https://$resolvedHost"
                                    } else {
                                        resolvedHost
                                    }
                                    val defaultUser = when (hintProto) {
                                        "smb" -> "guest"
                                        "sftp" -> ""
                                        else -> "anonymous"
                                    }
                                    val cleanName = resolvedInfo.serviceName
                                        .removeSuffix(".local")
                                        .trim()
                                        .ifEmpty { "$resolvedHost ($hintProto)" }
                                    addOrUpdateDevice(
                                        DiscoveredDevice(
                                            id = "mdns_${hintProto}_${resolvedHost}:$port",
                                            deviceName = cleanName,
                                            host = hostPrefix,
                                            port = port,
                                            protocol = hintProto,
                                            shareOrPath = shareOrPath,
                                            username = attrs["u"]?.let { String(it) } ?: defaultUser,
                                            password = "",
                                            isGoShare = false,
                                            source = "mDNS",
                                            lastSeen = System.currentTimeMillis()
                                        )
                                    )
                                }
                            } finally {
                                if (cont.isActive) cont.resume(Unit) {}
                            }
                        }
                    })
                } catch (e: Exception) {
                    if (cont.isActive) cont.resume(Unit) {}
                }
            }
        }
    }

    private fun pickBestHostAddress(resolvedInfo: NsdServiceInfo): String? {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            val v4 = resolvedInfo.hostAddresses.firstOrNull { it is Inet4Address && !it.isLoopbackAddress }
            if (v4 != null) return v4.hostAddress
            val any = resolvedInfo.hostAddresses.firstOrNull { !it.isLoopbackAddress }
            if (any != null) return any.hostAddress
        }
        @Suppress("DEPRECATION")
        return resolvedInfo.host?.hostAddress
    }

    private suspend fun sendWsdProbeLoop(localIp: String?) {
        var socket: DatagramSocket? = null
        try {
            socket = DatagramSocket().apply {
                soTimeout = 2500
            }
            val msgId = "urn:uuid:${UUID.randomUUID()}"
            val probeXml = """
                <?xml version="1.0" encoding="utf-8"?>
                <soap:Envelope xmlns:soap="http://www.w3.org/2003/05/soap-envelope"
                    xmlns:wsa="http://schemas.xmlsoap.org/ws/2004/08/addressing"
                    xmlns:wsd="http://schemas.xmlsoap.org/ws/2005/04/discovery"
                    xmlns:wsdp="http://schemas.xmlsoap.org/ws/2006/02/devprof">
                    <soap:Header>
                        <wsa:To>urn:schemas-xmlsoap-org:ws:2005:04:discovery</wsa:To>
                        <wsa:Action>http://schemas.xmlsoap.org/ws/2005/04/discovery/Probe</wsa:Action>
                        <wsa:MessageID>$msgId</wsa:MessageID>
                    </soap:Header>
                    <soap:Body>
                        <wsd:Probe>
                            <wsd:Types>wsdp:Device</wsd:Types>
                        </wsd:Probe>
                    </soap:Body>
                </soap:Envelope>
            """.trimIndent().toByteArray(Charsets.UTF_8)

            val mcastAddr = InetAddress.getByName(WSD_MULTICAST_ADDR)
            val probePacket = DatagramPacket(probeXml, probeXml.size, mcastAddr, WSD_PORT)
            socket.send(probePacket)

            val buf = ByteArray(4096)
            val respPacket = DatagramPacket(buf, buf.size)
            val deadline = System.currentTimeMillis() + 3000L
            while (currentCoroutineContext().isActive && System.currentTimeMillis() < deadline) {
                try {
                    socket.receive(respPacket)
                    val peerIp = respPacket.address?.hostAddress ?: continue
                    if (localIp != null && peerIp == localIp) continue
                    val body = String(respPacket.data, 0, respPacket.length, Charsets.UTF_8)
                    if (!body.contains("ProbeMatches", ignoreCase = true)) continue

                    // Extract friendly name or fallback to IP
                    val isGoSharePeer = body.contains("GOSHARE", ignoreCase = true)
                    if (isGoSharePeer) continue // GoShare peers are already discovered with full port/cred metadata via UDP/mDNS

                    addOrUpdateDevice(
                        DiscoveredDevice(
                            id = "wsd_smb_$peerIp",
                            deviceName = "Windows / SMB ($peerIp)",
                            host = peerIp,
                            port = 445,
                            protocol = "smb",
                            shareOrPath = "",
                            username = "",
                            password = "",
                            isGoShare = false,
                            source = "WSD",
                            lastSeen = System.currentTimeMillis()
                        )
                    )
                } catch (_: Exception) {
                    break
                }
            }
        } catch (_: Exception) {
            // WSD is best-effort supplemental discovery
        } finally {
            socket?.close()
        }
    }

    fun stopScanning() {
        _isScanning.value = false
        listenerJob?.cancel()
        listenerJob = null
        wsdProbeJob?.cancel()
        wsdProbeJob = null
        pruneJob?.cancel()
        pruneJob = null
        resolveWorkerJob?.cancel()
        resolveWorkerJob = null
        resolveChannel?.close()
        resolveChannel = null

        try {
            udpSocket?.close()
            udpSocket = null
        } catch (_: Exception) {
        }

        discoveryListeners.forEach { listener ->
            try {
                nsdManager?.stopServiceDiscovery(listener)
            } catch (e: Exception) {
                Log.w(TAG, "Error stopping NSD discovery: ${e.message}")
            }
        }
        discoveryListeners.clear()

        releaseMulticastLock()
    }

    fun rescan() {
        synchronized(devicesLock) {
            _discoveredDevices.value = emptyList()
        }
        stopScanning()
        startScanning()
    }

    private fun addOrUpdateDevice(device: DiscoveredDevice) {
        synchronized(devicesLock) {
            val current = _discoveredDevices.value.toMutableList()
            val index = current.indexOfFirst {
                it.id == device.id ||
                        (it.host == device.host && it.port == device.port && it.protocol == device.protocol)
            }
            if (index >= 0) {
                // Keep richer GoShare metadata if already known
                val existing = current[index]
                val merged = if (existing.isGoShare && !device.isGoShare) {
                    existing.copy(lastSeen = System.currentTimeMillis())
                } else {
                    device.copy(lastSeen = System.currentTimeMillis())
                }
                current[index] = merged
            } else {
                current.add(device)
            }
            _discoveredDevices.value = current.sortedWith(
                compareByDescending<DiscoveredDevice> { it.isGoShare }
                    .thenBy { it.deviceName.lowercase() }
            )
        }
    }

    private fun acquireMulticastLock() {
        try {
            if (multicastLock == null) {
                multicastLock = wifiManager?.createMulticastLock("GoShareDiscoveryLock")?.apply {
                    setReferenceCounted(true)
                }
            }
            if (multicastLock?.isHeld == false) {
                multicastLock?.acquire()
            }
        } catch (e: Exception) {
            Log.w(TAG, "MulticastLock acquire error: ${e.message}")
        }
    }

    private fun releaseMulticastLock() {
        try {
            if (multicastLock?.isHeld == true) {
                multicastLock?.release()
            }
        } catch (e: Exception) {
            Log.w(TAG, "MulticastLock release error: ${e.message}")
        }
    }

    fun cleanup() {
        stopBroadcasting()
        stopScanning()
        scope.cancel()
    }
}
