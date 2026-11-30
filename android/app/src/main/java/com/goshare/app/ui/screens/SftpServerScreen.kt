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
import com.goshare.app.ui.viewmodels.SftpServerViewModel
import com.goshare.app.utils.StoragePermissionHelper
import com.goshare.app.ui.components.DirectoryPickerDialog
import com.goshare.app.ui.components.QrCodeDialog
import com.goshare.app.utils.QrCodeGenerator

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun SftpServerScreen(
    viewModel: SftpServerViewModel,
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

    val sftpUrl = "sftp://${settings.username.ifEmpty { "admin" }}@$effectiveIp:$effectivePort/"
    val sftpSshCmd = "sftp -P $effectivePort ${settings.username.ifEmpty { "admin" }}@$effectiveIp"
    val qrSftpUrl = remember(effectiveIp, effectivePort, settings.username, settings.password) {
        QrCodeGenerator.buildServerUri(
            protocol = "sftp",
            host = effectiveIp,
            port = effectivePort,
            shareOrPath = "",
            username = settings.username.ifEmpty { "admin" },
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
                viewModel.setRootDir(realPath)
                Toast.makeText(context, "Root set to: $realPath", Toast.LENGTH_SHORT).show()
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
                                text = "SFTP / SSH DAEMON",
                                fontFamily = FontFamily.Monospace,
                                fontWeight = FontWeight.Bold,
                                fontSize = 14.sp,
                                color = TerminalText
                            )
                            val roBadge = if (serverState.isRunning && serverState.readOnly) " • Read-Only" else ""
                            val clients =
                                if (serverState.isRunning) " • ${serverState.activeClientsCount} active" else ""
                            Text(
                                text = "Port: $effectivePort$roBadge$clients",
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
                        text = "SFTP Connect URL:",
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
                            text = sftpUrl,
                            fontFamily = FontFamily.Monospace,
                            fontWeight = FontWeight.Bold,
                            fontSize = 13.sp,
                            color = if (serverState.isRunning) TerminalGreen else TerminalBluePrompt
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
                                cb.setPrimaryClip(ClipData.newPlainText("SFTP URL", sftpUrl))
                                Toast.makeText(context, "Copied SFTP URL", Toast.LENGTH_SHORT).show()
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

                    Spacer(modifier = Modifier.height(4.dp))
                    Text(
                        text = "SSH CLI connect command:",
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
                            text = sftpSshCmd,
                            fontFamily = FontFamily.Monospace,
                            fontWeight = FontWeight.Bold,
                            fontSize = 11.sp,
                            color = TerminalCyan
                        )
                        IconButton(onClick = {
                            val cb = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                            cb.setPrimaryClip(ClipData.newPlainText("SFTP Command", sftpSshCmd))
                            Toast.makeText(context, "Copied SSH command", Toast.LENGTH_SHORT).show()
                        }, modifier = Modifier.size(28.dp)) {
                            Icon(
                                Icons.Default.ContentCopy,
                                contentDescription = "Copy Command",
                                tint = TerminalCyan,
                                modifier = Modifier.size(15.dp)
                            )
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
                        fontSize = 12.sp,
                        modifier = Modifier.weight(1f)
                    )
                    IconButton(onClick = { viewModel.clearError() }, modifier = Modifier.size(24.dp)) {
                        Icon(
                            Icons.Default.Close,
                            contentDescription = "Clear",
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
                    text = "01. SFTP Server Configuration",
                    fontFamily = FontFamily.Monospace,
                    fontWeight = FontWeight.Bold,
                    fontSize = 13.sp,
                    color = TerminalCyan
                )

                // Root Directory
                OutlinedTextField(
                    value = settings.rootDir,
                    onValueChange = { viewModel.setRootDir(it) },
                    label = { Text("Shared Root Directory", fontFamily = FontFamily.Monospace, fontSize = 12.sp) },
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
                                selected = settings.rootDir == path,
                                onClick = { viewModel.setRootDir(path) },
                                label = { Text(label, fontFamily = FontFamily.Monospace, fontSize = 10.sp) },
                                shape = RoundedCornerShape(4.dp)
                            )
                        }
                    }
                }

                // Port Row
                OutlinedTextField(
                    value = settings.port.toString(),
                    onValueChange = { viewModel.setPort(it) },
                    label = { Text("Port (default: 2222)", fontFamily = FontFamily.Monospace, fontSize = 12.sp) },
                    textStyle = LocalTextStyle.current.copy(fontFamily = FontFamily.Monospace, fontSize = 13.sp),
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                    enabled = !serverState.isRunning,
                    modifier = Modifier.fillMaxWidth(),
                    singleLine = true
                )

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

                // Read-Only Toggle
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column(modifier = Modifier.weight(1f).padding(end = 8.dp)) {
                        Text(
                            text = "Read-Only Mode",
                            fontFamily = FontFamily.Monospace,
                            fontSize = 13.sp,
                            fontWeight = FontWeight.Medium
                        )
                        Text(
                            text = "Prevent clients from uploading, modifying, or deleting files",
                            fontFamily = FontFamily.Monospace,
                            fontSize = 10.sp,
                            color = TerminalTextDim
                        )
                    }
                    Switch(colors = terminalSwitchColors(), 
                        checked = settings.readOnly,
                        onCheckedChange = { viewModel.setReadOnly(it) },
                        enabled = !serverState.isRunning
                    )
                }
            }
        }

        // Start / Stop Main Action Button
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
                text = if (serverState.isRunning) "Stop SFTP Server" else "Start SFTP Server",
                fontFamily = FontFamily.Monospace,
                fontSize = 14.sp,
                fontWeight = FontWeight.Bold
            )
        }

        // SFTP Activity Logs Card
        LogViewerCard(
            title = "SFTP Server Logs",
            logs = serverState.logs,
            isLive = serverState.isRunning,
            liveEmptyText = "Server active, awaiting connections...",
            idleEmptyText = "Server stopped. Tap Start to listen.",
            conciseSubtitle = "Filtering SSH handshakes, 0B probes & SFTP directory scans",
            onClearLogs = { viewModel.clearLogs() },
            conciseFilter = { line ->
                val noisy = listOf("[DEBUG]", "kex", "rekey", "NOOP", "0 bytes transferred")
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
            initialPath = settings.rootDir,
            title = "SFTP Root Directory",
            onSelect = { selectedPath ->
                viewModel.setRootDir(selectedPath)
                Toast.makeText(context, "Root set to: $selectedPath", Toast.LENGTH_SHORT).show()
            },
            onOpenSystemPicker = { folderPickerLauncher.launch(null) },
            onDismiss = { showDirPicker = false }
        )
    }

    if (showQrDialog) {
        QrCodeDialog(
            title = "SFTP Server QR Code",
            qrContent = qrSftpUrl,
            rawContentWithoutCreds = sftpUrl,
            subtitle = "Scan with GoShare Client camera on another device to connect immediately.",
            onDismiss = { showQrDialog = false }
        )
    }
}
