package com.goshare.app.ui.screens

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.widget.Toast
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.goshare.app.ui.theme.*
import com.goshare.app.utils.LogBufferHelper

/**
 * Standard, full-featured live log viewer matching the GoShare Server design:
 * - Collapsible card with Hide/Show toggle
 * - Copy all logs to system clipboard
 * - Clear/Delete all logs
 * - Height expand/collapse toggle (220dp <-> 380dp)
 * - Concise (default ON: essential events only) vs Verbose (all protocol handshakes, wire commands & I/O)
 * - Color-coded monospace log lines with auto-scroll to bottom
 */
@Composable
fun LogViewerCard(
    title: String,
    logs: List<String>,
    isLive: Boolean,
    liveEmptyText: String = "Waiting for server activity...",
    idleEmptyText: String = "Stopped. Tap Start to listen.",
    conciseSubtitle: String = "Essential lifecycle, auth, transfers & errors",
    verboseSubtitle: String = "All protocol handshakes, wire commands & I/O",
    onClearLogs: () -> Unit,
    conciseFilter: (String) -> String? = { it },
    colorMapper: (String) -> Color = { getStandardLogColor(it) },
    defaultShow: Boolean = false,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    var showLogs by rememberSaveable { mutableStateOf(defaultShow) }
    var isVerbose by rememberSaveable { mutableStateOf(false) }
    var isLogExpanded by rememberSaveable { mutableStateOf(false) }

    val displayLogs = remember(logs, isVerbose, conciseFilter) {
        if (isVerbose) {
            logs.map { LogBufferHelper.formatForVerboseDisplay(it) }
        } else {
            logs.mapNotNull { line ->
                if (LogBufferHelper.isVerboseLine(line)) null else conciseFilter(line)
            }
        }
    }

    if (!showLogs) {
        // Collapsed Preview Card
        Card(
            shape = RoundedCornerShape(8.dp),
            colors = CardDefaults.cardColors(containerColor = TerminalSurface),
            border = BorderStroke(1.dp, TerminalBorder),
            modifier = modifier.fillMaxWidth()
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable { showLogs = true }
                    .padding(12.dp)
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                    modifier = Modifier.weight(1f)
                ) {
                    Icon(
                        imageVector = Icons.Default.Terminal,
                        contentDescription = null,
                        tint = TerminalGreen,
                        modifier = Modifier.size(18.dp)
                    )
                    Column {
                        Text(
                            text = title,
                            fontFamily = FontFamily.Monospace,
                            fontWeight = FontWeight.Bold,
                            fontSize = 13.sp,
                            color = TerminalText
                        )
                        Text(
                            text = "Console stream hidden (${displayLogs.size} ${if (isVerbose) "total" else "concise"} lines)",
                            fontFamily = FontFamily.Monospace,
                            fontSize = 10.sp,
                            color = TerminalTextDim
                        )
                    }
                }

                Button(
                    onClick = { showLogs = true },
                    shape = RoundedCornerShape(6.dp),
                    contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
                    colors = ButtonDefaults.buttonColors(
                        containerColor = TerminalSurfaceVariant,
                        contentColor = TerminalCyan
                    )
                ) {
                    Icon(Icons.Default.Visibility, contentDescription = null, modifier = Modifier.size(14.dp))
                    Spacer(modifier = Modifier.width(4.dp))
                    Text("View", fontFamily = FontFamily.Monospace, fontSize = 11.sp, fontWeight = FontWeight.Bold)
                }
            }
        }
    } else {
        // Expanded Full Log Viewer Card
        Card(
            shape = RoundedCornerShape(8.dp),
            colors = CardDefaults.cardColors(containerColor = TerminalSurface),
            border = BorderStroke(1.dp, TerminalBorder),
            modifier = modifier.fillMaxWidth()
        ) {
            Column(
                modifier = Modifier.padding(12.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                // Header: Title + Copy Button + Clear Button + Height Toggle + Hide Button
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        Text(
                            text = title,
                            fontFamily = FontFamily.Monospace,
                            fontWeight = FontWeight.Bold,
                            fontSize = 13.sp,
                            color = TerminalText
                        )
                        Text(
                            text = "(${displayLogs.size})",
                            fontFamily = FontFamily.Monospace,
                            fontSize = 11.sp,
                            color = TerminalCyan
                        )
                    }

                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(2.dp)
                    ) {
                        // Copy All Logs Button
                        IconButton(
                            onClick = {
                                if (displayLogs.isNotEmpty()) {
                                    val fullLogsText = displayLogs.joinToString("\n")
                                    val clipboard =
                                        context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                                    clipboard.setPrimaryClip(
                                        ClipData.newPlainText("$title Logs", fullLogsText)
                                    )
                                    Toast.makeText(context, "Copied logs to clipboard", Toast.LENGTH_SHORT).show()
                                } else {
                                    Toast.makeText(context, "No logs to copy", Toast.LENGTH_SHORT).show()
                                }
                            },
                            modifier = Modifier.size(30.dp)
                        ) {
                            Icon(
                                Icons.Default.ContentCopy,
                                contentDescription = "Copy Logs",
                                tint = TerminalCyan,
                                modifier = Modifier.size(15.dp)
                            )
                        }

                        // Clear Logs Button
                        IconButton(
                            onClick = onClearLogs,
                            modifier = Modifier.size(30.dp)
                        ) {
                            Icon(
                                Icons.Default.DeleteOutline,
                                contentDescription = "Clear Logs",
                                tint = TerminalRed,
                                modifier = Modifier.size(15.dp)
                            )
                        }

                        // Expand/Collapse height
                        IconButton(
                            onClick = { isLogExpanded = !isLogExpanded },
                            modifier = Modifier.size(30.dp)
                        ) {
                            Icon(
                                if (isLogExpanded) Icons.Default.VerticalAlignBottom else Icons.Default.VerticalAlignCenter,
                                contentDescription = "Toggle Height",
                                tint = TerminalTextDim,
                                modifier = Modifier.size(15.dp)
                            )
                        }

                        // Hide Logs section button
                        IconButton(
                            onClick = { showLogs = false },
                            modifier = Modifier.size(30.dp)
                        ) {
                            Icon(
                                Icons.Default.VisibilityOff,
                                contentDescription = "Hide Logs",
                                tint = TerminalTextDim,
                                modifier = Modifier.size(15.dp)
                            )
                        }
                    }
                }

                // Verbose vs Concise Mode Toggle Row
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                    modifier = Modifier
                        .fillMaxWidth()
                        .background(TerminalBlack, RoundedCornerShape(6.dp))
                        .border(0.5.dp, TerminalBorder, RoundedCornerShape(6.dp))
                        .padding(horizontal = 8.dp, vertical = 4.dp)
                ) {
                    Column(modifier = Modifier.weight(1f).padding(end = 8.dp)) {
                        Text(
                            text = if (isVerbose) "Verbose Stream" else "Concise Events",
                            fontFamily = FontFamily.Monospace,
                            fontWeight = FontWeight.Bold,
                            fontSize = 10.sp,
                            color = TerminalText
                        )
                        Text(
                            text = if (isVerbose) verboseSubtitle else conciseSubtitle,
                            fontFamily = FontFamily.Monospace,
                            fontSize = 9.sp,
                            color = TerminalTextDim
                        )
                    }
                    Switch(
                        checked = isVerbose,
                        onCheckedChange = { isVerbose = it },
                        modifier = Modifier.height(24.dp)
                    )
                }

                // Live Terminal Output Box
                val listHeight = if (isLogExpanded) 380.dp else 220.dp
                val listState = rememberLazyListState()

                // Auto-scroll to bottom on new log additions
                LaunchedEffect(displayLogs.size) {
                    val lastIndex = displayLogs.lastIndex
                    if (lastIndex >= 0) {
                        try {
                            listState.animateScrollToItem(lastIndex)
                        } catch (e: kotlinx.coroutines.CancellationException) {
                            throw e
                        } catch (_: Throwable) {
                        }
                    }
                }

                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(listHeight)
                        .background(TerminalBlack, RoundedCornerShape(6.dp))
                        .border(0.5.dp, TerminalBorder, RoundedCornerShape(6.dp))
                        .padding(8.dp)
                ) {
                    if (displayLogs.isEmpty()) {
                        Text(
                            text = if (isLive) liveEmptyText else idleEmptyText,
                            fontFamily = FontFamily.Monospace,
                            fontSize = 11.sp,
                            color = TerminalTextDim,
                            modifier = Modifier.align(Alignment.Center)
                        )
                    } else {
                        LazyColumn(
                            state = listState,
                            modifier = Modifier.fillMaxSize(),
                            verticalArrangement = Arrangement.spacedBy(3.dp)
                        ) {
                            items(displayLogs) { line ->
                                SelectionContainer {
                                    Text(
                                        text = line,
                                        fontFamily = FontFamily.Monospace,
                                        fontSize = 11.sp,
                                        color = colorMapper(line),
                                        lineHeight = 15.sp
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

/**
 * Standard log color classifier across all server and client engines.
 */
fun getStandardLogColor(line: String): Color {
    return when {
        line.contains("❌") || line.contains("⛔") || line.contains("🔒") || line.contains("ERR") || line.contains(
            "failed",
            ignoreCase = true
        ) -> TerminalRed

        line.contains("⚠️") || line.contains("WARN") || line.contains("🛑") -> TerminalAmber
        LogBufferHelper.isVerboseDisplayLine(line) -> TerminalTextDim
        line.contains("✅") || line.contains("🚀") || line.contains("started on port") || line.contains("Connected") -> TerminalGreen
        line.contains("▶️") || line.contains("📤") || line.contains("📥") || line.contains("STOR ") || line.contains("RETR ") -> TerminalCyan
        line.contains("📁") || line.contains("📂") || line.contains("🗑️") || line.contains("✏️") || line.contains("🔗") || line.contains(
            "🔌"
        ) || line.contains("📋") || line.contains("📡") || line.contains("LIST") -> TerminalBluePrompt

        else -> TerminalText
    }
}
