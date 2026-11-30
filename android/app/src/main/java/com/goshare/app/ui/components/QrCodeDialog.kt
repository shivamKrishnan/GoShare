package com.goshare.app.ui.components

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.widget.Toast
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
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
import com.goshare.app.utils.QrCodeGenerator

@Composable
fun QrCodeDialog(
    title: String,
    qrContent: String,
    rawContentWithoutCreds: String? = null,
    subtitle: String? = null,
    onDismiss: () -> Unit
) {
    val context = LocalContext.current
    val hasCredentials = remember(qrContent) {
        val schemeEnd = qrContent.indexOf("://")
        val atIndex = qrContent.indexOf('@')
        schemeEnd in 1..<atIndex
    }

    var includeCredentials by remember { mutableStateOf(true) }
    var revealPassword by remember { mutableStateOf(false) }

    val cleanWithoutCreds = remember(qrContent, rawContentWithoutCreds) {
        if (!rawContentWithoutCreds.isNullOrBlank()) {
            rawContentWithoutCreds
        } else {
            val schemeEnd = qrContent.indexOf("://")
            val atIndex = qrContent.indexOf('@')
            if (schemeEnd in 1..<atIndex) {
                qrContent.substring(0, schemeEnd + 3) + qrContent.substring(atIndex + 1)
            } else {
                qrContent
            }
        }
    }

    val activeQrString = if (hasCredentials && !includeCredentials) cleanWithoutCreds else qrContent

    val qrBitmap = remember(activeQrString) {
        QrCodeGenerator.generateQrBitmap(activeQrString, sizePx = 640)
    }

    Dialog(onDismissRequest = onDismiss) {
        Card(
            shape = RoundedCornerShape(8.dp),
            border = BorderStroke(1.dp, TerminalBorder),
            colors = CardDefaults.cardColors(containerColor = TerminalSurface),
            modifier = Modifier
                .fillMaxWidth()
                .padding(8.dp)
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(18.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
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
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Icon(
                            Icons.Default.QrCode2,
                            contentDescription = null,
                            tint = TerminalCyan,
                            modifier = Modifier.size(20.dp)
                        )
                        Text(
                            text = title,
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

                // QR Code Display Card (White background to guarantee sharp camera recognition)
                Box(
                    modifier = Modifier
                        .size(220.dp)
                        .clip(RoundedCornerShape(8.dp))
                        .background(Color.White)
                        .padding(12.dp),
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

                // Subtitle / Guide
                if (!subtitle.isNullOrBlank()) {
                    Text(
                        text = subtitle,
                        fontFamily = FontFamily.Monospace,
                        fontSize = 11.sp,
                        color = TerminalTextDim,
                        textAlign = TextAlign.Center
                    )
                }

                // Credentials in QR toggle (if credentials exist)
                if (hasCredentials) {
                    Surface(
                        color = TerminalBlack,
                        shape = RoundedCornerShape(4.dp),
                        border = BorderStroke(0.5.dp, TerminalBorder),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 10.dp, vertical = 6.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = "Include Credentials",
                                    fontFamily = FontFamily.Monospace,
                                    fontSize = 11.sp,
                                    fontWeight = FontWeight.Bold,
                                    color = TerminalText
                                )
                                Text(
                                    text = if (includeCredentials) "Auto-login when scanned" else "Anonymous / prompt password",
                                    fontFamily = FontFamily.Monospace,
                                    fontSize = 9.sp,
                                    color = if (includeCredentials) TerminalGreen else TerminalTextDim
                                )
                            }
                            Switch(
                                checked = includeCredentials,
                                onCheckedChange = { includeCredentials = it },
                                colors = SwitchDefaults.colors(
                                    checkedThumbColor = TerminalBlack,
                                    checkedTrackColor = TerminalGreen,
                                    uncheckedThumbColor = TerminalTextDim,
                                    uncheckedTrackColor = TerminalSurfaceVariant
                                )
                            )
                        }
                    }
                }

                // URL / Content Box with Masking & Copy
                val displayUrl = if (activeQrString == qrContent && hasCredentials && !revealPassword) {
                    QrCodeGenerator.maskCredentialsInUri(activeQrString)
                } else {
                    activeQrString
                }

                Surface(
                    shape = RoundedCornerShape(4.dp),
                    color = TerminalBlack,
                    border = BorderStroke(1.dp, TerminalBorder),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 10.dp, vertical = 6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Text(
                            text = displayUrl,
                            fontFamily = FontFamily.Monospace,
                            fontSize = 11.sp,
                            color = TerminalCyan,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f)
                        )

                        Row(verticalAlignment = Alignment.CenterVertically) {
                            if (hasCredentials && includeCredentials) {
                                IconButton(
                                    onClick = { revealPassword = !revealPassword },
                                    modifier = Modifier.size(28.dp)
                                ) {
                                    Icon(
                                        imageVector = if (revealPassword) Icons.Default.Visibility else Icons.Default.VisibilityOff,
                                        contentDescription = if (revealPassword) "Hide password" else "Show password",
                                        tint = TerminalTextDim,
                                        modifier = Modifier.size(15.dp)
                                    )
                                }
                            }
                            IconButton(
                                onClick = {
                                    val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                                    cm.setPrimaryClip(ClipData.newPlainText("GoShare Address", activeQrString))
                                    Toast.makeText(context, "Copied to clipboard", Toast.LENGTH_SHORT).show()
                                },
                                modifier = Modifier.size(28.dp)
                            ) {
                                Icon(
                                    Icons.Default.ContentCopy,
                                    contentDescription = "Copy",
                                    tint = TerminalCyan,
                                    modifier = Modifier.size(15.dp)
                                )
                            }
                        }
                    }
                }

                // Dismiss Button
                Button(
                    onClick = onDismiss,
                    shape = RoundedCornerShape(4.dp),
                    colors = ButtonDefaults.buttonColors(
                        containerColor = TerminalSurfaceVariant,
                        contentColor = TerminalText
                    ),
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(36.dp)
                ) {
                    Text(
                        "Dismiss",
                        fontFamily = FontFamily.Monospace,
                        fontSize = 12.sp,
                        fontWeight = FontWeight.Bold
                    )
                }
            }
        }
    }
}
