package com.goshare.app.ui.screens

import android.net.Uri
import android.os.Environment
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.expandVertically
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.material3.TabRowDefaults.tabIndicatorOffset
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.goshare.app.discovery.DiscoveredDevice
import com.goshare.app.ui.theme.*
import com.goshare.app.ui.viewmodels.FtpClientViewModel
import com.goshare.app.ui.viewmodels.ShareViewModel
import com.goshare.app.utils.StoragePermissionHelper
import com.goshare.app.ui.components.HotspotAssistantDialog
import com.goshare.app.ui.components.DirectoryPickerDialog
import com.goshare.app.ui.components.QrCodeDialog
import java.io.File

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun ShareScreen(
    viewModel: ShareViewModel,
    clientViewModel: FtpClientViewModel,
    onRequestStoragePermission: () -> Unit,
    onNavigateToClient: () -> Unit,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    var subTab by rememberSaveable { mutableIntStateOf(0) } // 0: Find Devices, 1: Broadcast & Share
    var showHotspotDialog by remember { mutableStateOf(false) }
    var showShareQrDialog by remember { mutableStateOf(false) }
    var showDirPicker by remember { mutableStateOf(false) }

    val discoveredDevices by viewModel.discoveredDevices.collectAsState()
    val isScanning by viewModel.isScanning.collectAsState()
    val isBroadcasting by viewModel.isBroadcasting.collectAsState()
    val selectedProtocol by viewModel.selectedProtocol.collectAsState()
    val sharedDirectory by viewModel.sharedDirectory.collectAsState()
    val serverPort by viewModel.serverPort.collectAsState()
    val deviceIp by viewModel.deviceIp.collectAsState()
    val activeHostedUrl by viewModel.activeHostedUrl.collectAsState()
    val errorMessage by viewModel.errorMessage.collectAsState()
    val statusMessage by viewModel.statusMessage.collectAsState()
    val openBroadcastTabRequest by viewModel.openBroadcastTabRequest.collectAsState()

    LaunchedEffect(Unit) {
        viewModel.initDefaults(context)
    }

    LaunchedEffect(openBroadcastTabRequest) {
        if (openBroadcastTabRequest) {
            subTab = 1
            viewModel.consumeOpenBroadcastTabRequest()
        }
    }

    val folderPickerLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocumentTree()
    ) { uri: Uri? ->
        if (uri != null) {
            val realPath = StoragePermissionHelper.getRealPathFromTreeUri(uri)
            if (!realPath.isNullOrEmpty()) {
                viewModel.setSharedDirectory(realPath)
                Toast.makeText(context, "Shared directory: $realPath", Toast.LENGTH_SHORT).show()
            } else {
                Toast.makeText(context, "Could not resolve storage path", Toast.LENGTH_SHORT).show()
            }
        }
    }

    val displayDirName = remember(sharedDirectory) {
        val rootPath = Environment.getExternalStorageDirectory().absolutePath
        val f = File(sharedDirectory)
        if (sharedDirectory.contains("GoShareDrops/drop_")) {
            "Quick Drop (Shared Files)"
        } else if (sharedDirectory == rootPath || sharedDirectory == "/" || sharedDirectory == "/storage/emulated/0") {
            "Internal Storage (Root)"
        } else if (f.name.isNotEmpty()) {
            f.name
        } else {
            f.absolutePath
        }
    }

    Column(
        modifier = modifier
            .fillMaxSize()
            .background(TerminalBackground)
    ) {
        // Top sub-tab bar: Find Devices | Broadcast & Share
        TabRow(
            selectedTabIndex = subTab,
            containerColor = TerminalBlack,
            contentColor = TerminalCyan,
            indicator = { tabPositions ->
                TabRowDefaults.SecondaryIndicator(
                    modifier = Modifier.tabIndicatorOffset(tabPositions[subTab]),
                    color = TerminalCyan,
                    height = 2.dp
                )
            },
            divider = {
                HorizontalDivider(thickness = 0.5.dp, color = TerminalBorder)
            }
        ) {
            Tab(
                selected = subTab == 0,
                onClick = { subTab = 0 },
                text = {
                    val countSuffix = if (discoveredDevices.isNotEmpty()) " (${discoveredDevices.size})" else ""
                    Text(
                        text = "Find Devices$countSuffix",
                        fontFamily = FontFamily.Monospace,
                        fontWeight = if (subTab == 0) FontWeight.Bold else FontWeight.Normal,
                        fontSize = 11.sp,
                        color = if (subTab == 0) TerminalCyan else TerminalTextDim
                    )
                },
                icon = {
                    Icon(
                        Icons.Default.WifiFind,
                        contentDescription = null,
                        tint = if (subTab == 0) TerminalCyan else TerminalTextDim,
                        modifier = Modifier.size(16.dp)
                    )
                }
            )
            Tab(
                selected = subTab == 1,
                onClick = { subTab = 1 },
                text = {
                    Text(
                        text = if (isBroadcasting) "Sharing (Live)" else "Broadcast & Share",
                        fontFamily = FontFamily.Monospace,
                        fontWeight = if (subTab == 1) FontWeight.Bold else FontWeight.Normal,
                        fontSize = 11.sp,
                        color = if (subTab == 1) (if (isBroadcasting) TerminalGreen else TerminalCyan) else TerminalTextDim
                    )
                },
                icon = {
                    Icon(
                        Icons.Default.CellTower,
                        contentDescription = null,
                        tint = if (subTab == 1) (if (isBroadcasting) TerminalGreen else TerminalCyan) else TerminalTextDim,
                        modifier = Modifier.size(16.dp)
                    )
                }
            )
        }

        // Banners
        if (errorMessage != null) {
            Card(
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.errorContainer),
                shape = RoundedCornerShape(4.dp),
                border = BorderStroke(1.dp, TerminalRedDim),
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 14.dp, vertical = 6.dp)
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Icon(
                        Icons.Default.Error,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.error,
                        modifier = Modifier.size(18.dp)
                    )
                    Spacer(modifier = Modifier.width(8.dp))
                    Text(
                        text = errorMessage ?: "",
                        color = MaterialTheme.colorScheme.onErrorContainer,
                        modifier = Modifier.weight(1f),
                        fontSize = 12.sp,
                        fontFamily = FontFamily.Monospace
                    )
                    IconButton(onClick = { viewModel.clearMessages() }, modifier = Modifier.size(24.dp)) {
                        Icon(Icons.Default.Close, contentDescription = "Dismiss", modifier = Modifier.size(14.dp))
                    }
                }
            }
        }

        if (statusMessage != null) {
            Card(
                colors = CardDefaults.cardColors(containerColor = TerminalSurfaceVariant),
                shape = RoundedCornerShape(4.dp),
                border = BorderStroke(1.dp, TerminalGreen),
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 14.dp, vertical = 6.dp)
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Icon(
                        Icons.Default.CheckCircle,
                        contentDescription = null,
                        tint = TerminalGreen,
                        modifier = Modifier.size(18.dp)
                    )
                    Spacer(modifier = Modifier.width(8.dp))
                    Text(
                        text = statusMessage ?: "",
                        color = TerminalGreen,
                        modifier = Modifier.weight(1f),
                        fontSize = 12.sp,
                        fontFamily = FontFamily.Monospace
                    )
                    IconButton(onClick = { viewModel.clearMessages() }, modifier = Modifier.size(24.dp)) {
                        Icon(Icons.Default.Close, contentDescription = "Dismiss", modifier = Modifier.size(14.dp))
                    }
                }
            }
        }

        // SUB-PANEL CONTENT
        when (subTab) {
            0 -> {
                // FIND DEVICES (RECEIVER / CONNECT MODE)
                Column(
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(14.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    // Header Radar Status Card
                    Card(
                        shape = RoundedCornerShape(6.dp),
                        border = BorderStroke(1.dp, TerminalBorder),
                        colors = CardDefaults.cardColors(containerColor = TerminalSurface),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Column(
                            modifier = Modifier.padding(12.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.SpaceBetween,
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                                    modifier = Modifier.weight(1f)
                                ) {
                                    if (isScanning) {
                                        CircularProgressIndicator(
                                            strokeWidth = 2.dp,
                                            modifier = Modifier.size(14.dp),
                                            color = TerminalCyan
                                        )
                                    } else {
                                        Box(modifier = Modifier.size(8.dp).background(TerminalTextDim, CircleShape))
                                    }
                                    Text(
                                        text = if (isScanning) "Network Scan Active" else "Network Scan Paused",
                                        fontFamily = FontFamily.Monospace,
                                        fontWeight = FontWeight.Bold,
                                        fontSize = 13.sp,
                                        color = if (isScanning) TerminalCyan else TerminalTextDim
                                    )
                                }

                                Row(
                                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    IconButton(
                                        onClick = { showHotspotDialog = true },
                                        modifier = Modifier.size(28.dp)
                                    ) {
                                        Icon(
                                            Icons.Default.WifiTethering,
                                            contentDescription = "Hotspot Assistant",
                                            tint = TerminalCyan,
                                            modifier = Modifier.size(18.dp)
                                        )
                                    }

                                    Button(
                                        onClick = { viewModel.rescan() },
                                        shape = RoundedCornerShape(4.dp),
                                        colors = ButtonDefaults.buttonColors(
                                            containerColor = TerminalSurfaceVariant,
                                            contentColor = TerminalText
                                        ),
                                        border = BorderStroke(0.5.dp, TerminalBorder),
                                        contentPadding = PaddingValues(horizontal = 8.dp, vertical = 2.dp),
                                        modifier = Modifier.height(28.dp)
                                    ) {
                                        Icon(
                                            Icons.Default.Refresh,
                                            contentDescription = null,
                                            modifier = Modifier.size(13.dp),
                                            tint = TerminalCyan
                                        )
                                        Spacer(modifier = Modifier.width(4.dp))
                                        Text(
                                            "RESCAN",
                                            fontSize = 10.sp,
                                            fontFamily = FontFamily.Monospace,
                                            fontWeight = FontWeight.Bold
                                        )
                                    }

                                    Button(
                                        onClick = { viewModel.toggleScanning() },
                                        shape = RoundedCornerShape(4.dp),
                                        colors = ButtonDefaults.buttonColors(
                                            containerColor = if (isScanning) TerminalRedDim else TerminalGreen,
                                            contentColor = if (isScanning) Color.White else TerminalOnGreen
                                        ),
                                        contentPadding = PaddingValues(horizontal = 8.dp, vertical = 2.dp),
                                        modifier = Modifier.height(28.dp)
                                    ) {
                                        Text(
                                            if (isScanning) "STOP" else "SCAN",
                                            fontSize = 10.sp,
                                            fontFamily = FontFamily.Monospace,
                                            fontWeight = FontWeight.Bold
                                        )
                                    }
                                }
                            }

                            // Subnet / Local IP Info
                            Surface(
                                color = TerminalBlack,
                                shape = RoundedCornerShape(4.dp),
                                border = BorderStroke(0.5.dp, TerminalBorder),
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                Row(
                                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.SpaceBetween
                                ) {
                                    Text(
                                        text = "Your IP: ${deviceIp ?: "Searching network..."}",
                                        fontSize = 11.sp,
                                        fontFamily = FontFamily.Monospace,
                                        color = TerminalTextDim
                                    )
                                    Text(
                                        text = "${discoveredDevices.size} nearby device(s)",
                                        fontSize = 10.sp,
                                        fontFamily = FontFamily.Monospace,
                                        fontWeight = FontWeight.Bold,
                                        color = if (discoveredDevices.isNotEmpty()) TerminalGreen else TerminalTextDim
                                    )
                                }
                            }
                        }
                    }

                    // Discovered Devices List
                    Card(
                        shape = RoundedCornerShape(6.dp),
                        border = BorderStroke(1.dp, TerminalBorder),
                        colors = CardDefaults.cardColors(containerColor = TerminalSurface),
                        modifier = Modifier
                            .fillMaxWidth()
                            .weight(1f)
                    ) {
                        if (discoveredDevices.isEmpty()) {
                            Box(
                                modifier = Modifier
                                    .fillMaxSize()
                                    .padding(20.dp),
                                contentAlignment = Alignment.Center
                            ) {
                                Column(
                                    horizontalAlignment = Alignment.CenterHorizontally,
                                    verticalArrangement = Arrangement.spacedBy(8.dp)
                                ) {
                                    Icon(
                                        Icons.Default.WifiTethering,
                                        contentDescription = null,
                                        tint = TerminalTextDim,
                                        modifier = Modifier.size(42.dp)
                                    )
                                    Text(
                                        text = "Searching Local Network...",
                                        fontFamily = FontFamily.Monospace,
                                        fontWeight = FontWeight.Bold,
                                        fontSize = 13.sp,
                                        color = TerminalCyan
                                    )
                                    Text(
                                        text = "Ensure both devices are on the same Wi-Fi or Hotspot.\nOn the sender device, open \"Broadcast & Share\"\nand tap 'Start Sharing'.",
                                        fontFamily = FontFamily.Monospace,
                                        fontSize = 11.sp,
                                        color = TerminalTextDim,
                                        textAlign = androidx.compose.ui.text.style.TextAlign.Center
                                    )

                                    Spacer(modifier = Modifier.height(6.dp))

                                    OutlinedButton(
                                        onClick = { showHotspotDialog = true },
                                        shape = RoundedCornerShape(4.dp),
                                        colors = ButtonDefaults.outlinedButtonColors(contentColor = TerminalCyan),
                                        border = BorderStroke(1.dp, TerminalCyan)
                                    ) {
                                        Icon(
                                            Icons.Default.WifiTethering,
                                            contentDescription = null,
                                            modifier = Modifier.size(14.dp),
                                            tint = TerminalCyan
                                        )
                                        Spacer(modifier = Modifier.width(6.dp))
                                        Text(
                                            "HOTSPOT ASSISTANT / QR",
                                            fontFamily = FontFamily.Monospace,
                                            fontSize = 11.sp,
                                            fontWeight = FontWeight.Bold
                                        )
                                    }
                                }
                            }
                        } else {
                            LazyColumn(
                                modifier = Modifier.fillMaxSize(),
                                contentPadding = PaddingValues(10.dp),
                                verticalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                items(discoveredDevices, key = { it.id }) { device ->
                                    DiscoveredDeviceCard(
                                        device = device,
                                        onConnect = {
                                            viewModel.connectToDevice(
                                                device = device,
                                                clientViewModel = clientViewModel,
                                                onNavigateToClient = onNavigateToClient
                                            )
                                        }
                                    )
                                }
                            }
                        }
                    }
                }
            }

            1 -> {
                // BROADCAST & SHARE (SENDER / HOST MODE)
                Column(
                    modifier = Modifier
                        .fillMaxSize()
                        .verticalScroll(rememberScrollState())
                        .padding(14.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    if (!isBroadcasting) {
                        // Configuration Card
                        Card(
                            shape = RoundedCornerShape(6.dp),
                            border = BorderStroke(1.dp, TerminalBorder),
                            colors = CardDefaults.cardColors(containerColor = TerminalSurface),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Column(
                                modifier = Modifier.padding(16.dp),
                                verticalArrangement = Arrangement.spacedBy(12.dp)
                            ) {
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                                ) {
                                    Icon(
                                        Icons.Default.CellTower,
                                        contentDescription = null,
                                        tint = TerminalGreen,
                                        modifier = Modifier.size(20.dp)
                                    )
                                    Text(
                                        text = "01. Start Sharing & Broadcast",
                                        fontWeight = FontWeight.Bold,
                                        fontSize = 15.sp,
                                        fontFamily = FontFamily.Monospace,
                                        color = TerminalText
                                    )
                                }

                                Text(
                                    text = "Select protocol and directory to broadcast to other devices on this network:",
                                    fontSize = 12.sp,
                                    fontFamily = FontFamily.Monospace,
                                    color = TerminalTextDim
                                )

                                // Protocol Selector Chips
                                FlowRow(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                                    verticalArrangement = Arrangement.spacedBy(4.dp)
                                ) {
                                    listOf(
                                        "ftp" to "FTP (Fast)",
                                        "webdav" to "WebDAV",
                                        "smb" to "SMB",
                                        "sftp" to "SFTP"
                                    ).forEach { (protoKey, protoTitle) ->
                                        val isSelected = selectedProtocol.equals(protoKey, ignoreCase = true)
                                        FilterChip(
                                            selected = isSelected,
                                            onClick = { viewModel.setSelectedProtocol(protoKey) },
                                            label = {
                                                Text(
                                                    text = protoTitle,
                                                    fontFamily = FontFamily.Monospace,
                                                    fontSize = 11.sp,
                                                    fontWeight = if (isSelected) FontWeight.Bold else FontWeight.Normal,
                                                    color = if (isSelected) TerminalGreen else TerminalTextDim
                                                )
                                            },
                                            shape = RoundedCornerShape(4.dp)
                                        )
                                    }
                                }

                                // Shared Directory Card
                                Surface(
                                    shape = RoundedCornerShape(4.dp),
                                    color = TerminalBlack,
                                    border = BorderStroke(0.5.dp, TerminalBorder),
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .clickable {
                                            if (StoragePermissionHelper.hasStoragePermission(context)) {
                                                showDirPicker = true
                                            } else {
                                                onRequestStoragePermission()
                                            }
                                        }
                                ) {
                                    Row(
                                        modifier = Modifier.padding(10.dp),
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.SpaceBetween
                                    ) {
                                        Row(
                                            verticalAlignment = Alignment.CenterVertically,
                                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                                            modifier = Modifier.weight(1f)
                                        ) {
                                            Icon(
                                                Icons.Default.FolderShared,
                                                contentDescription = null,
                                                tint = TerminalCyan,
                                                modifier = Modifier.size(18.dp)
                                            )
                                            Column {
                                                Text(
                                                    "Shared Folder:",
                                                    fontSize = 10.sp,
                                                    fontFamily = FontFamily.Monospace,
                                                    color = TerminalTextDim
                                                )
                                                Text(
                                                    text = displayDirName,
                                                    fontWeight = FontWeight.Bold,
                                                    fontFamily = FontFamily.Monospace,
                                                    fontSize = 12.sp,
                                                    color = TerminalText,
                                                    maxLines = 1,
                                                    overflow = TextOverflow.Ellipsis
                                                )
                                            }
                                        }
                                        Text(
                                            text = "Change",
                                            fontFamily = FontFamily.Monospace,
                                            fontSize = 10.sp,
                                            fontWeight = FontWeight.Bold,
                                            color = TerminalCyan
                                        )
                                    }
                                }

                                // Quick Directory Selection Chips (Root, Downloads, Documents, DCIM)
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .horizontalScroll(rememberScrollState()),
                                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                                ) {
                                    val rootStorage = Environment.getExternalStorageDirectory().absolutePath
                                    val downloads = Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS).absolutePath
                                    val documents = Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOCUMENTS).absolutePath
                                    val dcim = Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DCIM).absolutePath

                                    listOf(
                                        "Root Storage" to rootStorage,
                                        "Downloads" to downloads,
                                        "Documents" to documents,
                                        "DCIM" to dcim
                                    ).forEach { (label, path) ->
                                        FilterChip(
                                            selected = sharedDirectory == path,
                                            onClick = {
                                                if (StoragePermissionHelper.hasStoragePermission(context)) {
                                                    viewModel.setSharedDirectory(path)
                                                } else {
                                                    onRequestStoragePermission()
                                                }
                                            },
                                            label = { Text(label, fontFamily = FontFamily.Monospace, fontSize = 10.sp) },
                                            shape = RoundedCornerShape(4.dp),
                                            colors = FilterChipDefaults.filterChipColors(
                                                selectedContainerColor = TerminalSurfaceVariant,
                                                selectedLabelColor = TerminalCyan,
                                                containerColor = TerminalBlack,
                                                labelColor = TerminalTextDim
                                            ),
                                            border = FilterChipDefaults.filterChipBorder(
                                                enabled = true,
                                                selected = sharedDirectory == path,
                                                borderColor = TerminalBorder,
                                                selectedBorderColor = TerminalCyan
                                            )
                                        )
                                    }
                                }

                                // Port Field
                                OutlinedTextField(
                                    value = serverPort,
                                    onValueChange = { viewModel.setServerPort(it) },
                                    label = {
                                        Text(
                                            "Server Port",
                                            fontSize = 11.sp,
                                            fontFamily = FontFamily.Monospace
                                        )
                                    },
                                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                                    singleLine = true,
                                    modifier = Modifier.fillMaxWidth(),
                                    shape = RoundedCornerShape(4.dp)
                                )

                                // Start Sharing Action Button & Hotspot Button Row
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                                ) {
                                    Button(
                                        onClick = {
                                            onRequestStoragePermission()
                                            viewModel.startHosting(context)
                                        },
                                        shape = RoundedCornerShape(4.dp),
                                        colors = ButtonDefaults.buttonColors(
                                            containerColor = TerminalGreen,
                                            contentColor = TerminalOnGreen
                                        ),
                                        modifier = Modifier
                                            .weight(1f)
                                            .height(44.dp)
                                    ) {
                                        Icon(
                                            Icons.Default.CellTower,
                                            contentDescription = null,
                                            modifier = Modifier.size(18.dp)
                                        )
                                        Spacer(modifier = Modifier.width(6.dp))
                                        Text(
                                            "Start Sharing",
                                            fontFamily = FontFamily.Monospace,
                                            fontWeight = FontWeight.Bold,
                                            fontSize = 12.sp
                                        )
                                    }

                                    OutlinedButton(
                                        onClick = { showHotspotDialog = true },
                                        shape = RoundedCornerShape(4.dp),
                                        colors = ButtonDefaults.outlinedButtonColors(contentColor = TerminalCyan),
                                        border = BorderStroke(1.dp, TerminalCyan),
                                        modifier = Modifier.height(44.dp)
                                    ) {
                                        Icon(
                                            Icons.Default.WifiTethering,
                                            contentDescription = null,
                                            modifier = Modifier.size(16.dp),
                                            tint = TerminalCyan
                                        )
                                        Spacer(modifier = Modifier.width(4.dp))
                                        Text(
                                            "Hotspot",
                                            fontFamily = FontFamily.Monospace,
                                            fontWeight = FontWeight.Bold,
                                            fontSize = 11.sp
                                        )
                                    }
                                }
                            }
                        }
                    } else {
                        // ACTIVE BROADCAST LIVE CARD
                        Card(
                            shape = RoundedCornerShape(6.dp),
                            border = BorderStroke(1.dp, TerminalGreen),
                            colors = CardDefaults.cardColors(containerColor = TerminalSurface),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Column(
                                modifier = Modifier.padding(16.dp),
                                verticalArrangement = Arrangement.spacedBy(12.dp)
                            ) {
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                    modifier = Modifier.fillMaxWidth()
                                ) {
                                    Row(
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                                    ) {
                                        Box(modifier = Modifier.size(10.dp).background(TerminalGreen, CircleShape))
                                        Text(
                                            text = "Broadcasting Live",
                                            fontWeight = FontWeight.Bold,
                                            fontSize = 15.sp,
                                            fontFamily = FontFamily.Monospace,
                                            color = TerminalGreen
                                        )
                                    }

                                    Surface(
                                        color = TerminalGreenContainer,
                                        shape = RoundedCornerShape(4.dp),
                                        border = BorderStroke(0.5.dp, TerminalGreen)
                                    ) {
                                        Text(
                                            text = selectedProtocol.uppercase(),
                                            fontFamily = FontFamily.Monospace,
                                            fontWeight = FontWeight.ExtraBold,
                                            fontSize = 10.sp,
                                            color = TerminalGreen,
                                            modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp)
                                        )
                                    }
                                }

                                // Access URL Pill with QR & Hotspot Actions
                                Surface(
                                    color = TerminalBlack,
                                    shape = RoundedCornerShape(4.dp),
                                    border = BorderStroke(1.dp, TerminalGreenDim),
                                    modifier = Modifier.fillMaxWidth()
                                ) {
                                    Row(
                                        modifier = Modifier.padding(12.dp),
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.SpaceBetween
                                    ) {
                                        Column(
                                            modifier = Modifier.weight(1f),
                                            verticalArrangement = Arrangement.spacedBy(4.dp)
                                        ) {
                                            Text(
                                                "Network Share Address:",
                                                fontSize = 10.sp,
                                                fontFamily = FontFamily.Monospace,
                                                color = TerminalTextDim
                                            )
                                            Text(
                                                text = activeHostedUrl ?: "Preparing...",
                                                fontWeight = FontWeight.Bold,
                                                fontFamily = FontFamily.Monospace,
                                                fontSize = 14.sp,
                                                color = TerminalCyan
                                            )
                                        }

                                        Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                                            IconButton(
                                                onClick = { showShareQrDialog = true },
                                                modifier = Modifier.size(36.dp)
                                            ) {
                                                Icon(
                                                    Icons.Default.QrCode2,
                                                    contentDescription = "Show QR Code",
                                                    tint = TerminalGreen,
                                                    modifier = Modifier.size(22.dp)
                                                )
                                            }
                                            IconButton(
                                                onClick = { showHotspotDialog = true },
                                                modifier = Modifier.size(36.dp)
                                            ) {
                                                Icon(
                                                    Icons.Default.WifiTethering,
                                                    contentDescription = "Hotspot Assistant",
                                                    tint = TerminalCyan,
                                                    modifier = Modifier.size(20.dp)
                                                )
                                            }
                                        }
                                    }
                                }

                                // Instructions Card
                                Surface(
                                    color = TerminalSurfaceVariant,
                                    shape = RoundedCornerShape(4.dp),
                                    border = BorderStroke(0.5.dp, TerminalBorder),
                                    modifier = Modifier.fillMaxWidth()
                                ) {
                                    Column(
                                        modifier = Modifier.padding(10.dp),
                                        verticalArrangement = Arrangement.spacedBy(4.dp)
                                    ) {
                                        Text(
                                            text = "How to connect from other device:",
                                            fontWeight = FontWeight.Bold,
                                            fontFamily = FontFamily.Monospace,
                                            fontSize = 11.sp,
                                            color = TerminalText
                                        )
                                        Text(
                                            text = "1. Open GoShare on the second device.\n2. Tap the Share tab -> Find Devices.\n3. Tap 'Connect' to instantly access and transfer files!",
                                            fontFamily = FontFamily.Monospace,
                                            fontSize = 11.sp,
                                            color = TerminalTextDim
                                        )
                                    }
                                }

                                // Stop Sharing Button
                                Button(
                                    onClick = { viewModel.stopHosting(context) },
                                    colors = ButtonDefaults.buttonColors(
                                        containerColor = TerminalRedDim,
                                        contentColor = Color.White
                                    ),
                                    shape = RoundedCornerShape(4.dp),
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .height(40.dp)
                                ) {
                                    Icon(Icons.Default.Stop, contentDescription = null, modifier = Modifier.size(18.dp))
                                    Spacer(modifier = Modifier.width(6.dp))
                                    Text(
                                        "Stop Sharing",
                                        fontFamily = FontFamily.Monospace,
                                        fontWeight = FontWeight.Bold,
                                        fontSize = 12.sp
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    if (showShareQrDialog && activeHostedUrl != null) {
        QrCodeDialog(
            title = "Share Server QR Code",
            subtitle = "Scan with another GoShare app or camera to connect",
            qrContent = activeHostedUrl!!,
            onDismiss = { showShareQrDialog = false }
        )
    }

    if (showDirPicker) {
        DirectoryPickerDialog(
            initialPath = sharedDirectory,
            title = "Share Root Directory",
            onSelect = { selectedPath ->
                viewModel.setSharedDirectory(selectedPath)
                Toast.makeText(context, "Shared directory: $selectedPath", Toast.LENGTH_SHORT).show()
            },
            onOpenSystemPicker = { folderPickerLauncher.launch(null) },
            onDismiss = { showDirPicker = false }
        )
    }

    if (showHotspotDialog) {
        HotspotAssistantDialog(
            currentIp = deviceIp,
            hostedUrl = activeHostedUrl,
            onDismiss = { showHotspotDialog = false }
        )
    }
}

@Composable
private fun DiscoveredDeviceCard(
    device: DiscoveredDevice,
    onConnect: () -> Unit
) {
    Surface(
        shape = RoundedCornerShape(4.dp),
        color = TerminalSurfaceVariant,
        border = BorderStroke(1.dp, TerminalBorder),
        modifier = Modifier.fillMaxWidth()
    ) {
        Row(
            modifier = Modifier.padding(12.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp),
                modifier = Modifier.weight(1f)
            ) {
                Surface(
                    shape = RoundedCornerShape(4.dp),
                    color = TerminalBlack,
                    border = BorderStroke(0.5.dp, TerminalBorder),
                    modifier = Modifier.size(38.dp)
                ) {
                    Box(contentAlignment = Alignment.Center) {
                        Icon(
                            imageVector = Icons.Default.Devices,
                            contentDescription = null,
                            tint = TerminalGreen,
                            modifier = Modifier.size(20.dp)
                        )
                    }
                }

                Column(modifier = Modifier.weight(1f)) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(5.dp)
                    ) {
                        Surface(
                            color = TerminalBlack,
                            shape = RoundedCornerShape(2.dp),
                            border = BorderStroke(0.5.dp, TerminalBorder)
                        ) {
                            Text(
                                text = device.protocol.uppercase(),
                                fontSize = 9.sp,
                                fontWeight = FontWeight.ExtraBold,
                                fontFamily = FontFamily.Monospace,
                                color = TerminalCyan,
                                modifier = Modifier.padding(horizontal = 4.dp, vertical = 1.dp)
                            )
                        }
                        Text(
                            text = device.deviceName,
                            fontWeight = FontWeight.Bold,
                            fontFamily = FontFamily.Monospace,
                            fontSize = 13.sp,
                            color = TerminalText,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f, fill = false)
                        )
                        Surface(
                            color = if (device.isGoShare) TerminalGreenContainer else TerminalSurfaceVariant,
                            shape = RoundedCornerShape(2.dp)
                        ) {
                            Text(
                                text = device.source,
                                fontSize = 8.sp,
                                fontWeight = FontWeight.Bold,
                                fontFamily = FontFamily.Monospace,
                                color = if (device.isGoShare) TerminalGreen else TerminalAmber,
                                modifier = Modifier.padding(horizontal = 4.dp, vertical = 1.dp)
                            )
                        }
                    }

                    val extra = if (device.shareOrPath.isNotEmpty()) " • ${device.shareOrPath}" else ""
                    Text(
                        text = "${device.host}:${device.port}$extra",
                        fontFamily = FontFamily.Monospace,
                        fontSize = 11.sp,
                        color = TerminalTextDim,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }

            Button(
                onClick = onConnect,
                shape = RoundedCornerShape(4.dp),
                colors = ButtonDefaults.buttonColors(containerColor = TerminalGreen, contentColor = TerminalOnGreen),
                contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
                modifier = Modifier.height(32.dp)
            ) {
                Icon(Icons.Default.CloudSync, contentDescription = null, modifier = Modifier.size(14.dp))
                Spacer(modifier = Modifier.width(4.dp))
                Text("CONNECT", fontSize = 11.sp, fontFamily = FontFamily.Monospace, fontWeight = FontWeight.Bold)
            }
        }
    }
}
