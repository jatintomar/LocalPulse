package com.example.data

import com.example.model.SelectedTransferItem

data class ExcludeFilterResult(
    val kept: List<SelectedTransferItem>,
    val excludedCount: Int,
    val excludedBytes: Long
)

/**
 * `.pulseignore`-style pattern matcher for excluding caches, thumbnails, temporary files,
 * and user-specified glob/folder patterns during folder & bulk transfers.
 *
 * Supported rules (comma or newline separated):
 * - Folder / segment name: `.thumbnails`, `Cache`, `node_modules`, `.git`
 * - Suffix / prefix / wildcard globs: `*.tmp`, `*.part`, `*.log`, `~*`, `*_cache*`
 * - Exact filenames: `.DS_Store`, `Thumbs.db`, `.nomedia`
 */
object ExcludePatternMatcher {

    const val DEFAULT_PATTERNS =
        ".thumbnails, Cache, cache, code_cache, *.tmp, *.part, *.log, .DS_Store, Thumbs.db"

    val PRESET_THUMBNAILS_CACHE = listOf(".thumbnails", "Cache", "cache", "code_cache", ".cache")
    val PRESET_TEMP_LOGS = listOf("*.tmp", "*.part", "*.log", "*.bak", "~*")
    val PRESET_SYSTEM_JUNK = listOf(".DS_Store", "Thumbs.db", "desktop.ini", ".Trash*")
    val PRESET_DEV_BUILD = listOf("node_modules", ".git", "build", ".gradle")

    fun parsePatterns(raw: String): List<String> {
        return raw.split(',', '\n', ';')
            .map { it.trim() }
            .filter { it.isNotEmpty() && !it.startsWith("#") }
            .distinct()
    }

    fun formatPatterns(patterns: Collection<String>): String {
        return patterns
            .map { it.trim() }
            .filter { it.isNotEmpty() }
            .distinct()
            .joinToString(", ")
    }

    fun hasAllPresetPatterns(raw: String, preset: List<String>): Boolean {
        val current = parsePatterns(raw).map { it.lowercase() }.toSet()
        return preset.all { it.lowercase() in current }
    }

    fun togglePreset(raw: String, preset: List<String>): String {
        val current = parsePatterns(raw).toMutableList()
        val lowerPreset = preset.map { it.lowercase() }.toSet()
        return if (hasAllPresetPatterns(raw, preset)) {
            formatPatterns(current.filterNot { it.lowercase() in lowerPreset })
        } else {
            val existingLower = current.map { it.lowercase() }.toSet()
            preset.forEach { rule ->
                if (rule.lowercase() !in existingLower) {
                    current.add(rule)
                }
            }
            formatPatterns(current)
        }
    }

    fun filterItems(
        items: List<SelectedTransferItem>,
        enabled: Boolean,
        rawPatterns: String
    ): ExcludeFilterResult {
        if (!enabled || items.isEmpty()) {
            return ExcludeFilterResult(kept = items, excludedCount = 0, excludedBytes = 0L)
        }
        val compiled = parsePatterns(rawPatterns).map { globToRegex(it) }
        if (compiled.isEmpty()) {
            return ExcludeFilterResult(kept = items, excludedCount = 0, excludedBytes = 0L)
        }

        val kept = ArrayList<SelectedTransferItem>(items.size)
        var excludedCount = 0
        var excludedBytes = 0L

        for (item in items) {
            if (matchesAny(item.fileName, item.relativePath, compiled)) {
                excludedCount++
                excludedBytes += item.size.coerceAtLeast(0L)
            } else {
                kept.add(item)
            }
        }
        return ExcludeFilterResult(
            kept = kept,
            excludedCount = excludedCount,
            excludedBytes = excludedBytes
        )
    }

    fun matchesPath(fileName: String, relativePath: String?, rawPatterns: String): Boolean {
        val compiled = parsePatterns(rawPatterns).map { globToRegex(it) }
        if (compiled.isEmpty()) return false
        return matchesAny(fileName, relativePath, compiled)
    }

    private fun matchesAny(
        fileName: String,
        relativePath: String?,
        regexes: List<Regex>
    ): Boolean {
        val cleanName = fileName.trim()
        val pathSegments = relativePath
            ?.replace('\\', '/')
            ?.split('/')
            ?.filter { it.isNotBlank() }
            ?: emptyList()
        val fullPath = relativePath?.replace('\\', '/')?.trim('/')

        for (regex in regexes) {
            if (regex.matches(cleanName)) return true
            if (fullPath != null && regex.matches(fullPath)) return true
            if (pathSegments.any { regex.matches(it) }) return true
        }
        return false
    }

    private fun globToRegex(pattern: String): Regex {
        val clean = pattern.trim().trim('/')
        val sb = StringBuilder("^")
        for (ch in clean) {
            when (ch) {
                '*' -> sb.append(".*")
                '?' -> sb.append(".")
                '.', '(', ')', '+', '|', '^', '$', '@', '%', '[', ']', '{', '}', '\\' -> {
                    sb.append('\\').append(ch)
                }
                else -> sb.append(ch)
            }
        }
        sb.append('$')
        return Regex(sb.toString(), RegexOption.IGNORE_CASE)
    }
}
