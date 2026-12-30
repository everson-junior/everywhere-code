package com.deepseek.everywhere.preferences;

/**
 * Constantes para preferências do plugin Everywhere.
 */
public final class PreferenceConstants {
    private PreferenceConstants() {}

    public static final String P_AUTO_START = "autoStart";
    public static final String P_PORT = "port";
    public static final String P_PROFILE = "profile";
    public static final String P_API_KEY = "apiKey";
    public static final String P_BASE_URL = "baseUrl";
    public static final String P_CUSTOM_DSH_PATH = "customDshPath";

    // Live Coding (UNIFIED.md, contrato 3): mesmos nomes e padrões da extensão do VS Code.
    public static final String P_LC_ENABLED = "liveCoding.enabled";
    public static final String P_LC_CHARS_PER_SECOND = "liveCoding.charsPerSecond";
    public static final String P_LC_MAX_DURATION_MS = "liveCoding.maxDurationPerFileMs";
    public static final String P_LC_HIGHLIGHT_MS = "liveCoding.highlightDurationMs";
    public static final String P_LC_FOLLOW_CURSOR = "liveCoding.followCursor";
    public static final String P_LC_PRESERVE_FOCUS = "liveCoding.preserveFocus";
    public static final String P_LC_ANIMATE_NEW_FILES = "liveCoding.animateNewFiles";
    public static final String P_LC_MAX_FILE_SIZE_KB = "liveCoding.maxFileSizeKB";
    /** Lista separada por vírgulas. */
    public static final String P_LC_EXCLUDE = "liveCoding.exclude";

    public static final String LC_DEFAULT_EXCLUDE = String.join(",",
            "node_modules", ".git", "dist", "out", "build", ".next", ".nuxt", "coverage", "target", "bin",
            "obj", ".venv", "venv", "__pycache__", ".vscode-test", ".gradle", ".idea", ".vs", ".metadata");
}
