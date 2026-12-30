package com.deepseek.everywhere.settings

/** Configurações do Live Coding, guardadas dentro de [EverywhereSettingsState]. */
class LiveCodingSettings {
    var enabled: Boolean = true
    var charsPerSecond: Int = 600
    var maxDurationPerFileMs: Int = 5000
    var highlightDurationMs: Int = 3000
    var followCursor: Boolean = true
    var preserveFocus: Boolean = true
    var animateNewFiles: Boolean = true
    var maxFileSizeKB: Int = 512
    var exclude: MutableList<String> = DEFAULT_EXCLUDE.toMutableList()

    companion object {
        val DEFAULT_EXCLUDE: List<String> = listOf(
            "node_modules", ".git", "dist", "out", "build", ".next", ".nuxt", "coverage", "target", "bin", "obj",
            ".venv", "venv", "__pycache__", ".vscode-test", ".gradle", ".idea", ".vs", ".metadata",
        )
    }
}
