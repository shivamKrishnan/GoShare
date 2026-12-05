package com.goshare.app.utils

import android.content.Context
import android.content.Intent
import android.os.Build
import android.provider.Settings
import android.util.Log
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.io.File
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Socket
import java.util.Locale

object NetworkDiagnosticsHelper {

    private const val TAG = "NetDiagnostics"

    data class PingResult(
        val targetIp: String,
        val reachable: Boolean,
        val transmitted: Int,
        val received: Int,
        val packetLossPct: Int,
        val avgRttMs: Double?,
        val minRttMs: Double?,
        val maxRttMs: Double?,
        val rawSummary: String
    )

    data class ServerPortStatus(
        val name: String,
        val port: Int,
        val isRunning: Boolean,
        val reachable: Boolean,
        val activeClients: Int,
        val url: String
    )

    data class GatewayProbeResult(
        val lanIp: String?,
        val interfaceName: String?,
        val gatewayIp: String?,
        val hasVpn: Boolean,
        val isHotspot: Boolean,
        val gatewayPing: PingResult?,
        val wifiBandLabel: String?,
        val wifiLinkSpeedMbps: Int?,
        val summaryLog: String,
        val hasWarning: Boolean
    )

    data class DiagnosticReport(
        val timestampMs: Long,
        val details: NetworkUtils.LanInterfaceDetails,
        val wifiBandLabel: String?,
        val gatewayPing: PingResult?,
        val serverChecks: List<ServerPortStatus>,
        val anyInboundClientConfirmed: Boolean,
        val customTargetHost: String? = null,
        val customTargetPing: PingResult? = null,
        val customTargetArpState: String? = null
    )

    private val SAFE_HOST_REGEX = Regex("^[a-zA-Z0-9][a-zA-Z0-9.:\\-]{0,252}$")
    private val PING_STATS_REGEX = Regex(
        "(\\d+)\\s+packets transmitted,\\s*(\\d+)(?:\\s+packets)?\\s+received,(?:[^\\n]*?)(\\d+(?:\\.\\d+)?)%\\s+packet loss"
    )
    private val PING_RTT_REGEX = Regex(
        "(?:rtt|round-trip)\\s+min/avg/max(?:/[a-zA-Z]+)?\\s*=\\s*([0-9.]+)/([0-9.]+)/([0-9.]+)"
    )

    fun isValidTargetHost(host: String): Boolean {
        val trimmed = host.trim()
        return trimmed.isNotEmpty() && SAFE_HOST_REGEX.matches(trimmed)
    }

    fun formatWifiBand(freqMhz: Int?): String? {
        if (freqMhz == null || freqMhz <= 0) return null
        return when {
            freqMhz in 2400..2500 -> "2.4 GHz ($freqMhz MHz)"
            freqMhz in 4900..5899 -> "5 GHz ($freqMhz MHz)"
            freqMhz >= 5900 -> "6 GHz ($freqMhz MHz)"
            else -> "$freqMhz MHz"
        }
    }

    /**
     * Parses iputils or toybox /system/bin/ping output into structured PingResult metrics.
     */
    fun parsePingOutput(targetIp: String, output: String, exitCode: Int): PingResult {
        val statsMatch = PING_STATS_REGEX.find(output)
        val transmitted = statsMatch?.groupValues?.getOrNull(1)?.toIntOrNull() ?: 0
        val received = statsMatch?.groupValues?.getOrNull(2)?.toIntOrNull()
            ?: Regex("bytes from\\s+", RegexOption.IGNORE_CASE).findAll(output).count()
        val parsedLoss = statsMatch?.groupValues?.getOrNull(3)?.toDoubleOrNull()?.toInt()
        val packetLossPct = parsedLoss ?: if (transmitted > 0) {
            (((transmitted - received).coerceAtLeast(0)) * 100) / transmitted
        } else if (exitCode == 0 && received > 0) {
            0
        } else {
            100
        }

        val rttMatch = PING_RTT_REGEX.find(output)
        val minRtt = rttMatch?.groupValues?.getOrNull(1)?.toDoubleOrNull()
        val avgRtt = rttMatch?.groupValues?.getOrNull(2)?.toDoubleOrNull()
        val maxRtt = rttMatch?.groupValues?.getOrNull(3)?.toDoubleOrNull()

        val reachable = received > 0 || (exitCode == 0 && packetLossPct < 100)
        val summaryLine = output.lineSequence()
            .map { it.trim() }
            .filter { it.isNotEmpty() }
            .lastOrNull {
                it.contains("packet loss", ignoreCase = true) ||
                        it.contains("min/avg/max", ignoreCase = true) ||
                        it.contains("unreachable", ignoreCase = true)
            }
            ?: if (reachable) "$received received (${packetLossPct}% loss)" else "No reply (100% loss)"

        return PingResult(
            targetIp = targetIp,
            reachable = reachable,
            transmitted = transmitted,
            received = received,
            packetLossPct = packetLossPct,
            avgRttMs = avgRtt,
            minRttMs = minRtt,
            maxRttMs = maxRtt,
            rawSummary = summaryLine
        )
    }

    suspend fun runPing(targetIp: String, count: Int = 3, timeoutSec: Int = 1): PingResult =
        withContext(Dispatchers.IO) {
            val sanitized = targetIp.trim()
            if (!isValidTargetHost(sanitized)) {
                return@withContext PingResult(
                    targetIp = sanitized,
                    reachable = false,
                    transmitted = 0,
                    received = 0,
                    packetLossPct = 100,
                    avgRttMs = null,
                    minRttMs = null,
                    maxRttMs = null,
                    rawSummary = "Invalid host or IP format"
                )
            }

            val maxWaitMs = ((count * (timeoutSec + 1)) + 3) * 1000L
            var process: Process? = null
            try {
                process = ProcessBuilder(
                    "/system/bin/ping",
                    "-c", count.coerceIn(1, 5).toString(),
                    "-W", timeoutSec.coerceIn(1, 3).toString(),
                    sanitized
                )
                    .redirectErrorStream(true)
                    .start()

                val result = withTimeoutOrNull(maxWaitMs) {
                    val text = process.inputStream.bufferedReader().use { it.readText() }
                    val code = process.waitFor()
                    parsePingOutput(sanitized, text, code)
                }

                if (result != null) {
                    result
                } else {
                    PingResult(
                        targetIp = sanitized,
                        reachable = false,
                        transmitted = count,
                        received = 0,
                        packetLossPct = 100,
                        avgRttMs = null,
                        minRttMs = null,
                        maxRttMs = null,
                        rawSummary = "Ping timed out after ${maxWaitMs / 1000}s"
                    )
                }
            } catch (e: Exception) {
                Log.w(TAG, "Ping failed for $sanitized: ${e.message}")
                PingResult(
                    targetIp = sanitized,
                    reachable = false,
                    transmitted = 0,
                    received = 0,
                    packetLossPct = 100,
                    avgRttMs = null,
                    minRttMs = null,
                    maxRttMs = null,
                    rawSummary = e.localizedMessage ?: "Ping execution failed"
                )
            } finally {
                try {
                    process?.destroy()
                } catch (_: Exception) {
                }
            }
        }

    /**
     * Sends tiny non-privileged UDP probes toward the gateway and local subnet broadcast
     * so the Wi-Fi chip exits low-power sleep / PS-Poll and refreshes ARP bindings.
     */
    suspend fun sendArpWakeupNudge(gatewayIp: String?, lanIp: String?) = withContext(Dispatchers.IO) {
        val targets = buildList {
            if (!gatewayIp.isNullOrBlank()) add(gatewayIp)
            if (!lanIp.isNullOrBlank()) {
                val parts = lanIp.split(".")
                if (parts.size == 4) {
                    add("${parts[0]}.${parts[1]}.${parts[2]}.255")
                }
            }
        }
        if (targets.isEmpty()) return@withContext

        try {
            DatagramSocket().use { socket ->
                socket.broadcast = true
                socket.soTimeout = 250
                val payload = byteArrayOf(0)
                for (ip in targets) {
                    try {
                        val addr = InetAddress.getByName(ip)
                        socket.send(DatagramPacket(payload, payload.size, addr, 9))
                    } catch (_: Exception) {
                    }
                }
            }
        } catch (_: Exception) {
        }
    }

    suspend fun probeLocalServerPort(ip: String?, port: Int, timeoutMs: Int = 800): Boolean =
        withContext(Dispatchers.IO) {
            val targetIp = ip?.takeIf { it.isNotBlank() && !it.startsWith("127.") } ?: "127.0.0.1"
            try {
                Socket().use { socket ->
                    socket.connect(InetSocketAddress(targetIp, port), timeoutMs)
                    true
                }
            } catch (_: Exception) {
                false
            }
        }

    /**
     * Best-effort ARP/neighbor cache check for a target peer IP.
     * Useful when Windows Firewall drops ICMP ping replies even though L2 ARP succeeded.
     */
    suspend fun readArpEntry(targetIp: String): String? = withContext(Dispatchers.IO) {
        val cleanIp = targetIp.trim()
        if (!isValidTargetHost(cleanIp)) return@withContext null

        // 1. Try /proc/net/arp (accessible on many devices; restricted on some Android 10+ SELinux policies)
        try {
            val arpFile = File("/proc/net/arp")
            if (arpFile.exists() && arpFile.canRead()) {
                val arpEntry = arpFile.bufferedReader().useLines { lines ->
                    lines.firstNotNullOfOrNull { line ->
                        val cols = line.trim().split(Regex("\\s+"))
                        if (cols.size >= 4 && cols[0] == cleanIp) {
                            val mac = cols[3].lowercase(Locale.US)
                            if (mac != "00:00:00:00:00:00" && mac.contains(":")) {
                                "ARP resolved ($mac)"
                            } else {
                                "ARP incomplete (00:00:00:00:00:00)"
                            }
                        } else {
                            null
                        }
                    }
                }
                if (arpEntry != null) {
                    return@withContext arpEntry
                }
            }
        } catch (_: Exception) {
        }

        // 2. Fallback: `/system/bin/ip neigh show <ip>`
        var process: Process? = null
        try {
            process = ProcessBuilder("/system/bin/ip", "neigh", "show", cleanIp)
                .redirectErrorStream(true)
                .start()
            val out = withTimeoutOrNull(1500L) {
                val txt = process.inputStream.bufferedReader().use { it.readText() }
                process.waitFor()
                txt.trim()
            }
            if (!out.isNullOrBlank()) {
                val macMatch = Regex("([0-9a-fA-F]{2}:){5}[0-9a-fA-F]{2}").find(out)
                return@withContext when {
                    macMatch != null -> "Neighbor resolved (${macMatch.value})"
                    out.contains("FAILED", ignoreCase = true) -> "Neighbor FAILED (unreachable on LAN)"
                    out.contains("INCOMPLETE", ignoreCase = true) -> "Neighbor INCOMPLETE (no ARP reply)"
                    else -> out.lines().firstOrNull()?.take(60)
                }
            }
        } catch (_: Exception) {
        } finally {
            try {
                process?.destroy()
            } catch (_: Exception) {
            }
        }
        null
    }

    /**
     * Lightweight startup probe called after a server starts.
     * Sends an ARP/UDP wake-up nudge and pings the router gateway to confirm LAN TX/RX health.
     */
    suspend fun nudgeGatewayOnStartup(context: Context): GatewayProbeResult = withContext(Dispatchers.IO) {
        val details = NetworkUtils.getActiveLanDetails(context)
        val band = formatWifiBand(details.wifiFrequencyMhz)

        if (details.isHotspotAp) {
            val ipText = details.lanIp ?: "192.168.43.1"
            val vpnNote = if (details.hasVpn) " — ⚠️ VPN active (may block local access)" else ""
            return@withContext GatewayProbeResult(
                lanIp = details.lanIp,
                interfaceName = details.interfaceName,
                gatewayIp = null,
                hasVpn = details.hasVpn,
                isHotspot = true,
                gatewayPing = null,
                wifiBandLabel = band,
                wifiLinkSpeedMbps = details.wifiLinkSpeedMbps,
                summaryLog = "📶 Hotspot AP active ($ipText)$vpnNote",
                hasWarning = details.hasVpn
            )
        }

        val lanIp = details.lanIp
        if (lanIp.isNullOrBlank()) {
            return@withContext GatewayProbeResult(
                lanIp = null,
                interfaceName = details.interfaceName,
                gatewayIp = details.gatewayIp,
                hasVpn = details.hasVpn,
                isHotspot = false,
                gatewayPing = null,
                wifiBandLabel = band,
                wifiLinkSpeedMbps = details.wifiLinkSpeedMbps,
                summaryLog = "⚠️ No Wi-Fi or Hotspot LAN IP detected yet.",
                hasWarning = true
            )
        }

        sendArpWakeupNudge(details.gatewayIp, lanIp)

        val gw = details.gatewayIp
        val ping = if (!gw.isNullOrBlank()) runPing(gw, count = 2, timeoutSec = 1) else null

        val hasIssue = details.hasVpn || (ping != null && (!ping.reachable || ping.packetLossPct > 0))
        val msg = buildString {
            when {
                ping == null -> append("📶 LAN IP $lanIp (${details.interfaceName ?: "wifi"}) — no router gateway reported")
                !ping.reachable -> append(
                    "⚠️ Gateway $gw unreachable (${ping.packetLossPct}% loss). Wi-Fi/ARP may be stalled — run PING check or toggle Airplane Mode ON/OFF"
                )

                ping.packetLossPct > 0 -> append(
                    "⚠️ Gateway $gw unstable (${ping.packetLossPct}% packet loss). If PC cannot connect, run PING check or toggle Airplane Mode ON/OFF"
                )

                else -> {
                    val rttStr = ping.avgRttMs?.let { String.format(Locale.US, "%.1f ms", it) } ?: "OK"
                    append("📶 Gateway $gw reachable ($rttStr, 0% loss)")
                }
            }
            if (details.hasVpn) {
                append(" • ⚠️ VPN active (may block LAN PC access)")
            }
        }

        GatewayProbeResult(
            lanIp = lanIp,
            interfaceName = details.interfaceName,
            gatewayIp = gw,
            hasVpn = details.hasVpn,
            isHotspot = false,
            gatewayPing = ping,
            wifiBandLabel = band,
            wifiLinkSpeedMbps = details.wifiLinkSpeedMbps,
            summaryLog = msg,
            hasWarning = hasIssue
        )
    }

    suspend fun runFullDiagnostics(
        context: Context,
        serversToCheck: List<ServerPortStatus>,
        anyInboundClientConfirmed: Boolean,
        customTargetHost: String? = null
    ): DiagnosticReport = withContext(Dispatchers.IO) {
        NetworkUtils.triggerIpEvaluation("net-check")
        val details = NetworkUtils.getActiveLanDetails(context)
        val band = formatWifiBand(details.wifiFrequencyMhz)

        if (!details.isHotspotAp && !details.lanIp.isNullOrBlank()) {
            sendArpWakeupNudge(details.gatewayIp, details.lanIp)
        }

        val gatewayPing = if (!details.isHotspotAp && !details.gatewayIp.isNullOrBlank()) {
            runPing(details.gatewayIp, count = 3, timeoutSec = 1)
        } else {
            null
        }

        val checkedServers = serversToCheck.map { srv ->
            if (srv.isRunning) {
                val ok = probeLocalServerPort(details.lanIp, srv.port)
                srv.copy(reachable = ok)
            } else {
                srv
            }
        }

        val cleanCustom = customTargetHost?.trim()?.takeIf { it.isNotEmpty() }
        val customPing = if (cleanCustom != null) runPing(cleanCustom, count = 2, timeoutSec = 1) else null
        val customArp = if (cleanCustom != null) readArpEntry(cleanCustom) else null

        DiagnosticReport(
            timestampMs = System.currentTimeMillis(),
            details = details,
            wifiBandLabel = band,
            gatewayPing = gatewayPing,
            serverChecks = checkedServers,
            anyInboundClientConfirmed = anyInboundClientConfirmed,
            customTargetHost = cleanCustom,
            customTargetPing = customPing,
            customTargetArpState = customArp
        )
    }

    fun openAirplaneModeSettings(context: Context) {
        val intents = listOf(
            Intent(Settings.ACTION_AIRPLANE_MODE_SETTINGS),
            Intent(Settings.ACTION_WIRELESS_SETTINGS),
            Intent(Settings.ACTION_WIFI_SETTINGS),
            Intent(Settings.ACTION_SETTINGS)
        )
        launchFirstSupportedIntent(context, intents)
    }

    fun openConnectivityPanel(context: Context) {
        val intents = buildList {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                add(Intent(Settings.Panel.ACTION_INTERNET_CONNECTIVITY))
            }
            add(Intent(Settings.ACTION_WIFI_SETTINGS))
            add(Intent(Settings.ACTION_WIRELESS_SETTINGS))
            add(Intent(Settings.ACTION_SETTINGS))
        }
        launchFirstSupportedIntent(context, intents)
    }

    private fun launchFirstSupportedIntent(context: Context, intents: List<Intent>) {
        for (intent in intents) {
            try {
                intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                context.startActivity(intent)
                return
            } catch (_: Exception) {
            }
        }
    }
}
