package com.goshare.app.data

enum class ConflictPolicy(val label: String, val description: String) {
    ASK("Ask", "Prompt each time a duplicate file is encountered"),
    OVERWRITE("Overwrite", "Replace existing files immediately"),
    SKIP("Skip", "Leave existing files untouched and skip transfer"),
    KEEP_BOTH("Keep Both", "Rename new file safely (e.g. file (1).ext)")
}

/**
 * Configuration settings for the Multi-Protocol Client runtime.
 */
data class ClientSettings(
    val downloadDirectory: String = "",       // Real filesystem path, default: Downloads folder
    val connectionTimeoutSec: Int = 15,       // Timeout for connecting (e.g. 5, 10, 15, 30, 60)
    val conflictPolicy: ConflictPolicy = ConflictPolicy.KEEP_BOTH,
    val showHiddenFiles: Boolean = true
) {
    val overwriteExisting: Boolean get() = conflictPolicy == ConflictPolicy.OVERWRITE
    val overwriteExistingFiles: Boolean get() = overwriteExisting

    companion object {
        val TIMEOUT_OPTIONS = listOf(5, 10, 15, 30, 60)
    }
}
