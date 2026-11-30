package com.goshare.app.ui.components

import android.content.Context
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import com.goshare.app.ui.theme.*
import com.goshare.app.utils.LocalHotspotManager
import com.goshare.app.utils.QrCodeGenerator

@Composable
fun HotspotAssistantDialog(
    currentIp: String?,
    hostedUrl: String?,
    onDismiss: () -> Unit
) {
    val context = LocalContext.current
    val hotspotState by LocalHotspotManager.hotspotState.collectAsState()

    var manualSsid by remember { mutableStateOf("GoShare-Hotspot") }
    var manualPass by remember { mutableStateOf("12345678") }
    var selectedQrTab by remember { mutableIntStateOf(0) } // 0: Wi-Fi Hotspot Join, 1: Server URL

    // Prefer system local-only hotspot SSID/Pass if active
    val effectiveSsid = hotspotState.ssid ?: manualSsid
    val effectivePass = hotspotState.password ?: manualPass

    val wifiQrString = remember(effectiveSsid, effectivePass) {
        QrCodeGenerator.buildWifiQrString(effectiveSsid, effectivePass)
    }

    val serverUrlString = remember(hostedUrl, currentIp) {
        hostedUrl ?: if (currentIp != null) "http://$currentIp:8080" else "http://192.168.43.1:8080"
    }

    val activeQrContent = if (selectedQrTab == 0) wifiQrString else serverUrlString
    val qrBitmap = remember(activeQrContent) {
        QrCodeGenerator.generateQrBitmap(activeQrContent, sizePx = 640)
    }

    Dialog(onDismissRequest = onDismiss) {
        Card(
            shape = RoundedCornerShape(8.dp),
            border = BorderStroke(1.dp, TerminalBorder),
            colors = CardDefaults.cardColors(containerColor = TerminalSurface),
            modifier = Modifier
                .fillMaxWidth()
                .padding(6.dp)
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(18.dp)
                    .verticalScroll(rememberScrollState()),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(12.dp)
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
                            Icons.Default.WifiTethering,
                            contentDescription = null,
                            tint = TerminalGreen,
                            modifier = Modifier.size(22.dp)
                        )
                        Text(
                            text = "Hotspot Share Assistant",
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

                // Network Status Indicator
                Surface(
                    shape = RoundedCornerShape(4.dp),
                    color = TerminalBlack,
                    border = BorderStroke(
                        1.dp,
                        if (currentIp != null) TerminalGreenDim else TerminalAmber.copy(alpha = 0.5f)
                    ),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 12.dp, vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Column {
                            Text(
                                text = "Current Network Host IP:",
                                fontSize = 10.sp,
                                fontFamily = FontFamily.Monospace,
                                color = TerminalTextDim
                            )
                            Text(
                                text = currentIp ?: "No active Wi-Fi or Hotspot",
                                fontSize = 12.sp,
                                fontFamily = FontFamily.Monospace,
                                fontWeight = FontWeight.Bold,
                                color = if (currentIp != null) TerminalGreen else TerminalAmber
                            )
                        }

                        if (hotspotState.isStarted) {
                            Surface(
                                shape = RoundedCornerShape(4.dp),
                                color = TerminalGreenContainer
                            ) {
                                Text(
                                    text = "LOCAL AP ON",
                                    fontSize = 9.sp,
                                    fontFamily = FontFamily.Monospace,
                                    fontWeight = FontWeight.Bold,
                                    color = TerminalGreen,
                                    modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp)
                                )
                            }
                        }
                    }
                }

                // Quick Action Buttons (Open Settings & Local Hotspot)
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    OutlinedButton(
                        onClick = { LocalHotspotManager.openHotspotSettings(context) },
                        shape = RoundedCornerShape(4.dp),
                        border = BorderStroke(1.dp, TerminalCyan),
                        colors = ButtonDefaults.outlinedButtonColors(contentColor = TerminalCyan),
                        modifier = Modifier
                            .weight(1f)
                            .height(36.dp),
                        contentPadding = PaddingValues(horizontal = 6.dp)
                    ) {
                        Icon(Icons.Default.Settings, contentDescription = null, modifier = Modifier.size(15.dp))
                        Spacer(modifier = Modifier.width(4.dp))
                        Text("Hotspot Settings", fontFamily = FontFamily.Monospace, fontSize = 10.sp)
                    }

                    Button(
                        onClick = {
                            if (hotspotState.isStarted) {
                                LocalHotspotManager.stopLocalHotspot()
                            } else {
                                LocalHotspotManager.startLocalHotspot(context)
                            }
                        },
                        shape = RoundedCornerShape(4.dp),
                        colors = ButtonDefaults.buttonColors(
                            containerColor = if (hotspotState.isStarted) TerminalRedDim else TerminalSurfaceVariant,
                            contentColor = if (hotspotState.isStarted) Color.White else TerminalGreen
                        ),
                        modifier = Modifier
                            .weight(1f)
                            .height(36.dp),
                        contentPadding = PaddingValues(horizontal = 6.dp)
                    ) {
                        Icon(
                            if (hotspotState.isStarted) Icons.Default.Stop else Icons.Default.PlayArrow,
                            contentDescription = null,
                            modifier = Modifier.size(15.dp)
                        )
                        Spacer(modifier = Modifier.width(4.dp))
                        Text(
                            if (hotspotState.isStarted) "Stop Hotspot" else "Start In-App",
                            fontFamily = FontFamily.Monospace,
                            fontSize = 10.sp,
                            fontWeight = FontWeight.Bold
                        )
                    }
                }

                if (hotspotState.errorMessage != null) {
                    Text(
                        text = "Notice: ${hotspotState.errorMessage}. Please use 'Hotspot Settings' above.",
                        fontSize = 10.sp,
                        fontFamily = FontFamily.Monospace,
                        color = TerminalAmber,
                        textAlign = TextAlign.Center
                    )
                }

                // QR Type Tabs: 0 -> Wi-Fi Join QR | 1 -> Server URL QR
                TabRow(
                    selectedTabIndex = selectedQrTab,
                    containerColor = TerminalBlack,
                    contentColor = TerminalCyan,
                    modifier = Modifier.clip(RoundedCornerShape(4.dp))
                ) {
                    Tab(
                        selected = selectedQrTab == 0,
                        onClick = { selectedQrTab = 0 },
                        text = {
                            Text(
                                "1. Join Hotspot",
                                fontFamily = FontFamily.Monospace,
                                fontSize = 11.sp,
                                fontWeight = if (selectedQrTab == 0) FontWeight.Bold else FontWeight.Normal,
                                color = if (selectedQrTab == 0) TerminalCyan else TerminalTextDim
                            )
                        }
                    )
                    Tab(
                        selected = selectedQrTab == 1,
                        onClick = { selectedQrTab = 1 },
                        text = {
                            Text(
                                "2. Open Web/App",
                                fontFamily = FontFamily.Monospace,
                                fontSize = 11.sp,
                                fontWeight = if (selectedQrTab == 1) FontWeight.Bold else FontWeight.Normal,
                                color = if (selectedQrTab == 1) TerminalCyan else TerminalTextDim
                            )
                        }
                    )
                }

                // QR Code Image (White canvas for 100% camera scanning accuracy)
                Box(
                    modifier = Modifier
                        .size(190.dp)
                        .clip(RoundedCornerShape(6.dp))
                        .background(Color.White)
                        .padding(10.dp),
                    contentAlignment = Alignment.Center
                ) {
                    if (qrBitmap != null) {
                        Image(
                            bitmap = qrBitmap.asImageBitmap(),
                            contentDescription = "QR Code",
                            modifier = Modifier.fillMaxSize()
                        )
                    } else {
                        CircularProgressIndicator(color = Color.Black)
                    }
                }

                // Subtitle Instruction
                Text(
                    text = if (selectedQrTab == 0) {
                        "Scan with other phone's camera to join Hotspot automatically without typing password."
                    } else {
                        "Scan with browser/camera on phone, tablet, or laptop to open WebDAV Web UI or connect client."
                    },
                    fontFamily = FontFamily.Monospace,
                    fontSize = 10.5.sp,
                    color = TerminalTextDim,
                    textAlign = TextAlign.Center
                )

                // Editable Fields if on Wi-Fi Tab and Local Hotspot is not auto-managed
                if (selectedQrTab == 0 && !hotspotState.isStarted) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        OutlinedTextField(
                            value = manualSsid,
                            onValueChange = { manualSsid = it },
                            label = { Text("Hotspot SSID", fontFamily = FontFamily.Monospace, fontSize = 10.sp) },
                            singleLine = true,
                            textStyle = LocalTextStyle.current.copy(
                                fontFamily = FontFamily.Monospace,
                                fontSize = 11.sp
                            ),
                            modifier = Modifier.weight(1f)
                        )
                        OutlinedTextField(
                            value = manualPass,
                            onValueChange = { manualPass = it },
                            label = { Text("Password", fontFamily = FontFamily.Monospace, fontSize = 10.sp) },
                            singleLine = true,
                            textStyle = LocalTextStyle.current.copy(
                                fontFamily = FontFamily.Monospace,
                                fontSize = 11.sp
                            ),
                            modifier = Modifier.weight(1f)
                        )
                    }
                } else if (selectedQrTab == 1) {
                    Surface(
                        shape = RoundedCornerShape(4.dp),
                        color = TerminalBlack,
                        border = BorderStroke(0.5.dp, TerminalBorder),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text(
                            text = serverUrlString,
                            fontFamily = FontFamily.Monospace,
                            fontSize = 11.sp,
                            fontWeight = FontWeight.Bold,
                            color = TerminalCyan,
                            textAlign = TextAlign.Center,
                            modifier = Modifier.padding(8.dp)
                        )
                    }
                }
            }
        }
    }
}
