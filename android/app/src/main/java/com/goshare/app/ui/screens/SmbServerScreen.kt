package com.goshare.app.ui.screens

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.net.Uri
import android.os.Environment
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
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
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.goshare.app.ui.theme.*
import com.goshare.app.ui.viewmodels.SmbServerViewModel
import com.goshare.app.utils.StoragePermissionHelper
import com.goshare.app.ui.components.DirectoryPickerDialog
import com.goshare.app.ui.components.QrCodeDialog
import com.goshare.app.utils.QrCodeGenerator

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun SmbServerScreen(
    viewModel: SmbServerViewModel,
    onRequestStoragePermission: () -> Unit,
    onNavigateToSettings: (() -> Unit)? = null,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val serverState by viewModel.serverState.collectAsState()
    val settings by viewModel.settings.collectAsState()
    val errorMessage by viewModel.errorMessage.collectAsState()
    val deviceIp by viewModel.deviceIp.collectAsState()
    var showQrDialog by remember { mutableStateOf(false) }
    var showDirPicker by remember { mutableStateOf(false) }

    LaunchedEffect(Unit) {
        viewModel.initDefaults(context)
    }

    val effectiveIp: String =
        if (serverState.isRunning && !serverState.ipAddress.isNullOrEmpty() && !serverState.ipAddress!!.startsWith("127.")) {
            serverState.ipAddress!!
        } else {
            deviceIp ?: "127.0.0.1"
        }
    val effectivePort = if (serverState.isRunning) serverState.port else settings.port
    val shareName = settings.shareName.ifEmpty { "share" }

    val uncPath = "\\\\$effectiveIp\\$shareName"
    val macSmbUrl = "smb://$effectiveIp:$effectivePort/$shareName"
    val qrSmbUrl = remember(effectiveIp, effectivePort, shareName, settings.username, settings.password) {
        QrCodeGenerator.buildServerUri(
            protocol = "smb",
            host = effectiveIp,
            port = effectivePort,
            shareOrPath = shareName,
            username = settings.username,
            password = settings.password,
            includeCredentials = true
        )
    }

    val isBatteryOptimized by viewModel.isBatteryOptimized.collectAsState()
    var passwordVisible by remember { mutableStateOf(false) }

    val folderPickerLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocumentTree()
    ) { uri: Uri? ->
        if (uri != null) {
            val realPath = StoragePermissionHelper.getRealPathFromTreeUri(uri)
            if (!realPath.isNullOrEmpty()) {
                viewModel.setShareDir(realPath)
                Toast.makeText(context, "Share root set to: $realPath", Toast.LENGTH_SHORT).show()
            } else {
                Toast.makeText(context, "Could not resolve storage path from URI", Toast.LENGTH_SHORT).show()
            }
        }
    }

    Column(
        modifier = modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(14.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        // Status Card
        Card(
            shape = RoundedCornerShape(8.dp),
            colors = CardDefaults.cardColors(containerColor = TerminalSurface),
            border = BorderStroke(
                1.dp,
                if (serverState.isRunning) TerminalGreen.copy(alpha = 0.5f) else TerminalBorder
            ),
            modifier = Modifier.fillMaxWidth()
        ) {
            Column(modifier = Modifier.padding(14.dp)) {
                // Header
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Surface(
                            shape = RoundedCornerShape(4.dp),
                            color = if (serverState.isRunning) TerminalGreenContainer else TerminalSurfaceVariant,
                            border = BorderStroke(1.dp, if (serverState.isRunning) TerminalGreen else TerminalTextDim)
                        ) {
                            Text(
                                text = if (serverState.isRunning) " RUNNING " else " STOPPED ",
                                fontFamily = FontFamily.Monospace,
                                fontWeight = FontWeight.Bold,
                                fontSize = 11.sp,
                                color = if (serverState.isRunning) TerminalGreen else TerminalTextDim,
                                modifier = Modifier.padding(horizontal = 6.dp, vertical = 3.dp)
                            )
                        }

                        Column {
                            Text(
                                text = "SMB / SAMBA SERVER",
                                fontFamily = FontFamily.Monospace,
                                fontWeight = FontWeight.Bold,
                                fontSize = 14.sp,
                                color = TerminalText
                            )
                            val userLabel = if (settings.username.isNotBlank()) " • User: ${settings.username}" else " • Guest"
                            Text(
                                text = "Port: $effectivePort • Share: \\\\$shareName$userLabel",
                                fontFamily = FontFamily.Monospace,
                                fontSize = 11.sp,
                                color = TerminalTextDim
                            )
                        }
                    }
                }

                Spacer(modifier = Modifier.height(10.dp))

                // Connect Addresses Box
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .background(TerminalBlack, RoundedCornerShape(6.dp))
                        .border(0.5.dp, TerminalBorder, RoundedCornerShape(6.dp))
                        .padding(10.dp)
                ) {
                    Text(
                        text = "Windows Explorer Network Path:",
                        fontFamily = FontFamily.Monospace,
                        fontSize = 11.sp,
                        color = TerminalTextDim
                    )
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween,
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text(
                            text = uncPath,
                            fontFamily = FontFamily.Monospace,
                            fontWeight = FontWeight.Bold,
                            fontSize = 13.sp,
                            color = if (serverState.isRunning) TerminalGreen else TerminalBluePrompt
                        )
                        IconButton(onClick = {
                            val cb = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                            cb.setPrimaryClip(ClipData.newPlainText("SMB Windows UNC Path", uncPath))
                            Toast.makeText(context, "Copied Windows UNC Path", Toast.LENGTH_SHORT).show()
                        }, modifier = Modifier.size(28.dp)) {
                            Icon(
                                Icons.Default.ContentCopy,
                                contentDescription = "Copy Path",
                                tint = TerminalCyan,
                                modifier = Modifier.size(15.dp)
                            )
                        }
                    }

                    Spacer(modifier = Modifier.height(4.dp))
                    Text(
                        text = "macOS / Linux / iOS URL:",
                        fontFamily = FontFamily.Monospace,
                        fontSize = 11.sp,
                        color = TerminalTextDim
                    )
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween,
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text(
                            text = macSmbUrl,
                            fontFamily = FontFamily.Monospace,
                            fontWeight = FontWeight.Bold,
                            fontSize = 12.sp,
                            color = TerminalCyan
                        )
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            IconButton(onClick = { showQrDialog = true }, modifier = Modifier.size(28.dp)) {
                                Icon(
                                    Icons.Default.QrCode2,
                                    contentDescription = "Show QR Code",
                                    tint = TerminalGreen,
                                    modifier = Modifier.size(16.dp)
                                )
                            }
                            IconButton(onClick = {
                                val cb = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                                cb.setPrimaryClip(ClipData.newPlainText("SMB URI", macSmbUrl))
                                Toast.makeText(context, "Copied SMB URL", Toast.LENGTH_SHORT).show()
                            }, modifier = Modifier.size(28.dp)) {
                                Icon(
                                    Icons.Default.ContentCopy,
                                    contentDescription = "Copy URL",
                                    tint = TerminalCyan,
                                    modifier = Modifier.size(15.dp)
                                )
                            }
                        }
                    }
                }
            }
        }

        // Background Warning Banner if battery optimization is active
        if (!isBatteryOptimized) {
            Card(
                shape = RoundedCornerShape(8.dp),
                colors = CardDefaults.cardColors(containerColor = TerminalSurface),
                border = BorderStroke(1.dp, TerminalAmber),
                modifier = Modifier.fillMaxWidth()
            ) {
                Row(
                    modifier = Modifier.padding(12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Row(
                        modifier = Modifier.weight(1f),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Icon(
                            Icons.Default.Warning,
                            contentDescription = null,
                            tint = TerminalAmber,
                            modifier = Modifier.size(18.dp)
                        )
                        Text(
                            text = "Battery saver may sleep server sockets.",
                            fontFamily = FontFamily.Monospace,
                            fontSize = 11.sp,
                            color = TerminalAmber
                        )
                    }
                    TextButton(onClick = { onNavigateToSettings?.invoke() }) {
                        Text(
                            "Fix in Settings",
                            fontFamily = FontFamily.Monospace,
                            fontWeight = FontWeight.Bold,
                            fontSize = 11.sp,
                            color = TerminalCyan
                        )
                    }
                }
            }
        }

        // Error message if any
        if (errorMessage != null) {
            Card(
                shape = RoundedCornerShape(8.dp),
                colors = CardDefaults.cardColors(containerColor = TerminalSurface),
                border = BorderStroke(1.dp, TerminalRed),
                modifier = Modifier.fillMaxWidth()
            ) {
                Row(
                    modifier = Modifier.padding(12.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Icon(
                        Icons.Default.Error,
                        contentDescription = null,
                        tint = TerminalRed,
                        modifier = Modifier.size(18.dp)
                    )
                    Spacer(modifier = Modifier.width(8.dp))
                    Text(
                        text = errorMessage ?: "",
                        fontFamily = FontFamily.Monospace,
                        color = TerminalRed,
                        modifier = Modifier.weight(1f),
                        fontSize = 12.sp
                    )
                    IconButton(onClick = { viewModel.clearError() }, modifier = Modifier.size(24.dp)) {
                        Icon(
                            Icons.Default.Close,
                            contentDescription = "Dismiss",
                            tint = TerminalRed,
                            modifier = Modifier.size(14.dp)
                        )
                    }
                }
            }
        }

        // Configuration Form
        Card(
            shape = RoundedCornerShape(8.dp),
            colors = CardDefaults.cardColors(containerColor = TerminalSurface),
            border = BorderStroke(1.dp, TerminalBorder),
            modifier = Modifier.fillMaxWidth()
        ) {
            Column(
                modifier = Modifier.padding(14.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                Text(
                    text = "01. SMB Share Configuration",
                    fontFamily = FontFamily.Monospace,
                    fontWeight = FontWeight.Bold,
                    fontSize = 13.sp,
                    color = TerminalCyan
                )

                // Share Directory
                OutlinedTextField(
                    value = settings.shareDir,
                    onValueChange = { viewModel.setShareDir(it) },
                    label = { Text("Shared Directory Path", fontFamily = FontFamily.Monospace, fontSize = 12.sp) },
                    textStyle = LocalTextStyle.current.copy(fontFamily = FontFamily.Monospace, fontSize = 13.sp),
                    enabled = !serverState.isRunning,
                    trailingIcon = {
                        IconButton(onClick = {
                            if (StoragePermissionHelper.hasStoragePermission(context)) {
                                showDirPicker = true
                            } else {
                                onRequestStoragePermission()
                            }
                        }) {
                            Icon(Icons.Default.FolderOpen, contentDescription = "Choose Folder", tint = TerminalGreen)
                        }
                    },
                    modifier = Modifier.fillMaxWidth(),
                    singleLine = true
                )

                // Quick Directory Preset Chips
                if (!serverState.isRunning) {
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalArrangement = Arrangement.spacedBy(4.dp),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        val internalStorage = Environment.getExternalStorageDirectory().absolutePath
                        val downloads =
                            Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS).absolutePath
                        val documents =
                            Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOCUMENTS).absolutePath
                        val dcim =
                            Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DCIM).absolutePath

                        listOf(
                            "Internal" to internalStorage,
                            "Downloads" to downloads,
                            "Documents" to documents,
                            "DCIM" to dcim,
                            "Root (/)" to "/"
                        ).forEach { (label, path) ->
                            FilterChip(
                                selected = settings.shareDir == path,
                                onClick = { viewModel.setShareDir(path) },
                                label = { Text(label, fontFamily = FontFamily.Monospace, fontSize = 10.sp) },
                                shape = RoundedCornerShape(4.dp)
                            )
                        }
                    }
                }

                // Share Name & Port Row
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    OutlinedTextField(
                        value = settings.shareName,
                        onValueChange = { viewModel.setShareName(it) },
                        label = { Text("Share Name", fontFamily = FontFamily.Monospace, fontSize = 11.sp) },
                        textStyle = LocalTextStyle.current.copy(fontFamily = FontFamily.Monospace, fontSize = 12.sp),
                        enabled = !serverState.isRunning,
                        modifier = Modifier.weight(1f),
                        singleLine = true
                    )
                    OutlinedTextField(
                        value = settings.port.toString(),
                        onValueChange = { viewModel.setPort(it) },
                        label = { Text("Port (default: 4450)", fontFamily = FontFamily.Monospace, fontSize = 11.sp) },
                        textStyle = LocalTextStyle.current.copy(fontFamily = FontFamily.Monospace, fontSize = 12.sp),
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                        enabled = !serverState.isRunning,
                        modifier = Modifier.weight(1f),
                        singleLine = true
                    )
                }

                // Username & Password Row
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    OutlinedTextField(
                        value = settings.username,
                        onValueChange = { viewModel.setUsername(it) },
                        label = { Text("Username", fontFamily = FontFamily.Monospace, fontSize = 11.sp) },
                        textStyle = LocalTextStyle.current.copy(fontFamily = FontFamily.Monospace, fontSize = 12.sp),
                        enabled = !serverState.isRunning,
                        modifier = Modifier.weight(1f),
                        singleLine = true
                    )
                    OutlinedTextField(
                        value = settings.password,
                        onValueChange = { viewModel.setPassword(it) },
                        label = { Text("Password", fontFamily = FontFamily.Monospace, fontSize = 11.sp) },
                        textStyle = LocalTextStyle.current.copy(fontFamily = FontFamily.Monospace, fontSize = 12.sp),
                        visualTransformation = if (passwordVisible) VisualTransformation.None else PasswordVisualTransformation(),
                        trailingIcon = {
                            IconButton(onClick = { passwordVisible = !passwordVisible }) {
                                Icon(
                                    imageVector = if (passwordVisible) Icons.Default.Visibility else Icons.Default.VisibilityOff,
                                    contentDescription = if (passwordVisible) "Hide password" else "Show password",
                                    modifier = Modifier.size(18.dp)
                                )
                            }
                        },
                        enabled = !serverState.isRunning,
                        modifier = Modifier.weight(1f),
                        singleLine = true
                    )
                }
            }
        }

        // Network Discovery Card
        Card(
            shape = RoundedCornerShape(8.dp),
            colors = CardDefaults.cardColors(containerColor = TerminalSurface),
            border = BorderStroke(1.dp, TerminalBorder),
            modifier = Modifier.fillMaxWidth()
        ) {
            Column(
                modifier = Modifier.padding(14.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                Text(
                    text = "02. Network Discovery & NetBIOS",
                    fontFamily = FontFamily.Monospace,
                    fontWeight = FontWeight.Bold,
                    fontSize = 13.sp,
                    color = TerminalCyan
                )

                // Enable Discovery Toggle
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column(modifier = Modifier.weight(1f).padding(end = 8.dp)) {
                        Text(
                            text = "Enable Network Discovery",
                            fontFamily = FontFamily.Monospace,
                            fontSize = 13.sp,
                            fontWeight = FontWeight.Medium
                        )
                        Text(
                            text = "Broadcasts server via mDNS and WS-Discovery for Windows Network neighborhood",
                            fontFamily = FontFamily.Monospace,
                            fontSize = 10.sp,
                            color = TerminalTextDim
                        )
                    }
                    Switch(colors = terminalSwitchColors(), 
                        checked = settings.discoveryEnabled,
                        onCheckedChange = { viewModel.setDiscoveryEnabled(it) },
                        enabled = !serverState.isRunning
                    )
                }

                if (settings.discoveryEnabled) {
                    HorizontalDivider(thickness = 0.5.dp, color = TerminalBorder)

                    // Server Hostname
                    OutlinedTextField(
                        value = settings.serverName,
                        onValueChange = { viewModel.setServerName(it) },
                        label = {
                            Text(
                                "NetBIOS / Discovery Name",
                                fontFamily = FontFamily.Monospace,
                                fontSize = 12.sp
                            )
                        },
                        textStyle = LocalTextStyle.current.copy(fontFamily = FontFamily.Monospace, fontSize = 13.sp),
                        enabled = !serverState.isRunning,
                        modifier = Modifier.fillMaxWidth(),
                        singleLine = true
                    )

                    // Workgroup
                    OutlinedTextField(
                        value = settings.workgroup,
                        onValueChange = { viewModel.setWorkgroup(it) },
                        label = { Text("Workgroup Name", fontFamily = FontFamily.Monospace, fontSize = 12.sp) },
                        textStyle = LocalTextStyle.current.copy(fontFamily = FontFamily.Monospace, fontSize = 13.sp),
                        enabled = !serverState.isRunning,
                        modifier = Modifier.fillMaxWidth(),
                        singleLine = true
                    )
                }
            }
        }

        // Action Button
        Button(
            onClick = { viewModel.toggleServer(context) },
            colors = ButtonDefaults.buttonColors(
                containerColor = if (serverState.isRunning) TerminalRed else TerminalGreen,
                contentColor = if (serverState.isRunning) Color.White else TerminalOnGreen
            ),
            shape = RoundedCornerShape(8.dp),
            modifier = Modifier
                .fillMaxWidth()
                .height(48.dp)
        ) {
            Icon(
                imageVector = if (serverState.isRunning) Icons.Default.Stop else Icons.Default.PlayArrow,
                contentDescription = null,
                modifier = Modifier.size(18.dp)
            )
            Spacer(modifier = Modifier.width(8.dp))
            Text(
                text = if (serverState.isRunning) "Stop SMB Server" else "Start SMB Server",
                fontFamily = FontFamily.Monospace,
                fontWeight = FontWeight.Bold,
                fontSize = 14.sp
            )
        }

        // SMB Activity Logs Card
        LogViewerCard(
            title = "SMB Server Logs",
            logs = serverState.logs,
            isLive = serverState.isRunning,
            liveEmptyText = "Server active, awaiting connections...",
            idleEmptyText = "Server stopped. Tap Start to listen.",
            conciseSubtitle = "Filtering discovery probes, SMB2 negotiation & VFS I/O",
            onClearLogs = { viewModel.clearLogs() },
            conciseFilter = { line ->
                val noisy = listOf("ECHO", "FLUSH", "LEASE_BREAK", "KEEP_ALIVE", "[VFS OPEN", "[VFS LIST")
                for (n in noisy) {
                    if (line.contains(n, ignoreCase = true)) return@LogViewerCard null
                }
                line
            },
            colorMapper = { line -> getStandardLogColor(line) }
        )
    }

    if (showDirPicker) {
        DirectoryPickerDialog(
            initialPath = settings.shareDir,
            title = "SMB Root Directory",
            onSelect = { selectedPath ->
                viewModel.setShareDir(selectedPath)
                Toast.makeText(context, "Root set to: $selectedPath", Toast.LENGTH_SHORT).show()
            },
            onOpenSystemPicker = { folderPickerLauncher.launch(null) },
            onDismiss = { showDirPicker = false }
        )
    }

    if (showQrDialog) {
        QrCodeDialog(
            title = "SMB Network Share QR Code",
            qrContent = qrSmbUrl,
            rawContentWithoutCreds = macSmbUrl,
            subtitle = "Scan with GoShare Client camera on another device to connect immediately.",
            onDismiss = { showQrDialog = false }
        )
    }
}
