package com.goshare.app.ui.screens

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.net.Uri
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.*
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.*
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
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.goshare.app.bridge.FtpFileItem
import com.goshare.app.data.ConflictPolicy
import com.goshare.app.data.RemoteBookmark
import com.goshare.app.discovery.DiscoveredDevice
import com.goshare.app.ui.theme.*
import com.goshare.app.ui.viewmodels.ConflictResolution
import com.goshare.app.ui.viewmodels.FileSortOrder
import com.goshare.app.ui.viewmodels.FolderProperties
import com.goshare.app.ui.viewmodels.FtpClientViewModel
import com.goshare.app.ui.viewmodels.PreviewMediaType
import com.goshare.app.ui.viewmodels.QueueFilter
import com.goshare.app.ui.viewmodels.QueueStatus
import com.goshare.app.ui.viewmodels.TransferQueueItem
import com.goshare.app.utils.StoragePermissionHelper
import com.journeyapps.barcodescanner.ScanContract
import com.journeyapps.barcodescanner.ScanOptions
import com.goshare.app.utils.QrCodeParser
import com.goshare.app.ui.components.PortraitCaptureActivity
import com.goshare.app.utils.QrCodeImageDecoder
import java.util.*

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class, ExperimentalFoundationApi::class)
@Composable
fun ClientScreen(
    viewModel: FtpClientViewModel,
    onRequestStoragePermission: () -> Unit,
    onNavigateToSettings: (() -> Unit)? = null,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current

    val isConnected by viewModel.isConnected.collectAsState()
    val isConnecting by viewModel.isConnecting.collectAsState()
    val connectionError by viewModel.connectionError.collectAsState()
    val statusMessage by viewModel.statusMessage.collectAsState()
    val isLoading by viewModel.isLoading.collectAsState()
    val activeProfileId by viewModel.activeProfileId.collectAsState()
    val selectedItems by viewModel.selectedItems.collectAsState()
    val isSelectionMode by viewModel.isSelectionMode.collectAsState()
    val currentPath by viewModel.currentPath.collectAsState()
    val logs by viewModel.logs.collectAsState()
    val clientProfiles by viewModel.savedProfiles.collectAsState()
    val remoteBookmarks by viewModel.remoteBookmarks.collectAsState()
    val currentServerBookmarks by viewModel.currentServerBookmarks.collectAsState()
    val isCurrentPathBookmarked by viewModel.isCurrentPathBookmarked.collectAsState()
    val discoveredDevices by viewModel.discoveredDevices.collectAsState()
    val isScanningLan by viewModel.isScanningLan.collectAsState()
    val clientSettings by viewModel.clientSettings.collectAsState()
    val sortOrder by viewModel.sortOrder.collectAsState()
    val displayedFiles by viewModel.displayedFiles.collectAsState()
    val searchQuery by viewModel.searchQuery.collectAsState()

    val imagePreview by viewModel.imagePreview.collectAsState()
    val textPreview by viewModel.textPreview.collectAsState()
    val audioPlayer by viewModel.audioPlayer.collectAsState()
    val videoChooser by viewModel.videoChooser.collectAsState()
    val isLoadingPreview by viewModel.isLoadingPreview.collectAsState()
    val conflictPrompt by viewModel.conflictPrompt.collectAsState()

    val host by viewModel.host.collectAsState()
    val port by viewModel.port.collectAsState()
    val username by viewModel.username.collectAsState()
    val password by viewModel.password.collectAsState()
    val protocol by viewModel.protocol.collectAsState()
    val shareName by viewModel.shareName.collectAsState()
    val webdavPath by viewModel.webdavPath.collectAsState()

    val isDownloading by viewModel.isDownloading.collectAsState()
    val isUploading by viewModel.isUploading.collectAsState()
    val transferProgress by viewModel.transferProgress.collectAsState()
    val currentTransferFileName by viewModel.currentTransferFileName.collectAsState()

    val transferQueue by viewModel.transferQueue.collectAsState()
    val isQueueRunning by viewModel.isQueueRunning.collectAsState()
    val selectedFilter by viewModel.selectedQueueFilter.collectAsState()

    var showSortMenu by remember { mutableStateOf(false) }
    var selectedItemForMenu by remember { mutableStateOf<FtpFileItem?>(null) }
    var showNewFolderDialog by remember { mutableStateOf(false) }
    var newFolderName by remember { mutableStateOf("") }
    var newFolderError by remember { mutableStateOf<String?>(null) }

    var itemToRename by remember { mutableStateOf<FtpFileItem?>(null) }
    var newRenameName by remember { mutableStateOf("") }
    var renameError by remember { mutableStateOf<String?>(null) }

    var folderPropertiesItem by remember { mutableStateOf<FolderProperties?>(null) }
    var isFetchingProperties by remember { mutableStateOf(false) }

    var showProfileSaveDialog by remember { mutableStateOf(false) }
    var profileNameInput by remember { mutableStateOf("") }
    var saveAsNewProfile by remember { mutableStateOf(false) }

    var itemToDelete by remember { mutableStateOf<FtpFileItem?>(null) }
    var showBatchDeleteConfirm by remember { mutableStateOf(false) }
    var showCancelQueueConfirm by remember { mutableStateOf(false) }

    var clientSubTab by rememberSaveable { mutableIntStateOf(0) } // 0: Explorer, 1: Transfers

    val uploadFileLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenMultipleDocuments()
    ) { uris: List<Uri>? ->
        if (!uris.isNullOrEmpty()) {
            uris.forEach { uri ->
                val name = StoragePermissionHelper.getDisplayNameFromUri(context, uri) ?: "upload_${System.currentTimeMillis()}"
                viewModel.queueUpload(uri, name)
            }
            Toast.makeText(context, "Queued ${uris.size} file(s) for upload", Toast.LENGTH_SHORT).show()
        }
    }

    val uploadFolderLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocumentTree()
    ) { uri: Uri? ->
        if (uri != null) {
            viewModel.uploadFolderFromUri(context, uri)
            Toast.makeText(context, "Scanning folder for upload...", Toast.LENGTH_SHORT).show()
        }
    }

    val downloadFolderPicker = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocumentTree()
    ) { uri: Uri? ->
        if (uri != null) {
            val realPath = StoragePermissionHelper.getRealPathFromTreeUri(uri)
            if (!realPath.isNullOrEmpty()) {
                viewModel.setDownloadDirectory(realPath)
                Toast.makeText(context, "Download folder: $realPath", Toast.LENGTH_SHORT).show()
            }
        }
    }

    fun handleScannedQrContent(qrText: String) {
        val scannedConfig = QrCodeParser.parseServerConfig(qrText)
        if (scannedConfig != null) {
            viewModel.setProtocol(scannedConfig.protocol)
            viewModel.setHost(scannedConfig.host)
            viewModel.setPort(scannedConfig.port.toString())
            viewModel.setUsername(scannedConfig.username)
            viewModel.setPassword(scannedConfig.password)
            if (scannedConfig.protocol.lowercase() == "smb") {
                viewModel.setShareName(scannedConfig.shareOrPath.ifEmpty { "share" })
            } else if (scannedConfig.protocol.lowercase() == "webdav") {
                viewModel.setWebdavPath(scannedConfig.shareOrPath)
            }
            val userLabel = if (scannedConfig.username.isNotEmpty()) " (${scannedConfig.username})" else " (Anon/Guest)"
            Toast.makeText(context, "Scanned: ${scannedConfig.protocol.uppercase()}://${scannedConfig.host}:${scannedConfig.port}$userLabel", Toast.LENGTH_SHORT).show()
            viewModel.connect()
        } else {
            Toast.makeText(context, "Scanned: $qrText", Toast.LENGTH_LONG).show()
        }
    }

    val qrScanLauncher = rememberLauncherForActivityResult(
        contract = ScanContract()
    ) { result ->
        if (result.contents != null) {
            handleScannedQrContent(result.contents)
        }
    }

    val qrPhotoPickerLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.GetContent()
    ) { uri: Uri? ->
        if (uri != null) {
            val decoded = QrCodeImageDecoder.decodeQrFromUri(context, uri)
            if (!decoded.isNullOrEmpty()) {
                handleScannedQrContent(decoded)
            } else {
                Toast.makeText(context, "No QR code found in selected photo or screenshot", Toast.LENGTH_LONG).show()
            }
        }
    }

    val downloadFolderDisplayName = remember(clientSettings.downloadDirectory) {
        val path = clientSettings.downloadDirectory
        if (path.length > 25) "..." + path.takeLast(22) else path
    }

    DisposableEffect(isConnected) {
        if (!isConnected) {
            viewModel.startLanDiscovery(context)
        } else {
            viewModel.stopLanDiscovery()
        }
        onDispose {
            viewModel.stopLanDiscovery()
        }
    }

    BackHandler(enabled = isSelectionMode) {
        viewModel.clearSelection()
    }
    BackHandler(enabled = !isSelectionMode && isConnected && currentPath != "/" && currentPath.isNotEmpty()) {
        viewModel.navigateUp()
    }

    Column(
        modifier = modifier
            .fillMaxSize()
            .background(TerminalBackground)
    ) {
        // CLIENT SUB-PANEL NAVIGATION BAR
        TabRow(
            selectedTabIndex = clientSubTab,
            containerColor = TerminalSurface,
            contentColor = TerminalCyan,
            indicator = { tabPositions ->
                TabRowDefaults.SecondaryIndicator(
                    modifier = Modifier.tabIndicatorOffset(tabPositions[clientSubTab]),
                    color = TerminalCyan,
                    height = 2.dp
                )
            },
            divider = {
                HorizontalDivider(thickness = 0.5.dp, color = TerminalBorder)
            }
        ) {
            Tab(
                selected = clientSubTab == 0,
                onClick = { clientSubTab = 0 },
                text = {
                    Text(
                        text = "Explorer",
                        fontFamily = FontFamily.Monospace,
                        fontWeight = if (clientSubTab == 0) FontWeight.Bold else FontWeight.Normal,
                        fontSize = 12.sp,
                        color = if (clientSubTab == 0) TerminalCyan else TerminalTextDim
                    )
                },
                icon = {
                    Icon(
                        Icons.Default.Folder,
                        contentDescription = null,
                        tint = if (clientSubTab == 0) TerminalCyan else TerminalTextDim,
                        modifier = Modifier.size(16.dp)
                    )
                }
            )
            Tab(
                selected = clientSubTab == 1,
                onClick = { clientSubTab = 1 },
                text = {
                    val queueLabel = if (transferQueue.isNotEmpty()) " (${transferQueue.size})" else ""
                    Text(
                        text = "Transfers$queueLabel",
                        fontFamily = FontFamily.Monospace,
                        fontWeight = if (clientSubTab == 1) FontWeight.Bold else FontWeight.Normal,
                        fontSize = 12.sp,
                        color = if (clientSubTab == 1) TerminalCyan else TerminalTextDim
                    )
                },
                icon = {
                    BadgedBox(
                        badge = {
                            if (transferQueue.isNotEmpty()) {
                                val activeBadgeCount = transferQueue.count {
                                    it.status == QueueStatus.QUEUED ||
                                        it.status == QueueStatus.DOWNLOADING ||
                                        it.status == QueueStatus.UPLOADING ||
                                        it.status == QueueStatus.PAUSED
                                }
                                if (activeBadgeCount > 0) {
                                    Badge(containerColor = TerminalCyan, contentColor = TerminalBlack) {
                                        Text(
                                            "$activeBadgeCount",
                                            fontSize = 9.sp,
                                            fontWeight = FontWeight.Bold
                                        )
                                    }
                                }
                            }
                        }
                    ) {
                        Icon(
                            Icons.Default.SwapVert,
                            contentDescription = null,
                            tint = if (clientSubTab == 1) TerminalCyan else TerminalTextDim,
                            modifier = Modifier.size(16.dp)
                        )
                    }
                }
            )
        }

        // TAB 0: Remote Explorer & Connection View
        if (clientSubTab == 0) {
            Column(modifier = Modifier.weight(1f).fillMaxWidth()) {
                LazyColumn(
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxWidth(),
                    contentPadding = PaddingValues(14.dp),
                    verticalArrangement = Arrangement.spacedBy(14.dp)
                ) {
                    if (!isConnected) {
                        // QUICK CONNECT FORM CARD
                        item {
                            Card(
                                shape = RoundedCornerShape(8.dp),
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
                                        horizontalArrangement = Arrangement.SpaceBetween,
                                        modifier = Modifier.fillMaxWidth()
                                    ) {
                                        Row(
                                            verticalAlignment = Alignment.CenterVertically,
                                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                                        ) {
                                            Icon(
                                                Icons.Default.Link,
                                                contentDescription = null,
                                                tint = TerminalCyan,
                                                modifier = Modifier.size(20.dp)
                                            )
                                            Text(
                                                text = "01. Quick Connect",
                                                fontWeight = FontWeight.Bold,
                                                fontSize = 15.sp,
                                                fontFamily = FontFamily.Monospace,
                                                color = TerminalText
                                            )
                                        }

                                        Row(
                                            verticalAlignment = Alignment.CenterVertically,
                                            horizontalArrangement = Arrangement.spacedBy(4.dp)
                                        ) {
                                            IconButton(
                                                onClick = {
                                                    val scanOptions = ScanOptions().apply {
                                                        setDesiredBarcodeFormats(ScanOptions.QR_CODE)
                                                        setPrompt("Scan GoShare Server or Connection QR Code")
                                                        setCameraId(0)
                                                        setBeepEnabled(true)
                                                        setBarcodeImageEnabled(false)
                                                        setOrientationLocked(true)
                                                        setCaptureActivity(PortraitCaptureActivity::class.java)
                                                    }
                                                    qrScanLauncher.launch(scanOptions)
                                                },
                                                modifier = Modifier.size(32.dp)
                                            ) {
                                                Icon(
                                                    Icons.Default.QrCodeScanner,
                                                    contentDescription = "Scan with Camera",
                                                    tint = TerminalCyan,
                                                    modifier = Modifier.size(18.dp)
                                                )
                                            }

                                            IconButton(
                                                onClick = {
                                                    qrPhotoPickerLauncher.launch("image/*")
                                                },
                                                modifier = Modifier.size(32.dp)
                                            ) {
                                                Icon(
                                                    Icons.Default.PhotoLibrary,
                                                    contentDescription = "Scan from Photo or Screenshot",
                                                    tint = TerminalCyan,
                                                    modifier = Modifier.size(18.dp)
                                                )
                                            }

                                            if (onNavigateToSettings != null) {
                                                TextButton(
                                                    onClick = onNavigateToSettings,
                                                    contentPadding = PaddingValues(horizontal = 8.dp, vertical = 2.dp)
                                                ) {
                                                    Icon(Icons.Default.Settings, contentDescription = null, tint = TerminalCyan, modifier = Modifier.size(14.dp))
                                                    Spacer(modifier = Modifier.width(4.dp))
                                                    Text("Settings", fontFamily = FontFamily.Monospace, fontSize = 11.sp, color = TerminalCyan)
                                                }
                                            }
                                        }
                                    }

                                    // PROTOCOL SELECTOR ROW
                                    FlowRow(
                                        modifier = Modifier.fillMaxWidth(),
                                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                                        verticalArrangement = Arrangement.spacedBy(4.dp)
                                    ) {
                                        listOf(
                                            "ftp" to "FTP",
                                            "sftp" to "SFTP",
                                            "smb" to "SMB",
                                            "webdav" to "WebDAV"
                                        ).forEach { (protoKey, protoLabel) ->
                                            val isSelected = protocol == protoKey
                                            FilterChip(
                                                selected = isSelected,
                                                onClick = {
                                                    viewModel.setProtocol(protoKey)
                                                },
                                                label = {
                                                    Text(
                                                        protoLabel,
                                                        fontFamily = FontFamily.Monospace,
                                                        fontSize = 11.sp,
                                                        fontWeight = if (isSelected) FontWeight.Bold else FontWeight.Normal
                                                    )
                                                },
                                                shape = RoundedCornerShape(4.dp),
                                                colors = FilterChipDefaults.filterChipColors(
                                                    selectedContainerColor = TerminalGreenContainer,
                                                    selectedLabelColor = TerminalGreen,
                                                    containerColor = TerminalSurfaceVariant,
                                                    labelColor = TerminalTextDim
                                                ),
                                                border = FilterChipDefaults.filterChipBorder(
                                                    enabled = true,
                                                    selected = isSelected,
                                                    borderColor = TerminalBorder,
                                                    selectedBorderColor = TerminalGreen
                                                )
                                            )
                                        }
                                    }

                                    // Host & Port Row
                                    Row(
                                        modifier = Modifier.fillMaxWidth(),
                                        horizontalArrangement = Arrangement.spacedBy(10.dp)
                                    ) {
                                        OutlinedTextField(
                                            value = host,
                                            onValueChange = { viewModel.setHost(it) },
                                            label = { Text("Server Host / IP", fontFamily = FontFamily.Monospace, fontSize = 12.sp) },
                                            textStyle = LocalTextStyle.current.copy(fontFamily = FontFamily.Monospace, fontSize = 13.sp),
                                            colors = OutlinedTextFieldDefaults.colors(
                                                focusedBorderColor = TerminalCyan,
                                                unfocusedBorderColor = TerminalBorder,
                                                focusedLabelColor = TerminalCyan,
                                                unfocusedLabelColor = TerminalTextDim,
                                                focusedTextColor = TerminalText,
                                                unfocusedTextColor = TerminalText
                                            ),
                                            singleLine = true,
                                            modifier = Modifier.weight(2.2f)
                                        )

                                        OutlinedTextField(
                                            value = port,
                                            onValueChange = { viewModel.setPort(it) },
                                            label = { Text("Port", fontFamily = FontFamily.Monospace, fontSize = 12.sp) },
                                            textStyle = LocalTextStyle.current.copy(fontFamily = FontFamily.Monospace, fontSize = 13.sp),
                                            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                                            colors = OutlinedTextFieldDefaults.colors(
                                                focusedBorderColor = TerminalCyan,
                                                unfocusedBorderColor = TerminalBorder,
                                                focusedLabelColor = TerminalCyan,
                                                unfocusedLabelColor = TerminalTextDim,
                                                focusedTextColor = TerminalText,
                                                unfocusedTextColor = TerminalText
                                            ),
                                            singleLine = true,
                                            modifier = Modifier.weight(1f)
                                        )
                                    }

                                    // PROTOCOL-SPECIFIC FIELDS
                                    when (protocol) {
                                        "smb" -> {
                                            OutlinedTextField(
                                                value = shareName,
                                                onValueChange = { viewModel.setShareName(it) },
                                                label = { Text("SMB Share Name (e.g. share)", fontFamily = FontFamily.Monospace, fontSize = 12.sp) },
                                                placeholder = { Text("share", fontFamily = FontFamily.Monospace, fontSize = 12.sp, color = TerminalTextDim) },
                                                textStyle = LocalTextStyle.current.copy(fontFamily = FontFamily.Monospace, fontSize = 13.sp),
                                                colors = OutlinedTextFieldDefaults.colors(
                                                    focusedBorderColor = TerminalCyan,
                                                    unfocusedBorderColor = TerminalBorder,
                                                    focusedLabelColor = TerminalCyan,
                                                    unfocusedLabelColor = TerminalTextDim,
                                                    focusedTextColor = TerminalText,
                                                    unfocusedTextColor = TerminalText
                                                ),
                                                singleLine = true,
                                                modifier = Modifier.fillMaxWidth()
                                            )
                                        }
                                        "webdav" -> {
                                            OutlinedTextField(
                                                value = webdavPath,
                                                onValueChange = { viewModel.setWebdavPath(it) },
                                                label = { Text("WebDAV Path Prefix (e.g. /webdav)", fontFamily = FontFamily.Monospace, fontSize = 12.sp) },
                                                placeholder = { Text("/webdav", fontFamily = FontFamily.Monospace, fontSize = 12.sp, color = TerminalTextDim) },
                                                textStyle = LocalTextStyle.current.copy(fontFamily = FontFamily.Monospace, fontSize = 13.sp),
                                                colors = OutlinedTextFieldDefaults.colors(
                                                    focusedBorderColor = TerminalCyan,
                                                    unfocusedBorderColor = TerminalBorder,
                                                    focusedLabelColor = TerminalCyan,
                                                    unfocusedLabelColor = TerminalTextDim,
                                                    focusedTextColor = TerminalText,
                                                    unfocusedTextColor = TerminalText
                                                ),
                                                singleLine = true,
                                                modifier = Modifier.fillMaxWidth()
                                            )
                                        }
                                    }

                                    // Username & Password Row
                                    Row(
                                        modifier = Modifier.fillMaxWidth(),
                                        horizontalArrangement = Arrangement.spacedBy(10.dp)
                                    ) {
                                        OutlinedTextField(
                                            value = username,
                                            onValueChange = { viewModel.setUsername(it) },
                                            label = { Text("Username", fontFamily = FontFamily.Monospace, fontSize = 12.sp) },
                                            textStyle = LocalTextStyle.current.copy(fontFamily = FontFamily.Monospace, fontSize = 13.sp),
                                            colors = OutlinedTextFieldDefaults.colors(
                                                focusedBorderColor = TerminalCyan,
                                                unfocusedBorderColor = TerminalBorder,
                                                focusedLabelColor = TerminalCyan,
                                                unfocusedLabelColor = TerminalTextDim,
                                                focusedTextColor = TerminalText,
                                                unfocusedTextColor = TerminalText
                                            ),
                                            singleLine = true,
                                            modifier = Modifier.weight(1f)
                                        )

                                        var pwVisible by remember { mutableStateOf(false) }
                                        OutlinedTextField(
                                            value = password,
                                            onValueChange = { viewModel.setPassword(it) },
                                            label = { Text("Password", fontFamily = FontFamily.Monospace, fontSize = 12.sp) },
                                            textStyle = LocalTextStyle.current.copy(fontFamily = FontFamily.Monospace, fontSize = 13.sp),
                                            visualTransformation = if (pwVisible) VisualTransformation.None else PasswordVisualTransformation(),
                                            trailingIcon = {
                                                IconButton(onClick = { pwVisible = !pwVisible }) {
                                                    Icon(
                                                        if (pwVisible) Icons.Default.Visibility else Icons.Default.VisibilityOff,
                                                        contentDescription = null,
                                                        tint = TerminalTextDim,
                                                        modifier = Modifier.size(16.dp)
                                                    )
                                                }
                                            },
                                            colors = OutlinedTextFieldDefaults.colors(
                                                focusedBorderColor = TerminalCyan,
                                                unfocusedBorderColor = TerminalBorder,
                                                focusedLabelColor = TerminalCyan,
                                                unfocusedLabelColor = TerminalTextDim,
                                                focusedTextColor = TerminalText,
                                                unfocusedTextColor = TerminalText
                                            ),
                                            singleLine = true,
                                            modifier = Modifier.weight(1f)
                                        )
                                    }

                                    // Error Message Box
                                    if (connectionError != null) {
                                        Surface(
                                            color = TerminalSurfaceVariant,
                                            border = BorderStroke(1.dp, TerminalRed),
                                            shape = RoundedCornerShape(4.dp),
                                            modifier = Modifier.fillMaxWidth()
                                        ) {
                                            Row(
                                                modifier = Modifier.padding(10.dp),
                                                verticalAlignment = Alignment.CenterVertically,
                                                horizontalArrangement = Arrangement.spacedBy(8.dp)
                                            ) {
                                                Icon(Icons.Default.Error, contentDescription = null, tint = TerminalRed, modifier = Modifier.size(16.dp))
                                                Text(
                                                    text = connectionError!!,
                                                    color = TerminalRed,
                                                    fontFamily = FontFamily.Monospace,
                                                    fontSize = 11.sp,
                                                    modifier = Modifier.weight(1f)
                                                )
                                                IconButton(
                                                    onClick = { viewModel.clearMessages() },
                                                    modifier = Modifier.size(22.dp)
                                                ) {
                                                    Icon(Icons.Default.Close, contentDescription = "Dismiss", tint = TerminalTextDim, modifier = Modifier.size(14.dp))
                                                }
                                            }
                                        }
                                    }

                                    // Action Buttons: Save Profile + Connect
                                    Row(
                                        modifier = Modifier.fillMaxWidth(),
                                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                                    ) {
                                        OutlinedButton(
                                            onClick = {
                                                profileNameInput = "$host (${protocol.uppercase()})"
                                                saveAsNewProfile = activeProfileId == null
                                                showProfileSaveDialog = true
                                            },
                                            colors = ButtonDefaults.outlinedButtonColors(contentColor = TerminalCyan),
                                            border = BorderStroke(1.dp, TerminalBorder),
                                            shape = RoundedCornerShape(6.dp),
                                            modifier = Modifier.weight(1f)
                                        ) {
                                            Icon(Icons.Default.BookmarkAdd, contentDescription = null, modifier = Modifier.size(16.dp))
                                            Spacer(modifier = Modifier.width(4.dp))
                                            Text("Save Profile", fontFamily = FontFamily.Monospace, fontSize = 12.sp)
                                        }

                                        Button(
                                            onClick = { viewModel.connect() },
                                            enabled = !isConnecting,
                                            colors = ButtonDefaults.buttonColors(
                                                containerColor = TerminalGreen,
                                                contentColor = TerminalOnGreen,
                                                disabledContainerColor = TerminalSurfaceVariant,
                                                disabledContentColor = TerminalTextDim
                                            ),
                                            shape = RoundedCornerShape(6.dp),
                                            modifier = Modifier.weight(1.3f)
                                        ) {
                                            if (isConnecting) {
                                                CircularProgressIndicator(
                                                    modifier = Modifier.size(14.dp),
                                                    color = TerminalCyan,
                                                    strokeWidth = 2.dp
                                                )
                                                Spacer(modifier = Modifier.width(6.dp))
                                                Text(
                                                    "Connecting...",
                                                    fontFamily = FontFamily.Monospace,
                                                    fontWeight = FontWeight.Bold,
                                                    fontSize = 12.sp
                                                )
                                            } else {
                                                Icon(
                                                    Icons.Default.PlayArrow,
                                                    contentDescription = null,
                                                    modifier = Modifier.size(16.dp)
                                                )
                                                Spacer(modifier = Modifier.width(6.dp))
                                                Text(
                                                    "Connect ${protocol.uppercase()}",
                                                    fontFamily = FontFamily.Monospace,
                                                    fontWeight = FontWeight.Bold,
                                                    fontSize = 13.sp
                                                )
                                            }
                                        }
                                    }
                                }
                            }

                        }

                        // NEARBY LAN SERVERS CARD (GoShare + Standard mDNS + WSD SMB)
                        item {
                            Card(
                                shape = RoundedCornerShape(8.dp),
                                border = BorderStroke(1.dp, TerminalBorder),
                                colors = CardDefaults.cardColors(containerColor = TerminalSurface),
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                Column(
                                    modifier = Modifier.padding(16.dp),
                                    verticalArrangement = Arrangement.spacedBy(10.dp)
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
                                            Icon(
                                                Icons.Default.WifiTethering,
                                                contentDescription = null,
                                                tint = TerminalCyan,
                                                modifier = Modifier.size(20.dp)
                                            )
                                            Text(
                                                text = "02. Nearby LAN Servers",
                                                fontWeight = FontWeight.Bold,
                                                fontSize = 15.sp,
                                                fontFamily = FontFamily.Monospace,
                                                color = TerminalText
                                            )
                                            if (discoveredDevices.isNotEmpty()) {
                                                Surface(
                                                    color = TerminalGreenContainer,
                                                    shape = RoundedCornerShape(4.dp),
                                                    border = BorderStroke(0.5.dp, TerminalGreen)
                                                ) {
                                                    Text(
                                                        text = "${discoveredDevices.size}",
                                                        fontSize = 10.sp,
                                                        fontWeight = FontWeight.Bold,
                                                        fontFamily = FontFamily.Monospace,
                                                        color = TerminalGreen,
                                                        modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp)
                                                    )
                                                }
                                            }
                                        }

                                        Row(
                                            verticalAlignment = Alignment.CenterVertically,
                                            horizontalArrangement = Arrangement.spacedBy(4.dp)
                                        ) {
                                            if (isScanningLan) {
                                                CircularProgressIndicator(
                                                    modifier = Modifier.size(14.dp),
                                                    color = TerminalCyan,
                                                    strokeWidth = 2.dp
                                                )
                                            }
                                            IconButton(
                                                onClick = { viewModel.rescanLanDiscovery(context) },
                                                modifier = Modifier.size(28.dp)
                                            ) {
                                                Icon(
                                                    Icons.Default.Refresh,
                                                    contentDescription = "Rescan LAN",
                                                    tint = TerminalCyan,
                                                    modifier = Modifier.size(16.dp)
                                                )
                                            }
                                        }
                                    }

                                    if (discoveredDevices.isEmpty()) {
                                        Surface(
                                            color = TerminalBlack,
                                            shape = RoundedCornerShape(4.dp),
                                            border = BorderStroke(0.5.dp, TerminalBorder),
                                            modifier = Modifier.fillMaxWidth()
                                        ) {
                                            Box(
                                                modifier = Modifier.padding(14.dp),
                                                contentAlignment = Alignment.Center
                                            ) {
                                                Text(
                                                    text = "Scanning LAN for GoShare, SMB, SFTP, FTP & WebDAV servers...",
                                                    color = TerminalTextDim,
                                                    fontFamily = FontFamily.Monospace,
                                                    fontSize = 11.sp
                                                )
                                            }
                                        }
                                    } else {
                                        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                            discoveredDevices.forEach { device: DiscoveredDevice ->
                                                Surface(
                                                    color = TerminalBlack,
                                                    shape = RoundedCornerShape(4.dp),
                                                    border = BorderStroke(
                                                        0.5.dp,
                                                        if (device.isGoShare) TerminalGreen else TerminalBorder
                                                    ),
                                                    modifier = Modifier
                                                        .fillMaxWidth()
                                                        .clickable {
                                                            viewModel.applyDiscoveredDevice(device, autoConnect = false)
                                                            Toast.makeText(
                                                                context,
                                                                "Loaded ${device.deviceName}",
                                                                Toast.LENGTH_SHORT
                                                            ).show()
                                                        }
                                                ) {
                                                    Row(
                                                        modifier = Modifier
                                                            .fillMaxWidth()
                                                            .padding(10.dp),
                                                        verticalAlignment = Alignment.CenterVertically,
                                                        horizontalArrangement = Arrangement.SpaceBetween
                                                    ) {
                                                        Column(modifier = Modifier.weight(1f)) {
                                                            Row(
                                                                verticalAlignment = Alignment.CenterVertically,
                                                                horizontalArrangement = Arrangement.spacedBy(6.dp)
                                                            ) {
                                                                Surface(
                                                                    color = TerminalSurfaceVariant,
                                                                    shape = RoundedCornerShape(3.dp)
                                                                ) {
                                                                    Text(
                                                                        text = device.protocol.uppercase(),
                                                                        fontFamily = FontFamily.Monospace,
                                                                        fontWeight = FontWeight.Bold,
                                                                        fontSize = 9.sp,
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
                                                                    shape = RoundedCornerShape(3.dp)
                                                                ) {
                                                                    Text(
                                                                        text = device.source,
                                                                        fontFamily = FontFamily.Monospace,
                                                                        fontSize = 8.sp,
                                                                        fontWeight = FontWeight.Bold,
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
                                                                color = TerminalTextDim
                                                            )
                                                        }

                                                        IconButton(
                                                            onClick = {
                                                                viewModel.applyDiscoveredDevice(device, autoConnect = true)
                                                            },
                                                            modifier = Modifier.size(30.dp)
                                                        ) {
                                                            Icon(
                                                                Icons.Default.PlayArrow,
                                                                contentDescription = "Connect",
                                                                tint = TerminalGreen,
                                                                modifier = Modifier.size(18.dp)
                                                            )
                                                        }
                                                    }
                                                }
                                            }
                                        }
                                    }
                                }
                            }
                        }

                        item {
                            // SAVED SERVER PROFILES CARD
                            Card(
                                shape = RoundedCornerShape(8.dp),
                                border = BorderStroke(1.dp, TerminalBorder),
                                colors = CardDefaults.cardColors(containerColor = TerminalSurface),
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                Column(
                                    modifier = Modifier.padding(16.dp),
                                    verticalArrangement = Arrangement.spacedBy(10.dp)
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
                                            Icon(
                                                Icons.Default.Computer,
                                                contentDescription = null,
                                                tint = TerminalCyan,
                                                modifier = Modifier.size(20.dp)
                                            )
                                            Text(
                                                text = "03. Saved Profiles",
                                                fontWeight = FontWeight.Bold,
                                                fontSize = 15.sp,
                                                fontFamily = FontFamily.Monospace,
                                                color = TerminalText
                                            )
                                            if (clientProfiles.isNotEmpty()) {
                                                Surface(
                                                    color = TerminalSurfaceVariant,
                                                    shape = RoundedCornerShape(4.dp),
                                                    border = BorderStroke(0.5.dp, TerminalBorder)
                                                ) {
                                                    Text(
                                                        text = "${clientProfiles.size}",
                                                        fontSize = 10.sp,
                                                        fontWeight = FontWeight.Bold,
                                                        fontFamily = FontFamily.Monospace,
                                                        color = TerminalCyan,
                                                        modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp)
                                                    )
                                                }
                                            }
                                        }
                                    }

                                    if (clientProfiles.isEmpty()) {
                                        Surface(
                                            color = TerminalBlack,
                                            shape = RoundedCornerShape(4.dp),
                                            border = BorderStroke(0.5.dp, TerminalBorder),
                                            modifier = Modifier.fillMaxWidth()
                                        ) {
                                            Box(
                                                modifier = Modifier.padding(16.dp),
                                                contentAlignment = Alignment.Center
                                            ) {
                                                Text(
                                                    text = "No saved profiles yet.\nEnter connection details above and tap 'Save Profile'.",
                                                    color = TerminalTextDim,
                                                    fontFamily = FontFamily.Monospace,
                                                    fontSize = 11.sp
                                                )
                                            }
                                        }
                                    } else {
                                        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                            clientProfiles.forEach { profile ->
                                                Surface(
                                                    color = TerminalBlack,
                                                    shape = RoundedCornerShape(4.dp),
                                                    border = BorderStroke(0.5.dp, TerminalBorder),
                                                    modifier = Modifier
                                                        .fillMaxWidth()
                                                        .clickable { viewModel.loadProfile(profile) }
                                                ) {
                                                    Row(
                                                        modifier = Modifier
                                                            .fillMaxWidth()
                                                            .padding(10.dp),
                                                        verticalAlignment = Alignment.CenterVertically,
                                                        horizontalArrangement = Arrangement.SpaceBetween
                                                    ) {
                                                        Column(modifier = Modifier.weight(1f)) {
                                                            Row(
                                                                verticalAlignment = Alignment.CenterVertically,
                                                                horizontalArrangement = Arrangement.spacedBy(6.dp)
                                                            ) {
                                                                Surface(
                                                                    color = TerminalSurfaceVariant,
                                                                    shape = RoundedCornerShape(3.dp)
                                                                ) {
                                                                    Text(
                                                                        text = profile.protocol.uppercase(),
                                                                        fontFamily = FontFamily.Monospace,
                                                                        fontWeight = FontWeight.Bold,
                                                                        fontSize = 9.sp,
                                                                        color = TerminalGreen,
                                                                        modifier = Modifier.padding(horizontal = 4.dp, vertical = 1.dp)
                                                                    )
                                                                }
                                                                Text(
                                                                    text = profile.name,
                                                                    fontWeight = FontWeight.Bold,
                                                                    fontFamily = FontFamily.Monospace,
                                                                    fontSize = 13.sp,
                                                                    color = TerminalText
                                                                )
                                                            }
                                                            val extraDetail = when (profile.protocol) {
                                                                "smb" -> " • Share: ${profile.shareName}"
                                                                "webdav" -> " • Path: ${profile.webdavPath}"
                                                                else -> ""
                                                            }
                                                            Text(
                                                                text = "${profile.username}@${profile.host}:${profile.port}$extraDetail",
                                                                fontFamily = FontFamily.Monospace,
                                                                fontSize = 11.sp,
                                                                color = TerminalTextDim
                                                            )
                                                        }

                                                        Row(verticalAlignment = Alignment.CenterVertically) {
                                                            IconButton(
                                                                onClick = {
                                                                    viewModel.loadProfile(profile)
                                                                    viewModel.connect()
                                                                },
                                                                modifier = Modifier.size(30.dp)
                                                            ) {
                                                                Icon(Icons.Default.PlayArrow, contentDescription = "Connect", tint = TerminalGreen, modifier = Modifier.size(18.dp))
                                                            }
                                                            IconButton(
                                                                onClick = { viewModel.deleteProfile(profile.id) },
                                                                modifier = Modifier.size(30.dp)
                                                            ) {
                                                                Icon(Icons.Default.DeleteOutline, contentDescription = "Delete", tint = TerminalTextDim, modifier = Modifier.size(16.dp))
                                                            }
                                                        }
                                                    }
                                                }
                                            }
                                        }
                                    }
                                }
                            }
                        }

                        if (remoteBookmarks.isNotEmpty()) {
                            item {
                                Card(
                                    shape = RoundedCornerShape(8.dp),
                                    border = BorderStroke(1.dp, TerminalBorder),
                                    colors = CardDefaults.cardColors(containerColor = TerminalSurface),
                                    modifier = Modifier.fillMaxWidth()
                                ) {
                                    Column(
                                        modifier = Modifier.padding(16.dp),
                                        verticalArrangement = Arrangement.spacedBy(10.dp)
                                    ) {
                                        Row(
                                            verticalAlignment = Alignment.CenterVertically,
                                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                                        ) {
                                            Icon(
                                                Icons.Default.Star,
                                                contentDescription = null,
                                                tint = TerminalAmber,
                                                modifier = Modifier.size(20.dp)
                                            )
                                            Text(
                                                text = "04. Pinned Folder Bookmarks",
                                                fontWeight = FontWeight.Bold,
                                                fontSize = 15.sp,
                                                fontFamily = FontFamily.Monospace,
                                                color = TerminalText
                                            )
                                        }

                                        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                            remoteBookmarks.forEach { bm: RemoteBookmark ->
                                                Surface(
                                                    color = TerminalBlack,
                                                    shape = RoundedCornerShape(4.dp),
                                                    border = BorderStroke(0.5.dp, TerminalBorder),
                                                    modifier = Modifier
                                                        .fillMaxWidth()
                                                        .clickable { viewModel.jumpToBookmark(bm) }
                                                ) {
                                                    Row(
                                                        modifier = Modifier
                                                            .fillMaxWidth()
                                                            .padding(10.dp),
                                                        verticalAlignment = Alignment.CenterVertically,
                                                        horizontalArrangement = Arrangement.SpaceBetween
                                                    ) {
                                                        Column(modifier = Modifier.weight(1f)) {
                                                            Row(
                                                                verticalAlignment = Alignment.CenterVertically,
                                                                horizontalArrangement = Arrangement.spacedBy(6.dp)
                                                            ) {
                                                                Surface(
                                                                    color = TerminalSurfaceVariant,
                                                                    shape = RoundedCornerShape(3.dp)
                                                                ) {
                                                                    Text(
                                                                        text = bm.protocol.uppercase(),
                                                                        fontFamily = FontFamily.Monospace,
                                                                        fontWeight = FontWeight.Bold,
                                                                        fontSize = 9.sp,
                                                                        color = TerminalAmber,
                                                                        modifier = Modifier.padding(horizontal = 4.dp, vertical = 1.dp)
                                                                    )
                                                                }
                                                                Text(
                                                                    text = bm.label,
                                                                    fontWeight = FontWeight.Bold,
                                                                    fontFamily = FontFamily.Monospace,
                                                                    fontSize = 13.sp,
                                                                    color = TerminalText,
                                                                    maxLines = 1,
                                                                    overflow = TextOverflow.Ellipsis
                                                                )
                                                            }
                                                            Text(
                                                                text = "${bm.host}:${bm.port} • ${bm.remotePath}",
                                                                fontFamily = FontFamily.Monospace,
                                                                fontSize = 11.sp,
                                                                color = TerminalCyan,
                                                                maxLines = 1,
                                                                overflow = TextOverflow.Ellipsis
                                                            )
                                                        }

                                                        Row(verticalAlignment = Alignment.CenterVertically) {
                                                            IconButton(
                                                                onClick = { viewModel.jumpToBookmark(bm) },
                                                                modifier = Modifier.size(30.dp)
                                                            ) {
                                                                Icon(
                                                                    Icons.Default.PlayArrow,
                                                                    contentDescription = "Open Bookmark",
                                                                    tint = TerminalGreen,
                                                                    modifier = Modifier.size(18.dp)
                                                                )
                                                            }
                                                            IconButton(
                                                                onClick = { viewModel.deleteBookmark(bm.id) },
                                                                modifier = Modifier.size(30.dp)
                                                            ) {
                                                                Icon(
                                                                    Icons.Default.DeleteOutline,
                                                                    contentDescription = "Remove Bookmark",
                                                                    tint = TerminalTextDim,
                                                                    modifier = Modifier.size(16.dp)
                                                                )
                                                            }
                                                        }
                                                    }
                                                }
                                            }
                                        }
                                    }
                                }
                            }
                        }
                    } else {
                        // CONNECTED TOP STATUS & NAVIGATION CARD
                        item {
                            Card(
                                shape = RoundedCornerShape(8.dp),
                                border = BorderStroke(1.dp, TerminalGreen),
                                colors = CardDefaults.cardColors(containerColor = TerminalSurface),
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(12.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.SpaceBetween
                                ) {
                                    Row(
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                                        modifier = Modifier.weight(1f)
                                    ) {
                                        Surface(
                                            color = TerminalGreenContainer,
                                            shape = RoundedCornerShape(4.dp),
                                            border = BorderStroke(1.dp, TerminalGreen)
                                        ) {
                                            Text(
                                                text = " CONNECTED ",
                                                fontFamily = FontFamily.Monospace,
                                                fontWeight = FontWeight.Bold,
                                                fontSize = 10.sp,
                                                color = TerminalGreen,
                                                modifier = Modifier.padding(horizontal = 4.dp, vertical = 2.dp)
                                            )
                                        }
                                        Column {
                                            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                                                Surface(
                                                    color = TerminalSurfaceVariant,
                                                    shape = RoundedCornerShape(3.dp)
                                                ) {
                                                    Text(
                                                        text = protocol.uppercase(),
                                                        fontFamily = FontFamily.Monospace,
                                                        fontSize = 9.sp,
                                                        fontWeight = FontWeight.Bold,
                                                        color = TerminalCyan,
                                                        modifier = Modifier.padding(horizontal = 4.dp, vertical = 1.dp)
                                                    )
                                                }
                                                Text(
                                                    text = "$host:$port",
                                                    fontFamily = FontFamily.Monospace,
                                                    fontWeight = FontWeight.Bold,
                                                    fontSize = 13.sp,
                                                    color = TerminalText
                                                )
                                            }
                                            val extraInfo = when (protocol) {
                                                "smb" -> " • Share: \\\\$shareName"
                                                "webdav" -> " • Prefix: $webdavPath"
                                                else -> ""
                                            }
                                            Text(
                                                text = "User: ${username.ifEmpty { "anonymous" }}$extraInfo",
                                                fontFamily = FontFamily.Monospace,
                                                fontSize = 10.sp,
                                                color = TerminalTextDim
                                            )
                                        }
                                    }

                                    Row(
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(4.dp)
                                    ) {
                                        Button(
                                            onClick = { viewModel.disconnect() },
                                            colors = ButtonDefaults.buttonColors(
                                                containerColor = TerminalRedDim,
                                                contentColor = Color.White
                                            ),
                                            shape = RoundedCornerShape(4.dp),
                                            contentPadding = PaddingValues(horizontal = 8.dp, vertical = 2.dp),
                                            modifier = Modifier.height(28.dp)
                                        ) {
                                            Text(
                                                "Disconnect",
                                                fontFamily = FontFamily.Monospace,
                                                fontSize = 11.sp,
                                                fontWeight = FontWeight.Bold
                                            )
                                        }
                                    }
                                }
                            }
                        }

                        // CONNECTED ERROR / STATUS FEEDBACK BANNER
                        if (connectionError != null || statusMessage != null) {
                            item {
                                ClientFeedbackBanners(
                                    errorMessage = connectionError,
                                    statusMessage = statusMessage,
                                    onDismiss = { viewModel.clearMessages() }
                                )
                            }
                        }

                        // EXPLORER TOOLBAR & BREADCRUMB CARD
                        item {
                            Card(
                                shape = RoundedCornerShape(8.dp),
                                border = BorderStroke(1.dp, TerminalBorder),
                                colors = CardDefaults.cardColors(containerColor = TerminalSurface),
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                Column(
                                    modifier = Modifier.padding(12.dp),
                                    verticalArrangement = Arrangement.spacedBy(8.dp)
                                ) {
                                    // Row 1: Home / Up + Clickable Breadcrumb Bar
                                    Row(
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(4.dp),
                                        modifier = Modifier.fillMaxWidth()
                                    ) {
                                        IconButton(
                                            onClick = { viewModel.navigateToPath("/") },
                                            enabled = currentPath != "/" && currentPath.isNotEmpty(),
                                            modifier = Modifier.size(28.dp)
                                        ) {
                                            Icon(
                                                Icons.Default.Home,
                                                contentDescription = "Root",
                                                tint = if (currentPath != "/" && currentPath.isNotEmpty()) TerminalCyan else TerminalTextDim,
                                                modifier = Modifier.size(16.dp)
                                            )
                                        }
                                        IconButton(
                                            onClick = { viewModel.navigateUp() },
                                            enabled = currentPath != "/" && currentPath.isNotEmpty(),
                                            modifier = Modifier.size(28.dp)
                                        ) {
                                            Icon(
                                                Icons.Default.ArrowUpward,
                                                contentDescription = "Up",
                                                tint = if (currentPath != "/" && currentPath.isNotEmpty()) TerminalCyan else TerminalTextDim,
                                                modifier = Modifier.size(16.dp)
                                            )
                                        }

                                        val segments = remember(currentPath) {
                                            currentPath.trim('/').split('/').filter { it.isNotEmpty() }
                                        }
                                        Surface(
                                            color = TerminalBlack,
                                            shape = RoundedCornerShape(4.dp),
                                            border = BorderStroke(0.5.dp, TerminalBorder),
                                            modifier = Modifier.weight(1f)
                                        ) {
                                            Row(
                                                modifier = Modifier
                                                    .fillMaxWidth()
                                                    .horizontalScroll(rememberScrollState())
                                                    .padding(horizontal = 8.dp, vertical = 6.dp),
                                                verticalAlignment = Alignment.CenterVertically
                                            ) {
                                                Text(
                                                    text = "/",
                                                    fontFamily = FontFamily.Monospace,
                                                    fontWeight = FontWeight.Bold,
                                                    fontSize = 12.sp,
                                                    color = if (segments.isEmpty()) TerminalGreen else TerminalCyan,
                                                    modifier = Modifier.clickable { viewModel.navigateToPath("/") }
                                                )
                                                segments.forEachIndexed { idx, seg ->
                                                    Text(
                                                        text = " › ",
                                                        fontFamily = FontFamily.Monospace,
                                                        fontSize = 11.sp,
                                                        color = TerminalTextDim
                                                    )
                                                    val target = "/" + segments.take(idx + 1).joinToString("/")
                                                    val isLast = idx == segments.lastIndex
                                                    Text(
                                                        text = seg,
                                                        fontFamily = FontFamily.Monospace,
                                                        fontWeight = if (isLast) FontWeight.Bold else FontWeight.Normal,
                                                        fontSize = 12.sp,
                                                        color = if (isLast) TerminalGreen else TerminalCyan,
                                                        modifier = Modifier.clickable(enabled = !isLast) {
                                                            viewModel.navigateToPath(target)
                                                        }
                                                    )
                                                }
                                            }
                                        }
                                    }

                                    // Row 2: Explorer Action Strip (clean spacing, never cramps path)
                                    Row(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .horizontalScroll(rememberScrollState()),
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                                    ) {
                                        ExplorerActionButton(
                                            icon = Icons.Default.Refresh,
                                            label = "Refresh",
                                            tint = TerminalCyan,
                                            onClick = { viewModel.refreshCurrentDirectory() }
                                        )
                                        ExplorerActionButton(
                                            icon = if (isCurrentPathBookmarked) Icons.Default.Star else Icons.Default.StarBorder,
                                            label = if (isCurrentPathBookmarked) "Pinned" else "Pin",
                                            tint = if (isCurrentPathBookmarked) TerminalAmber else TerminalTextDim,
                                            highlighted = isCurrentPathBookmarked,
                                            onClick = { viewModel.toggleBookmarkCurrentFolder() }
                                        )
                                        Box {
                                            ExplorerActionButton(
                                                icon = Icons.AutoMirrored.Filled.Sort,
                                                label = sortOrder.name.replace("_", " ").lowercase().replaceFirstChar { it.uppercase() },
                                                tint = TerminalCyan,
                                                onClick = { showSortMenu = true }
                                            )
                                            DropdownMenu(
                                                expanded = showSortMenu,
                                                onDismissRequest = { showSortMenu = false },
                                                modifier = Modifier.background(TerminalSurfaceVariant)
                                            ) {
                                                FileSortOrder.entries.forEach { order ->
                                                    DropdownMenuItem(
                                                        text = {
                                                            Text(
                                                                text = order.label,
                                                                fontFamily = FontFamily.Monospace,
                                                                fontSize = 12.sp,
                                                                fontWeight = if (sortOrder == order) FontWeight.Bold else FontWeight.Normal,
                                                                color = if (sortOrder == order) TerminalCyan else TerminalText
                                                            )
                                                        },
                                                        trailingIcon = if (sortOrder == order) {
                                                            {
                                                                Icon(
                                                                    Icons.Default.Check,
                                                                    contentDescription = null,
                                                                    tint = TerminalGreen,
                                                                    modifier = Modifier.size(15.dp)
                                                                )
                                                            }
                                                        } else null,
                                                        onClick = {
                                                            viewModel.setSortOrder(order)
                                                            showSortMenu = false
                                                        }
                                                    )
                                                }
                                            }
                                        }
                                        ExplorerActionButton(
                                            icon = if (clientSettings.showHiddenFiles) Icons.Default.Visibility else Icons.Default.VisibilityOff,
                                            label = "Hidden",
                                            tint = if (clientSettings.showHiddenFiles) TerminalCyan else TerminalTextDim,
                                            highlighted = clientSettings.showHiddenFiles,
                                            onClick = { viewModel.toggleShowHiddenFiles() }
                                        )
                                        ExplorerActionButton(
                                            icon = Icons.Default.Checklist,
                                            label = if (isSelectionMode) "Selecting" else "Select",
                                            tint = if (isSelectionMode) TerminalGreen else TerminalCyan,
                                            highlighted = isSelectionMode,
                                            onClick = { viewModel.toggleSelectionMode() }
                                        )
                                        ExplorerActionButton(
                                            icon = Icons.Default.CreateNewFolder,
                                            label = "New Dir",
                                            tint = TerminalCyan,
                                            onClick = {
                                                newFolderName = ""
                                                newFolderError = null
                                                showNewFolderDialog = true
                                            }
                                        )
                                        ExplorerActionButton(
                                            icon = Icons.Default.UploadFile,
                                            label = "Upload",
                                            tint = TerminalGreen,
                                            onClick = { uploadFileLauncher.launch(arrayOf("*/*")) }
                                        )
                                        ExplorerActionButton(
                                            icon = Icons.Default.DriveFolderUpload,
                                            label = "Folder",
                                            tint = TerminalGreen,
                                            onClick = { uploadFolderLauncher.launch(null) }
                                        )
                                    }

                                    // Multi-Selection Batch Action Bar
                                    if (isSelectionMode) {
                                        Surface(
                                            color = TerminalBlack,
                                            shape = RoundedCornerShape(6.dp),
                                            border = BorderStroke(1.dp, TerminalCyan),
                                            modifier = Modifier.fillMaxWidth()
                                        ) {
                                            Row(
                                                modifier = Modifier
                                                    .fillMaxWidth()
                                                    .padding(horizontal = 8.dp, vertical = 6.dp),
                                                verticalAlignment = Alignment.CenterVertically,
                                                horizontalArrangement = Arrangement.SpaceBetween
                                            ) {
                                                Text(
                                                    text = "${selectedItems.size} selected",
                                                    fontFamily = FontFamily.Monospace,
                                                    fontWeight = FontWeight.Bold,
                                                    fontSize = 11.sp,
                                                    color = TerminalCyan
                                                )
                                                Row(
                                                    verticalAlignment = Alignment.CenterVertically,
                                                    horizontalArrangement = Arrangement.spacedBy(4.dp)
                                                ) {
                                                    TextButton(
                                                        onClick = {
                                                            if (selectedItems.size >= displayedFiles.size && displayedFiles.isNotEmpty()) {
                                                                viewModel.clearSelection()
                                                            } else {
                                                                viewModel.selectAll()
                                                            }
                                                        },
                                                        contentPadding = PaddingValues(horizontal = 6.dp, vertical = 2.dp)
                                                    ) {
                                                        Text(
                                                            text = if (selectedItems.size >= displayedFiles.size && displayedFiles.isNotEmpty()) "None" else "All",
                                                            fontFamily = FontFamily.Monospace,
                                                            fontSize = 10.sp,
                                                            color = TerminalCyan
                                                        )
                                                    }
                                                    IconButton(
                                                        onClick = { viewModel.enqueueSelectedForDownload(context) },
                                                        enabled = selectedItems.isNotEmpty(),
                                                        modifier = Modifier.size(28.dp)
                                                    ) {
                                                        Icon(
                                                            Icons.Default.Download,
                                                            contentDescription = "Download Selected",
                                                            tint = if (selectedItems.isNotEmpty()) TerminalGreen else TerminalTextDim,
                                                            modifier = Modifier.size(17.dp)
                                                        )
                                                    }
                                                    IconButton(
                                                        onClick = { showBatchDeleteConfirm = true },
                                                        enabled = selectedItems.isNotEmpty(),
                                                        modifier = Modifier.size(28.dp)
                                                    ) {
                                                        Icon(
                                                            Icons.Default.Delete,
                                                            contentDescription = "Delete Selected",
                                                            tint = if (selectedItems.isNotEmpty()) TerminalRed else TerminalTextDim,
                                                            modifier = Modifier.size(17.dp)
                                                        )
                                                    }
                                                    IconButton(
                                                        onClick = { viewModel.clearSelection() },
                                                        modifier = Modifier.size(28.dp)
                                                    ) {
                                                        Icon(
                                                            Icons.Default.Close,
                                                            contentDescription = "Exit Selection",
                                                            tint = TerminalTextDim,
                                                            modifier = Modifier.size(16.dp)
                                                        )
                                                    }
                                                }
                                            }
                                        }
                                    }

                                    // Bookmarks Quick Jump Bar for Current Server
                                    if (currentServerBookmarks.isNotEmpty()) {
                                        Row(
                                            modifier = Modifier
                                                .fillMaxWidth()
                                                .horizontalScroll(rememberScrollState()),
                                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                                            verticalAlignment = Alignment.CenterVertically
                                        ) {
                                            Icon(
                                                Icons.Default.Star,
                                                contentDescription = null,
                                                tint = TerminalAmber,
                                                modifier = Modifier.size(13.dp)
                                            )
                                            currentServerBookmarks.forEach { bm ->
                                                val isActivePath = currentPath.trimEnd('/').ifEmpty { "/" } == bm.remotePath.trimEnd('/').ifEmpty { "/" }
                                                Surface(
                                                    color = if (isActivePath) TerminalGreenContainer else TerminalBlack,
                                                    shape = RoundedCornerShape(4.dp),
                                                    border = BorderStroke(0.5.dp, if (isActivePath) TerminalGreen else TerminalBorder),
                                                    modifier = Modifier.clickable { viewModel.jumpToBookmark(bm) }
                                                ) {
                                                    Text(
                                                        text = bm.label,
                                                        fontFamily = FontFamily.Monospace,
                                                        fontSize = 10.sp,
                                                        fontWeight = if (isActivePath) FontWeight.Bold else FontWeight.Normal,
                                                        color = if (isActivePath) TerminalGreen else TerminalCyan,
                                                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp)
                                                    )
                                                }
                                            }
                                        }
                                    }

                                    // Filter / Search Input
                                    OutlinedTextField(
                                        value = searchQuery,
                                        onValueChange = { viewModel.setSearchQuery(it) },
                                        placeholder = { Text("Filter files in directory...", fontFamily = FontFamily.Monospace, fontSize = 11.sp, color = TerminalTextDim) },
                                        leadingIcon = { Icon(Icons.Default.Search, contentDescription = null, tint = TerminalTextDim, modifier = Modifier.size(16.dp)) },
                                        trailingIcon = {
                                            if (searchQuery.isNotEmpty()) {
                                                IconButton(onClick = { viewModel.setSearchQuery("") }, modifier = Modifier.size(24.dp)) {
                                                    Icon(Icons.Default.Close, contentDescription = null, tint = TerminalTextDim, modifier = Modifier.size(14.dp))
                                                }
                                            }
                                        },
                                        textStyle = LocalTextStyle.current.copy(fontFamily = FontFamily.Monospace, fontSize = 12.sp),
                                        colors = OutlinedTextFieldDefaults.colors(
                                            focusedBorderColor = TerminalCyan,
                                            unfocusedBorderColor = TerminalBorder,
                                            focusedTextColor = TerminalText,
                                            unfocusedTextColor = TerminalText
                                        ),
                                        singleLine = true,
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .height(44.dp)
                                    )

                                    if (isLoading || isLoadingPreview || isFetchingProperties) {
                                        LinearProgressIndicator(
                                            modifier = Modifier
                                                .fillMaxWidth()
                                                .height(2.dp),
                                            color = TerminalCyan,
                                            trackColor = TerminalBlack
                                        )
                                    }
                                }
                            }
                        }

                        // FILE LISTING ITEMS
                        if (displayedFiles.isEmpty()) {
                            item {
                                Surface(
                                    color = TerminalSurface,
                                    shape = RoundedCornerShape(8.dp),
                                    border = BorderStroke(1.dp, TerminalBorder),
                                    modifier = Modifier.fillMaxWidth()
                                ) {
                                    Box(
                                        modifier = Modifier.padding(32.dp),
                                        contentAlignment = Alignment.Center
                                    ) {
                                        Text(
                                            text = if (searchQuery.isNotEmpty()) "No files matching '$searchQuery'" else "Folder is empty",
                                            fontFamily = FontFamily.Monospace,
                                            fontSize = 12.sp,
                                            color = TerminalTextDim
                                        )
                                    }
                                }
                            }
                        } else {
                            itemsIndexed(displayedFiles, key = { idx, item -> "${idx}_${item.isDirectory}_${item.name}" }) { _, file ->
                                val mediaType = if (file.isDirectory) PreviewMediaType.OTHER else viewModel.classifyMediaType(file.name)
                                val isRowSelected = selectedItems.contains(file.name)
                                Card(
                                    shape = RoundedCornerShape(6.dp),
                                    border = BorderStroke(
                                        if (isRowSelected) 1.dp else 0.5.dp,
                                        if (isRowSelected) TerminalCyan else TerminalBorder
                                    ),
                                    colors = CardDefaults.cardColors(
                                        containerColor = if (isRowSelected) TerminalSurfaceVariant else TerminalSurface
                                    ),
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .combinedClickable(
                                            onClick = {
                                                if (isSelectionMode) {
                                                    viewModel.toggleSelectItem(file.name)
                                                } else if (file.isDirectory) {
                                                    viewModel.changeDirectory(file.name)
                                                } else if (mediaType != PreviewMediaType.OTHER) {
                                                    viewModel.openOrPreviewFile(context, file)
                                                } else {
                                                    viewModel.queueDownload(file)
                                                    Toast.makeText(context, "Added '${file.name}' to Transfer Queue", Toast.LENGTH_SHORT).show()
                                                }
                                            },
                                            onLongClick = {
                                                viewModel.toggleSelectItem(file.name)
                                            }
                                        )
                                ) {
                                    Row(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .padding(horizontal = 12.dp, vertical = 8.dp),
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.SpaceBetween
                                    ) {
                                        Row(
                                            verticalAlignment = Alignment.CenterVertically,
                                            horizontalArrangement = Arrangement.spacedBy(10.dp),
                                            modifier = Modifier.weight(1f)
                                        ) {
                                            val (itemIcon, itemTint) = when {
                                                file.isDirectory -> Icons.Default.Folder to TerminalAmber
                                                mediaType == PreviewMediaType.IMAGE -> Icons.Default.Image to TerminalGreen
                                                mediaType == PreviewMediaType.AUDIO -> Icons.Default.MusicNote to TerminalCyan
                                                mediaType == PreviewMediaType.VIDEO -> Icons.Default.Movie to TerminalAmber
                                                mediaType == PreviewMediaType.TEXT -> Icons.Default.Description to TerminalCyan
                                                else -> Icons.AutoMirrored.Filled.InsertDriveFile to TerminalCyan
                                            }
                                            Icon(
                                                imageVector = itemIcon,
                                                contentDescription = null,
                                                tint = itemTint,
                                                modifier = Modifier.size(20.dp)
                                            )
                                            Column(modifier = Modifier.weight(1f)) {
                                                Text(
                                                    text = file.name,
                                                    fontFamily = FontFamily.Monospace,
                                                    fontWeight = if (file.isDirectory) FontWeight.Bold else FontWeight.Normal,
                                                    fontSize = 13.sp,
                                                    color = TerminalText,
                                                    maxLines = 1,
                                                    overflow = TextOverflow.Ellipsis
                                                )
                                                Row(
                                                    verticalAlignment = Alignment.CenterVertically,
                                                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                                                ) {
                                                    Text(
                                                        text = if (file.isDirectory) "Directory" else file.formattedSize(),
                                                        fontFamily = FontFamily.Monospace,
                                                        fontSize = 10.sp,
                                                        color = TerminalTextDim
                                                    )
                                                    if (file.formattedDate().isNotEmpty()) {
                                                        Text(
                                                            text = "• ${file.formattedDate()}",
                                                            fontFamily = FontFamily.Monospace,
                                                            fontSize = 10.sp,
                                                            color = TerminalTextDim
                                                        )
                                                    }
                                                }
                                            }
                                        }

                                        Row(verticalAlignment = Alignment.CenterVertically) {
                                            if (isSelectionMode) {
                                                Checkbox(
                                                    checked = isRowSelected,
                                                    onCheckedChange = { viewModel.toggleSelectItem(file.name) },
                                                    colors = CheckboxDefaults.colors(
                                                        checkedColor = TerminalCyan,
                                                        uncheckedColor = TerminalTextDim,
                                                        checkmarkColor = TerminalBlack
                                                    ),
                                                    modifier = Modifier.size(28.dp)
                                                )
                                            } else {
                                            if (!file.isDirectory) {
                                                IconButton(
                                                    onClick = {
                                                        viewModel.queueDownload(file)
                                                        Toast.makeText(context, "Queued '${file.name}' for download", Toast.LENGTH_SHORT).show()
                                                    },
                                                    modifier = Modifier.size(30.dp)
                                                ) {
                                                    Icon(Icons.Default.Download, contentDescription = "Download", tint = TerminalGreen, modifier = Modifier.size(16.dp))
                                                }
                                            }

                                            Box {
                                                IconButton(
                                                    onClick = { selectedItemForMenu = file },
                                                    modifier = Modifier.size(30.dp)
                                                ) {
                                                    Icon(Icons.Default.MoreVert, contentDescription = "Options", tint = TerminalTextDim, modifier = Modifier.size(16.dp))
                                                }

                                                DropdownMenu(
                                                    expanded = selectedItemForMenu == file,
                                                    onDismissRequest = { selectedItemForMenu = null },
                                                    modifier = Modifier.background(TerminalSurfaceVariant)
                                                ) {
                                                    if (file.isDirectory) {
                                                        DropdownMenuItem(
                                                            text = {
                                                                Text("Download Complete Folder", fontFamily = FontFamily.Monospace, fontSize = 12.sp, color = TerminalText)
                                                            },
                                                            leadingIcon = {
                                                                Icon(Icons.Default.Download, contentDescription = null, tint = TerminalGreen, modifier = Modifier.size(16.dp))
                                                            },
                                                            onClick = {
                                                                val folderName = file.name
                                                                selectedItemForMenu = null
                                                                viewModel.downloadCompleteFolder(folderName)
                                                                Toast.makeText(context, "Scanning & downloading complete folder '$folderName'...", Toast.LENGTH_SHORT).show()
                                                            }
                                                        )

                                                        DropdownMenuItem(
                                                            text = {
                                                                Text("Download as ZIP", fontFamily = FontFamily.Monospace, fontSize = 12.sp, color = TerminalText)
                                                            },
                                                            leadingIcon = {
                                                                Icon(Icons.Default.Archive, contentDescription = null, tint = TerminalCyan, modifier = Modifier.size(16.dp))
                                                            },
                                                            onClick = {
                                                                val folderName = file.name
                                                                selectedItemForMenu = null
                                                                viewModel.downloadFolderAsZip(folderName)
                                                                Toast.makeText(context, "Streaming '$folderName' as ZIP archive...", Toast.LENGTH_SHORT).show()
                                                            }
                                                        )

                                                        DropdownMenuItem(
                                                            text = {
                                                                Text("Folder Properties / Info", fontFamily = FontFamily.Monospace, fontSize = 12.sp, color = TerminalText)
                                                            },
                                                            leadingIcon = {
                                                                Icon(Icons.Default.Info, contentDescription = null, tint = TerminalCyan, modifier = Modifier.size(16.dp))
                                                            },
                                                            onClick = {
                                                                val folderName = file.name
                                                                selectedItemForMenu = null
                                                                isFetchingProperties = true
                                                                viewModel.fetchFolderProperties(folderName) { props ->
                                                                    isFetchingProperties = false
                                                                    folderPropertiesItem = props
                                                                }
                                                            }
                                                        )

                                                        DropdownMenuItem(
                                                            text = {
                                                                Text("Queue All Files Inside", fontFamily = FontFamily.Monospace, fontSize = 12.sp, color = TerminalText)
                                                            },
                                                            leadingIcon = {
                                                                Icon(Icons.AutoMirrored.Filled.PlaylistAdd, contentDescription = null, tint = TerminalCyan, modifier = Modifier.size(16.dp))
                                                            },
                                                            onClick = {
                                                                val folderName = file.name
                                                                selectedItemForMenu = null
                                                                viewModel.queueFilesInFolder(folderName)
                                                                Toast.makeText(context, "Scanning & queuing files in '$folderName'...", Toast.LENGTH_SHORT).show()
                                                            }
                                                        )

                                                        HorizontalDivider(thickness = 0.5.dp, color = TerminalBorder)
                                                    } else {
                                                        if (mediaType != PreviewMediaType.OTHER) {
                                                            DropdownMenuItem(
                                                                text = {
                                                                    Text(
                                                                        if (mediaType == PreviewMediaType.VIDEO) "Stream Video" else "Preview / Stream",
                                                                        fontFamily = FontFamily.Monospace,
                                                                        fontSize = 12.sp,
                                                                        color = TerminalCyan
                                                                    )
                                                                },
                                                                leadingIcon = {
                                                                    Icon(Icons.Default.PlayCircleOutline, contentDescription = null, tint = TerminalCyan, modifier = Modifier.size(16.dp))
                                                                },
                                                                onClick = {
                                                                    selectedItemForMenu = null
                                                                    viewModel.openOrPreviewFile(context, file)
                                                                }
                                                            )
                                                        }

                                                        DropdownMenuItem(
                                                            text = {
                                                                Text("Download File", fontFamily = FontFamily.Monospace, fontSize = 12.sp, color = TerminalGreen)
                                                            },
                                                            leadingIcon = {
                                                                Icon(Icons.Default.Download, contentDescription = null, tint = TerminalGreen, modifier = Modifier.size(16.dp))
                                                            },
                                                            onClick = {
                                                                selectedItemForMenu = null
                                                                viewModel.queueDownload(file)
                                                                Toast.makeText(context, "Queued '${file.name}' for download", Toast.LENGTH_SHORT).show()
                                                            }
                                                        )

                                                        HorizontalDivider(thickness = 0.5.dp, color = TerminalBorder)
                                                    }

                                                    DropdownMenuItem(
                                                        text = {
                                                            Text("Copy Remote Path", fontFamily = FontFamily.Monospace, fontSize = 12.sp, color = TerminalText)
                                                        },
                                                        leadingIcon = {
                                                            Icon(Icons.Default.ContentCopy, contentDescription = null, tint = TerminalCyan, modifier = Modifier.size(16.dp))
                                                        },
                                                        onClick = {
                                                            val fullPath = viewModel.copyRemotePath(file.name)
                                                            selectedItemForMenu = null
                                                            val cb = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                                                            cb.setPrimaryClip(ClipData.newPlainText("Remote Path", fullPath))
                                                            Toast.makeText(context, "Copied remote path", Toast.LENGTH_SHORT).show()
                                                        }
                                                    )

                                                    DropdownMenuItem(
                                                        text = {
                                                            Text(if (file.isDirectory) "Rename Folder" else "Rename File", fontFamily = FontFamily.Monospace, fontSize = 12.sp, color = TerminalText)
                                                        },
                                                        leadingIcon = {
                                                            Icon(Icons.Default.DriveFileRenameOutline, contentDescription = null, tint = TerminalCyan, modifier = Modifier.size(16.dp))
                                                        },
                                                        onClick = {
                                                            itemToRename = file
                                                            newRenameName = file.name
                                                            renameError = null
                                                            selectedItemForMenu = null
                                                        }
                                                    )

                                                    HorizontalDivider(thickness = 0.5.dp, color = TerminalBorder)

                                                    DropdownMenuItem(
                                                        text = {
                                                            Text(if (file.isDirectory) "Delete Folder" else "Delete File", fontFamily = FontFamily.Monospace, fontSize = 12.sp, color = TerminalRed)
                                                        },
                                                        leadingIcon = {
                                                            Icon(Icons.Default.Delete, contentDescription = null, tint = TerminalRed, modifier = Modifier.size(16.dp))
                                                        },
                                                        onClick = {
                                                            itemToDelete = file
                                                            selectedItemForMenu = null
                                                        }
                                                    )
                                                }
                                            }
                                            }
                                        }
                                    }
                                }
                            }
                        }

                        // ACTIVE QUEUE PROGRESS BANNER
                        if (isQueueRunning || transferProgress != null) {
                            item {
                                Surface(
                                    color = TerminalSurfaceVariant,
                                    shape = RoundedCornerShape(8.dp),
                                    border = BorderStroke(1.dp, TerminalCyan),
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .clickable { clientSubTab = 1 }
                                ) {
                                    Row(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .padding(10.dp),
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.SpaceBetween
                                    ) {
                                        Row(
                                            verticalAlignment = Alignment.CenterVertically,
                                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                                            modifier = Modifier.weight(1f)
                                        ) {
                                            CircularProgressIndicator(
                                                modifier = Modifier.size(16.dp),
                                                color = TerminalCyan,
                                                strokeWidth = 2.dp
                                            )
                                            Text(
                                                text = "Active: ${currentTransferFileName ?: "Processing queue..."}",
                                                fontFamily = FontFamily.Monospace,
                                                fontSize = 11.sp,
                                                color = TerminalText,
                                                maxLines = 1,
                                                overflow = TextOverflow.Ellipsis
                                            )
                                        }

                                        Row(verticalAlignment = Alignment.CenterVertically) {
                                            if (transferProgress != null) {
                                                Text(
                                                    text = "${(transferProgress!! * 100).toInt()}%",
                                                    fontFamily = FontFamily.Monospace,
                                                    fontWeight = FontWeight.Bold,
                                                    fontSize = 11.sp,
                                                    color = TerminalCyan
                                                )
                                                Spacer(modifier = Modifier.width(6.dp))
                                            }
                                            Text(
                                                text = "View Manager",
                                                fontFamily = FontFamily.Monospace,
                                                fontSize = 11.sp,
                                                fontWeight = FontWeight.Bold,
                                                color = TerminalCyan
                                            )
                                        }
                                    }
                                }
                            }
                        }

                    }

                    // Client Activity Logs Card (visible both before connecting & while connected)
                    item {
                        LogViewerCard(
                            title = "Client Activity Logs",
                            logs = logs,
                            isLive = isConnected,
                            liveEmptyText = "Connected to server. Ready for file transfers.",
                            idleEmptyText = "Not connected. Enter connection details and connect.",
                            conciseSubtitle = "Filtering folder navigation, clipboard & internal protocol traces",
                            onClearLogs = { viewModel.clearLogs() },
                            colorMapper = { line -> getStandardLogColor(line) }
                        )
                    }
                }

            }
        }

        // TAB 1: Transfer Queue Manager View
        if (clientSubTab == 1) {
            Column(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth()
                    .padding(14.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                if (connectionError != null || statusMessage != null) {
                    ClientFeedbackBanners(
                        errorMessage = connectionError,
                        statusMessage = statusMessage,
                        onDismiss = { viewModel.clearMessages() }
                    )
                }
                // Transfer Manager Top Card
                Card(
                    shape = RoundedCornerShape(8.dp),
                    border = BorderStroke(1.dp, TerminalBorder),
                    colors = CardDefaults.cardColors(containerColor = TerminalSurface),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column(
                        modifier = Modifier.padding(14.dp),
                        verticalArrangement = Arrangement.spacedBy(10.dp)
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
                                Icon(
                                    Icons.Default.Sync,
                                    contentDescription = null,
                                    tint = if (isQueueRunning) TerminalGreen else TerminalCyan,
                                    modifier = Modifier.size(20.dp)
                                )
                                Text(
                                    text = "Transfer Manager",
                                    fontWeight = FontWeight.Bold,
                                    fontFamily = FontFamily.Monospace,
                                    fontSize = 15.sp,
                                    color = TerminalText
                                )
                            }

                            // Status pill
                            val queuedCount = transferQueue.count { it.status == QueueStatus.QUEUED }
                            Surface(
                                shape = RoundedCornerShape(4.dp),
                                color = when {
                                    isQueueRunning -> TerminalGreenContainer
                                    transferQueue.isNotEmpty() && queuedCount == 0 -> TerminalSurfaceVariant
                                    else -> TerminalBlack
                                },
                                border = BorderStroke(
                                    1.dp,
                                    if (isQueueRunning) TerminalGreen else TerminalBorder
                                )
                            ) {
                                Text(
                                    text = when {
                                        isQueueRunning -> "Running"
                                        transferQueue.isNotEmpty() && queuedCount == 0 -> "Finished"
                                        else -> "Idle"
                                    },
                                    fontFamily = FontFamily.Monospace,
                                    fontWeight = FontWeight.Bold,
                                    fontSize = 11.sp,
                                    color = if (isQueueRunning) TerminalGreen else TerminalTextDim,
                                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp)
                                )
                            }
                        }

                        // Storage Destination Pill
                        Surface(
                            color = TerminalBlack,
                            shape = RoundedCornerShape(4.dp),
                            border = BorderStroke(0.5.dp, TerminalBorder),
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable { downloadFolderPicker.launch(null) }
                        ) {
                            Row(
                                modifier = Modifier.padding(horizontal = 10.dp, vertical = 8.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.SpaceBetween
                            ) {
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                                    modifier = Modifier.weight(1f)
                                ) {
                                    Icon(
                                        Icons.Default.FolderSpecial,
                                        contentDescription = null,
                                        tint = TerminalAmber,
                                        modifier = Modifier.size(16.dp)
                                    )
                                    Text(
                                        text = "Target: $downloadFolderDisplayName",
                                        fontSize = 11.sp,
                                        fontFamily = FontFamily.Monospace,
                                        color = TerminalTextDim,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                }
                                Text(
                                    text = "Change",
                                    fontFamily = FontFamily.Monospace,
                                    fontSize = 11.sp,
                                    fontWeight = FontWeight.Bold,
                                    color = TerminalCyan
                                )
                            }
                        }

                        // Conflict Policy Quick Chips
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            Text(
                                text = "Conflict:",
                                fontFamily = FontFamily.Monospace,
                                fontSize = 10.sp,
                                color = TerminalTextDim
                            )
                            Row(
                                modifier = Modifier
                                    .weight(1f)
                                    .horizontalScroll(rememberScrollState()),
                                horizontalArrangement = Arrangement.spacedBy(4.dp)
                            ) {
                                ConflictPolicy.entries.forEach { policy ->
                                    val isSel = clientSettings.conflictPolicy == policy
                                    Surface(
                                        color = if (isSel) TerminalGreenContainer else TerminalBlack,
                                        shape = RoundedCornerShape(4.dp),
                                        border = BorderStroke(0.5.dp, if (isSel) TerminalGreen else TerminalBorder),
                                        modifier = Modifier.clickable { viewModel.setConflictPolicy(policy) }
                                    ) {
                                        Text(
                                            text = policy.label,
                                            fontFamily = FontFamily.Monospace,
                                            fontSize = 10.sp,
                                            fontWeight = if (isSel) FontWeight.Bold else FontWeight.Normal,
                                            color = if (isSel) TerminalGreen else TerminalTextDim,
                                            modifier = Modifier.padding(horizontal = 7.dp, vertical = 3.dp)
                                        )
                                    }
                                }
                            }
                        }
                    }
                }

                // ACTIVE TRANSFER CARD
                if (currentTransferFileName != null || transferProgress != null || isQueueRunning) {
                    Card(
                        shape = RoundedCornerShape(8.dp),
                        border = BorderStroke(1.dp, TerminalCyan),
                        colors = CardDefaults.cardColors(containerColor = TerminalSurfaceVariant),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Column(
                            modifier = Modifier.padding(12.dp),
                            verticalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.SpaceBetween,
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                                    modifier = Modifier.weight(1f)
                                ) {
                                    Icon(
                                        if (isUploading) Icons.Default.CloudUpload else Icons.Default.CloudDownload,
                                        contentDescription = null,
                                        tint = TerminalCyan,
                                        modifier = Modifier.size(16.dp)
                                    )
                                    Text(
                                        text = currentTransferFileName ?: "Processing queue...",
                                        fontWeight = FontWeight.Bold,
                                        fontFamily = FontFamily.Monospace,
                                        fontSize = 12.sp,
                                        color = TerminalText,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                }
                                Text(
                                    text = "${((transferProgress ?: 0f) * 100).toInt()}%",
                                    fontFamily = FontFamily.Monospace,
                                    fontWeight = FontWeight.Bold,
                                    fontSize = 12.sp,
                                    color = TerminalGreen
                                )
                            }

                            LinearProgressIndicator(
                                progress = { transferProgress ?: 0f },
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .height(4.dp),
                                color = TerminalGreen,
                                trackColor = TerminalBlack
                            )
                        }
                    }
                }

                // UPLOAD ACTIONS ROW
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    OutlinedButton(
                        onClick = { uploadFileLauncher.launch(arrayOf("*/*")) },
                        shape = RoundedCornerShape(4.dp),
                        border = BorderStroke(1.dp, TerminalCyan),
                        colors = ButtonDefaults.outlinedButtonColors(contentColor = TerminalCyan),
                        modifier = Modifier
                            .weight(1f)
                            .height(36.dp),
                        contentPadding = PaddingValues(horizontal = 8.dp)
                    ) {
                        Icon(Icons.Default.UploadFile, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(modifier = Modifier.width(4.dp))
                        Text("Upload Files", fontFamily = FontFamily.Monospace, fontSize = 11.sp)
                    }
                    OutlinedButton(
                        onClick = { uploadFolderLauncher.launch(null) },
                        shape = RoundedCornerShape(4.dp),
                        border = BorderStroke(1.dp, TerminalCyan),
                        colors = ButtonDefaults.outlinedButtonColors(contentColor = TerminalCyan),
                        modifier = Modifier
                            .weight(1f)
                            .height(36.dp),
                        contentPadding = PaddingValues(horizontal = 8.dp)
                    ) {
                        Icon(Icons.Default.DriveFolderUpload, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(modifier = Modifier.width(4.dp))
                        Text("Upload Folder", fontFamily = FontFamily.Monospace, fontSize = 11.sp)
                    }
                }

                // QUEUE CONTROLS & FILTER CHIPS ROW
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Row(
                        modifier = Modifier
                            .weight(1f)
                            .horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                        QueueFilter.values().forEach { filter ->
                            val isSel = selectedFilter == filter
                            val count = when (filter) {
                                QueueFilter.ALL -> transferQueue.size
                                QueueFilter.QUEUED -> transferQueue.count { it.status == QueueStatus.QUEUED }
                                QueueFilter.PAUSED -> transferQueue.count { it.status == QueueStatus.PAUSED }
                                QueueFilter.DOWNLOADING -> transferQueue.count { it.status == QueueStatus.DOWNLOADING }
                                QueueFilter.UPLOADING -> transferQueue.count { it.status == QueueStatus.UPLOADING }
                                QueueFilter.COMPLETED -> transferQueue.count { it.status == QueueStatus.COMPLETED }
                                QueueFilter.FAILED -> transferQueue.count { it.status == QueueStatus.FAILED }
                                QueueFilter.UPLOADS -> transferQueue.count { it.isUpload }
                                QueueFilter.DOWNLOADS -> transferQueue.count { !it.isUpload }
                            }
                            FilterChip(
                                selected = isSel,
                                onClick = { viewModel.setQueueFilter(filter) },
                                label = {
                                    Text(
                                        "${filter.name.lowercase().replaceFirstChar { it.uppercase() }} ($count)",
                                        fontFamily = FontFamily.Monospace,
                                        fontSize = 10.sp
                                    )
                                },
                                shape = RoundedCornerShape(4.dp),
                                colors = FilterChipDefaults.filterChipColors(
                                    selectedContainerColor = TerminalSurfaceVariant,
                                    selectedLabelColor = TerminalCyan,
                                    containerColor = TerminalBlack,
                                    labelColor = TerminalTextDim
                                ),
                                border = FilterChipDefaults.filterChipBorder(
                                    enabled = true,
                                    selected = isSel,
                                    borderColor = TerminalBorder,
                                    selectedBorderColor = TerminalCyan
                                )
                            )
                        }
                    }

                    Spacer(modifier = Modifier.width(6.dp))

                    Row(horizontalArrangement = Arrangement.spacedBy(2.dp)) {
                        IconButton(
                            onClick = {
                                if (isQueueRunning) viewModel.pauseQueue()
                                else viewModel.startQueue()
                            },
                            modifier = Modifier.size(32.dp)
                        ) {
                            Icon(
                                if (isQueueRunning) Icons.Default.Pause else Icons.Default.PlayArrow,
                                contentDescription = if (isQueueRunning) "Pause Queue" else "Start Queue",
                                tint = if (isQueueRunning) TerminalAmber else TerminalGreen,
                                modifier = Modifier.size(18.dp)
                            )
                        }

                        IconButton(
                            onClick = { viewModel.retryFailedTransfers() },
                            modifier = Modifier.size(32.dp)
                        ) {
                            Icon(
                                Icons.Default.Refresh,
                                contentDescription = "Retry Failed",
                                tint = TerminalCyan,
                                modifier = Modifier.size(18.dp)
                            )
                        }

                        IconButton(
                            onClick = { viewModel.clearFinishedTransfers() },
                            modifier = Modifier.size(32.dp)
                        ) {
                            Icon(
                                Icons.Default.DeleteSweep,
                                contentDescription = "Clear Finished",
                                tint = TerminalTextDim,
                                modifier = Modifier.size(18.dp)
                            )
                        }

                        IconButton(
                            onClick = {
                                if (isQueueRunning || transferQueue.any { it.status != QueueStatus.COMPLETED }) {
                                    showCancelQueueConfirm = true
                                } else {
                                    viewModel.cancelQueue()
                                }
                            },
                            enabled = transferQueue.isNotEmpty(),
                            modifier = Modifier.size(32.dp)
                        ) {
                            Icon(
                                Icons.Default.Cancel,
                                contentDescription = "Cancel & Clear All",
                                tint = if (transferQueue.isNotEmpty()) TerminalRed else TerminalTextDim,
                                modifier = Modifier.size(18.dp)
                            )
                        }
                    }
                }

                // QUEUED ITEMS LIST
                val filteredList: List<TransferQueueItem> = remember(transferQueue, selectedFilter) {
                    when (selectedFilter) {
                        QueueFilter.ALL -> transferQueue
                        QueueFilter.QUEUED -> transferQueue.filter { it.status == QueueStatus.QUEUED }
                        QueueFilter.PAUSED -> transferQueue.filter { it.status == QueueStatus.PAUSED }
                        QueueFilter.DOWNLOADING -> transferQueue.filter { it.status == QueueStatus.DOWNLOADING }
                        QueueFilter.UPLOADING -> transferQueue.filter { it.status == QueueStatus.UPLOADING }
                        QueueFilter.COMPLETED -> transferQueue.filter { it.status == QueueStatus.COMPLETED }
                        QueueFilter.FAILED -> transferQueue.filter { it.status == QueueStatus.FAILED }
                        QueueFilter.UPLOADS -> transferQueue.filter { it.isUpload }
                        QueueFilter.DOWNLOADS -> transferQueue.filter { !it.isUpload }
                    }
                }

                Card(
                    shape = RoundedCornerShape(8.dp),
                    border = BorderStroke(1.dp, TerminalBorder),
                    colors = CardDefaults.cardColors(containerColor = TerminalSurface),
                    modifier = Modifier
                        .fillMaxWidth()
                        .weight(1f)
                ) {
                    if (filteredList.isEmpty()) {
                        Box(
                            modifier = Modifier
                                .fillMaxSize()
                                .padding(24.dp),
                            contentAlignment = Alignment.Center
                        ) {
                            Column(
                                horizontalAlignment = Alignment.CenterHorizontally,
                                verticalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                Icon(
                                    Icons.Default.CloudQueue,
                                    contentDescription = null,
                                    tint = TerminalTextDim,
                                    modifier = Modifier.size(36.dp)
                                )
                                Text(
                                    text = if (transferQueue.isEmpty()) "No files in transfer queue" else "No files match '${selectedFilter.name}'",
                                    fontFamily = FontFamily.Monospace,
                                    fontSize = 12.sp,
                                    color = TerminalTextDim
                                )
                                if (transferQueue.isEmpty()) {
                                    Button(
                                        onClick = { clientSubTab = 0 },
                                        colors = ButtonDefaults.buttonColors(
                                            containerColor = TerminalCyan,
                                            contentColor = TerminalBlack
                                        ),
                                        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 4.dp),
                                        modifier = Modifier.height(30.dp)
                                    ) {
                                        Text(
                                            "Go to Explorer",
                                            fontFamily = FontFamily.Monospace,
                                            fontSize = 11.sp,
                                            fontWeight = FontWeight.Bold
                                        )
                                    }
                                }
                            }
                        }
                    } else {
                        LazyColumn(
                            modifier = Modifier.fillMaxSize(),
                            contentPadding = PaddingValues(vertical = 4.dp)
                        ) {
                            items(filteredList, key = { it.id }) { qItem: TransferQueueItem ->
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(horizontal = 10.dp, vertical = 6.dp)
                                        .background(TerminalBlack, RoundedCornerShape(4.dp))
                                        .border(0.5.dp, TerminalBorder, RoundedCornerShape(4.dp))
                                        .padding(horizontal = 10.dp, vertical = 8.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.SpaceBetween
                                ) {
                                    Row(
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                                        modifier = Modifier.weight(1f)
                                    ) {
                                        Surface(
                                            shape = RoundedCornerShape(4.dp),
                                            color = TerminalSurfaceVariant,
                                            modifier = Modifier.size(30.dp)
                                        ) {
                                            Box(contentAlignment = Alignment.Center) {
                                                Icon(
                                                    imageVector = if (qItem.isUpload) Icons.Default.ArrowUpward else Icons.Default.ArrowDownward,
                                                    contentDescription = null,
                                                    tint = if (qItem.isUpload) TerminalGreen else TerminalCyan,
                                                    modifier = Modifier.size(16.dp)
                                                )
                                            }
                                        }

                                        Column(modifier = Modifier.weight(1f)) {
                                            Text(
                                                text = qItem.item.name,
                                                fontWeight = FontWeight.SemiBold,
                                                fontFamily = FontFamily.Monospace,
                                                fontSize = 12.sp,
                                                color = TerminalText,
                                                maxLines = 1,
                                                overflow = TextOverflow.Ellipsis
                                            )
                                            if (qItem.remotePath.isNotEmpty() && qItem.remotePath != qItem.item.name) {
                                                Text(
                                                    text = qItem.remotePath,
                                                    fontSize = 9.sp,
                                                    fontFamily = FontFamily.Monospace,
                                                    color = TerminalTextDim,
                                                    maxLines = 1,
                                                    overflow = TextOverflow.Ellipsis
                                                )
                                            }
                                            Row(verticalAlignment = Alignment.CenterVertically) {
                                                val sizeLabel = if (qItem.bytesTransferred > 0 && qItem.totalBytes > 0 && qItem.status != QueueStatus.COMPLETED) {
                                                    "${formatBytesHuman(qItem.bytesTransferred)} / ${formatBytesHuman(qItem.totalBytes)}"
                                                } else {
                                                    qItem.item.formattedSize()
                                                }
                                                Text(
                                                    text = sizeLabel,
                                                    fontSize = 10.sp,
                                                    fontFamily = FontFamily.Monospace,
                                                    color = TerminalTextDim
                                                )
                                                Spacer(modifier = Modifier.width(6.dp))
                                                Text(
                                                    text = qItem.status.name,
                                                    fontSize = 9.sp,
                                                    fontWeight = FontWeight.Bold,
                                                    fontFamily = FontFamily.Monospace,
                                                    color = when (qItem.status) {
                                                        QueueStatus.COMPLETED -> TerminalGreen
                                                        QueueStatus.FAILED -> TerminalRed
                                                        QueueStatus.DOWNLOADING -> TerminalCyan
                                                        QueueStatus.UPLOADING -> TerminalGreen
                                                        QueueStatus.PAUSED -> TerminalAmber
                                                        QueueStatus.QUEUED -> TerminalTextDim
                                                    }
                                                )
                                                if (qItem.errorMessage != null) {
                                                    Spacer(modifier = Modifier.width(4.dp))
                                                    Text(
                                                        text = "(${qItem.errorMessage})",
                                                        fontSize = 9.sp,
                                                        fontFamily = FontFamily.Monospace,
                                                        color = TerminalRed,
                                                        maxLines = 1,
                                                        overflow = TextOverflow.Ellipsis
                                                    )
                                                }
                                            }
                                            if ((qItem.status == QueueStatus.DOWNLOADING ||
                                                    qItem.status == QueueStatus.UPLOADING ||
                                                    qItem.status == QueueStatus.PAUSED ||
                                                    qItem.status == QueueStatus.FAILED) &&
                                                qItem.totalBytes > 0 && qItem.bytesTransferred > 0
                                            ) {
                                                Spacer(modifier = Modifier.height(4.dp))
                                                val frac = (qItem.bytesTransferred.toFloat() / qItem.totalBytes.toFloat()).coerceIn(0f, 1f)
                                                LinearProgressIndicator(
                                                    progress = { frac },
                                                    modifier = Modifier
                                                        .fillMaxWidth()
                                                        .height(3.dp),
                                                    color = if (qItem.status == QueueStatus.PAUSED) TerminalAmber else TerminalCyan,
                                                    trackColor = TerminalSurfaceVariant
                                                )
                                            }
                                        }
                                    }

                                    Row(verticalAlignment = Alignment.CenterVertically) {
                                        if (qItem.status == QueueStatus.DOWNLOADING ||
                                            qItem.status == QueueStatus.UPLOADING ||
                                            qItem.status == QueueStatus.QUEUED
                                        ) {
                                            IconButton(
                                                onClick = { viewModel.pauseTransferItem(qItem.id) },
                                                modifier = Modifier.size(28.dp)
                                            ) {
                                                Icon(Icons.Default.Pause, contentDescription = "Pause", tint = TerminalAmber, modifier = Modifier.size(15.dp))
                                            }
                                        } else if (qItem.status == QueueStatus.PAUSED || qItem.status == QueueStatus.FAILED) {
                                            IconButton(
                                                onClick = { viewModel.resumeTransferItem(context, qItem.id) },
                                                modifier = Modifier.size(28.dp)
                                            ) {
                                                Icon(Icons.Default.PlayArrow, contentDescription = "Resume", tint = TerminalGreen, modifier = Modifier.size(16.dp))
                                            }
                                        }
                                        IconButton(
                                            onClick = { viewModel.cancelTransferItem(qItem.id) },
                                            modifier = Modifier.size(26.dp)
                                        ) {
                                            Icon(Icons.Default.Close, contentDescription = "Cancel", tint = TerminalTextDim, modifier = Modifier.size(14.dp))
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }

        val activeAudio = audioPlayer
        if (activeAudio != null) {
            AudioMiniPlayerBar(
                state = activeAudio,
                onTogglePlay = { viewModel.toggleAudioPlayPause() },
                onSeek = { viewModel.seekAudioTo(it) },
                onClose = { viewModel.stopAudioPlayer() }
            )
        }
    }

    // NEW FOLDER DIALOG
    if (showNewFolderDialog) {
        AlertDialog(
            onDismissRequest = { showNewFolderDialog = false },
            title = {
                Text("Create New Directory", fontFamily = FontFamily.Monospace, fontWeight = FontWeight.Bold, fontSize = 15.sp)
            },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(
                        value = newFolderName,
                        onValueChange = {
                            newFolderName = it
                            newFolderError = null
                        },
                        label = { Text("Directory Name", fontFamily = FontFamily.Monospace, fontSize = 12.sp) },
                        textStyle = LocalTextStyle.current.copy(fontFamily = FontFamily.Monospace, fontSize = 13.sp),
                        singleLine = true,
                        colors = OutlinedTextFieldDefaults.colors(
                            focusedBorderColor = TerminalCyan,
                            unfocusedBorderColor = TerminalBorder,
                            focusedTextColor = TerminalText,
                            unfocusedTextColor = TerminalText
                        )
                    )
                    if (newFolderError != null) {
                        Text(newFolderError!!, color = TerminalRed, fontFamily = FontFamily.Monospace, fontSize = 11.sp)
                    }
                }
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        val name = newFolderName.trim()
                        if (name.isEmpty()) {
                            newFolderError = "Name cannot be empty"
                        } else {
                            viewModel.makeDirectory(name)
                            showNewFolderDialog = false
                        }
                    }
                ) {
                    Text("Create", fontFamily = FontFamily.Monospace, fontWeight = FontWeight.Bold, color = TerminalGreen)
                }
            },
            dismissButton = {
                TextButton(onClick = { showNewFolderDialog = false }) {
                    Text("Cancel", fontFamily = FontFamily.Monospace, color = TerminalTextDim)
                }
            }
        )
    }

    // RENAME ITEM DIALOG
    val currentItemToRename = itemToRename
    if (currentItemToRename != null) {
        AlertDialog(
            onDismissRequest = { itemToRename = null },
            title = {
                Text(
                    text = if (currentItemToRename.isDirectory) "Rename Folder" else "Rename File",
                    fontFamily = FontFamily.Monospace,
                    fontWeight = FontWeight.Bold,
                    fontSize = 15.sp
                )
            },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        text = "Current: ${currentItemToRename.name}",
                        fontFamily = FontFamily.Monospace,
                        fontSize = 11.sp,
                        color = TerminalTextDim
                    )
                    OutlinedTextField(
                        value = newRenameName,
                        onValueChange = {
                            newRenameName = it
                            renameError = null
                        },
                        label = { Text("New Name", fontFamily = FontFamily.Monospace, fontSize = 12.sp) },
                        textStyle = LocalTextStyle.current.copy(fontFamily = FontFamily.Monospace, fontSize = 13.sp),
                        singleLine = true,
                        colors = OutlinedTextFieldDefaults.colors(
                            focusedBorderColor = TerminalCyan,
                            unfocusedBorderColor = TerminalBorder,
                            focusedTextColor = TerminalText,
                            unfocusedTextColor = TerminalText
                        )
                    )
                    if (renameError != null) {
                        Text(renameError!!, color = TerminalRed, fontFamily = FontFamily.Monospace, fontSize = 11.sp)
                    }
                }
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        val target = itemToRename
                        val trimmed = newRenameName.trim()
                        if (trimmed.isEmpty()) {
                            renameError = "Name cannot be empty"
                        } else if (trimmed == target?.name) {
                            itemToRename = null
                        } else if (target != null) {
                            viewModel.renameItem(target, trimmed)
                            itemToRename = null
                        }
                    }
                ) {
                    Text("Rename", fontFamily = FontFamily.Monospace, fontWeight = FontWeight.Bold, color = TerminalGreen)
                }
            },
            dismissButton = {
                TextButton(onClick = { itemToRename = null }) {
                    Text("Cancel", fontFamily = FontFamily.Monospace, color = TerminalTextDim)
                }
            }
        )
    }

    // FOLDER PROPERTIES DIALOG
    val props = folderPropertiesItem
    if (props != null) {
        AlertDialog(
            onDismissRequest = { folderPropertiesItem = null },
            title = {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Icon(Icons.Default.Folder, contentDescription = null, tint = TerminalAmber, modifier = Modifier.size(20.dp))
                    Text("Folder Properties", fontFamily = FontFamily.Monospace, fontWeight = FontWeight.Bold, fontSize = 15.sp)
                }
            },
            text = {
                Column(
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                    modifier = Modifier.padding(vertical = 4.dp)
                ) {
                    Surface(
                        color = TerminalBlack,
                        shape = RoundedCornerShape(4.dp),
                        border = BorderStroke(0.5.dp, TerminalBorder),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Column(modifier = Modifier.padding(10.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                            Text("Name: ${props.name}", fontFamily = FontFamily.Monospace, fontWeight = FontWeight.Bold, fontSize = 12.sp, color = TerminalText)
                            Text("Remote Path: ${props.path}", fontFamily = FontFamily.Monospace, fontSize = 11.sp, color = TerminalCyan)
                            HorizontalDivider(thickness = 0.5.dp, color = TerminalBorder)
                            Text("Total Size: ${props.formattedSize()}", fontFamily = FontFamily.Monospace, fontSize = 12.sp, color = TerminalGreen)
                            Text("Files Inside: ${props.fileCount}", fontFamily = FontFamily.Monospace, fontSize = 11.sp, color = TerminalText)
                            Text("Directories Inside: ${props.dirCount}", fontFamily = FontFamily.Monospace, fontSize = 11.sp, color = TerminalText)
                            if (props.modTime.isNotEmpty()) {
                                Text("Last Modified: ${props.modTime}", fontFamily = FontFamily.Monospace, fontSize = 11.sp, color = TerminalTextDim)
                            }
                        }
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = { folderPropertiesItem = null }) {
                    Text("Close", fontFamily = FontFamily.Monospace, fontWeight = FontWeight.Bold, color = TerminalCyan)
                }
            }
        )
    }

    // SAVE PROFILE DIALOG
    if (showProfileSaveDialog) {
        AlertDialog(
            onDismissRequest = { showProfileSaveDialog = false },
            title = {
                Text("Save Server Profile", fontFamily = FontFamily.Monospace, fontWeight = FontWeight.Bold, fontSize = 15.sp)
            },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(
                        value = profileNameInput,
                        onValueChange = { profileNameInput = it },
                        label = { Text("Profile Name", fontFamily = FontFamily.Monospace, fontSize = 12.sp) },
                        textStyle = LocalTextStyle.current.copy(fontFamily = FontFamily.Monospace, fontSize = 13.sp),
                        singleLine = true,
                        colors = OutlinedTextFieldDefaults.colors(
                            focusedBorderColor = TerminalCyan,
                            unfocusedBorderColor = TerminalBorder,
                            focusedTextColor = TerminalText,
                            unfocusedTextColor = TerminalText
                        )
                    )
                    if (activeProfileId != null) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable { saveAsNewProfile = !saveAsNewProfile }
                        ) {
                            Checkbox(
                                checked = saveAsNewProfile,
                                onCheckedChange = { saveAsNewProfile = it },
                                colors = CheckboxDefaults.colors(
                                    checkedColor = TerminalCyan,
                                    uncheckedColor = TerminalTextDim,
                                    checkmarkColor = TerminalBlack
                                )
                            )
                            Text(
                                text = "Save as new profile (keep existing)",
                                fontFamily = FontFamily.Monospace,
                                fontSize = 11.sp,
                                color = TerminalText
                            )
                        }
                    }
                }
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        val name = profileNameInput.trim().ifEmpty { "$host (${protocol.uppercase()})" }
                        viewModel.saveCurrentProfile(name, saveAsNew = saveAsNewProfile)
                        showProfileSaveDialog = false
                        Toast.makeText(context, "Saved profile '$name'", Toast.LENGTH_SHORT).show()
                    }
                ) {
                    Text("Save", fontFamily = FontFamily.Monospace, fontWeight = FontWeight.Bold, color = TerminalGreen)
                }
            },
            dismissButton = {
                TextButton(onClick = { showProfileSaveDialog = false }) {
                    Text("Cancel", fontFamily = FontFamily.Monospace, color = TerminalTextDim)
                }
            }
        )
    }

    // REMOTE IMAGE PREVIEW DIALOG
    val activeImg = imagePreview
    if (activeImg != null) {
        RemoteImagePreviewDialog(
            state = activeImg,
            onDismiss = { viewModel.dismissImagePreview() },
            onDownload = {
                viewModel.queueDownload(activeImg.fileItem)
                viewModel.dismissImagePreview()
                Toast.makeText(context, "Queued '${activeImg.fileName}' for download", Toast.LENGTH_SHORT).show()
            }
        )
    }

    // REMOTE TEXT PREVIEW DIALOG
    val activeText = textPreview
    if (activeText != null) {
        RemoteTextPreviewDialog(
            state = activeText,
            onDismiss = { viewModel.dismissTextPreview() },
            onDownload = {
                viewModel.queueDownload(activeText.fileItem)
                Toast.makeText(context, "Queued '${activeText.fileName}' for download", Toast.LENGTH_SHORT).show()
            },
            onCopy = {
                val cb = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                cb.setPrimaryClip(ClipData.newPlainText(activeText.fileName, activeText.content))
                Toast.makeText(context, "Copied content to clipboard", Toast.LENGTH_SHORT).show()
            }
        )
    }

    // VIDEO PLAYER CHOOSER DIALOG
    val activeVideo = videoChooser
    if (activeVideo != null) {
        VideoPlayerChooserDialog(
            state = activeVideo,
            onPickPlayer = { opt ->
                viewModel.launchExternalVideo(
                    context = context,
                    streamUrl = activeVideo.streamUrl,
                    mimeType = activeVideo.mimeType,
                    title = activeVideo.fileName,
                    option = opt
                )
            },
            onSystemChooser = {
                viewModel.launchExternalVideo(
                    context = context,
                    streamUrl = activeVideo.streamUrl,
                    mimeType = activeVideo.mimeType,
                    title = activeVideo.fileName,
                    option = null
                )
            },
            onDismiss = { viewModel.dismissVideoChooser() }
        )
    }

    // TRANSFER CONFLICT PROMPT DIALOG
    val activeConflict = conflictPrompt
    if (activeConflict != null) {
        TransferConflictDialog(
            state = activeConflict,
            onResolve = { resolution, applyAll ->
                viewModel.resolveConflict(resolution, applyAll)
            }
        )
    }

    // SINGLE DELETE CONFIRMATION DIALOG
    val deleteTarget = itemToDelete
    if (deleteTarget != null) {
        AlertDialog(
            onDismissRequest = { itemToDelete = null },
            title = {
                Text(
                    text = if (deleteTarget.isDirectory) "Delete Remote Folder?" else "Delete Remote File?",
                    fontFamily = FontFamily.Monospace,
                    fontWeight = FontWeight.Bold,
                    fontSize = 15.sp,
                    color = TerminalRed
                )
            },
            text = {
                Text(
                    text = "Permanently delete '${deleteTarget.name}' from the remote server? This cannot be undone.",
                    fontFamily = FontFamily.Monospace,
                    fontSize = 12.sp,
                    color = TerminalText
                )
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        if (deleteTarget.isDirectory) {
                            viewModel.deleteDirectory(deleteTarget.name)
                        } else {
                            viewModel.deleteFile(deleteTarget.name)
                        }
                        itemToDelete = null
                    }
                ) {
                    Text("Delete", fontFamily = FontFamily.Monospace, fontWeight = FontWeight.Bold, color = TerminalRed)
                }
            },
            dismissButton = {
                TextButton(onClick = { itemToDelete = null }) {
                    Text("Cancel", fontFamily = FontFamily.Monospace, color = TerminalTextDim)
                }
            }
        )
    }

    // BATCH DELETE CONFIRMATION DIALOG
    if (showBatchDeleteConfirm) {
        AlertDialog(
            onDismissRequest = { showBatchDeleteConfirm = false },
            title = {
                Text(
                    text = "Delete ${selectedItems.size} Item(s)?",
                    fontFamily = FontFamily.Monospace,
                    fontWeight = FontWeight.Bold,
                    fontSize = 15.sp,
                    color = TerminalRed
                )
            },
            text = {
                Text(
                    text = "Permanently delete ${selectedItems.size} selected item(s) from the remote server? This cannot be undone.",
                    fontFamily = FontFamily.Monospace,
                    fontSize = 12.sp,
                    color = TerminalText
                )
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        viewModel.deleteSelectedItems()
                        showBatchDeleteConfirm = false
                    }
                ) {
                    Text("Delete All", fontFamily = FontFamily.Monospace, fontWeight = FontWeight.Bold, color = TerminalRed)
                }
            },
            dismissButton = {
                TextButton(onClick = { showBatchDeleteConfirm = false }) {
                    Text("Cancel", fontFamily = FontFamily.Monospace, color = TerminalTextDim)
                }
            }
        )
    }

    // CANCEL ENTIRE QUEUE CONFIRMATION DIALOG
    if (showCancelQueueConfirm) {
        AlertDialog(
            onDismissRequest = { showCancelQueueConfirm = false },
            title = {
                Text(
                    text = "Cancel & Clear All Transfers?",
                    fontFamily = FontFamily.Monospace,
                    fontWeight = FontWeight.Bold,
                    fontSize = 15.sp,
                    color = TerminalRed
                )
            },
            text = {
                Text(
                    text = "Stop active transfers, remove partial '.part' files, and clear all ${transferQueue.size} queue item(s)?",
                    fontFamily = FontFamily.Monospace,
                    fontSize = 12.sp,
                    color = TerminalText
                )
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        viewModel.cancelQueue()
                        showCancelQueueConfirm = false
                    }
                ) {
                    Text("Clear Queue", fontFamily = FontFamily.Monospace, fontWeight = FontWeight.Bold, color = TerminalRed)
                }
            },
            dismissButton = {
                TextButton(onClick = { showCancelQueueConfirm = false }) {
                    Text("Keep", fontFamily = FontFamily.Monospace, color = TerminalTextDim)
                }
            }
        )
    }

    // FOLDER PROPERTIES SCANNING DIALOG
    if (isFetchingProperties && folderPropertiesItem == null) {
        AlertDialog(
            onDismissRequest = {},
            title = {
                Text("Calculating Folder Size...", fontFamily = FontFamily.Monospace, fontWeight = FontWeight.Bold, fontSize = 14.sp)
            },
            text = {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                    modifier = Modifier.padding(vertical = 8.dp)
                ) {
                    CircularProgressIndicator(modifier = Modifier.size(20.dp), color = TerminalCyan, strokeWidth = 2.dp)
                    Text(
                        text = "Scanning remote directory contents...",
                        fontFamily = FontFamily.Monospace,
                        fontSize = 12.sp,
                        color = TerminalTextDim
                    )
                }
            },
            confirmButton = {}
        )
    }

}

@Composable
private fun ClientFeedbackBanners(
    errorMessage: String?,
    statusMessage: String?,
    onDismiss: () -> Unit
) {
    Column(verticalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.fillMaxWidth()) {
        if (!errorMessage.isNullOrBlank()) {
            Surface(
                color = TerminalSurfaceVariant,
                border = BorderStroke(1.dp, TerminalRed),
                shape = RoundedCornerShape(6.dp),
                modifier = Modifier.fillMaxWidth()
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Icon(Icons.Default.Error, contentDescription = null, tint = TerminalRed, modifier = Modifier.size(16.dp))
                    Text(
                        text = errorMessage,
                        color = TerminalRed,
                        fontFamily = FontFamily.Monospace,
                        fontSize = 11.sp,
                        modifier = Modifier.weight(1f)
                    )
                    IconButton(onClick = onDismiss, modifier = Modifier.size(22.dp)) {
                        Icon(Icons.Default.Close, contentDescription = "Dismiss", tint = TerminalTextDim, modifier = Modifier.size(14.dp))
                    }
                }
            }
        }
        if (!statusMessage.isNullOrBlank()) {
            Surface(
                color = TerminalGreenContainer,
                border = BorderStroke(1.dp, TerminalGreenDim),
                shape = RoundedCornerShape(6.dp),
                modifier = Modifier.fillMaxWidth()
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Icon(Icons.Default.CheckCircle, contentDescription = null, tint = TerminalGreen, modifier = Modifier.size(16.dp))
                    Text(
                        text = statusMessage,
                        color = TerminalGreen,
                        fontFamily = FontFamily.Monospace,
                        fontSize = 11.sp,
                        modifier = Modifier.weight(1f)
                    )
                    IconButton(onClick = onDismiss, modifier = Modifier.size(22.dp)) {
                        Icon(Icons.Default.Close, contentDescription = "Dismiss", tint = TerminalTextDim, modifier = Modifier.size(14.dp))
                    }
                }
            }
        }
    }
}

@Composable
private fun ExplorerActionButton(
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    label: String,
    tint: Color,
    highlighted: Boolean = false,
    onClick: () -> Unit
) {
    Surface(
        color = if (highlighted) TerminalSurfaceVariant else TerminalBlack,
        shape = RoundedCornerShape(4.dp),
        border = BorderStroke(0.5.dp, if (highlighted) tint else TerminalBorder),
        modifier = Modifier.clickable(onClick = onClick)
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 8.dp, vertical = 5.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(4.dp)
        ) {
            Icon(icon, contentDescription = label, tint = tint, modifier = Modifier.size(14.dp))
            Text(
                text = label,
                fontFamily = FontFamily.Monospace,
                fontSize = 10.sp,
                fontWeight = if (highlighted) FontWeight.Bold else FontWeight.Medium,
                color = tint
            )
        }
    }
}
