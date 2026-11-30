package com.goshare.app.utils

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.net.ConnectivityManager
import android.net.LinkProperties
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.os.Build
import android.util.Log
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.net.Inet4Address
import java.net.NetworkInterface
import java.util.concurrent.CopyOnWriteArraySet

object NetworkUtils {

    private const val TAG = "NetworkUtils"

    fun interface OnIpChangeListener {
        fun onIpChanged(newIp: String?, oldIp: String?)
    }

    private val ipChangeListeners = CopyOnWriteArraySet<OnIpChangeListener>()

    private val _deviceIpFlow = MutableStateFlow<String?>(null)
    val deviceIpFlow: StateFlow<String?> = _deviceIpFlow.asStateFlow()

    private var isMonitoring = false
    private var appContext: Context? = null
    private val monitorScope = CoroutineScope(Dispatchers.IO + SupervisorJob())
    private var debounceJob: Job? = null

    @Volatile
    private var lastKnownIp: String? = null

    fun addIpChangeListener(listener: OnIpChangeListener) {
        ipChangeListeners.add(listener)
    }

    fun removeIpChangeListener(listener: OnIpChangeListener) {
        ipChangeListeners.remove(listener)
    }

    @Synchronized
    fun startMonitoring(context: Context) {
        val appCtx = context.applicationContext
        if (isMonitoring && appContext != null) return
        appContext = appCtx
        isMonitoring = true

        val initialIp = getLocalIpv4Address(appCtx)
        lastKnownIp = initialIp
        _deviceIpFlow.value = initialIp

        val cm = appCtx.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
        if (cm != null) {
            val networkCallback = object : ConnectivityManager.NetworkCallback() {
                override fun onAvailable(network: Network) {
                    triggerIpEvaluation("network available")
                }

                override fun onLost(network: Network) {
                    triggerIpEvaluation("network lost")
                }

                override fun onCapabilitiesChanged(network: Network, networkCapabilities: NetworkCapabilities) {
                    triggerIpEvaluation("capabilities changed")
                }

                override fun onLinkPropertiesChanged(network: Network, linkProperties: LinkProperties) {
                    triggerIpEvaluation("link properties changed")
                }
            }

            try {
                cm.registerDefaultNetworkCallback(networkCallback)
            } catch (e: Exception) {
                Log.w(TAG, "Failed to register default network callback: ${e.message}")
            }

            try {
                val req = NetworkRequest.Builder()
                    .addTransportType(NetworkCapabilities.TRANSPORT_WIFI)
                    .addTransportType(NetworkCapabilities.TRANSPORT_ETHERNET)
                    .addTransportType(NetworkCapabilities.TRANSPORT_CELLULAR)
                    .build()
                cm.registerNetworkCallback(req, networkCallback)
            } catch (e: Exception) {
                Log.w(TAG, "Failed to register network request callback: ${e.message}")
            }
        }

        // BroadcastReceiver for Wi-Fi and Wi-Fi AP (Hotspot) state transitions
        val filter = IntentFilter().apply {
            addAction("android.net.conn.CONNECTIVITY_CHANGE")
            addAction("android.net.wifi.WIFI_STATE_CHANGED")
            addAction("android.net.wifi.STATE_CHANGE")
            addAction("android.net.wifi.WIFI_AP_STATE_CHANGED")
        }
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(context: Context?, intent: Intent?) {
                triggerIpEvaluation(intent?.action ?: "broadcast")
            }
        }
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                appCtx.registerReceiver(receiver, filter, Context.RECEIVER_EXPORTED)
            } else {
                appCtx.registerReceiver(receiver, filter)
            }
        } catch (_: Exception) {
            try {
                appCtx.registerReceiver(receiver, filter)
            } catch (_: Exception) {
            }
        }
    }

    fun triggerIpEvaluation(reason: String = "manual") {
        val ctx = appContext ?: return
        debounceJob?.cancel()
        debounceJob = monitorScope.launch {
            delay(750) // Debounce rapid network changes / repeater roaming / DHCP negotiation
            val newIp = getLocalIpv4Address(ctx)
            val oldIp = lastKnownIp
            if (newIp != oldIp) {
                Log.i(TAG, "IP changed ($reason): $oldIp -> $newIp")
                lastKnownIp = newIp
                _deviceIpFlow.value = newIp
                withContext(Dispatchers.Main) {
                    for (listener in ipChangeListeners) {
                        try {
                            listener.onIpChanged(newIp, oldIp)
                        } catch (e: Exception) {
                            Log.e(TAG, "Error in IP change listener", e)
                        }
                    }
                }
            }
        }
    }

    private fun isExcludedInterfaceName(ifaceName: String): Boolean {
        val lower = ifaceName.lowercase().trim()
        if (lower.isEmpty()) return true
        val excludedPrefixes = listOf(
            "lo", "rmnet", "ccmni", "pdp", "wwan", "tun", "tap", "ppp",
            "dummy", "veth", "docker", "virbr", "sit", "ip6tnl", "ip_vti",
            "wg", "tailscale", "v4-", "clat", "ifb", "gre"
        )
        return excludedPrefixes.any { lower.startsWith(it) } ||
                lower.contains("rmnet") || lower.contains("ccmni")
    }

    private fun isAllowedLanIpv4(addr: Inet4Address): Boolean {
        if (addr.isLoopbackAddress || addr.isLinkLocalAddress || addr.isMulticastAddress || addr.isAnyLocalAddress) {
            return false
        }
        val bytes = addr.address
        if (bytes.size != 4) return false
        val b0 = bytes[0].toInt() and 0xFF
        val b1 = bytes[1].toInt() and 0xFF
        if (b0 == 127) return false
        // Skip CGNAT 100.64.0.0/10
        if (b0 == 100 && b1 in 64..127) return false
        return true
    }

    /**
     * Collects all active local LAN IPv4 addresses/CIDRs (e.g., "wlan0=192.168.1.13/24")
     * using ConnectivityManager and NetworkInterface fallback so Go SMB discovery can
     * advertise real LAN IPs even when Android 11+ SELinux blocks Go's net.Interfaces().
     */
    fun getLocalLanAddresses(context: Context): List<String> {
        val result = mutableListOf<String>()
        val seenIps = HashSet<String>()

        fun addCandidate(ifaceName: String, host: String, prefixLen: Int) {
            if (!seenIps.add(host)) return
            val validPrefix = if (prefixLen in 1..32) prefixLen else 24
            val cleanIface = ifaceName.trim()
            val formatted = if (cleanIface.isNotEmpty()) "$cleanIface=$host/$validPrefix" else "$host/$validPrefix"
            result.add(formatted)
        }

        val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
        if (cm != null) {
            @Suppress("DEPRECATION")
            val networks = cm.allNetworks
            // Inspect activeNetwork first, then remaining networks
            val orderedNetworks = buildList {
                cm.activeNetwork?.let { add(it) }
                for (n in networks) {
                    if (n != cm.activeNetwork) add(n)
                }
            }
            for (network in orderedNetworks) {
                val caps = cm.getNetworkCapabilities(network) ?: continue
                val isLocalMedium = caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) ||
                        caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET)
                if (!isLocalMedium ||
                    caps.hasTransport(NetworkCapabilities.TRANSPORT_VPN) ||
                    caps.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR)
                ) {
                    continue
                }
                val lp = cm.getLinkProperties(network) ?: continue
                val ifaceName = lp.interfaceName?.lowercase().orEmpty()
                if (ifaceName.isNotEmpty() && isExcludedInterfaceName(ifaceName)) {
                    continue
                }
                for (linkAddr in lp.linkAddresses) {
                    val addr = linkAddr.address as? Inet4Address ?: continue
                    if (!isAllowedLanIpv4(addr)) continue
                    val host = addr.hostAddress ?: continue
                    addCandidate(ifaceName, host, linkAddr.prefixLength)
                }
            }
        }

        // Supplement with NetworkInterface enumeration (captures Hotspot AP / USB tethering)
        try {
            val interfaces = NetworkInterface.getNetworkInterfaces()
            while (interfaces != null && interfaces.hasMoreElements()) {
                val iface = interfaces.nextElement()
                if (iface.isLoopback || !iface.isUp) continue
                val ifaceName = iface.name.lowercase()
                if (isExcludedInterfaceName(ifaceName)) continue

                for (ifAddr in iface.interfaceAddresses) {
                    val addr = ifAddr.address as? Inet4Address ?: continue
                    if (!isAllowedLanIpv4(addr)) continue
                    val host = addr.hostAddress ?: continue
                    addCandidate(ifaceName, host, ifAddr.networkPrefixLength.toInt())
                }
            }
        } catch (_: Exception) {
        }

        if (result.isEmpty()) {
            val fallbackIp = getLocalIpv4Address(context)
            if (!fallbackIp.isNullOrBlank() && !fallbackIp.startsWith("127.")) {
                addCandidate("", fallbackIp, 24)
            }
        }

        return result
    }

    /**
     * Resolves the primary local IPv4 address of the device (Wi-Fi, Hotspot AP, Ethernet, or USB Tethering).
     */
    fun getLocalIpv4Address(context: Context): String? {
        val connectivityManager =
            context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager

        // 1. Try active network link properties first, prioritizing Wi-Fi or Ethernet
        if (connectivityManager != null) {
            val activeNetwork = connectivityManager.activeNetwork
            if (activeNetwork != null) {
                val caps = connectivityManager.getNetworkCapabilities(activeNetwork)
                val isLocalMedium = caps != null && (
                        caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) ||
                                caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET)
                        )
                if (isLocalMedium) {
                    val linkProperties = connectivityManager.getLinkProperties(activeNetwork)
                    linkProperties?.linkAddresses?.forEach { linkAddr ->
                        val addr = linkAddr.address
                        if (addr is Inet4Address && !addr.isLoopbackAddress) {
                            val host = addr.hostAddress
                            if (host != null && !host.startsWith("127.")) {
                                return host
                            }
                        }
                    }
                }
            }
        }

        // 2. Scan network interfaces with smart priority (Hotspot AP, Wi-Fi, Ethernet, USB)
        return getBestNetworkInterfaceIpv4()
    }

    private fun getBestNetworkInterfaceIpv4(): String? {
        data class Candidate(val ifaceName: String, val ip: String, val priority: Int)

        val candidates = mutableListOf<Candidate>()
        try {
            val interfaces = NetworkInterface.getNetworkInterfaces() ?: return null
            while (interfaces.hasMoreElements()) {
                val iface = interfaces.nextElement()
                if (iface.isLoopback || !iface.isUp) continue

                val ifaceName = iface.name.lowercase()
                val addresses = iface.inetAddresses
                while (addresses.hasMoreElements()) {
                    val addr = addresses.nextElement()
                    if (!addr.isLoopbackAddress && addr is Inet4Address) {
                        val hostAddress = addr.hostAddress
                        if (hostAddress != null && !hostAddress.startsWith("127.")) {
                            val priority = when {
                                ifaceName.startsWith("wlan") -> 1
                                ifaceName.startsWith("ap") || ifaceName.startsWith("swlan") || ifaceName.startsWith("softap") -> 2
                                ifaceName.startsWith("eth") -> 3
                                ifaceName.startsWith("rndis") || ifaceName.startsWith("usb") -> 4
                                ifaceName.startsWith("p2p") -> 5
                                ifaceName.startsWith("rmnet") || ifaceName.startsWith("ccmni") -> 10
                                else -> 6
                            }
                            candidates.add(Candidate(ifaceName, hostAddress, priority))
                        }
                    }
                }
            }
        } catch (_: Exception) {
            // Ignore socket/interface inspection errors
        }

        if (candidates.isEmpty()) return null

        // Sort by priority (lowest number first), then prefer standard private LAN subnets (192.168.x.x, 10.x.x.x, 172.x)
        return candidates.minWithOrNull(
            compareBy<Candidate> { it.priority }
                .thenByDescending { it.ip.startsWith("192.168.") }
                .thenByDescending { it.ip.startsWith("10.") }
                .thenByDescending { it.ip.startsWith("172.") }
        )?.ip
    }

    fun getFormattedFtpUrl(ip: String?, port: Int): String {
        if (ip.isNullOrBlank() || ip.startsWith("127.")) {
            return "ftp://hostIP:port"
        }
        return "ftp://$ip:$port"
    }
}
