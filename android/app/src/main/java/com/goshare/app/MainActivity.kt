package com.goshare.app

import android.content.Intent
import android.os.Build
import android.os.Bundle
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Cloud
import androidx.compose.material.icons.filled.Dns
import androidx.compose.material.icons.filled.FolderShared
import androidx.compose.material.icons.filled.Language
import androidx.compose.material.icons.filled.NetworkCheck
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.Share
import androidx.compose.material.icons.filled.Terminal
import androidx.compose.material.icons.filled.WifiTethering
import androidx.compose.material3.*
import androidx.compose.material3.TabRowDefaults.tabIndicatorOffset
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.goshare.app.ui.components.HotspotAssistantDialog
import com.goshare.app.ui.components.IncomingShareDialog
import com.goshare.app.ui.components.NetworkDiagnosticsDialog
import com.goshare.app.ui.components.QrCodeDialog
import com.goshare.app.ui.screens.ClientScreen
import com.goshare.app.ui.screens.ServerScreen
import com.goshare.app.ui.screens.SettingsScreen
import com.goshare.app.ui.screens.SftpServerScreen
import com.goshare.app.ui.screens.ShareScreen
import com.goshare.app.ui.screens.SmbServerScreen
import com.goshare.app.ui.screens.WebdavServerScreen
import com.goshare.app.ui.theme.*
import com.goshare.app.ui.viewmodels.FtpClientViewModel
import com.goshare.app.ui.viewmodels.FtpServerViewModel
import com.goshare.app.ui.viewmodels.SftpServerViewModel
import com.goshare.app.ui.viewmodels.ShareViewModel
import com.goshare.app.ui.viewmodels.SmbServerViewModel
import com.goshare.app.ui.viewmodels.WebdavServerViewModel
import com.goshare.app.utils.IncomingSharePayload
import com.goshare.app.utils.LocalHotspotManager
import com.goshare.app.utils.NetworkDiagnosticsHelper
import com.goshare.app.utils.NetworkUtils
import com.goshare.app.utils.ShareIntentHelper
import com.goshare.app.utils.StoragePermissionHelper
import kotlinx.coroutines.launch

class MainActivity : ComponentActivity() {

    private val serverViewModel: FtpServerViewModel by viewModels()
    private val clientViewModel: FtpClientViewModel by viewModels()
    private val smbViewModel: SmbServerViewModel by viewModels()
    private val sftpViewModel: SftpServerViewModel by viewModels()
    private val webdavViewModel: WebdavServerViewModel by viewModels()
    private val shareViewModel: ShareViewModel by viewModels()

    private var pendingSharePayload by mutableStateOf<IncomingSharePayload?>(null)
    private var quickDropQrUrl by mutableStateOf<String?>(null)

    private fun handleIncomingIntent(intent: Intent?) {
        val payload = ShareIntentHelper.parseIncomingShareIntent(this, intent)
        if (payload != null) {
            pendingSharePayload = payload
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handleIncomingIntent(intent)
    }

    @OptIn(ExperimentalMaterial3Api::class, ExperimentalFoundationApi::class)
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        if (savedInstanceState == null) {
            handleIncomingIntent(intent)
        }

        setContent {
            GoShareTheme {
                val context = LocalContext.current
                val coroutineScope = rememberCoroutineScope()
                var selectedMainTab by rememberSaveable { mutableIntStateOf(0) }
                val serverPagerState = rememberPagerState(initialPage = 0) { 4 }

                val ftpServerState by serverViewModel.serverState.collectAsState()
                val sftpServerState by sftpViewModel.serverState.collectAsState()
                val smbServerState by smbViewModel.serverState.collectAsState()
                val webdavServerState by webdavViewModel.serverState.collectAsState()
                val activeServerCount = listOf(
                    ftpServerState.isRunning,
                    sftpServerState.isRunning,
                    smbServerState.isRunning,
                    webdavServerState.isRunning
                ).count { it }
                var showTopHotspotDialog by remember { mutableStateOf(false) }
                var showNetDiagnosticsDialog by remember { mutableStateOf(false) }
                val hotspotState by LocalHotspotManager.hotspotState.collectAsState()
                val liveDeviceIp by NetworkUtils.deviceIpFlow.collectAsState()
                val shareActiveUrl by shareViewModel.activeHostedUrl.collectAsState()
                val effectiveTopIp = remember(
                    liveDeviceIp,
                    webdavServerState.ipAddress,
                    ftpServerState.ipAddress,
                    sftpServerState.ipAddress,
                    smbServerState.ipAddress
                ) {
                    listOf(
                        liveDeviceIp,
                        webdavServerState.ipAddress,
                        ftpServerState.ipAddress,
                        sftpServerState.ipAddress,
                        smbServerState.ipAddress
                    ).firstOrNull { !it.isNullOrBlank() && !it.startsWith("127.") }
                }
                val activeShareOrServerUrl = remember(
                    shareActiveUrl,
                    effectiveTopIp,
                    webdavServerState,
                    ftpServerState,
                    sftpServerState,
                    smbServerState
                ) {
                    shareActiveUrl ?: run {
                        val ip = effectiveTopIp ?: "192.168.43.1"
                        when {
                            webdavServerState.isRunning -> {
                                val scheme = if (webdavServerState.enableHttps) "https" else "http"
                                "$scheme://$ip:${webdavServerState.port}"
                            }

                            ftpServerState.isRunning -> "ftp://$ip:${ftpServerState.port}"
                            sftpServerState.isRunning -> "sftp://$ip:${sftpServerState.port}"
                            smbServerState.isRunning -> "smb://$ip:${smbServerState.port}/share"
                            else -> null
                        }
                    }
                }

                val clientConnectionStatus by clientViewModel.connectionStatus.collectAsState()
                val clientSavedProfiles by clientViewModel.savedProfiles.collectAsState()
                val isPreparingShare by shareViewModel.isPreparingShare.collectAsState()
                val shareErrorMessage by shareViewModel.errorMessage.collectAsState()

                // Android 11+ All Files Access Launcher
                val manageStorageLauncher = rememberLauncherForActivityResult(
                    contract = ActivityResultContracts.StartActivityForResult()
                ) {
                    if (StoragePermissionHelper.hasStoragePermission(context)) {
                        Toast.makeText(context, "Storage access granted", Toast.LENGTH_SHORT).show()
                        serverViewModel.initDefaults(context)
                        clientViewModel.initDefaults(context)
                        smbViewModel.initDefaults(context)
                        sftpViewModel.initDefaults(context)
                        webdavViewModel.initDefaults(context)
                        shareViewModel.initDefaults(context)
                    } else {
                        Toast.makeText(context, "Storage access is required for file sharing", Toast.LENGTH_LONG).show()
                    }
                }

                // Android 13+ Notification Permission Launcher
                val notificationPermissionLauncher = rememberLauncherForActivityResult(
                    contract = ActivityResultContracts.RequestPermission()
                ) { isGranted ->
                    if (!isGranted) {
                        Toast.makeText(
                            context,
                            "Notification permission is needed for background server persistence",
                            Toast.LENGTH_SHORT
                        ).show()
                    }
                }

                // Legacy Storage Permission Launcher (< Android 11)
                val legacyStorageLauncher = rememberLauncherForActivityResult(
                    contract = ActivityResultContracts.RequestMultiplePermissions()
                ) { permissions ->
                    val allGranted = permissions.values.all { it }
                    if (allGranted) {
                        serverViewModel.initDefaults(context)
                        clientViewModel.initDefaults(context)
                        smbViewModel.initDefaults(context)
                        sftpViewModel.initDefaults(context)
                        webdavViewModel.initDefaults(context)
                        shareViewModel.initDefaults(context)
                    }
                }

                val requestStorageAccess = {
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                        if (!StoragePermissionHelper.hasStoragePermission(context)) {
                            manageStorageLauncher.launch(StoragePermissionHelper.createManageStorageIntent(context))
                        }
                    } else {
                        legacyStorageLauncher.launch(StoragePermissionHelper.legacyStoragePermissions)
                    }
                }

                LaunchedEffect(Unit) {
                    com.goshare.app.utils.NetworkUtils.startMonitoring(context.applicationContext)
                    clientViewModel.ensureInitialized(context)
                    shareViewModel.initDefaults(context)

                    if (StoragePermissionHelper.hasStoragePermission(context)) {
                        serverViewModel.initDefaults(context)
                        clientViewModel.initDefaults(context)
                        smbViewModel.initDefaults(context)
                        sftpViewModel.initDefaults(context)
                        webdavViewModel.initDefaults(context)
                    }
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                        if (!StoragePermissionHelper.hasNotificationPermission(context)) {
                            notificationPermissionLauncher.launch(android.Manifest.permission.POST_NOTIFICATIONS)
                        }
                    }
                    if (pendingSharePayload == null) {
                        requestStorageAccess()
                    }
                }

                LaunchedEffect(shareErrorMessage, pendingSharePayload) {
                    if (pendingSharePayload != null && !shareErrorMessage.isNullOrBlank()) {
                        Toast.makeText(context, shareErrorMessage, Toast.LENGTH_LONG).show()
                        shareViewModel.clearMessages()
                    }
                }

                Scaffold(
                    containerColor = TerminalBackground,
                    topBar = {
                        TopAppBar(
                            title = {
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                                ) {
                                    Text(
                                        text = ">_",
                                        color = TerminalGreen,
                                        fontFamily = FontFamily.Monospace,
                                        fontWeight = FontWeight.Bold,
                                        fontSize = 17.sp
                                    )
                                    Text(
                                        text = "GoShare",
                                        fontFamily = FontFamily.Monospace,
                                        fontWeight = FontWeight.Bold,
                                        fontSize = 15.sp,
                                        color = TerminalText,
                                        maxLines = 1
                                    )
                                    Surface(
                                        shape = RoundedCornerShape(4.dp),
                                        color = if (activeServerCount > 0) TerminalGreenContainer else TerminalSurfaceVariant,
                                        border = BorderStroke(
                                            1.dp,
                                            if (activeServerCount > 0) TerminalGreen else TerminalBorder
                                        )
                                    ) {
                                        Text(
                                            text = if (activeServerCount > 0) "$activeServerCount LIVE" else "IDLE",
                                            fontFamily = FontFamily.Monospace,
                                            fontSize = 10.sp,
                                            color = if (activeServerCount > 0) TerminalGreen else TerminalTextDim,
                                            fontWeight = FontWeight.Bold,
                                            maxLines = 1,
                                            modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp)
                                        )
                                    }
                                }
                            },
                            actions = {
                                Surface(
                                    onClick = { showNetDiagnosticsDialog = true },
                                    shape = RoundedCornerShape(6.dp),
                                    color = TerminalSurfaceVariant,
                                    border = BorderStroke(
                                        1.dp,
                                        if (effectiveTopIp != null) TerminalAmber.copy(alpha = 0.7f) else TerminalRed.copy(
                                            alpha = 0.7f
                                        )
                                    ),
                                    modifier = Modifier.padding(end = 6.dp)
                                ) {
                                    Row(
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(4.dp),
                                        modifier = Modifier.padding(horizontal = 7.dp, vertical = 5.dp)
                                    ) {
                                        Icon(
                                            imageVector = Icons.Default.NetworkCheck,
                                            contentDescription = "LAN Ping Check",
                                            tint = if (effectiveTopIp != null) TerminalAmber else TerminalRed,
                                            modifier = Modifier.size(14.dp)
                                        )
                                        Text(
                                            text = "PING",
                                            fontFamily = FontFamily.Monospace,
                                            fontSize = 10.sp,
                                            fontWeight = FontWeight.Bold,
                                            color = if (effectiveTopIp != null) TerminalAmber else TerminalRed,
                                            maxLines = 1
                                        )
                                    }
                                }

                                Surface(
                                    onClick = { showTopHotspotDialog = true },
                                    shape = RoundedCornerShape(6.dp),
                                    color = if (hotspotState.isStarted) TerminalGreenContainer else TerminalSurfaceVariant,
                                    border = BorderStroke(
                                        1.dp,
                                        if (hotspotState.isStarted) TerminalGreen else TerminalCyan.copy(alpha = 0.65f)
                                    ),
                                    modifier = Modifier.padding(end = 8.dp)
                                ) {
                                    Row(
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(4.dp),
                                        modifier = Modifier.padding(horizontal = 7.dp, vertical = 5.dp)
                                    ) {
                                        Icon(
                                            imageVector = Icons.Default.WifiTethering,
                                            contentDescription = "Hotspot",
                                            tint = if (hotspotState.isStarted) TerminalGreen else TerminalCyan,
                                            modifier = Modifier.size(14.dp)
                                        )
                                        Text(
                                            text = if (hotspotState.isStarted) "AP ON" else "HOTSPOT",
                                            fontFamily = FontFamily.Monospace,
                                            fontSize = 10.sp,
                                            fontWeight = FontWeight.Bold,
                                            color = if (hotspotState.isStarted) TerminalGreen else TerminalCyan,
                                            maxLines = 1
                                        )
                                    }
                                }
                            },
                            colors = TopAppBarDefaults.topAppBarColors(
                                containerColor = TerminalSurface,
                                titleContentColor = TerminalText
                            ),
                            modifier = Modifier.border(width = 0.5.dp, color = TerminalBorder)
                        )
                    }
                ) { innerPadding ->
                    Column(
                        modifier = Modifier
                            .fillMaxSize()
                            .padding(innerPadding)
                            .background(TerminalBackground)
                    ) {
                        // Top-level Primary Tab Row (SERVER | CLIENT | SHARE | CONFIG)
                        TabRow(
                            selectedTabIndex = selectedMainTab,
                            containerColor = TerminalSurface,
                            contentColor = TerminalGreen,
                            indicator = { tabPositions ->
                                TabRowDefaults.SecondaryIndicator(
                                    modifier = Modifier.tabIndicatorOffset(tabPositions[selectedMainTab]),
                                    color = TerminalGreen,
                                    height = 2.dp
                                )
                            },
                            divider = {
                                HorizontalDivider(thickness = 0.5.dp, color = TerminalBorder)
                            }
                        ) {
                            Tab(
                                selected = selectedMainTab == 0,
                                onClick = { selectedMainTab = 0 },
                                text = {
                                    Text(
                                        text = "[ SERVER ]",
                                        fontFamily = FontFamily.Monospace,
                                        fontWeight = if (selectedMainTab == 0) FontWeight.Bold else FontWeight.Normal,
                                        fontSize = 11.sp,
                                        color = if (selectedMainTab == 0) TerminalGreen else TerminalTextDim
                                    )
                                },
                                icon = {
                                    BadgedBox(
                                        badge = {
                                            if (activeServerCount > 0) {
                                                Badge(containerColor = TerminalGreen, contentColor = TerminalBlack) {
                                                    Text(
                                                        "$activeServerCount",
                                                        fontSize = 9.sp,
                                                        fontWeight = FontWeight.Bold
                                                    )
                                                }
                                            }
                                        }
                                    ) {
                                        Icon(
                                            Icons.Default.Dns,
                                            contentDescription = null,
                                            tint = if (selectedMainTab == 0) TerminalGreen else TerminalTextDim,
                                            modifier = Modifier.size(17.dp)
                                        )
                                    }
                                }
                            )
                            Tab(
                                selected = selectedMainTab == 1,
                                onClick = { selectedMainTab = 1 },
                                text = {
                                    Text(
                                        text = "[ CLIENT ]",
                                        fontFamily = FontFamily.Monospace,
                                        fontWeight = if (selectedMainTab == 1) FontWeight.Bold else FontWeight.Normal,
                                        fontSize = 11.sp,
                                        color = if (selectedMainTab == 1) TerminalGreen else TerminalTextDim
                                    )
                                },
                                icon = {
                                    Icon(
                                        Icons.Default.Cloud,
                                        contentDescription = null,
                                        tint = if (selectedMainTab == 1) TerminalGreen else TerminalTextDim,
                                        modifier = Modifier.size(17.dp)
                                    )
                                }
                            )
                            Tab(
                                selected = selectedMainTab == 2,
                                onClick = { selectedMainTab = 2 },
                                text = {
                                    Text(
                                        text = "[ SHARE ]",
                                        fontFamily = FontFamily.Monospace,
                                        fontWeight = if (selectedMainTab == 2) FontWeight.Bold else FontWeight.Normal,
                                        fontSize = 11.sp,
                                        color = if (selectedMainTab == 2) TerminalGreen else TerminalTextDim
                                    )
                                },
                                icon = {
                                    Icon(
                                        Icons.Default.Share,
                                        contentDescription = null,
                                        tint = if (selectedMainTab == 2) TerminalGreen else TerminalTextDim,
                                        modifier = Modifier.size(17.dp)
                                    )
                                }
                            )
                            Tab(
                                selected = selectedMainTab == 3,
                                onClick = { selectedMainTab = 3 },
                                text = {
                                    Text(
                                        text = "[ CONFIG ]",
                                        fontFamily = FontFamily.Monospace,
                                        fontWeight = if (selectedMainTab == 3) FontWeight.Bold else FontWeight.Normal,
                                        fontSize = 11.sp,
                                        color = if (selectedMainTab == 3) TerminalGreen else TerminalTextDim
                                    )
                                },
                                icon = {
                                    Icon(
                                        Icons.Default.Settings,
                                        contentDescription = null,
                                        tint = if (selectedMainTab == 3) TerminalGreen else TerminalTextDim,
                                        modifier = Modifier.size(17.dp)
                                    )
                                }
                            )
                        }

                        when (selectedMainTab) {
                            0 -> {
                                Column(modifier = Modifier.weight(1f)) {
                                    // Server Sub-panels: FTP, SFTP, SMB, WebDAV
                                    TabRow(
                                        selectedTabIndex = serverPagerState.currentPage,
                                        containerColor = TerminalBlack,
                                        contentColor = TerminalCyan,
                                        indicator = { tabPositions ->
                                            TabRowDefaults.SecondaryIndicator(
                                                modifier = Modifier.tabIndicatorOffset(tabPositions[serverPagerState.currentPage]),
                                                color = TerminalCyan,
                                                height = 2.dp
                                            )
                                        },
                                        divider = {
                                            HorizontalDivider(thickness = 0.5.dp, color = TerminalBorder)
                                        }
                                    ) {
                                        val serverTabs = listOf(
                                            Triple("FTP", Icons.Default.Dns, ftpServerState.isRunning),
                                            Triple("SFTP", Icons.Default.Terminal, sftpServerState.isRunning),
                                            Triple("SMB", Icons.Default.FolderShared, smbServerState.isRunning),
                                            Triple("WebDAV", Icons.Default.Language, webdavServerState.isRunning)
                                        )
                                        serverTabs.forEachIndexed { idx, (label, icon, isLive) ->
                                            val isSelected = serverPagerState.currentPage == idx
                                            Tab(
                                                selected = isSelected,
                                                onClick = {
                                                    coroutineScope.launch {
                                                        serverPagerState.animateScrollToPage(
                                                            idx,
                                                            animationSpec = tween(
                                                                durationMillis = 220,
                                                                easing = FastOutSlowInEasing
                                                            )
                                                        )
                                                    }
                                                },
                                                text = {
                                                    Row(
                                                        verticalAlignment = Alignment.CenterVertically,
                                                        horizontalArrangement = Arrangement.spacedBy(4.dp)
                                                    ) {
                                                        if (isLive) {
                                                            Box(
                                                                modifier = Modifier
                                                                    .size(6.dp)
                                                                    .clip(CircleShape)
                                                                    .background(TerminalGreen)
                                                            )
                                                        }
                                                        Text(
                                                            text = "[ $label ]",
                                                            fontFamily = FontFamily.Monospace,
                                                            fontWeight = if (isSelected) FontWeight.Bold else FontWeight.Normal,
                                                            fontSize = 11.sp,
                                                            color = when {
                                                                isSelected -> TerminalCyan
                                                                isLive -> TerminalGreen
                                                                else -> TerminalTextDim
                                                            }
                                                        )
                                                    }
                                                },
                                                icon = {
                                                    Icon(
                                                        icon,
                                                        contentDescription = null,
                                                        tint = when {
                                                            isSelected -> TerminalCyan
                                                            isLive -> TerminalGreen
                                                            else -> TerminalTextDim
                                                        },
                                                        modifier = Modifier.size(16.dp)
                                                    )
                                                }
                                            )
                                        }
                                    }

                                    HorizontalPager(
                                        state = serverPagerState,
                                        beyondBoundsPageCount = 3,
                                        modifier = Modifier.fillMaxSize()
                                    ) { page ->
                                        when (page) {
                                            0 -> ServerScreen(
                                                viewModel = serverViewModel,
                                                onRequestStoragePermission = requestStorageAccess,
                                                onNavigateToSettings = { selectedMainTab = 3 },
                                                modifier = Modifier.fillMaxSize()
                                            )

                                            1 -> SftpServerScreen(
                                                viewModel = sftpViewModel,
                                                onRequestStoragePermission = requestStorageAccess,
                                                onNavigateToSettings = { selectedMainTab = 3 },
                                                modifier = Modifier.fillMaxSize()
                                            )

                                            2 -> SmbServerScreen(
                                                viewModel = smbViewModel,
                                                onRequestStoragePermission = requestStorageAccess,
                                                onNavigateToSettings = { selectedMainTab = 3 },
                                                modifier = Modifier.fillMaxSize()
                                            )

                                            3 -> WebdavServerScreen(
                                                viewModel = webdavViewModel,
                                                onRequestStoragePermission = requestStorageAccess,
                                                onNavigateToSettings = { selectedMainTab = 3 },
                                                modifier = Modifier.fillMaxSize()
                                            )
                                        }
                                    }
                                }
                            }

                            1 -> ClientScreen(
                                viewModel = clientViewModel,
                                onRequestStoragePermission = requestStorageAccess,
                                onNavigateToSettings = { selectedMainTab = 3 },
                                modifier = Modifier.weight(1f)
                            )

                            2 -> ShareScreen(
                                viewModel = shareViewModel,
                                clientViewModel = clientViewModel,
                                onRequestStoragePermission = requestStorageAccess,
                                onNavigateToClient = { selectedMainTab = 1 },
                                modifier = Modifier.weight(1f)
                            )

                            3 -> SettingsScreen(
                                serverViewModel = serverViewModel,
                                clientViewModel = clientViewModel,
                                anyServerRunning = activeServerCount > 0,
                                onRequestStoragePermission = requestStorageAccess,
                                modifier = Modifier.weight(1f)
                            )
                        }
                    }
                }

                pendingSharePayload?.let { payload ->
                    IncomingShareDialog(
                        payload = payload,
                        connectionStatus = clientConnectionStatus,
                        savedProfiles = clientSavedProfiles,
                        isPreparing = isPreparingShare,
                        onHostAndShowQr = { protocol ->
                            shareViewModel.hostSharedPayload(
                                context = context,
                                payload = payload,
                                protocol = protocol
                            ) { hostedUrl ->
                                pendingSharePayload = null
                                selectedMainTab = 2
                                quickDropQrUrl = hostedUrl
                            }
                        },
                        onUploadToCurrent = {
                            pendingSharePayload = null
                            clientViewModel.queueSharedPayload(
                                context = context,
                                payload = payload,
                                targetProfile = null
                            ) {
                                selectedMainTab = 1
                            }
                        },
                        onUploadToProfile = { profile ->
                            pendingSharePayload = null
                            clientViewModel.queueSharedPayload(
                                context = context,
                                payload = payload,
                                targetProfile = profile
                            ) {
                                selectedMainTab = 1
                            }
                        },
                        onOpenClientTab = {
                            pendingSharePayload = null
                            selectedMainTab = 1
                        },
                        onDismiss = {
                            pendingSharePayload = null
                        }
                    )
                }

                quickDropQrUrl?.let { qrUrl ->
                    QrCodeDialog(
                        title = "Quick Drop QR Code",
                        subtitle = "Scan with another GoShare app or browser to download shared items",
                        qrContent = qrUrl,
                        onDismiss = { quickDropQrUrl = null }
                    )
                }

                if (showTopHotspotDialog) {
                    HotspotAssistantDialog(
                        currentIp = effectiveTopIp,
                        hostedUrl = activeShareOrServerUrl,
                        onDismiss = { showTopHotspotDialog = false }
                    )
                }

                if (showNetDiagnosticsDialog) {
                    val servers = listOf(
                        NetworkDiagnosticsHelper.ServerPortStatus(
                            name = if (ftpServerState.enableFTPS) "FTPS" else "FTP",
                            port = ftpServerState.port,
                            isRunning = ftpServerState.isRunning,
                            reachable = false,
                            activeClients = ftpServerState.connectedClients,
                            url = "ftp://${effectiveTopIp ?: "0.0.0.0"}:${ftpServerState.port}"
                        ),
                        NetworkDiagnosticsHelper.ServerPortStatus(
                            name = "SFTP",
                            port = sftpServerState.port,
                            isRunning = sftpServerState.isRunning,
                            reachable = false,
                            activeClients = sftpServerState.activeClientsCount,
                            url = "sftp://${effectiveTopIp ?: "0.0.0.0"}:${sftpServerState.port}"
                        ),
                        NetworkDiagnosticsHelper.ServerPortStatus(
                            name = "SMB",
                            port = smbServerState.port,
                            isRunning = smbServerState.isRunning,
                            reachable = false,
                            activeClients = 0,
                            url = "smb://${effectiveTopIp ?: "0.0.0.0"}:${smbServerState.port}/${smbServerState.shareName}"
                        ),
                        NetworkDiagnosticsHelper.ServerPortStatus(
                            name = if (webdavServerState.enableHttps) "WebDAV-HTTPS" else "WebDAV",
                            port = webdavServerState.port,
                            isRunning = webdavServerState.isRunning,
                            reachable = false,
                            activeClients = webdavServerState.activeClientsCount,
                            url = "${if (webdavServerState.enableHttps) "https" else "http"}://${effectiveTopIp ?: "0.0.0.0"}:${webdavServerState.port}"
                        )
                    )
                    val inboundConfirmed = ftpServerState.connectedClients > 0 ||
                            sftpServerState.activeClientsCount > 0 ||
                            webdavServerState.activeClientsCount > 0

                    NetworkDiagnosticsDialog(
                        serversToCheck = servers,
                        anyInboundClientConfirmed = inboundConfirmed,
                        onOpenHotspotDialog = { showTopHotspotDialog = true },
                        onDismiss = { showNetDiagnosticsDialog = false }
                    )
                }
            }
        }
    }

    override fun onResume() {
        super.onResume()
        serverViewModel.checkBatteryOptimizations(this)
        webdavViewModel.checkBatteryOptimizations(this)
        shareViewModel.refreshDeviceIp(this)
    }
}
