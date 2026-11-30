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
import androidx.compose.foundation.clickable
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
import com.goshare.app.utils.LogBufferHelper
import com.goshare.app.ui.viewmodels.FtpServerViewModel
import com.goshare.app.utils.StoragePermissionHelper
import com.goshare.app.ui.components.DirectoryPickerDialog
import com.goshare.app.ui.components.QrCodeDialog
import com.goshare.app.utils.QrCodeGenerator

/**
 * Modern High-Performance FTP Server Console with Open WebUI aesthetic.
 */
@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun ServerScreen(
    viewModel: FtpServerViewModel,
    onRequestStoragePermission: () -> Unit,
    onNavigateToSettings: (() -> Unit)? = null,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val serverState by viewModel.serverState.collectAsState()
    val settings by viewModel.settings.collectAsState()
    val errorMessage by viewModel.errorMessage.collectAsState()
    val deviceIp by viewModel.deviceIp.collectAsState()

    var passwordVisible by remember { mutableStateOf(false) }
    var showAdvancedSettings by remember { mutableStateOf(false) }
    var showClientsDialog by remember { mutableStateOf(false) }
    var showQrDialog by remember { mutableStateOf(false) }
    var showDirPicker by remember { mutableStateOf(false) }

    var ftpPortText by remember(settings.port) { mutableStateOf(settings.port.toString()) }
    var pasvStartText by remember(settings.passivePortStart) { mutableStateOf(settings.passivePortStart.toString()) }
    var pasvEndText by remember(settings.passivePortEnd) { mutableStateOf(settings.passivePortEnd.toString()) }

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

    val effectiveIp: String =
        if (serverState.isRunning && !serverState.ipAddress.isNullOrEmpty() && !serverState.ipAddress!!.startsWith("127.")) {
            serverState.ipAddress!!
        } else {
            deviceIp ?: "127.0.0.1"
        }
    val effectivePort = if (serverState.isRunning) serverState.port else settings.port

    val proto = if (settings.enableFtps) "ftps" else "ftp"
    val ftpUri = "$proto://$effectiveIp:$effectivePort"
    val qrFtpUrl = remember(proto, effectiveIp, effectivePort, settings.anonymousAllowed, settings.username, settings.password) {
        val u = if (settings.anonymousAllowed) "" else settings.username
        val p = if (settings.anonymousAllowed) "" else settings.password
        QrCodeGenerator.buildServerUri(
            protocol = proto,
            host = effectiveIp,
            port = effectivePort,
            shareOrPath = "",
            username = u,
            password = p,
            includeCredentials = true
        )
    }
    val curlCmd =
        "curl -u ${settings.username.ifEmpty { "anonymous" }}:**** $proto://$effectiveIp:$effectivePort/"

    val isBatteryOptimized by viewModel.isBatteryOptimized.collectAsState()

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
                // Status Header Row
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
                                text = "FTP SERVER DAEMON",
                                fontFamily = FontFamily.Monospace,
                                fontWeight = FontWeight.Bold,
                                fontSize = 14.sp,
                                color = TerminalText
                            )
                            val ftpsLabel = if (settings.enableFtps) " • FTPS (TLS)" else " • Plain FTP"
                            val roLabel = if (settings.readOnly) " • Read-Only" else ""
                            Text(
                                text = "Port: $effectivePort$ftpsLabel$roLabel",
                                fontFamily = FontFamily.Monospace,
                                fontSize = 11.sp,
                                color = TerminalTextDim
                            )
                        }
                    }

                    // Connected Clients Chip
                    Surface(
                        shape = RoundedCornerShape(4.dp),
                        color = if (serverState.clientCount > 0) TerminalSurfaceVariant else Color.Transparent,
                        border = BorderStroke(
                            1.dp,
                            if (serverState.clientCount > 0) TerminalCyan.copy(alpha = 0.5f) else TerminalBorder
                        ),
                        modifier = Modifier.clickable {
                            if (serverState.isRunning) showClientsDialog = true
                        }
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(4.dp),
                            modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp)
                        ) {
                            Icon(
                                Icons.Default.People,
                                contentDescription = null,
                                tint = if (serverState.clientCount > 0) TerminalCyan else TerminalTextDim,
                                modifier = Modifier.size(14.dp)
                            )
                            Text(
                                text = "${serverState.clientCount} clients",
                                fontFamily = FontFamily.Monospace,
                                fontSize = 11.sp,
                                fontWeight = FontWeight.Bold,
                                color = if (serverState.clientCount > 0) TerminalCyan else TerminalTextDim
                            )
                        }
                    }
                }

                Spacer(modifier = Modifier.height(10.dp))

                // Connect Address Box
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .background(TerminalBlack, RoundedCornerShape(6.dp))
                        .border(0.5.dp, TerminalBorder, RoundedCornerShape(6.dp))
                        .padding(10.dp)
                ) {
                    Text(
                        text = "FTP Connect URL:",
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
                            text = ftpUri,
                            fontFamily = FontFamily.Monospace,
                            fontWeight = FontWeight.Bold,
                            fontSize = 14.sp,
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
                                cb.setPrimaryClip(ClipData.newPlainText("FTP URL", ftpUri))
                                Toast.makeText(context, "Copied URL", Toast.LENGTH_SHORT).show()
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
                        text = "cURL / CLI test command:",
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
                            text = curlCmd,
                            fontFamily = FontFamily.Monospace,
                            fontWeight = FontWeight.Bold,
                            fontSize = 11.sp,
                            color = TerminalCyan
                        )
                        IconButton(onClick = {
                            val cb = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                            cb.setPrimaryClip(ClipData.newPlainText("cURL Command", curlCmd))
                            Toast.makeText(context, "Copied cURL command", Toast.LENGTH_SHORT).show()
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

        // Error Banner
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

        // Configuration Form Card (Individual FTP Server Settings)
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
                    text = "01. FTP Server Configuration",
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
                    value = ftpPortText,
                    onValueChange = {
                        ftpPortText = it
                        it.toIntOrNull()?.let { p ->
                            if (p in 1024..65535) viewModel.setPort(p)
                        }
                    },
                    label = { Text("Port (default: 2121)", fontFamily = FontFamily.Monospace, fontSize = 12.sp) },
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

                // FTPS (TLS) Toggle
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column(modifier = Modifier.weight(1f).padding(end = 8.dp)) {
                        Text(
                            text = "FTPS (TLS Encryption)",
                            fontFamily = FontFamily.Monospace,
                            fontSize = 13.sp,
                            fontWeight = FontWeight.Medium
                        )
                        Text(
                            text = "Require explicit TLS encryption (self-signed cert)",
                            fontFamily = FontFamily.Monospace,
                            fontSize = 10.sp,
                            color = TerminalTextDim
                        )
                    }
                    Switch(colors = terminalSwitchColors(), 
                        checked = settings.enableFtps,
                        onCheckedChange = { viewModel.setEnableFtps(it) },
                        enabled = !serverState.isRunning
                    )
                }

                // Anonymous Login Toggle
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column(modifier = Modifier.weight(1f).padding(end = 8.dp)) {
                        Text(
                            text = "Anonymous Login",
                            fontFamily = FontFamily.Monospace,
                            fontSize = 13.sp,
                            fontWeight = FontWeight.Medium
                        )
                        Text(
                            text = "Permit access using 'anonymous' username without password",
                            fontFamily = FontFamily.Monospace,
                            fontSize = 10.sp,
                            color = TerminalTextDim
                        )
                    }
                    Switch(colors = terminalSwitchColors(), 
                        checked = settings.anonymousLogin,
                        onCheckedChange = { viewModel.setAnonymousLogin(it) },
                        enabled = !serverState.isRunning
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

                // Advanced Settings Toggle Row
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable { showAdvancedSettings = !showAdvancedSettings }
                        .padding(vertical = 4.dp)
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Icon(
                            Icons.Default.Tune,
                            contentDescription = null,
                            tint = TerminalCyan,
                            modifier = Modifier.size(16.dp)
                        )
                        Text(
                            text = "02. Advanced Network & Performance",
                            fontFamily = FontFamily.Monospace,
                            fontSize = 12.sp,
                            fontWeight = FontWeight.Bold,
                            color = TerminalCyan
                        )
                    }
                    Icon(
                        imageVector = if (showAdvancedSettings) Icons.Default.ExpandLess else Icons.Default.ExpandMore,
                        contentDescription = "Toggle Advanced Settings",
                        tint = TerminalCyan
                    )
                }

                // Advanced Settings Content
                if (showAdvancedSettings) {
                    Column(
                        verticalArrangement = Arrangement.spacedBy(12.dp),
                        modifier = Modifier.padding(top = 4.dp)
                    ) {
                        // Buffer Size selection
                        Column {
                            Text(
                                text = "Transfer Buffer Size: ${settings.bufferSizeKb} KB",
                                fontFamily = FontFamily.Monospace,
                                fontSize = 11.sp,
                                color = TerminalTextDim
                            )
                            FlowRow(
                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                                verticalArrangement = Arrangement.spacedBy(4.dp),
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                listOf(64, 128, 256, 512, 1024).forEach { size ->
                                    FilterChip(
                                        selected = settings.bufferSizeKb == size,
                                        onClick = { if (!serverState.isRunning) viewModel.setBufferSizeKb(size) },
                                        label = {
                                            Text(
                                                "${size}K",
                                                fontFamily = FontFamily.Monospace,
                                                fontSize = 10.sp
                                            )
                                        },
                                        shape = RoundedCornerShape(4.dp),
                                        enabled = !serverState.isRunning
                                    )
                                }
                            }
                        }

                        // Passive Port Range
                        Text(
                            text = "Passive Data Port Range:",
                            fontFamily = FontFamily.Monospace,
                            fontSize = 11.sp,
                            color = TerminalTextDim
                        )
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(10.dp)
                        ) {
                            OutlinedTextField(
                                value = pasvStartText,
                                onValueChange = {
                                    pasvStartText = it
                                    it.toIntOrNull()?.let { start ->
                                        if (start in 1024..65535) viewModel.setPassivePortRange(
                                            start,
                                            settings.passivePortEnd
                                        )
                                    }
                                },
                                label = {
                                    Text(
                                        "Start (2122)",
                                        fontFamily = FontFamily.Monospace,
                                        fontSize = 10.sp
                                    )
                                },
                                textStyle = LocalTextStyle.current.copy(
                                    fontFamily = FontFamily.Monospace,
                                    fontSize = 11.sp
                                ),
                                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                                enabled = !serverState.isRunning,
                                modifier = Modifier.weight(1f),
                                singleLine = true
                            )
                            OutlinedTextField(
                                value = pasvEndText,
                                onValueChange = {
                                    pasvEndText = it
                                    it.toIntOrNull()?.let { end ->
                                        if (end in 1024..65535) viewModel.setPassivePortRange(
                                            settings.passivePortStart,
                                            end
                                        )
                                    }
                                },
                                label = {
                                    Text(
                                        "End (2141)",
                                        fontFamily = FontFamily.Monospace,
                                        fontSize = 10.sp
                                    )
                                },
                                textStyle = LocalTextStyle.current.copy(
                                    fontFamily = FontFamily.Monospace,
                                    fontSize = 11.sp
                                ),
                                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                                enabled = !serverState.isRunning,
                                modifier = Modifier.weight(1f),
                                singleLine = true
                            )
                        }

                        // Inactivity Timeout
                        Column {
                            Text(
                                text = "Client Inactivity Timeout: ${settings.inactivityTimeoutSec}s",
                                fontFamily = FontFamily.Monospace,
                                fontSize = 11.sp,
                                color = TerminalTextDim
                            )
                            FlowRow(
                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                                verticalArrangement = Arrangement.spacedBy(4.dp),
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                listOf(60, 180, 300, 600, 1800).forEach { timeout ->
                                    FilterChip(
                                        selected = settings.inactivityTimeoutSec == timeout,
                                        onClick = { if (!serverState.isRunning) viewModel.setInactivityTimeoutSec(timeout) },
                                        label = {
                                            Text(
                                                "${timeout}s",
                                                fontFamily = FontFamily.Monospace,
                                                fontSize = 10.sp
                                            )
                                        },
                                        shape = RoundedCornerShape(4.dp),
                                        enabled = !serverState.isRunning
                                    )
                                }
                            }
                        }

                        // Connection Handshake Timeout
                        Column {
                            Text(
                                text = "TCP Handshake Timeout: ${settings.connectionTimeoutSec}s",
                                fontFamily = FontFamily.Monospace,
                                fontSize = 11.sp,
                                color = TerminalTextDim
                            )
                            FlowRow(
                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                                verticalArrangement = Arrangement.spacedBy(4.dp),
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                listOf(10, 30, 60, 120).forEach { timeout ->
                                    FilterChip(
                                        selected = settings.connectionTimeoutSec == timeout,
                                        onClick = { if (!serverState.isRunning) viewModel.setConnectionTimeoutSec(timeout) },
                                        label = {
                                            Text(
                                                "${timeout}s",
                                                fontFamily = FontFamily.Monospace,
                                                fontSize = 10.sp
                                            )
                                        },
                                        shape = RoundedCornerShape(4.dp),
                                        enabled = !serverState.isRunning
                                    )
                                }
                            }
                        }


                        // MLSD toggle
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween,
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Column(modifier = Modifier.weight(1f).padding(end = 8.dp)) {
                                Text(
                                    text = "Enable MLSD Command",
                                    fontFamily = FontFamily.Monospace,
                                    fontSize = 12.sp,
                                    fontWeight = FontWeight.Medium
                                )
                                Text(
                                    text = "Machine-readable directory listings (RFC 3659)",
                                    fontFamily = FontFamily.Monospace,
                                    fontSize = 10.sp,
                                    color = TerminalTextDim
                                )
                            }
                            Switch(colors = terminalSwitchColors(), 
                                checked = settings.enableMlsd,
                                onCheckedChange = { viewModel.setEnableMlsd(it) },
                                enabled = !serverState.isRunning
                            )
                        }

                        // Deflate toggle
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween,
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Column(modifier = Modifier.weight(1f).padding(end = 8.dp)) {
                                Text(
                                    text = "Enable Mode Z (Deflate)",
                                    fontFamily = FontFamily.Monospace,
                                    fontSize = 12.sp,
                                    fontWeight = FontWeight.Medium
                                )
                                Text(
                                    text = "In-flight stream compression for slow networks",
                                    fontFamily = FontFamily.Monospace,
                                    fontSize = 10.sp,
                                    color = TerminalTextDim
                                )
                            }
                            Switch(colors = terminalSwitchColors(), 
                                checked = settings.enableDeflate,
                                onCheckedChange = { viewModel.setEnableDeflate(it) },
                                enabled = !serverState.isRunning
                            )
                        }
                    }
                }
            }
        }

        // Start / Stop Action Button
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
                text = if (serverState.isRunning) "Stop FTP Server" else "Start FTP Server",
                fontFamily = FontFamily.Monospace,
                fontWeight = FontWeight.Bold,
                fontSize = 14.sp
            )
        }

        // Universal Log Viewer Card
        LogViewerCard(
            title = "FTP Server Logs",
            logs = serverState.logs,
            isLive = serverState.isRunning,
            liveEmptyText = "Server active, awaiting client connections...",
            idleEmptyText = "Server stopped. Tap Start to listen.",
            conciseSubtitle = "Filtering wire commands, directory listings & NOOPs",
            onClearLogs = { viewModel.clearLogs() },
            conciseFilter = { line ->
                filterAndFormatLog(line, false)
            },
            colorMapper = { line ->
                when {
                    line.contains("❌") || line.contains("530") || line.contains("451") || line.contains("550") -> TerminalRed
                    line.contains("⚠️") || line.contains("🛑") -> TerminalAmber
                    LogBufferHelper.isVerboseDisplayLine(line) -> TerminalTextDim
                    line.contains("✅") || line.contains("🚀") || line.contains("220") || line.contains("230") || line.contains("226") -> TerminalGreen
                    line.contains("▶️") || line.contains("📥") || line.contains("📤") || line.contains("STOR") || line.contains("RETR") -> TerminalCyan
                    line.contains("📁") || line.contains("🗑️") || line.contains("✏️") || line.contains("🔗") || line.contains("🔌") -> TerminalBluePrompt
                    else -> getStandardLogColor(line)
                }
            }
        )
    }

    // Dialog showing Connected Clients details with IP Tree Dropdown
    if (showClientsDialog) {
        val clientIps = serverState.clientIps
        AlertDialog(
            onDismissRequest = { showClientsDialog = false },
            title = {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Icon(Icons.Default.Devices, contentDescription = null, tint = TerminalCyan)
                    Text(
                        "Connected Clients (${clientIps.size})",
                        fontFamily = FontFamily.Monospace,
                        fontWeight = FontWeight.Bold,
                        fontSize = 16.sp
                    )
                }
            },
            text = {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(vertical = 8.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    if (clientIps.isEmpty()) {
                        Text(
                            "No active client sessions connected.",
                            fontFamily = FontFamily.Monospace,
                            fontSize = 12.sp,
                            color = TerminalTextDim
                        )
                    } else {
                        Text(
                            "Active IP sessions:",
                            fontFamily = FontFamily.Monospace,
                            fontSize = 11.sp,
                            color = TerminalTextDim
                        )
                        clientIps.forEach { ip ->
                            Surface(
                                shape = RoundedCornerShape(4.dp),
                                color = TerminalBlack,
                                border = BorderStroke(0.5.dp, TerminalBorder),
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                    modifier = Modifier.padding(8.dp)
                                ) {
                                    Row(
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                                    ) {
                                        Text("●", color = TerminalGreen, fontSize = 10.sp)
                                        Text(
                                            ip,
                                            fontFamily = FontFamily.Monospace,
                                            fontWeight = FontWeight.Bold,
                                            fontSize = 12.sp,
                                            color = TerminalText
                                        )
                                    }
                                    Text(
                                        "ACTIVE",
                                        fontFamily = FontFamily.Monospace,
                                        fontSize = 10.sp,
                                        color = TerminalCyan
                                    )
                                }
                            }
                        }
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = { showClientsDialog = false }) {
                    Text(
                        "Close",
                        fontFamily = FontFamily.Monospace,
                        fontWeight = FontWeight.Bold,
                        color = TerminalGreen
                    )
                }
            }
        )
    }

    if (showDirPicker) {
        DirectoryPickerDialog(
            initialPath = settings.rootDir,
            title = "FTP Root Directory",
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
            title = "FTP Server QR Code",
            qrContent = qrFtpUrl,
            rawContentWithoutCreds = ftpUri,
            subtitle = "Scan with GoShare Client camera on another device to connect immediately.",
            onDismiss = { showQrDialog = false }
        )
    }
}

fun filterAndFormatLog(log: String, isVerbose: Boolean): String? {
    if (isVerbose) return LogBufferHelper.formatForVerboseDisplay(log)
    if (LogBufferHelper.isVerboseLine(log)) return null
    val nonVerboseIgnore = listOf(
        "NOOP", "TYPE I", "TYPE A", "FEAT", "SYST", "PWD", "PASV", "EPSV",
        "200 NOOP", "200 Type", "215 UNIX", "211", "257 \"/\""
    )
    for (ignore in nonVerboseIgnore) {
        if (log.contains(ignore, ignoreCase = true)) return null
    }
    return log
}
