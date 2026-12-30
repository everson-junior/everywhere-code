package com.deepseek.everywhere.preferences;

import com.deepseek.everywhere.Activator;
import org.eclipse.core.runtime.preferences.AbstractPreferenceInitializer;
import org.eclipse.jface.preference.IPreferenceStore;

/**
 * Inicializador de valores padrão para as preferências do Everywhere.
 */
public class PreferenceInitializer extends AbstractPreferenceInitializer {

    @Override
    public void initializeDefaultPreferences() {
        IPreferenceStore store = Activator.getDefault().getPreferenceStore();
        store.setDefault(PreferenceConstants.P_AUTO_START, true);
        store.setDefault(PreferenceConstants.P_PORT, 0);
        store.setDefault(PreferenceConstants.P_PROFILE, "web");
        store.setDefault(PreferenceConstants.P_API_KEY, "");
        store.setDefault(PreferenceConstants.P_BASE_URL, "https://api.deepseek.com");
        store.setDefault(PreferenceConstants.P_CUSTOM_DSH_PATH, "");

        store.setDefault(PreferenceConstants.P_LC_ENABLED, true);
        store.setDefault(PreferenceConstants.P_LC_CHARS_PER_SECOND, 600);
        store.setDefault(PreferenceConstants.P_LC_MAX_DURATION_MS, 5000);
        store.setDefault(PreferenceConstants.P_LC_HIGHLIGHT_MS, 3000);
        store.setDefault(PreferenceConstants.P_LC_FOLLOW_CURSOR, true);
        store.setDefault(PreferenceConstants.P_LC_PRESERVE_FOCUS, true);
        store.setDefault(PreferenceConstants.P_LC_ANIMATE_NEW_FILES, true);
        store.setDefault(PreferenceConstants.P_LC_MAX_FILE_SIZE_KB, 512);
        store.setDefault(PreferenceConstants.P_LC_EXCLUDE, PreferenceConstants.LC_DEFAULT_EXCLUDE);
    }
}
