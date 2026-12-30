package com.deepseek.everywhere.livecoding;

import java.util.LinkedHashSet;
import java.util.Set;

import org.eclipse.jface.preference.IPreferenceStore;

import com.deepseek.everywhere.preferences.PreferenceConstants;

/** Snapshot imutável das preferências do Live Coding. */
record LiveCodingSettings(
        boolean enabled,
        int charsPerSecond,
        int maxDurationPerFileMs,
        int highlightDurationMs,
        boolean followCursor,
        boolean preserveFocus,
        boolean animateNewFiles,
        int maxFileSizeKB,
        Set<String> exclude) {

    static LiveCodingSettings read(IPreferenceStore store) {
        return new LiveCodingSettings(
                store.getBoolean(PreferenceConstants.P_LC_ENABLED),
                Math.max(10, store.getInt(PreferenceConstants.P_LC_CHARS_PER_SECOND)),
                Math.max(0, store.getInt(PreferenceConstants.P_LC_MAX_DURATION_MS)),
                Math.max(0, store.getInt(PreferenceConstants.P_LC_HIGHLIGHT_MS)),
                store.getBoolean(PreferenceConstants.P_LC_FOLLOW_CURSOR),
                store.getBoolean(PreferenceConstants.P_LC_PRESERVE_FOCUS),
                store.getBoolean(PreferenceConstants.P_LC_ANIMATE_NEW_FILES),
                Math.max(1, store.getInt(PreferenceConstants.P_LC_MAX_FILE_SIZE_KB)),
                parseList(store.getString(PreferenceConstants.P_LC_EXCLUDE)));
    }

    static Set<String> parseList(String value) {
        Set<String> out = new LinkedHashSet<>();
        if (value == null) return out;
        for (String part : value.split("[,;\\r\\n]")) {
            String s = part.trim();
            if (!s.isEmpty()) out.add(s);
        }
        return Set.copyOf(out);
    }
}
