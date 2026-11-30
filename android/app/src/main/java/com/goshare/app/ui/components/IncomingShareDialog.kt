package com.goshare.app.ui.components

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.*
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import com.goshare.app.data.ClientProfile
import com.goshare.app.ui.theme.*
import com.goshare.app.ui.viewmodels.FtpClientViewModel
import com.goshare.app.utils.IncomingSharePayload
import com.goshare.app.utils.ShareIntentHelper

@Composable
fun IncomingShareDialog(
    payload: IncomingSharePayload,
    connectionStatus: FtpClientViewModel.ConnectionStatus,
    savedProfiles: List<ClientProfile>,
    isPreparing: Boolean,
    onHostAndShowQr: (protocol: String) -> Unit,
    onUploadToCurrent: () -> Unit,
    onUploadToProfile: (ClientProfile) -> Unit,
    onOpenClientTab: () -> Unit,
    onDismiss: () -> Unit
) {
    var selectedProtocol by remember { mutableStateOf("webdav") }

    Dialog(onDismissRequest = { if (!isPreparing) onDismiss() }) {
        Card(
            shape = RoundedCornerShape(8.dp),
            border = BorderStroke(1.dp, TerminalBorder),
            colors = CardDefaults.cardColors(containerColor = TerminalSurface),
            modifier = Modifier
                .fillMaxWidth()
                .padding(vertical = 8.dp)
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState())
                    .padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                // Header Row
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        modifier = Modifier.weight(1f)
                    ) {
                        Icon(
                            Icons.Default.Share,
                            contentDescription = null,
                            tint = TerminalGreen,
                            modifier = Modifier.size(20.dp)
                        )
                        Text(
                            text = "Incoming Share",
                            fontFamily = FontFamily.Monospace,
                            fontWeight = FontWeight.Bold,
                            fontSize = 15.sp,
                            color = TerminalText
                        )
                        Surface(
                            color = TerminalGreenContainer,
                            shape = RoundedCornerShape(4.dp),
                            border = BorderStroke(0.5.dp, TerminalGreen)
                        ) {
                            Text(
                                text = "${payload.itemCount} ITEM${if (payload.itemCount == 1) "" else "S"}",
                                fontFamily = FontFamily.Monospace,
                                fontWeight = FontWeight.ExtraBold,
                                fontSize = 9.sp,
                                color = TerminalGreen,
                                modifier = Modifier.padding(horizontal = 5.dp, vertical = 2.dp)
                            )
                        }
                    }

                    IconButton(
                        onClick = onDismiss,
                        enabled = !isPreparing,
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

                // Shared Payload Preview Card
                Surface(
                    shape = RoundedCornerShape(4.dp),
                    color = TerminalBlack,
                    border = BorderStroke(1.dp, TerminalBorder),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(max = 140.dp)
                            .verticalScroll(rememberScrollState())
                            .padding(10.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        payload.items.forEach { item ->
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.SpaceBetween
                            ) {
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                                    modifier = Modifier.weight(1f)
                                ) {
                                    Icon(
                                        Icons.AutoMirrored.Filled.InsertDriveFile,
                                        contentDescription = null,
                                        tint = TerminalCyan,
                                        modifier = Modifier.size(14.dp)
                                    )
                                    Text(
                                        text = item.displayName,
                                        fontFamily = FontFamily.Monospace,
                                        fontSize = 11.sp,
                                        color = TerminalText,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                }
                                Spacer(modifier = Modifier.width(8.dp))
                                Text(
                                    text = ShareIntentHelper.formatBytes(item.sizeBytes),
                                    fontFamily = FontFamily.Monospace,
                                    fontSize = 10.sp,
                                    color = TerminalTextDim
                                )
                            }
                        }

                        if (!payload.sharedText.isNullOrBlank()) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                verticalAlignment = Alignment.Top,
                                horizontalArrangement = Arrangement.spacedBy(6.dp)
                            ) {
                                Icon(
                                    Icons.AutoMirrored.Filled.Notes,
                                    contentDescription = null,
                                    tint = TerminalAmber,
                                    modifier = Modifier.size(14.dp)
                                )
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(
                                        text = "shared_text.txt",
                                        fontFamily = FontFamily.Monospace,
                                        fontWeight = FontWeight.Bold,
                                        fontSize = 11.sp,
                                        color = TerminalText
                                    )
                                    Text(
                                        text = payload.sharedText.trim(),
                                        fontFamily = FontFamily.Monospace,
                                        fontSize = 10.sp,
                                        color = TerminalTextDim,
                                        maxLines = 2,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                }
                            }
                        }

                        HorizontalDivider(thickness = 0.5.dp, color = TerminalBorder)
                        Text(
                            text = "Total payload: ${ShareIntentHelper.formatBytes(payload.totalBytes)}",
                            fontFamily = FontFamily.Monospace,
                            fontSize = 10.sp,
                            color = TerminalCyan
                        )
                    }
                }

                // Option 1: Host & Show QR (Quick Drop)
                Surface(
                    shape = RoundedCornerShape(6.dp),
                    color = TerminalSurfaceVariant,
                    border = BorderStroke(1.dp, TerminalBorder),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column(
                        modifier = Modifier.padding(12.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            Icon(
                                Icons.Default.QrCode2,
                                contentDescription = null,
                                tint = TerminalGreen,
                                modifier = Modifier.size(16.dp)
                            )
                            Text(
                                text = "Host & Show QR (Quick Drop)",
                                fontFamily = FontFamily.Monospace,
                                fontWeight = FontWeight.Bold,
                                fontSize = 12.sp,
                                color = TerminalText
                            )
                        }

                        Text(
                            text = "Host only these items in an isolated drop folder and show a QR code:",
                            fontFamily = FontFamily.Monospace,
                            fontSize = 10.sp,
                            color = TerminalTextDim
                        )

                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            listOf(
                                "webdav" to "WebDAV",
                                "smb" to "SMB",
                                "ftp" to "FTP"
                            ).forEach { (protoKey, label) ->
                                val selected = selectedProtocol == protoKey
                                FilterChip(
                                    selected = selected,
                                    onClick = { if (!isPreparing) selectedProtocol = protoKey },
                                    label = {
                                        Text(
                                            text = label,
                                            fontFamily = FontFamily.Monospace,
                                            fontSize = 10.sp,
                                            fontWeight = if (selected) FontWeight.Bold else FontWeight.Normal
                                        )
                                    },
                                    shape = RoundedCornerShape(4.dp),
                                    colors = FilterChipDefaults.filterChipColors(
                                        selectedContainerColor = TerminalBlack,
                                        selectedLabelColor = TerminalCyan,
                                        containerColor = TerminalBlack,
                                        labelColor = TerminalTextDim
                                    ),
                                    border = FilterChipDefaults.filterChipBorder(
                                        enabled = !isPreparing,
                                        selected = selected,
                                        borderColor = TerminalBorder,
                                        selectedBorderColor = TerminalCyan
                                    ),
                                    modifier = Modifier.weight(1f)
                                )
                            }
                        }

                        Button(
                            onClick = { onHostAndShowQr(selectedProtocol) },
                            enabled = !isPreparing,
                            shape = RoundedCornerShape(4.dp),
                            colors = ButtonDefaults.buttonColors(
                                containerColor = TerminalGreen,
                                contentColor = TerminalOnGreen
                            ),
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(40.dp)
                        ) {
                            if (isPreparing) {
                                CircularProgressIndicator(
                                    strokeWidth = 2.dp,
                                    color = TerminalOnGreen,
                                    modifier = Modifier.size(16.dp)
                                )
                                Spacer(modifier = Modifier.width(8.dp))
                                Text(
                                    text = "STAGING FILES...",
                                    fontFamily = FontFamily.Monospace,
                                    fontWeight = FontWeight.Bold,
                                    fontSize = 11.sp
                                )
                            } else {
                                Icon(
                                    Icons.Default.QrCode2,
                                    contentDescription = null,
                                    modifier = Modifier.size(16.dp)
                                )
                                Spacer(modifier = Modifier.width(6.dp))
                                Text(
                                    text = "HOST & SHOW QR",
                                    fontFamily = FontFamily.Monospace,
                                    fontWeight = FontWeight.Bold,
                                    fontSize = 11.sp
                                )
                            }
                        }
                    }
                }

                // Option 2: Upload via Client
                Surface(
                    shape = RoundedCornerShape(6.dp),
                    color = TerminalSurfaceVariant,
                    border = BorderStroke(1.dp, TerminalBorder),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column(
                        modifier = Modifier.padding(12.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            Icon(
                                Icons.Default.CloudUpload,
                                contentDescription = null,
                                tint = TerminalCyan,
                                modifier = Modifier.size(16.dp)
                            )
                            Text(
                                text = "Upload via Client",
                                fontFamily = FontFamily.Monospace,
                                fontWeight = FontWeight.Bold,
                                fontSize = 12.sp,
                                color = TerminalText
                            )
                        }

                        if (connectionStatus is FtpClientViewModel.ConnectionStatus.Connected) {
                            Button(
                                onClick = onUploadToCurrent,
                                enabled = !isPreparing,
                                shape = RoundedCornerShape(4.dp),
                                colors = ButtonDefaults.buttonColors(
                                    containerColor = TerminalCyan,
                                    contentColor = TerminalBlack
                                ),
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                Icon(
                                    Icons.Default.Upload,
                                    contentDescription = null,
                                    modifier = Modifier.size(16.dp)
                                )
                                Spacer(modifier = Modifier.width(6.dp))
                                Text(
                                    text = "UPLOAD TO ${connectionStatus.protocol.uppercase()}://${connectionStatus.host}:${connectionStatus.port}",
                                    fontFamily = FontFamily.Monospace,
                                    fontWeight = FontWeight.Bold,
                                    fontSize = 11.sp,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                        }

                        if (savedProfiles.isNotEmpty()) {
                            Text(
                                text = if (connectionStatus is FtpClientViewModel.ConnectionStatus.Connected) {
                                    "Or connect & upload to a saved server:"
                                } else {
                                    "Connect & upload directly to a saved server:"
                                },
                                fontFamily = FontFamily.Monospace,
                                fontSize = 10.sp,
                                color = TerminalTextDim
                            )

                            Column(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .heightIn(max = 150.dp)
                                    .verticalScroll(rememberScrollState()),
                                verticalArrangement = Arrangement.spacedBy(6.dp)
                            ) {
                                savedProfiles.forEach { profile ->
                                    Surface(
                                        shape = RoundedCornerShape(4.dp),
                                        color = TerminalBlack,
                                        border = BorderStroke(0.5.dp, TerminalBorder),
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .clickable(enabled = !isPreparing) { onUploadToProfile(profile) }
                                    ) {
                                        Row(
                                            modifier = Modifier
                                                .fillMaxWidth()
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
                                                    color = TerminalSurfaceVariant,
                                                    shape = RoundedCornerShape(2.dp),
                                                    border = BorderStroke(0.5.dp, TerminalBorder)
                                                ) {
                                                    Text(
                                                        text = profile.protocol.uppercase(),
                                                        fontFamily = FontFamily.Monospace,
                                                        fontWeight = FontWeight.Bold,
                                                        fontSize = 9.sp,
                                                        color = TerminalCyan,
                                                        modifier = Modifier.padding(horizontal = 4.dp, vertical = 2.dp)
                                                    )
                                                }
                                                Column(modifier = Modifier.weight(1f)) {
                                                    Text(
                                                        text = profile.name,
                                                        fontFamily = FontFamily.Monospace,
                                                        fontWeight = FontWeight.Bold,
                                                        fontSize = 11.sp,
                                                        color = TerminalText,
                                                        maxLines = 1,
                                                        overflow = TextOverflow.Ellipsis
                                                    )
                                                    Text(
                                                        text = "${profile.host}:${profile.port}",
                                                        fontFamily = FontFamily.Monospace,
                                                        fontSize = 10.sp,
                                                        color = TerminalTextDim,
                                                        maxLines = 1,
                                                        overflow = TextOverflow.Ellipsis
                                                    )
                                                }
                                            }
                                            Icon(
                                                Icons.Default.Upload,
                                                contentDescription = "Upload",
                                                tint = TerminalGreen,
                                                modifier = Modifier.size(16.dp)
                                            )
                                        }
                                    }
                                }
                            }
                        } else if (connectionStatus !is FtpClientViewModel.ConnectionStatus.Connected) {
                            Text(
                                text = "No active client connection or saved profile found.",
                                fontFamily = FontFamily.Monospace,
                                fontSize = 10.sp,
                                color = TerminalTextDim
                            )
                            OutlinedButton(
                                onClick = onOpenClientTab,
                                enabled = !isPreparing,
                                shape = RoundedCornerShape(4.dp),
                                colors = ButtonDefaults.outlinedButtonColors(contentColor = TerminalCyan),
                                border = BorderStroke(1.dp, TerminalCyan),
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                Text(
                                    text = "OPEN CLIENT TAB",
                                    fontFamily = FontFamily.Monospace,
                                    fontWeight = FontWeight.Bold,
                                    fontSize = 11.sp
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}
