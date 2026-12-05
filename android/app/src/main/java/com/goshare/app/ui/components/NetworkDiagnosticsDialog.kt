package com.goshare.app.ui.components

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.goshare.app.ui.theme.*
import com.goshare.app.utils.NetworkDiagnosticsHelper
import kotlinx.coroutines.launch
import java.util.Locale

@Composable
fun NetworkDiagnosticsDialog(
    serversToCheck: List<NetworkDiagnosticsHelper.ServerPortStatus>,
    anyInboundClientConfirmed: Boolean,
    onOpenHotspotDialog: () -> Unit,
    onDismiss: () -> Unit
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()

    var isRunning by remember { mutableStateOf(true) }
    var report by remember { mutableStateOf<NetworkDiagnosticsHelper.DiagnosticReport?>(null) }
    var pcIpInput by remember { mutableStateOf("") }
    var showTroubleshootingTips by remember { mutableStateOf(false) }

    fun triggerDiagnostics(customHost: String? = pcIpInput.trim().takeIf { it.isNotEmpty() }) {
        scope.launch {
            isRunning = true
            report = NetworkDiagnosticsHelper.runFullDiagnostics(
                context = context,
                serversToCheck = serversToCheck,
                anyInboundClientConfirmed = anyInboundClientConfirmed,
                customTargetHost = customHost
            )
            isRunning = false
        }
    }

    LaunchedEffect(Unit) {
        triggerDiagnostics(null)
    }

    val currentReport = report
    val details = currentReport?.details
    val gwPing = currentReport?.gatewayPing
    val hasGatewayIssue = details != null && !details.isHotspotAp &&
            (details.lanIp.isNullOrBlank() || (gwPing != null && (!gwPing.reachable || gwPing.packetLossPct > 0)))
    val hasVpn = details?.hasVpn == true

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false)
    ) {
        Card(
            shape = RoundedCornerShape(8.dp),
            border = BorderStroke(1.dp, TerminalBorder),
            colors = CardDefaults.cardColors(containerColor = TerminalSurface),
            modifier = Modifier
                .fillMaxWidth(0.94f)
                .heightIn(max = 680.dp)
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(16.dp)
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                // Header
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Default.NetworkCheck,
                            contentDescription = null,
                            tint = TerminalCyan,
                            modifier = Modifier.size(21.dp)
                        )
                        Text(
                            text = "LAN Reachability Check",
                            fontFamily = FontFamily.Monospace,
                            fontWeight = FontWeight.Bold,
                            fontSize = 14.sp,
                            color = TerminalText
                        )
                    }

                    IconButton(
                        onClick = onDismiss,
                        modifier = Modifier.size(28.dp)
                    ) {
                        Icon(
                            Icons.Default.Close,
                            contentDescription = "Close",
                            tint = TerminalTextDim,
                            modifier = Modifier.size(18.dp)
                        )
                    }
                }

                // Interface & IP Summary Box
                Surface(
                    shape = RoundedCornerShape(6.dp),
                    color = TerminalBlack,
                    border = BorderStroke(
                        1.dp,
                        when {
                            isRunning -> TerminalBorder
                            hasGatewayIssue || hasVpn -> TerminalAmber.copy(alpha = 0.7f)
                            details?.lanIp != null -> TerminalGreenDim
                            else -> TerminalRed.copy(alpha = 0.7f)
                        }
                    ),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(10.dp),
                        verticalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                        if (isRunning && currentReport == null) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                CircularProgressIndicator(
                                    modifier = Modifier.size(14.dp),
                                    strokeWidth = 2.dp,
                                    color = TerminalCyan
                                )
                                Text(
                                    text = "Inspecting Wi-Fi, ARP & router gateway...",
                                    fontFamily = FontFamily.Monospace,
                                    fontSize = 11.sp,
                                    color = TerminalText
                                )
                            }
                        } else if (details != null) {
                            val ifaceTag = details.interfaceName ?: if (details.isHotspotAp) "ap0" else "none"
                            val ipDisplay = details.lanIp?.let { "$it/${details.prefixLength}" } ?: "No LAN IP"
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Text(
                                    text = "$ifaceTag • $ipDisplay",
                                    fontFamily = FontFamily.Monospace,
                                    fontWeight = FontWeight.Bold,
                                    fontSize = 12.sp,
                                    color = if (details.lanIp != null) TerminalGreen else TerminalRed
                                )
                                if (hasVpn) {
                                    Surface(
                                        shape = RoundedCornerShape(4.dp),
                                        color = TerminalRedDim.copy(alpha = 0.25f),
                                        border = BorderStroke(1.dp, TerminalRed)
                                    ) {
                                        Text(
                                            text = "VPN ON",
                                            fontFamily = FontFamily.Monospace,
                                            fontWeight = FontWeight.Bold,
                                            fontSize = 9.sp,
                                            color = TerminalRed,
                                            modifier = Modifier.padding(horizontal = 5.dp, vertical = 2.dp)
                                        )
                                    }
                                }
                            }

                            val metaParts = buildList {
                                if (details.isHotspotAp) {
                                    add("Mode: Hotspot AP")
                                } else {
                                    add("Gateway: ${details.gatewayIp ?: "N/A"}")
                                }
                                currentReport.wifiBandLabel?.let { add(it) }
                                details.wifiLinkSpeedMbps?.let { add("${it} Mbps") }
                            }
                            Text(
                                text = metaParts.joinToString(" • "),
                                fontFamily = FontFamily.Monospace,
                                fontSize = 10.sp,
                                color = TerminalTextDim
                            )
                        }
                    }
                }

                // Diagnostic Rows
                if (details != null) {
                    // 1. LAN & VPN
                    DiagnosticStatusRow(
                        icon = if (details.lanIp != null && !hasVpn) Icons.Default.CheckCircle else Icons.Default.Warning,
                        tint = when {
                            details.lanIp == null -> TerminalRed
                            hasVpn -> TerminalAmber
                            else -> TerminalGreen
                        },
                        title = "Wi-Fi / LAN & VPN",
                        detail = when {
                            details.lanIp == null && details.hasCellularOnly ->
                                "Only cellular mobile data active. Connect to Wi-Fi or turn on Hotspot."

                            details.lanIp == null ->
                                "No local LAN IPv4 address assigned on Wi-Fi or Hotspot."

                            hasVpn ->
                                "LAN IP ${details.lanIp} found, but VPN is active! Turn off VPN or enable 'Allow LAN / Bypass local network' so PC can reach phone."

                            details.wifiSsid != null ->
                                "Connected to ${details.wifiSsid} (${details.lanIp}), no VPN blocking LAN."

                            else ->
                                "Active LAN IP ${details.lanIp}, no VPN detected."
                        }
                    )

                    // 2. Gateway Ping & ARP Wakeup
                    if (details.isHotspotAp) {
                        DiagnosticStatusRow(
                            icon = Icons.Default.WifiTethering,
                            tint = TerminalCyan,
                            title = "Hotspot AP Mode",
                            detail = "Phone acts as gateway (${details.lanIp ?: "192.168.43.1"}). Connect PC directly to phone's Wi-Fi hotspot."
                        )
                    } else {
                        val gw = details.gatewayIp
                        val gwTint = when {
                            isRunning -> TerminalCyan
                            gwPing == null -> TerminalAmber
                            gwPing.reachable && gwPing.packetLossPct == 0 -> TerminalGreen
                            gwPing.reachable -> TerminalAmber
                            else -> TerminalRed
                        }
                        val gwTitle = if (gw != null) "Router Ping ($gw)" else "Router Gateway"
                        val gwDetail = when {
                            isRunning -> "Sending ARP wake-up & pinging router..."
                            gw == null -> "No IPv4 router gateway reported by DHCP."
                            gwPing == null -> "Gateway ping skipped."
                            gwPing.reachable && gwPing.packetLossPct == 0 -> {
                                val rtt = gwPing.avgRttMs?.let { String.format(Locale.US, "%.1f ms", it) } ?: "OK"
                                "Reachable • ${gwPing.received}/${gwPing.transmitted} replies • avg $rtt • 0% loss"
                            }

                            gwPing.reachable -> {
                                val rtt = gwPing.avgRttMs?.let { String.format(Locale.US, "%.1f ms", it) } ?: "OK"
                                "Unstable • ${gwPing.packetLossPct}% packet loss (avg $rtt). Wi-Fi link or router may be dropping packets."
                            }

                            else ->
                                "UNREACHABLE (100% packet loss). Wi-Fi radio/ARP is likely stuck! Toggle Airplane Mode ON for 3s then OFF."
                        }
                        DiagnosticStatusRow(
                            icon = when {
                                gwPing?.reachable == true && gwPing.packetLossPct == 0 -> Icons.Default.CheckCircle
                                gwPing?.reachable == true -> Icons.Default.Warning
                                else -> Icons.Default.ErrorOutline
                            },
                            tint = gwTint,
                            title = gwTitle,
                            detail = gwDetail
                        )
                    }

                    // 3. Running Server Socket Probe
                    val runningServers = currentReport.serverChecks.filter { it.isRunning }
                    if (runningServers.isEmpty()) {
                        DiagnosticStatusRow(
                            icon = Icons.Default.Dns,
                            tint = TerminalTextDim,
                            title = "Local Server Ports",
                            detail = "No server is currently running. Start FTP, SFTP, SMB, or WebDAV to verify port binding."
                        )
                    } else {
                        val allOpen = runningServers.all { it.reachable }
                        val serverSummary = runningServers.joinToString("\n") { srv ->
                            val stateTag = if (srv.reachable) "OK" else "FAIL"
                            val clientTag = if (srv.activeClients > 0) " (${srv.activeClients} connected)" else ""
                            "• ${srv.name} :${srv.port} [$stateTag]$clientTag"
                        }
                        DiagnosticStatusRow(
                            icon = if (allOpen) Icons.Default.CheckCircle else Icons.Default.ErrorOutline,
                            tint = if (allOpen) TerminalGreen else TerminalRed,
                            title = "Local Server Sockets (${runningServers.size} running)",
                            detail = serverSummary
                        )
                    }

                    // 4. Inbound PC Verification & Motorola ARP Caveat
                    val verifyTargetIp = details.lanIp ?: "<phone-ip>"
                    DiagnosticStatusRow(
                        icon = if (currentReport.anyInboundClientConfirmed) Icons.Default.CheckCircle else Icons.Default.Computer,
                        tint = if (currentReport.anyInboundClientConfirmed) TerminalGreen else TerminalCyan,
                        title = "PC Inbound Reachability",
                        detail = if (currentReport.anyInboundClientConfirmed) {
                            "Inbound LAN traffic confirmed — active client currently connected to GoShare."
                        } else {
                            "Test from PC terminal: ping $verifyTargetIp\n" +
                                    "Note: Motorola / MediaTek Wi-Fi drivers can sometimes pass Phone ➔ Router ping while still silently dropping inbound ARP requests from your PC."
                        }
                    )
                }

                // Expandable Motorola / Wi-Fi ARP Fix Checklist
                Surface(
                    shape = RoundedCornerShape(6.dp),
                    color = TerminalBlack,
                    border = BorderStroke(
                        1.dp,
                        if (hasGatewayIssue) TerminalAmber else TerminalBorder
                    ),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column(modifier = Modifier.fillMaxWidth()) {
                        TextButton(
                            onClick = { showTroubleshootingTips = !showTroubleshootingTips },
                            modifier = Modifier.fillMaxWidth(),
                            contentPadding = PaddingValues(horizontal = 10.dp, vertical = 6.dp)
                        ) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Text(
                                    text = if (hasGatewayIssue) {
                                        "RECOMMENDED FIX: Airplane Mode / Wi-Fi ARP"
                                    } else {
                                        "PC still can't ping phone? (Motorola / Wi-Fi tips)"
                                    },
                                    fontFamily = FontFamily.Monospace,
                                    fontWeight = FontWeight.Bold,
                                    fontSize = 10.5.sp,
                                    color = if (hasGatewayIssue) TerminalAmber else TerminalCyan
                                )
                                Icon(
                                    imageVector = if (showTroubleshootingTips || hasGatewayIssue) {
                                        Icons.Default.ExpandLess
                                    } else {
                                        Icons.Default.ExpandMore
                                    },
                                    contentDescription = null,
                                    tint = TerminalTextDim,
                                    modifier = Modifier.size(16.dp)
                                )
                            }
                        }

                        if (showTroubleshootingTips || hasGatewayIssue) {
                            Column(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(start = 10.dp, end = 10.dp, bottom = 10.dp),
                                verticalArrangement = Arrangement.spacedBy(4.dp)
                            ) {
                                Text(
                                    text = "1. Tap 'Airplane Mode' below ➔ switch ON for 3 seconds ➔ switch OFF (resets Wi-Fi firmware RX/ARP filter).",
                                    fontFamily = FontFamily.Monospace,
                                    fontSize = 10.sp,
                                    color = TerminalText
                                )
                                Text(
                                    text = "2. Android Wi-Fi ➔ Router gear icon ➔ Privacy ➔ set 'Use device MAC' instead of Randomized MAC.",
                                    fontFamily = FontFamily.Monospace,
                                    fontSize = 10.sp,
                                    color = TerminalTextDim
                                )
                                Text(
                                    text = "3. Ensure router 'AP / Client Isolation' is disabled & PC Wi-Fi profile is set to Private (not Public).",
                                    fontFamily = FontFamily.Monospace,
                                    fontSize = 10.sp,
                                    color = TerminalTextDim
                                )
                            }
                        }
                    }
                }

                // Optional Specific PC IP Probe
                Column(
                    modifier = Modifier.fillMaxWidth(),
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    Text(
                        text = "Optional: Ping PC IP from phone",
                        fontFamily = FontFamily.Monospace,
                        fontSize = 10.sp,
                        fontWeight = FontWeight.Bold,
                        color = TerminalTextDim
                    )
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        OutlinedTextField(
                            value = pcIpInput,
                            onValueChange = { pcIpInput = it },
                            placeholder = {
                                Text("e.g. 192.168.1.50", fontFamily = FontFamily.Monospace, fontSize = 11.sp)
                            },
                            singleLine = true,
                            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri),
                            textStyle = LocalTextStyle.current.copy(
                                fontFamily = FontFamily.Monospace,
                                fontSize = 11.sp,
                                color = TerminalText
                            ),
                            modifier = Modifier.weight(1f)
                        )
                        Button(
                            onClick = { triggerDiagnostics(pcIpInput.trim()) },
                            enabled = !isRunning && NetworkDiagnosticsHelper.isValidTargetHost(pcIpInput),
                            shape = RoundedCornerShape(4.dp),
                            colors = ButtonDefaults.buttonColors(
                                containerColor = TerminalSurfaceVariant,
                                contentColor = TerminalCyan
                            ),
                            contentPadding = PaddingValues(horizontal = 10.dp, vertical = 10.dp),
                            modifier = Modifier.height(48.dp)
                        ) {
                            Text(
                                "PING PC",
                                fontFamily = FontFamily.Monospace,
                                fontSize = 10.sp,
                                fontWeight = FontWeight.Bold
                            )
                        }
                    }

                    currentReport?.customTargetHost?.let { host ->
                        val cPing = currentReport.customTargetPing
                        val cArp = currentReport.customTargetArpState
                        Surface(
                            shape = RoundedCornerShape(4.dp),
                            color = TerminalBlack,
                            border = BorderStroke(0.5.dp, TerminalBorder),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Column(
                                modifier = Modifier.padding(8.dp),
                                verticalArrangement = Arrangement.spacedBy(2.dp)
                            ) {
                                val pingLine = if (cPing?.reachable == true) {
                                    val rtt = cPing.avgRttMs?.let { String.format(Locale.US, "%.1f ms", it) } ?: "OK"
                                    "Ping $host: OK ($rtt, ${cPing.packetLossPct}% loss)"
                                } else {
                                    "Ping $host: No ICMP reply (Windows Firewall blocks ICMP by default)"
                                }
                                Text(
                                    text = pingLine,
                                    fontFamily = FontFamily.Monospace,
                                    fontSize = 10.sp,
                                    color = if (cPing?.reachable == true) TerminalGreen else TerminalAmber
                                )
                                if (!cArp.isNullOrBlank()) {
                                    Text(
                                        text = "LAN ARP table: $cArp",
                                        fontFamily = FontFamily.Monospace,
                                        fontSize = 10.sp,
                                        color = if (cArp.contains(
                                                "resolved",
                                                ignoreCase = true
                                            )
                                        ) TerminalGreen else TerminalTextDim
                                    )
                                }
                            }
                        }
                    }
                }

                HorizontalDivider(color = TerminalBorder, thickness = 0.5.dp)

                // Primary Wake & Re-check Button
                Button(
                    onClick = { triggerDiagnostics() },
                    enabled = !isRunning,
                    shape = RoundedCornerShape(6.dp),
                    colors = ButtonDefaults.buttonColors(
                        containerColor = TerminalGreenContainer,
                        contentColor = TerminalGreen
                    ),
                    border = BorderStroke(1.dp, TerminalGreenDim),
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(40.dp)
                ) {
                    if (isRunning) {
                        CircularProgressIndicator(
                            modifier = Modifier.size(14.dp),
                            strokeWidth = 2.dp,
                            color = TerminalGreen
                        )
                        Spacer(modifier = Modifier.width(8.dp))
                        Text(
                            "Pinging & Waking Wi-Fi...",
                            fontFamily = FontFamily.Monospace,
                            fontSize = 11.sp,
                            fontWeight = FontWeight.Bold
                        )
                    } else {
                        Icon(Icons.Default.Refresh, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(modifier = Modifier.width(6.dp))
                        Text(
                            "Wake Wi-Fi & Re-check Ping",
                            fontFamily = FontFamily.Monospace,
                            fontSize = 11.sp,
                            fontWeight = FontWeight.Bold
                        )
                    }
                }

                // 1-Tap Recovery Actions
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    OutlinedButton(
                        onClick = { NetworkDiagnosticsHelper.openAirplaneModeSettings(context) },
                        shape = RoundedCornerShape(4.dp),
                        border = BorderStroke(1.dp, TerminalAmber),
                        colors = ButtonDefaults.outlinedButtonColors(contentColor = TerminalAmber),
                        modifier = Modifier
                            .weight(1f)
                            .height(36.dp),
                        contentPadding = PaddingValues(horizontal = 4.dp)
                    ) {
                        Icon(
                            Icons.Default.AirplanemodeActive,
                            contentDescription = null,
                            modifier = Modifier.size(14.dp)
                        )
                        Spacer(modifier = Modifier.width(4.dp))
                        Text(
                            "Airplane",
                            fontFamily = FontFamily.Monospace,
                            fontSize = 10.sp,
                            fontWeight = FontWeight.Bold
                        )
                    }

                    OutlinedButton(
                        onClick = { NetworkDiagnosticsHelper.openConnectivityPanel(context) },
                        shape = RoundedCornerShape(4.dp),
                        border = BorderStroke(1.dp, TerminalCyan),
                        colors = ButtonDefaults.outlinedButtonColors(contentColor = TerminalCyan),
                        modifier = Modifier
                            .weight(1f)
                            .height(36.dp),
                        contentPadding = PaddingValues(horizontal = 4.dp)
                    ) {
                        Icon(Icons.Default.Wifi, contentDescription = null, modifier = Modifier.size(14.dp))
                        Spacer(modifier = Modifier.width(4.dp))
                        Text("Wi-Fi Panel", fontFamily = FontFamily.Monospace, fontSize = 10.sp)
                    }

                    OutlinedButton(
                        onClick = {
                            onDismiss()
                            onOpenHotspotDialog()
                        },
                        shape = RoundedCornerShape(4.dp),
                        border = BorderStroke(1.dp, TerminalGreenDim),
                        colors = ButtonDefaults.outlinedButtonColors(contentColor = TerminalGreen),
                        modifier = Modifier
                            .weight(1f)
                            .height(36.dp),
                        contentPadding = PaddingValues(horizontal = 4.dp)
                    ) {
                        Icon(Icons.Default.WifiTethering, contentDescription = null, modifier = Modifier.size(14.dp))
                        Spacer(modifier = Modifier.width(4.dp))
                        Text("Hotspot", fontFamily = FontFamily.Monospace, fontSize = 10.sp)
                    }
                }
            }
        }
    }
}

@Composable
private fun DiagnosticStatusRow(
    icon: ImageVector,
    tint: Color,
    title: String,
    detail: String
) {
    Surface(
        shape = RoundedCornerShape(5.dp),
        color = TerminalBlack.copy(alpha = 0.6f),
        border = BorderStroke(0.5.dp, TerminalBorder),
        modifier = Modifier.fillMaxWidth()
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 10.dp, vertical = 8.dp),
            verticalAlignment = Alignment.Top,
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                tint = tint,
                modifier = Modifier
                    .padding(top = 1.dp)
                    .size(16.dp)
            )
            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(2.dp)
            ) {
                Text(
                    text = title,
                    fontFamily = FontFamily.Monospace,
                    fontWeight = FontWeight.Bold,
                    fontSize = 11.sp,
                    color = tint
                )
                Text(
                    text = detail,
                    fontFamily = FontFamily.Monospace,
                    fontSize = 10.sp,
                    lineHeight = 14.sp,
                    color = TerminalText
                )
            }
        }
    }
}
