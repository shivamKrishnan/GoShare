package com.goshare.app.service

import android.annotation.SuppressLint
import android.app.PendingIntent
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.graphics.drawable.Icon
import android.os.Build
import android.service.quicksettings.Tile
import android.service.quicksettings.TileService
import android.widget.Toast
import com.goshare.app.MainActivity
import com.goshare.app.R
import com.goshare.app.data.SettingsRepository
import com.goshare.app.utils.NetworkUtils
import com.goshare.app.utils.StoragePermissionHelper

class GoShareTileService : TileService() {

    private data class RunningServerInfo(
        val protocol: String,
        val port: Int,
        val ipAddress: String?,
        val iconRes: Int
    )

    override fun onTileAdded() {
        super.onTileAdded()
        syncTileState()
    }

    override fun onStartListening() {
        super.onStartListening()
        syncTileState()
    }

    override fun onClick() {
        super.onClick()
        val running = getRunningServers()
        if (running.isNotEmpty()) {
            stopAllRunningServers()
            updateTileAppearance(
                active = false,
                label = "GoShare (${SettingsRepository.getInstance(this).loadQuickTileProtocol().uppercase()})",
                subtitle = "Stopping...",
                iconRes = R.drawable.ic_notification_server
            )
            return
        }

        if (!StoragePermissionHelper.hasStoragePermission(this)) {
            Toast.makeText(this, "Grant storage permission in GoShare first", Toast.LENGTH_SHORT).show()
            openMainActivity()
            return
        }

        val repo = SettingsRepository.getInstance(this)
        val protocol = repo.loadQuickTileProtocol()
        startPreferredServer(repo, protocol)

        val (iconRes, defaultPort) = when (protocol) {
            "smb" -> R.drawable.ic_notification_smb to repo.loadSmbSettings().port
            "sftp" -> R.drawable.ic_notification_sftp to repo.loadSftpSettings().port
            "webdav" -> R.drawable.ic_notification_webdav to repo.loadWebdavSettings().port
            else -> R.drawable.ic_notification_server to repo.loadServerSettings().port
        }
        val ip = NetworkUtils.getLocalIpv4Address(this)
        updateTileAppearance(
            active = true,
            label = "GoShare (${protocol.uppercase()})",
            subtitle = if (ip != null) "$ip:$defaultPort" else "Starting...",
            iconRes = iconRes
        )
    }

    private fun syncTileState() {
        val running = getRunningServers()
        if (running.isNotEmpty()) {
            val primary = running.first()
            val liveIp = primary.ipAddress ?: NetworkUtils.getLocalIpv4Address(this)
            val subtitle = if (running.size > 1) {
                "${running.size} servers active"
            } else if (!liveIp.isNullOrBlank()) {
                "$liveIp:${primary.port}"
            } else {
                "Port ${primary.port}"
            }
            updateTileAppearance(
                active = true,
                label = "GoShare (${primary.protocol})",
                subtitle = subtitle,
                iconRes = primary.iconRes
            )
        } else {
            val preferred = SettingsRepository.getInstance(this).loadQuickTileProtocol()
            val iconRes = when (preferred) {
                "smb" -> R.drawable.ic_notification_smb
                "sftp" -> R.drawable.ic_notification_sftp
                "webdav" -> R.drawable.ic_notification_webdav
                else -> R.drawable.ic_notification_server
            }
            updateTileAppearance(
                active = false,
                label = "GoShare (${preferred.uppercase()})",
                subtitle = "Tap to start",
                iconRes = iconRes
            )
        }
    }

    private fun updateTileAppearance(
        active: Boolean,
        label: String,
        subtitle: String,
        iconRes: Int
    ) {
        val tile = qsTile ?: return
        tile.state = if (active) Tile.STATE_ACTIVE else Tile.STATE_INACTIVE
        tile.label = label
        tile.icon = Icon.createWithResource(this, iconRes)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            tile.subtitle = subtitle
        }
        tile.updateTile()
    }

    private fun getRunningServers(): List<RunningServerInfo> {
        val list = mutableListOf<RunningServerInfo>()
        val smb = SmbServerService.smbState.value
        if (smb.isRunning) {
            list.add(RunningServerInfo("SMB", smb.port, smb.ipAddress, R.drawable.ic_notification_smb))
        }
        val ftp = FtpServerService.serverState.value
        if (ftp.isRunning) {
            list.add(
                RunningServerInfo(
                    if (ftp.enableFTPS) "FTPS" else "FTP",
                    ftp.port,
                    ftp.ipAddress,
                    R.drawable.ic_notification_server
                )
            )
        }
        val webdav = WebdavServerService.webdavState.value
        if (webdav.isRunning) {
            list.add(RunningServerInfo("WebDAV", webdav.port, webdav.ipAddress, R.drawable.ic_notification_webdav))
        }
        val sftp = SftpServerService.sftpState.value
        if (sftp.isRunning) {
            list.add(RunningServerInfo("SFTP", sftp.port, sftp.ipAddress, R.drawable.ic_notification_sftp))
        }
        return list
    }

    private fun startPreferredServer(repo: SettingsRepository, protocol: String) {
        when (protocol.lowercase()) {
            "smb" -> SmbServerService.start(this, repo.loadSmbSettings())
            "sftp" -> SftpServerService.start(this, repo.loadSftpSettings())
            "webdav" -> WebdavServerService.start(this, repo.loadWebdavSettings())
            else -> FtpServerService.start(this, repo.loadServerSettings())
        }
    }

    private fun stopAllRunningServers() {
        if (FtpServerService.serverState.value.isRunning) FtpServerService.stop(this)
        if (SftpServerService.sftpState.value.isRunning) SftpServerService.stop(this)
        if (SmbServerService.smbState.value.isRunning) SmbServerService.stop(this)
        if (WebdavServerService.webdavState.value.isRunning) WebdavServerService.stop(this)
    }

    @SuppressLint("StartActivityAndCollapseDeprecated")
    private fun openMainActivity() {
        val intent = Intent(this, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            val pendingIntent = PendingIntent.getActivity(
                this,
                0,
                intent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )
            startActivityAndCollapse(pendingIntent)
        } else {
            @Suppress("DEPRECATION")
            startActivityAndCollapse(intent)
        }
    }

    companion object {
        fun requestTileUpdate(context: Context) {
            try {
                requestListeningState(
                    context.applicationContext,
                    ComponentName(context.applicationContext, GoShareTileService::class.java)
                )
            } catch (_: Throwable) {
            }
        }
    }
}
