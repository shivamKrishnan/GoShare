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
import android.net.wifi.WifiInfo
import android.net.wifi.WifiManager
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

    data class LanInterfaceDetails(
        val lanIp: String?,
        val interfaceName: String?,
        val prefixLength: Int,
        val gatewayIp: String?,
        val isHotspotAp: Boolean,
        val hasWifiTransport: Boolean,
        val hasEthernetTransport: Boolean,
        val hasCellularOnly: Boolean,
        val hasVpn: Boolean,
        val wifiFrequencyMhz: Int?,
        val wifiLinkSpeedMbps: Int?,
        val wifiSsid: String?
    )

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

    private fun isHotspotInterfaceName(ifaceName: String?): Boolean {
        val lower = ifaceName?.lowercase()?.trim().orEmpty()
        return lower.startsWith("ap") || lower.startsWith("swlan") || lower.startsWith("softap")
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

    fun isVpnActive(context: Context): Boolean {
        try {
            val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
            if (cm != null) {
                @Suppress("DEPRECATION")
                for (network in cm.allNetworks) {
                    val caps = cm.getNetworkCapabilities(network) ?: continue
                    if (caps.hasTransport(NetworkCapabilities.TRANSPORT_VPN)) {
                        return true
                    }
                }
            }
        } catch (_: Exception) {
        }

        try {
            val interfaces = NetworkInterface.getNetworkInterfaces()
            while (interfaces != null && interfaces.hasMoreElements()) {
                val iface = interfaces.nextElement()
                if (iface.isLoopback || !iface.isUp) continue
                val name = iface.name.lowercase()
                if (name.startsWith("tun") || name.startsWith("tap") ||
                    name.startsWith("wg") || name.startsWith("tailscale") || name.startsWith("ppp")
                ) {
                    if (iface.inetAddresses.hasMoreElements()) {
                        return true
                    }
                }
            }
        } catch (_: Exception) {
        }

        return false
    }

    fun getDefaultGatewayIpv4(context: Context): String? {
        try {
            val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
            if (cm != null) {
                @Suppress("DEPRECATION")
                val networks = cm.allNetworks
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
                    val defaultRouteGw = lp.routes.firstOrNull { route ->
                        val gw = route.gateway
                        (route.isDefaultRoute || route.destination.prefixLength == 0) &&
                                gw is Inet4Address &&
                                !gw.isLoopbackAddress &&
                                !gw.isAnyLocalAddress
                    }?.gateway as? Inet4Address
                    if (defaultRouteGw?.hostAddress != null) {
                        return defaultRouteGw.hostAddress
                    }

                    // Fallback to any non-zero IPv4 gateway route on the same local LinkProperties
                    val anyGw = lp.routes.firstOrNull { route ->
                        val gw = route.gateway
                        gw is Inet4Address && !gw.isLoopbackAddress && !gw.isAnyLocalAddress
                    }?.gateway as? Inet4Address
                    if (anyGw?.hostAddress != null) {
                        return anyGw.hostAddress
                    }
                }
            }
        } catch (_: Exception) {
        }

        // Legacy WifiManager DHCP info fallback
        try {
            val wm = context.applicationContext.getSystemService(Context.WIFI_SERVICE) as? WifiManager

            @Suppress("DEPRECATION")
            val gwInt = wm?.dhcpInfo?.gateway ?: 0
            if (gwInt != 0) {
                val gwIp = String.format(
                    java.util.Locale.US,
                    "%d.%d.%d.%d",
                    gwInt and 0xFF,
                    (gwInt shr 8) and 0xFF,
                    (gwInt shr 16) and 0xFF,
                    (gwInt shr 24) and 0xFF
                )
                if (gwIp != "0.0.0.0" && !gwIp.startsWith("127.")) {
                    return gwIp
                }
            }
        } catch (_: Exception) {
        }

        return null
    }

    fun getActiveLanDetails(context: Context): LanInterfaceDetails {
        var lanIp: String? = null
        var interfaceName: String? = null
        var prefixLength = 24
        var hasWifiTransport = false
        var hasEthernetTransport = false
        var hasCellularOnly = false
        var wifiInfo: WifiInfo? = null

        val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
        if (cm != null) {
            val activeNetwork = cm.activeNetwork
            val activeCaps = if (activeNetwork != null) cm.getNetworkCapabilities(activeNetwork) else null
            if (activeCaps != null &&
                activeCaps.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) &&
                !activeCaps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) &&
                !activeCaps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET)
            ) {
                hasCellularOnly = true
            }

            @Suppress("DEPRECATION")
            val networks = cm.allNetworks
            val orderedNetworks = buildList {
                activeNetwork?.let { add(it) }
                for (n in networks) {
                    if (n != activeNetwork) add(n)
                }
            }

            for (network in orderedNetworks) {
                val caps = cm.getNetworkCapabilities(network) ?: continue
                if (caps.hasTransport(NetworkCapabilities.TRANSPORT_VPN) ||
                    caps.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR)
                ) {
                    continue
                }
                val isWifi = caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)
                val isEth = caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET)
                if (!isWifi && !isEth) continue

                if (isWifi) {
                    hasWifiTransport = true
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q && wifiInfo == null) {
                        wifiInfo = caps.transportInfo as? WifiInfo
                    }
                }
                if (isEth) {
                    hasEthernetTransport = true
                }

                val lp = cm.getLinkProperties(network) ?: continue
                val iface = lp.interfaceName?.lowercase().orEmpty()
                if (iface.isNotEmpty() && isExcludedInterfaceName(iface)) continue

                for (linkAddr in lp.linkAddresses) {
                    val addr = linkAddr.address as? Inet4Address ?: continue
                    if (!isAllowedLanIpv4(addr)) continue
                    val host = addr.hostAddress ?: continue
                    if (lanIp == null) {
                        lanIp = host
                        interfaceName = iface.ifBlank { null }
                        prefixLength = if (linkAddr.prefixLength in 1..32) linkAddr.prefixLength else 24
                    }
                }
            }
        }

        // Supplement with NetworkInterface scan (captures Hotspot AP / USB tethering)
        if (lanIp == null || interfaceName == null) {
            val best = getBestNetworkInterfaceCandidate()
            if (best != null) {
                if (lanIp == null) lanIp = best.ip
                if (interfaceName == null) interfaceName = best.ifaceName
                prefixLength = best.prefixLength
            }
        }

        val isHotspot = LocalHotspotManager.hotspotState.value.isStarted ||
                isHotspotInterfaceName(interfaceName) ||
                (!hasWifiTransport && !hasEthernetTransport && lanIp?.startsWith("192.168.43.") == true)

        if (isHotspot) {
            hasCellularOnly = false
        }

        if (wifiInfo == null && hasWifiTransport) {
            try {
                val wm = context.applicationContext.getSystemService(Context.WIFI_SERVICE) as? WifiManager
                @Suppress("DEPRECATION")
                wifiInfo = wm?.connectionInfo
            } catch (_: Exception) {
            }
        }

        val freqMhz = wifiInfo?.frequency?.takeIf { it > 0 }
        val linkSpeed = wifiInfo?.linkSpeed?.takeIf { it > 0 }
        val rawSsid = try {
            wifiInfo?.ssid?.removeSurrounding("\"")
        } catch (_: Exception) {
            null
        }
        val cleanSsid = rawSsid?.takeIf {
            it.isNotBlank() &&
                    !it.equals("<unknown ssid>", ignoreCase = true) &&
                    !it.equals("0x", ignoreCase = true)
        }

        val gatewayIp = if (isHotspot) null else getDefaultGatewayIpv4(context)
        val hasVpn = isVpnActive(context)

        return LanInterfaceDetails(
            lanIp = lanIp,
            interfaceName = interfaceName,
            prefixLength = prefixLength,
            gatewayIp = gatewayIp,
            isHotspotAp = isHotspot,
            hasWifiTransport = hasWifiTransport,
            hasEthernetTransport = hasEthernetTransport,
            hasCellularOnly = hasCellularOnly,
            hasVpn = hasVpn,
            wifiFrequencyMhz = freqMhz,
            wifiLinkSpeedMbps = linkSpeed,
            wifiSsid = cleanSsid
        )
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

    private data class InterfaceCandidate(
        val ifaceName: String,
        val ip: String,
        val priority: Int,
        val prefixLength: Int
    )

    private fun getBestNetworkInterfaceCandidate(): InterfaceCandidate? {
        val candidates = mutableListOf<InterfaceCandidate>()
        try {
            val interfaces = NetworkInterface.getNetworkInterfaces() ?: return null
            while (interfaces.hasMoreElements()) {
                val iface = interfaces.nextElement()
                if (iface.isLoopback || !iface.isUp) continue

                val ifaceName = iface.name.lowercase()
                for (ifAddr in iface.interfaceAddresses) {
                    val addr = ifAddr.address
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
                            val prefix =
                                if (ifAddr.networkPrefixLength in 1..32) ifAddr.networkPrefixLength.toInt() else 24
                            candidates.add(InterfaceCandidate(ifaceName, hostAddress, priority, prefix))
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
            compareBy<InterfaceCandidate> { it.priority }
                .thenByDescending { it.ip.startsWith("192.168.") }
                .thenByDescending { it.ip.startsWith("10.") }
                .thenByDescending { it.ip.startsWith("172.") }
        )
    }

    private fun getBestNetworkInterfaceIpv4(): String? {
        return getBestNetworkInterfaceCandidate()?.ip
    }

    fun getFormattedFtpUrl(ip: String?, port: Int): String {
        if (ip.isNullOrBlank() || ip.startsWith("127.")) {
            return "ftp://hostIP:port"
        }
        return "ftp://$ip:$port"
    }
}
