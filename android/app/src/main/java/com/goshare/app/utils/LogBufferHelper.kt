package com.goshare.app.utils

object LogBufferHelper {
    const val VERBOSE_MARKER = "[VERBOSE]"
    const val VERBOSE_DISPLAY_MARKER = "[V]"

    fun isVerboseLine(line: String): Boolean {
        return line.contains(VERBOSE_MARKER)
    }

    fun isVerboseDisplayLine(line: String): Boolean {
        return line.contains("$VERBOSE_DISPLAY_MARKER ") || line.contains(VERBOSE_MARKER)
    }

    fun formatForVerboseDisplay(line: String): String {
        return if (line.contains("$VERBOSE_MARKER ")) {
            line.replace("$VERBOSE_MARKER ", "$VERBOSE_DISPLAY_MARKER ")
        } else if (line.contains(VERBOSE_MARKER)) {
            line.replace(VERBOSE_MARKER, VERBOSE_DISPLAY_MARKER)
        } else {
            line
        }
    }

    /**
     * Appends a log line while bounding total buffer size to [maxTotal] entries.
     * When evicting old entries, drops oldest [VERBOSE_MARKER] lines first so at least
     * [minConcise] concise events remain protected during high-throughput verbose bursts.
     */
    fun appendBounded(
        current: List<String>,
        entry: String,
        maxTotal: Int = 1000,
        minConcise: Int = 300
    ): List<String> {
        val updated = current.toMutableList().apply { add(entry) }
        while (updated.size > maxTotal) {
            val conciseCount = updated.count { !isVerboseLine(it) }
            if (conciseCount <= minConcise) {
                val oldestVerboseIdx = updated.indexOfFirst { isVerboseLine(it) }
                if (oldestVerboseIdx >= 0) {
                    updated.removeAt(oldestVerboseIdx)
                    continue
                }
            }
            updated.removeAt(0)
        }
        return updated
    }
}
