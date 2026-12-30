package com.deepseek.everywhere.preferences;

import com.deepseek.everywhere.Activator;
import org.eclipse.jface.preference.BooleanFieldEditor;
import org.eclipse.jface.preference.FieldEditorPreferencePage;
import org.eclipse.jface.preference.FileFieldEditor;
import org.eclipse.jface.preference.IntegerFieldEditor;
import org.eclipse.jface.preference.StringFieldEditor;
import org.eclipse.swt.SWT;
import org.eclipse.swt.layout.GridData;
import org.eclipse.swt.widgets.Composite;
import org.eclipse.swt.widgets.Label;
import org.eclipse.ui.IWorkbench;
import org.eclipse.ui.IWorkbenchPreferencePage;

/**
 * Página de preferências do Everywhere no Eclipse (Window -> Preferences -> Everywhere).
 */
public class EverywherePreferencePage extends FieldEditorPreferencePage implements IWorkbenchPreferencePage {

    public EverywherePreferencePage() {
        super(GRID);
        setPreferenceStore(Activator.getDefault().getPreferenceStore());
        setDescription("Configurações do EveryWhere Harness Runtime (Everywhere) e do Live Coding");
    }

    @Override
    public void createFieldEditors() {
        addField(new BooleanFieldEditor(
                PreferenceConstants.P_AUTO_START,
                "&Iniciar automaticamente ao abrir a visualização",
                getFieldEditorParent()));

        IntegerFieldEditor portEditor = new IntegerFieldEditor(
                PreferenceConstants.P_PORT,
                "&Porta do Servidor HTTP (0 para porta livre automática):",
                getFieldEditorParent());
        portEditor.setValidRange(0, 65535);
        addField(portEditor);

        addField(new StringFieldEditor(
                PreferenceConstants.P_PROFILE,
                "&Perfil do Harness (padrão: 'web'):",
                getFieldEditorParent()));

        StringFieldEditor apiKeyEditor = new StringFieldEditor(
                PreferenceConstants.P_API_KEY,
                "&EveryWhere API Key (opcional, aceita via env):",
                getFieldEditorParent());
        apiKeyEditor.getTextControl(getFieldEditorParent()).setEchoChar('*');
        addField(apiKeyEditor);

        addField(new StringFieldEditor(
                PreferenceConstants.P_BASE_URL,
                "&URL Base da API EveryWhere:",
                getFieldEditorParent()));

        FileFieldEditor dshPathEditor = new FileFieldEditor(
                PreferenceConstants.P_CUSTOM_DSH_PATH,
                "&Caminho customizado do executável (ewh / dsh):",
                getFieldEditorParent());
        dshPathEditor.setEmptyStringAllowed(true);
        addField(dshPathEditor);

        createLiveCodingFields();
    }

    /** Live Coding: abre e anima arquivos alterados fora do editor (agente do DSH, scripts, git). */
    private void createLiveCodingFields() {
        Composite parent = getFieldEditorParent();
        Label separator = new Label(parent, SWT.SEPARATOR | SWT.HORIZONTAL);
        separator.setLayoutData(new GridData(SWT.FILL, SWT.CENTER, true, false, 3, 1));
        Label title = new Label(parent, SWT.NONE);
        title.setText("Live Coding (arquivos alterados fora do editor são abertos e animados)");
        title.setLayoutData(new GridData(SWT.FILL, SWT.CENTER, true, false, 3, 1));

        addField(new BooleanFieldEditor(PreferenceConstants.P_LC_ENABLED,
                "&Ligar Live Coding", getFieldEditorParent()));
        addField(range(new IntegerFieldEditor(PreferenceConstants.P_LC_CHARS_PER_SECOND,
                "Velocidade (caracteres por segundo):", getFieldEditorParent()), 10, 1_000_000));
        addField(range(new IntegerFieldEditor(PreferenceConstants.P_LC_MAX_DURATION_MS,
                "Duração máxima por arquivo (ms):", getFieldEditorParent()), 0, 600_000));
        addField(range(new IntegerFieldEditor(PreferenceConstants.P_LC_HIGHLIGHT_MS,
                "Manter o destaque depois da animação (ms):", getFieldEditorParent()), 0, 600_000));
        addField(new BooleanFieldEditor(PreferenceConstants.P_LC_FOLLOW_CURSOR,
                "Acompanhar o cursor da animação (rolar o editor)", getFieldEditorParent()));
        addField(new BooleanFieldEditor(PreferenceConstants.P_LC_PRESERVE_FOCUS,
                "Não roubar o foco ao abrir o arquivo", getFieldEditorParent()));
        addField(new BooleanFieldEditor(PreferenceConstants.P_LC_ANIMATE_NEW_FILES,
                "Animar arquivos novos", getFieldEditorParent()));
        addField(range(new IntegerFieldEditor(PreferenceConstants.P_LC_MAX_FILE_SIZE_KB,
                "Tamanho máximo do arquivo (KB):", getFieldEditorParent()), 1, 1_000_000));
        addField(new StringFieldEditor(PreferenceConstants.P_LC_EXCLUDE,
                "Pastas ignoradas (separadas por vírgula):", getFieldEditorParent()));
    }

    private static IntegerFieldEditor range(IntegerFieldEditor editor, int min, int max) {
        editor.setValidRange(min, max);
        return editor;
    }

    @Override
    public void init(IWorkbench workbench) {
    }
}
