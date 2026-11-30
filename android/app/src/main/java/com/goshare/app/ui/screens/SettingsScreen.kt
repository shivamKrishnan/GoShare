package com.goshare.app.ui.screens

import android.app.StatusBarManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.graphics.drawable.Icon
import android.net.Uri
import android.os.Build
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
import androidx.compose.material.icons.automirrored.filled.*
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
import com.goshare.app.R
import com.goshare.app.data.ClientSettings
import com.goshare.app.data.ConflictPolicy
import com.goshare.app.data.SettingsRepository
import com.goshare.app.service.GoShareTileService
import com.goshare.app.ui.theme.*
import com.goshare.app.ui.viewmodels.FtpClientViewModel
import com.goshare.app.ui.viewmodels.FtpServerViewModel
import com.goshare.app.utils.StoragePermissionHelper

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun SettingsScreen(
    serverViewModel: FtpServerViewModel,
    clientViewModel: FtpClientViewModel,
    anyServerRunning: Boolean = false,
    onRequestStoragePermission: () -> Unit,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val settingsRepo = remember { SettingsRepository.getInstance(context) }

    val serverSettings by serverViewModel.settings.collectAsState()
    val serverState by serverViewModel.serverState.collectAsState()
    val isBatteryOptimized by serverViewModel.isBatteryOptimizationIgnored.collectAsState()
    val clientSettings by clientViewModel.clientSettings.collectAsState()
    val quickTileProtocol by settingsRepo.quickTileProtocol.collectAsState()

    var permissionsExpanded by remember { mutableStateOf(true) }
    
    var hasStoragePerm by remember { mutableStateOf(StoragePermissionHelper.hasStoragePermission(context)) }
    var hasNotifPerm by remember { mutableStateOf(StoragePermissionHelper.hasNotificationPermission(context)) }

    // Launcher for Notification permission (Android 13+)
    val notifPermissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission()
    ) { granted ->
        hasNotifPerm = granted
        if (granted) {
            Toast.makeText(context, "Notification permission granted", Toast.LENGTH_SHORT).show()
        } else {
            Toast.makeText(context, "Notification permission not granted", Toast.LENGTH_SHORT).show()
        }
    }

    // SAF Document Tree folder picker for Client Download Directory
    val clientFolderPickerLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocumentTree()
    ) { uri: Uri? ->
        if (uri != null) {
            val realPath = StoragePermissionHelper.getRealPathFromTreeUri(uri)
            if (!realPath.isNullOrEmpty()) {
                clientViewModel.setDownloadDirectory(realPath)
                Toast.makeText(context, "Download location set to: $realPath", Toast.LENGTH_SHORT).show()
            } else {
                Toast.makeText(context, "Could not resolve storage path from URI", Toast.LENGTH_SHORT).show()
            }
        }
    }

    LaunchedEffect(Unit) {
        serverViewModel.initDefaults(context)
        clientViewModel.initDefaults(context)
        serverViewModel.checkBatteryOptimizations(context)
        hasStoragePerm = StoragePermissionHelper.hasStoragePermission(context)
        hasNotifPerm = StoragePermissionHelper.hasNotificationPermission(context)
    }

    Column(
        modifier = modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(14.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        // ==========================================
        // SECTION 1: SYSTEM PERMISSIONS & BATTERY DOZE
        // ==========================================
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
            modifier = Modifier
                .fillMaxWidth()
                .clickable { permissionsExpanded = !permissionsExpanded }
        ) {
            Text(
                text = "01. System Permissions & Power",
                fontFamily = FontFamily.Monospace,
                fontWeight = FontWeight.Bold,
                fontSize = 13.sp,
                color = TerminalCyan
            )
            IconButton(onClick = { permissionsExpanded = !permissionsExpanded }, modifier = Modifier.size(24.dp)) {
                Icon(
                    imageVector = if (permissionsExpanded) Icons.Default.ExpandLess else Icons.Default.ExpandMore,
                    contentDescription = "Toggle Permissions",
                    tint = TerminalCyan
                )
            }
        }

        if (permissionsExpanded) {
            Card(
                shape = RoundedCornerShape(6.dp),
                colors = CardDefaults.cardColors(containerColor = TerminalSurface),
                border = BorderStroke(1.dp, TerminalBorder),
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(
                    modifier = Modifier.padding(14.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    // 1. All Files Access (Storage)
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween,
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Column(modifier = Modifier.weight(1f).padding(end = 8.dp)) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Text(
                                    text = if (hasStoragePerm) "OK  " else "WARN  ",
                                    fontFamily = FontFamily.Monospace,
                                    fontWeight = FontWeight.Bold,
                                    fontSize = 12.sp,
                                    color = if (hasStoragePerm) TerminalGreen else TerminalAmber
                                )
                                Text(
                                    text = "All Files Access",
                                    fontFamily = FontFamily.Monospace,
                                    fontWeight = FontWeight.SemiBold,
                                    fontSize = 12.sp,
                                    color = TerminalText
                                )
                            }
                            Text(
                                text = if (hasStoragePerm) "Granted • Servers have full filesystem access" else "Required • Hosting files & downloading",
                                fontFamily = FontFamily.Monospace,
                                fontSize = 10.sp,
                                color = TerminalTextDim
                            )
                        }

                        Button(
                            onClick = {
                                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                                    try {
                                        context.startActivity(StoragePermissionHelper.createManageStorageIntent(context))
                                    } catch (_: Exception) {
                                        onRequestStoragePermission()
                                    }
                                } else {
                                    onRequestStoragePermission()
                                }
                            },
                            shape = RoundedCornerShape(4.dp),
                            contentPadding = PaddingValues(horizontal = 8.dp, vertical = 4.dp),
                            colors = ButtonDefaults.buttonColors(
                                containerColor = if (hasStoragePerm) TerminalSurfaceVariant else TerminalGreen,
                                contentColor = if (hasStoragePerm) TerminalTextDim else TerminalOnGreen
                            )
                        ) {
                            Text(
                                text = if (hasStoragePerm) "Manage" else "Grant",
                                fontFamily = FontFamily.Monospace,
                                fontSize = 11.sp,
                                fontWeight = FontWeight.Bold
                            )
                        }
                    }

                    HorizontalDivider(thickness = 0.5.dp, color = TerminalBorder)

                    // 2. Notification Permission
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween,
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Column(modifier = Modifier.weight(1f).padding(end = 8.dp)) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Text(
                                    text = if (hasNotifPerm) "OK  " else "WARN  ",
                                    fontFamily = FontFamily.Monospace,
                                    fontWeight = FontWeight.Bold,
                                    fontSize = 12.sp,
                                    color = if (hasNotifPerm) TerminalGreen else TerminalAmber
                                )
                                Text(
                                    text = "Foreground Notifications",
                                    fontFamily = FontFamily.Monospace,
                                    fontWeight = FontWeight.SemiBold,
                                    fontSize = 12.sp,
                                    color = TerminalText
                                )
                            }
                            Text(
                                text = if (hasNotifPerm) "Granted • Background daemons show persistent status" else "Required on Android 13+ to avoid OS kill",
                                fontFamily = FontFamily.Monospace,
                                fontSize = 10.sp,
                                color = TerminalTextDim
                            )
                        }

                        Button(
                            onClick = {
                                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                                    notifPermissionLauncher.launch(android.Manifest.permission.POST_NOTIFICATIONS)
                                } else {
                                    try {
                                        context.startActivity(
                                            StoragePermissionHelper.createNotificationSettingsIntent(
                                                context
                                            )
                                        )
                                    } catch (_: Exception) {
                                    }
                                }
                            },
                            shape = RoundedCornerShape(4.dp),
                            contentPadding = PaddingValues(horizontal = 8.dp, vertical = 4.dp),
                            colors = ButtonDefaults.buttonColors(
                                containerColor = if (hasNotifPerm) TerminalSurfaceVariant else TerminalGreen,
                                contentColor = if (hasNotifPerm) TerminalTextDim else TerminalOnGreen
                            )
                        ) {
                            Text(
                                text = if (hasNotifPerm) "Allowed" else "Allow",
                                fontFamily = FontFamily.Monospace,
                                fontSize = 11.sp,
                                fontWeight = FontWeight.Bold
                            )
                        }
                    }

                    HorizontalDivider(thickness = 0.5.dp, color = TerminalBorder)

                    // 3. Battery Optimization Exemption
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween,
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Column(modifier = Modifier.weight(1f).padding(end = 8.dp)) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Text(
                                    text = if (isBatteryOptimized) "OK  " else "WARN  ",
                                    fontFamily = FontFamily.Monospace,
                                    fontWeight = FontWeight.Bold,
                                    fontSize = 12.sp,
                                    color = if (isBatteryOptimized) TerminalGreen else TerminalAmber
                                )
                                Text(
                                    text = "Doze Battery Exemption",
                                    fontFamily = FontFamily.Monospace,
                                    fontWeight = FontWeight.SemiBold,
                                    fontSize = 12.sp,
                                    color = TerminalText
                                )
                            }
                            Text(
                                text = if (isBatteryOptimized) "Exempted • CPU & Wi-Fi will not suspend when locked" else "Restricted • Phone may drop active server connections",
                                fontFamily = FontFamily.Monospace,
                                fontSize = 10.sp,
                                color = TerminalTextDim
                            )
                        }

                        Button(
                            onClick = {
                                try {
                                    val intent = StoragePermissionHelper.createIgnoreBatteryOptimizationIntent(context)
                                    context.startActivity(intent)
                                } catch (e: Exception) {
                                    Toast.makeText(context, "Could not open settings: ${e.message}", Toast.LENGTH_SHORT)
                                        .show()
                                }
                            },
                            shape = RoundedCornerShape(4.dp),
                            contentPadding = PaddingValues(horizontal = 8.dp, vertical = 4.dp),
                            colors = ButtonDefaults.buttonColors(
                                containerColor = if (isBatteryOptimized) TerminalSurfaceVariant else TerminalAmber,
                                contentColor = if (isBatteryOptimized) TerminalTextDim else Color.Black
                            )
                        ) {
                            Text(
                                text = if (isBatteryOptimized) "Exempted" else "Exempt",
                                fontFamily = FontFamily.Monospace,
                                fontSize = 11.sp,
                                fontWeight = FontWeight.Bold
                            )
                        }
                    }

                    HorizontalDivider(thickness = 0.5.dp, color = TerminalBorder)

                    // 4. Open System App Settings Button
                    OutlinedButton(
                        onClick = {
                            try {
                                context.startActivity(StoragePermissionHelper.createAppDetailsSettingsIntent(context))
                            } catch (e: Exception) {
                                Toast.makeText(context, "Could not open app settings: ${e.message}", Toast.LENGTH_SHORT)
                                    .show()
                            }
                        },
                        shape = RoundedCornerShape(4.dp),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Icon(
                            Icons.Default.Settings,
                            contentDescription = null,
                            modifier = Modifier.size(15.dp),
                            tint = TerminalCyan
                        )
                        Spacer(modifier = Modifier.width(6.dp))
                        Text(
                            "Open Android App Settings",
                            fontFamily = FontFamily.Monospace,
                            fontSize = 11.sp,
                            color = TerminalCyan
                        )
                    }
                }
            }
        }

        // ==========================================
        // SECTION 2: GLOBAL SERVER POWER & LOCKS
        // ==========================================
        val locksDisabled = anyServerRunning || serverState.isRunning
        Text(
            text = "02. Global Server Performance & Locks",
            fontFamily = FontFamily.Monospace,
            fontWeight = FontWeight.Bold,
            fontSize = 13.sp,
            color = TerminalCyan
        )

        Card(
            shape = RoundedCornerShape(6.dp),
            colors = CardDefaults.cardColors(containerColor = TerminalSurface),
            border = BorderStroke(1.dp, TerminalBorder),
            modifier = Modifier.fillMaxWidth()
        ) {
            Column(
                modifier = Modifier.padding(14.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                if (locksDisabled) {
                    Text(
                        text = "Stop active server(s) to change WakeLock / Wi-Fi power locks.",
                        fontFamily = FontFamily.Monospace,
                        fontSize = 10.sp,
                        color = TerminalAmber
                    )
                }
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column(modifier = Modifier.weight(1f).padding(end = 12.dp)) {
                        Text(
                            "Keep CPU Awake (WakeLock)",
                            fontFamily = FontFamily.Monospace,
                            fontSize = 12.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = TerminalText
                        )
                        Text(
                            "Holds partial wake lock to prevent CPU sleep during active server transfers",
                            fontFamily = FontFamily.Monospace,
                            fontSize = 10.sp,
                            color = TerminalTextDim
                        )
                    }
                    Switch(
                        checked = serverSettings.keepCpuAwake,
                        onCheckedChange = {
                            serverViewModel.updateSettings(serverSettings.copy(keepCpuAwake = it))
                        },
                        enabled = !locksDisabled
                    )
                }

                HorizontalDivider(thickness = 0.5.dp, color = TerminalBorder)

                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column(modifier = Modifier.weight(1f).padding(end = 12.dp)) {
                        Text(
                            "Keep Wi-Fi High Performance",
                            fontFamily = FontFamily.Monospace,
                            fontSize = 12.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = TerminalText
                        )
                        Text(
                            "Locks Wi-Fi adapter in active low-latency mode to avoid packet drop when idle",
                            fontFamily = FontFamily.Monospace,
                            fontSize = 10.sp,
                            color = TerminalTextDim
                        )
                    }
                    Switch(
                        checked = serverSettings.keepWifiHighPerf,
                        onCheckedChange = {
                            serverViewModel.updateSettings(serverSettings.copy(keepWifiHighPerf = it))
                        },
                        enabled = !locksDisabled
                    )
                }

                HorizontalDivider(thickness = 0.5.dp, color = TerminalBorder)

                // Quick Settings Tile Default Protocol
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text(
                        "Quick Settings Tile Server",
                        fontFamily = FontFamily.Monospace,
                        fontSize = 12.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = TerminalText
                    )
                    Text(
                        "Choose which server starts when tapping the GoShare tile in Android Quick Settings (tapping while active stops any running server).",
                        fontFamily = FontFamily.Monospace,
                        fontSize = 10.sp,
                        color = TerminalTextDim
                    )

                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                        listOf(
                            "smb" to "SMB",
                            "ftp" to "FTP",
                            "webdav" to "WebDAV",
                            "sftp" to "SFTP"
                        ).forEach { (proto, label) ->
                            FilterChip(
                                selected = quickTileProtocol == proto,
                                onClick = {
                                    settingsRepo.updateQuickTileProtocol(proto)
                                    GoShareTileService.requestTileUpdate(context)
                                },
                                label = {
                                    Text(
                                        "--$label",
                                        fontFamily = FontFamily.Monospace,
                                        fontSize = 10.sp
                                    )
                                },
                                shape = RoundedCornerShape(4.dp)
                            )
                        }
                    }

                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                        OutlinedButton(
                            onClick = {
                                try {
                                    val sbm = context.getSystemService(StatusBarManager::class.java)
                                    sbm?.requestAddTileService(
                                        ComponentName(context, GoShareTileService::class.java),
                                        "GoShare",
                                        Icon.createWithResource(context, R.drawable.ic_notification_server),
                                        context.mainExecutor
                                    ) { resultCode ->
                                        val msg = when (resultCode) {
                                            StatusBarManager.TILE_ADD_REQUEST_RESULT_TILE_ADDED ->
                                                "Quick Settings tile added"

                                            StatusBarManager.TILE_ADD_REQUEST_RESULT_TILE_ALREADY_ADDED ->
                                                "Quick Settings tile is already added"

                                            else ->
                                                "Tile request dismissed"
                                        }
                                        Toast.makeText(context, msg, Toast.LENGTH_SHORT).show()
                                    }
                                } catch (e: Exception) {
                                    Toast.makeText(
                                        context,
                                        "Add tile from Android Quick Settings edit menu",
                                        Toast.LENGTH_SHORT
                                    ).show()
                                }
                            },
                            shape = RoundedCornerShape(4.dp),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Icon(
                                Icons.AutoMirrored.Filled.AddToHomeScreen,
                                contentDescription = null,
                                modifier = Modifier.size(15.dp),
                                tint = TerminalGreen
                            )
                            Spacer(modifier = Modifier.width(6.dp))
                            Text(
                                "Pin GoShare Tile to Quick Settings",
                                fontFamily = FontFamily.Monospace,
                                fontSize = 11.sp,
                                color = TerminalGreen
                            )
                        }
                    }
                }
            }
        }

        // ==========================================
        // SECTION 3: GLOBAL CLIENT & DOWNLOAD SETTINGS
        // ==========================================
        Text(
            text = "03. Client & Download Preferences",
            fontFamily = FontFamily.Monospace,
            fontWeight = FontWeight.Bold,
            fontSize = 13.sp,
            color = TerminalCyan
        )

        Card(
            shape = RoundedCornerShape(6.dp),
            colors = CardDefaults.cardColors(containerColor = TerminalSurface),
            border = BorderStroke(1.dp, TerminalBorder),
            modifier = Modifier.fillMaxWidth()
        ) {
            Column(
                modifier = Modifier.padding(14.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                OutlinedTextField(
                    value = clientSettings.downloadDirectory,
                    onValueChange = { clientViewModel.setDownloadDirectory(it) },
                    label = {
                        Text(
                            ">_ Default Download Directory",
                            fontFamily = FontFamily.Monospace,
                            fontSize = 12.sp
                        )
                    },
                    textStyle = LocalTextStyle.current.copy(fontFamily = FontFamily.Monospace, fontSize = 13.sp),
                    trailingIcon = {
                        IconButton(onClick = {
                            onRequestStoragePermission()
                            clientFolderPickerLauncher.launch(null)
                        }) {
                            Icon(Icons.Default.FolderOpen, contentDescription = "Browse Folder", tint = TerminalGreen)
                        }
                    },
                    modifier = Modifier.fillMaxWidth()
                )

                // Quick Directory Shortcut Chips
                Text("# Quick shortcuts:", fontFamily = FontFamily.Monospace, fontSize = 10.sp, color = TerminalTextDim)
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    val extStorage = Environment.getExternalStorageDirectory().absolutePath
                    val defaultDownload = StoragePermissionHelper.getDefaultDownloadDirectory(context)
                    val shortcuts = listOf(
                        "--downloads" to defaultDownload,
                        "--documents" to "$extStorage/Documents",
                        "--movies" to "$extStorage/Movies",
                        "--pictures" to "$extStorage/Pictures",
                        "--dcim" to "$extStorage/DCIM"
                    )
                    shortcuts.forEach { (name, path) ->
                        AssistChip(
                            onClick = { clientViewModel.setDownloadDirectory(path) },
                            label = { Text(name, fontFamily = FontFamily.Monospace, fontSize = 10.sp) },
                            shape = RoundedCornerShape(4.dp)
                        )
                    }
                }

                HorizontalDivider(thickness = 0.5.dp, color = TerminalBorder)

                // File Conflict Policy Selector
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text(
                        "Duplicate File Conflict Policy",
                        fontFamily = FontFamily.Monospace,
                        fontSize = 12.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = TerminalText
                    )
                    Text(
                        clientSettings.conflictPolicy.description,
                        fontFamily = FontFamily.Monospace,
                        fontSize = 10.sp,
                        color = TerminalTextDim
                    )
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                        ConflictPolicy.entries.forEach { policy ->
                            FilterChip(
                                selected = clientSettings.conflictPolicy == policy,
                                onClick = {
                                    clientViewModel.updateClientSettings(clientSettings.copy(conflictPolicy = policy))
                                },
                                label = {
                                    Text(
                                        policy.label,
                                        fontFamily = FontFamily.Monospace,
                                        fontSize = 10.sp
                                    )
                                },
                                shape = RoundedCornerShape(4.dp)
                            )
                        }
                    }
                }

                HorizontalDivider(thickness = 0.5.dp, color = TerminalBorder)

                // Show Hidden Files Toggle
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column(modifier = Modifier.weight(1f).padding(end = 12.dp)) {
                        Text(
                            "Show Hidden Files (dotfiles)",
                            fontFamily = FontFamily.Monospace,
                            fontSize = 12.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = TerminalText
                        )
                        Text(
                            "Display entries starting with '.' (.nomedia, .config)",
                            fontFamily = FontFamily.Monospace,
                            fontSize = 10.sp,
                            color = TerminalTextDim
                        )
                    }
                    Switch(
                        checked = clientSettings.showHiddenFiles,
                        onCheckedChange = {
                            clientViewModel.updateClientSettings(clientSettings.copy(showHiddenFiles = it))
                        }
                    )
                }

                HorizontalDivider(thickness = 0.5.dp, color = TerminalBorder)

                // Connection Timeout
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text(
                        text = "Connection Timeout: ${clientSettings.connectionTimeoutSec}s",
                        fontFamily = FontFamily.Monospace,
                        fontSize = 12.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = TerminalText
                    )
                    Text(
                        text = "Maximum seconds to wait when establishing connection with remote servers.",
                        fontFamily = FontFamily.Monospace,
                        fontSize = 10.sp,
                        color = TerminalTextDim
                    )

                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                        ClientSettings.TIMEOUT_OPTIONS.forEach { timeout ->
                            FilterChip(
                                selected = clientSettings.connectionTimeoutSec == timeout,
                                onClick = {
                                    clientViewModel.updateClientSettings(
                                        clientSettings.copy(connectionTimeoutSec = timeout)
                                    )
                                },
                                label = { Text("--${timeout}s", fontFamily = FontFamily.Monospace, fontSize = 10.sp) },
                                shape = RoundedCornerShape(4.dp)
                            )
                        }
                    }
                }

            }
        }

        // Reset Client Settings Button
        OutlinedButton(
            onClick = {
                val repo = com.goshare.app.data.SettingsRepository.getInstance(context)
                repo.resetClientSettings()
                clientViewModel.initDefaults(context)
                Toast.makeText(context, "Client settings reset to defaults", Toast.LENGTH_SHORT).show()
            },
            shape = RoundedCornerShape(4.dp),
            modifier = Modifier.fillMaxWidth()
        ) {
            Icon(Icons.Default.Restore, contentDescription = null, tint = TerminalRed, modifier = Modifier.size(16.dp))
            Spacer(modifier = Modifier.width(6.dp))
            Text(
                "Reset Client Settings to Defaults",
                fontFamily = FontFamily.Monospace,
                fontSize = 11.sp,
                color = TerminalRed
            )
        }

        Spacer(modifier = Modifier.height(16.dp))
    }
}
