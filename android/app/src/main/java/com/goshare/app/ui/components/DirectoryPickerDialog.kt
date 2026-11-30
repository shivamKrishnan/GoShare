package com.goshare.app.ui.components

import android.os.Environment
import android.widget.Toast
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.goshare.app.ui.theme.*
import java.io.File

@Composable
fun DirectoryPickerDialog(
    initialPath: String,
    title: String = "Choose Root Directory",
    onSelect: (String) -> Unit,
    onOpenSystemPicker: (() -> Unit)? = null,
    onDismiss: () -> Unit
) {
    val context = LocalContext.current
    val internalRoot = remember { Environment.getExternalStorageDirectory().absolutePath }

    var currentPath by remember(initialPath) {
        val candidate = File(initialPath)
        mutableStateOf(
            if (initialPath.isNotBlank() && candidate.exists() && candidate.isDirectory) {
                candidate.absolutePath
            } else {
                internalRoot
            }
        )
    }
    var showHidden by remember { mutableStateOf(false) }
    var showCreateFolder by remember { mutableStateOf(false) }
    var newFolderName by remember { mutableStateOf("") }
    var refreshTick by remember { mutableIntStateOf(0) }

    val quickRoots = remember {
        val roots = mutableListOf<Pair<String, String>>()
        roots.add("Internal Root" to internalRoot)

        // Detect external SD cards / USB OTG mounted under /storage
        try {
            File("/storage").listFiles()?.forEach { f ->
                val name = f.name
                if (f.isDirectory && name != "emulated" && name != "self" && f.canRead()) {
                    roots.add("Storage: $name" to f.absolutePath)
                }
            }
        } catch (_: Exception) {}

        val downloads = Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS).absolutePath
        val documents = Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOCUMENTS).absolutePath
        val dcim = Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DCIM).absolutePath
        roots.add("Downloads" to downloads)
        roots.add("Documents" to documents)
        roots.add("DCIM" to dcim)

        val storageParent = File("/storage")
        if (storageParent.exists() && storageParent.isDirectory && storageParent.canRead()) {
            roots.add("/storage" to "/storage")
        }
        val sysRoot = File("/")
        if (sysRoot.exists() && sysRoot.isDirectory) {
            roots.add("Device /" to "/")
        }
        roots.distinctBy { it.second }
    }

    val currentDir = remember(currentPath, refreshTick) { File(currentPath) }
    val parentFile = remember(currentDir) { currentDir.parentFile }
    val subdirectories = remember(currentPath, showHidden, refreshTick) {
        val children = try {
            currentDir.listFiles()
        } catch (_: Exception) {
            null
        }
        if (children == null) {
            null
        } else {
            children
                .filter { it.isDirectory && (showHidden || !it.name.startsWith(".")) }
                .sortedBy { it.name.lowercase() }
        }
    }

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false)
    ) {
        Card(
            shape = RoundedCornerShape(10.dp),
            colors = CardDefaults.cardColors(containerColor = TerminalSurface),
            border = BorderStroke(1.dp, TerminalBorder),
            modifier = Modifier
                .fillMaxWidth(0.94f)
                .fillMaxHeight(0.84f)
        ) {
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(14.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                // Header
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
                            Icons.Default.FolderOpen,
                            contentDescription = null,
                            tint = TerminalGreen,
                            modifier = Modifier.size(20.dp)
                        )
                        Text(
                            text = title,
                            fontFamily = FontFamily.Monospace,
                            fontWeight = FontWeight.Bold,
                            fontSize = 14.sp,
                            color = TerminalText,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                        IconButton(
                            onClick = { showHidden = !showHidden },
                            modifier = Modifier.size(30.dp)
                        ) {
                            Icon(
                                if (showHidden) Icons.Default.Visibility else Icons.Default.VisibilityOff,
                                contentDescription = "Toggle hidden folders",
                                tint = if (showHidden) TerminalCyan else TerminalTextDim,
                                modifier = Modifier.size(18.dp)
                            )
                        }
                        IconButton(
                            onClick = { showCreateFolder = !showCreateFolder },
                            modifier = Modifier.size(30.dp)
                        ) {
                            Icon(
                                Icons.Default.CreateNewFolder,
                                contentDescription = "New Folder",
                                tint = TerminalCyan,
                                modifier = Modifier.size(18.dp)
                            )
                        }
                        IconButton(
                            onClick = onDismiss,
                            modifier = Modifier.size(30.dp)
                        ) {
                            Icon(
                                Icons.Default.Close,
                                contentDescription = "Close",
                                tint = TerminalTextDim,
                                modifier = Modifier.size(18.dp)
                            )
                        }
                    }
                }

                // Quick Storage Roots
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    quickRoots.forEach { (label, path) ->
                        val selected = currentPath == path
                        FilterChip(
                            selected = selected,
                            onClick = { currentPath = path },
                            label = { Text(label, fontFamily = FontFamily.Monospace, fontSize = 10.sp) },
                            shape = RoundedCornerShape(4.dp),
                            colors = FilterChipDefaults.filterChipColors(
                                selectedContainerColor = TerminalGreenContainer,
                                selectedLabelColor = TerminalGreen,
                                containerColor = TerminalBlack,
                                labelColor = TerminalTextDim
                            ),
                            border = FilterChipDefaults.filterChipBorder(
                                enabled = true,
                                selected = selected,
                                borderColor = TerminalBorder,
                                selectedBorderColor = TerminalGreen
                            )
                        )
                    }
                }

                // Current Path Bar + Up Button
                Surface(
                    shape = RoundedCornerShape(6.dp),
                    color = TerminalBlack,
                    border = BorderStroke(0.5.dp, TerminalBorder),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 6.dp)
                    ) {
                        IconButton(
                            onClick = {
                                if (parentFile != null) {
                                    currentPath = parentFile.absolutePath
                                }
                            },
                            enabled = parentFile != null,
                            modifier = Modifier.size(28.dp)
                        ) {
                            Icon(
                                Icons.AutoMirrored.Filled.ArrowBack,
                                contentDescription = "Parent folder",
                                tint = if (parentFile != null) TerminalCyan else TerminalTextDim,
                                modifier = Modifier.size(16.dp)
                            )
                        }
                        Spacer(modifier = Modifier.width(6.dp))
                        Text(
                            text = currentPath,
                            fontFamily = FontFamily.Monospace,
                            fontSize = 11.sp,
                            color = TerminalGreen,
                            modifier = Modifier
                                .weight(1f)
                                .horizontalScroll(rememberScrollState()),
                            maxLines = 1
                        )
                    }
                }

                // Optional inline New Folder input
                if (showCreateFolder) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        OutlinedTextField(
                            value = newFolderName,
                            onValueChange = { newFolderName = it },
                            label = { Text("New folder name", fontFamily = FontFamily.Monospace, fontSize = 11.sp) },
                            textStyle = LocalTextStyle.current.copy(fontFamily = FontFamily.Monospace, fontSize = 12.sp),
                            singleLine = true,
                            modifier = Modifier.weight(1f)
                        )
                        Button(
                            onClick = {
                                val trimmed = newFolderName.trim()
                                if (trimmed.isNotEmpty() && !trimmed.contains("/")) {
                                    val target = File(currentDir, trimmed)
                                    if (target.exists() || target.mkdirs()) {
                                        currentPath = target.absolutePath
                                        newFolderName = ""
                                        showCreateFolder = false
                                        refreshTick++
                                    } else {
                                        Toast.makeText(context, "Failed to create folder here", Toast.LENGTH_SHORT).show()
                                    }
                                }
                            },
                            shape = RoundedCornerShape(4.dp),
                            colors = ButtonDefaults.buttonColors(containerColor = TerminalCyan, contentColor = TerminalBlack)
                        ) {
                            Text("Create", fontFamily = FontFamily.Monospace, fontSize = 11.sp, fontWeight = FontWeight.Bold)
                        }
                    }
                }

                // Subdirectory List
                Box(
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxWidth()
                        .background(TerminalBlack, RoundedCornerShape(6.dp))
                ) {
                    when {
                        subdirectories == null -> {
                            Column(
                                modifier = Modifier
                                    .fillMaxSize()
                                    .padding(16.dp),
                                verticalArrangement = Arrangement.Center,
                                horizontalAlignment = Alignment.CenterHorizontally
                            ) {
                                Icon(
                                    Icons.Default.Lock,
                                    contentDescription = null,
                                    tint = TerminalAmber,
                                    modifier = Modifier.size(28.dp)
                                )
                                Spacer(modifier = Modifier.height(8.dp))
                                Text(
                                    text = "Directory listing restricted by Android OS at $currentPath",
                                    fontFamily = FontFamily.Monospace,
                                    fontSize = 11.sp,
                                    color = TerminalAmber
                                )
                                Spacer(modifier = Modifier.height(6.dp))
                                Text(
                                    text = "Tap 'Internal Root' above or navigate to /storage/emulated/0.",
                                    fontFamily = FontFamily.Monospace,
                                    fontSize = 10.sp,
                                    color = TerminalTextDim
                                )
                            }
                        }

                        subdirectories.isEmpty() -> {
                            Column(
                                modifier = Modifier
                                    .fillMaxSize()
                                    .padding(16.dp),
                                verticalArrangement = Arrangement.Center,
                                horizontalAlignment = Alignment.CenterHorizontally
                            ) {
                                Icon(
                                    Icons.Default.FolderOpen,
                                    contentDescription = null,
                                    tint = TerminalTextDim,
                                    modifier = Modifier.size(28.dp)
                                )
                                Spacer(modifier = Modifier.height(6.dp))
                                Text(
                                    text = "No subdirectories",
                                    fontFamily = FontFamily.Monospace,
                                    fontSize = 11.sp,
                                    color = TerminalTextDim
                                )
                            }
                        }

                        else -> {
                            LazyColumn(
                                modifier = Modifier.fillMaxSize(),
                                contentPadding = PaddingValues(vertical = 4.dp)
                            ) {
                                items(subdirectories, key = { it.absolutePath }) { dir ->
                                    Row(
                                        verticalAlignment = Alignment.CenterVertically,
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .clickable { currentPath = dir.absolutePath }
                                            .padding(horizontal = 10.dp, vertical = 9.dp)
                                    ) {
                                        Icon(
                                            Icons.Default.Folder,
                                            contentDescription = null,
                                            tint = TerminalAmber,
                                            modifier = Modifier.size(18.dp)
                                        )
                                        Spacer(modifier = Modifier.width(10.dp))
                                        Text(
                                            text = dir.name,
                                            fontFamily = FontFamily.Monospace,
                                            fontSize = 12.sp,
                                            color = TerminalText,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis,
                                            modifier = Modifier.weight(1f)
                                        )
                                        Icon(
                                            Icons.Default.ChevronRight,
                                            contentDescription = null,
                                            tint = TerminalTextDim,
                                            modifier = Modifier.size(16.dp)
                                        )
                                    }
                                    HorizontalDivider(thickness = 0.5.dp, color = TerminalBorder.copy(alpha = 0.4f))
                                }
                            }
                        }
                    }
                }

                // Bottom Actions
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    if (onOpenSystemPicker != null) {
                        OutlinedButton(
                            onClick = {
                                onDismiss()
                                onOpenSystemPicker()
                            },
                            shape = RoundedCornerShape(4.dp),
                            border = BorderStroke(1.dp, TerminalBorder)
                        ) {
                            Text(
                                text = "System Picker",
                                fontFamily = FontFamily.Monospace,
                                fontSize = 11.sp,
                                color = TerminalTextDim
                            )
                        }
                    }
                    Spacer(modifier = Modifier.weight(1f))
                    TextButton(onClick = onDismiss) {
                        Text(
                            text = "Cancel",
                            fontFamily = FontFamily.Monospace,
                            fontSize = 11.sp,
                            color = TerminalTextDim
                        )
                    }
                    Button(
                        onClick = {
                            onSelect(currentPath)
                            onDismiss()
                        },
                        shape = RoundedCornerShape(4.dp),
                        colors = ButtonDefaults.buttonColors(
                            containerColor = TerminalGreen,
                            contentColor = TerminalOnGreen
                        )
                    ) {
                        Icon(
                            Icons.Default.Check,
                            contentDescription = null,
                            modifier = Modifier.size(15.dp)
                        )
                        Spacer(modifier = Modifier.width(5.dp))
                        Text(
                            text = "Use This Folder",
                            fontFamily = FontFamily.Monospace,
                            fontSize = 11.sp,
                            fontWeight = FontWeight.Bold
                        )
                    }
                }
            }
        }
    }
}
