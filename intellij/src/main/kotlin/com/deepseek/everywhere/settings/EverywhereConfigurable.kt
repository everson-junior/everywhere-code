package com.deepseek.everywhere.settings

import com.intellij.openapi.fileChooser.FileChooserDescriptorFactory
import com.intellij.openapi.options.Configurable
import com.intellij.openapi.ui.TextFieldWithBrowseButton
import com.deepseek.everywhere.livecoding.LiveCodingService
import com.intellij.ui.TitledSeparator
import com.intellij.ui.components.JBCheckBox
import com.intellij.ui.components.JBLabel
import com.intellij.ui.components.JBPasswordField
import com.intellij.ui.components.JBTextField
import com.intellij.util.ui.FormBuilder
import com.intellij.util.ui.UIUtil
import javax.swing.JComponent
import javax.swing.JPanel

class EverywhereConfigurable : Configurable {
    private var mainPanel: JPanel? = null
    private val autoStartCheckBox = JBCheckBox("Iniciar o agente automaticamente ao abrir a Tool Window (Auto-Start)")
    private val portField = JBTextField()
    private val profileField = JBTextField()
    private val apiKeyField = JBPasswordField()
    private val baseUrlField = JBTextField()
    private val customDshPathField = TextFieldWithBrowseButton()

    // Live Coding
    private val lcEnabled = JBCheckBox("Ligar o Live Coding (abrir e animar arquivos alterados fora do editor)")
    private val lcCharsPerSecond = JBTextField()
    private val lcMaxDuration = JBTextField()
    private val lcHighlightDuration = JBTextField()
    private val lcFollowCursor = JBCheckBox("Rolar o editor acompanhando o cursor da animação")
    private val lcPreserveFocus = JBCheckBox("Não roubar o foco ao abrir o arquivo")
    private val lcAnimateNewFiles = JBCheckBox("Animar arquivos novos desde o início")
    private val lcMaxFileSize = JBTextField()
    private val lcExclude = JBTextField()

    override fun getDisplayName(): String = "EveryWhere Harness"

    override fun createComponent(): JComponent {
        customDshPathField.addBrowseFolderListener(
            "Selecionar Executável EveryWhere Harness (ewh / dsh)",
            "Localize o binário ewh, dsh ou executável em seu sistema",
            null,
            FileChooserDescriptorFactory.createSingleFileNoJarsDescriptor()
        )

        mainPanel = FormBuilder.createFormBuilder()
            .addLabeledComponent(JBLabel("Caminho personalizado do executável:"), customDshPathField, 1, false)
            .addTooltip("Deixe em branco para detecção automática no PATH/npm/pnpm padrão.")
            .addSeparator()
            .addLabeledComponent(JBLabel("Porta do servidor (0 = automática):"), portField, 1, false)
            .addLabeledComponent(JBLabel("Perfil de execução:"), profileField, 1, false)
            .addTooltip("Padrão: 'web' (outras opções incluem 'headless' ou 'tui').")
            .addSeparator()
            .addLabeledComponent(JBLabel("EveryWhere API Key:"), apiKeyField, 1, false)
            .addTooltip("Opcional se a variável de ambiente EVERYWHERE_API_KEY ou DEEPSEEK_API_KEY já estiver configurada.")
            .addLabeledComponent(JBLabel("Base URL da API:"), baseUrlField, 1, false)
            .addSeparator()
            .addComponent(autoStartCheckBox, 1)
            .addComponent(TitledSeparator("Live Coding"), 8)
            .addComponent(lcEnabled, 1)
            .addLabeledComponent(JBLabel("Caracteres por segundo:"), lcCharsPerSecond, 1, false)
            .addLabeledComponent(JBLabel("Duração máxima por arquivo (ms):"), lcMaxDuration, 1, false)
            .addLabeledComponent(JBLabel("Manter destaque depois da animação (ms):"), lcHighlightDuration, 1, false)
            .addComponent(lcFollowCursor, 1)
            .addComponent(lcPreserveFocus, 1)
            .addComponent(lcAnimateNewFiles, 1)
            .addLabeledComponent(JBLabel("Tamanho máximo de arquivo (KB):"), lcMaxFileSize, 1, false)
            .addLabeledComponent(JBLabel("Pastas ignoradas:"), lcExclude, 1, false)
            .addTooltip("Separadas por vírgula. Um caminho é ignorado se qualquer pasta dele estiver na lista.")
            .addComponentFillVertically(JPanel(), 0)
            .panel

        return mainPanel!!
    }

    override fun isModified(): Boolean {
        val state = EverywhereSettingsState.instance
        var modified = autoStartCheckBox.isSelected != state.autoStart
        modified = modified || portField.text.trim() != state.port.toString()
        modified = modified || profileField.text.trim() != state.profile
        modified = modified || String(apiKeyField.password).trim() != state.apiKey
        modified = modified || baseUrlField.text.trim() != state.baseUrl
        modified = modified || customDshPathField.text.trim() != state.customDshPath
        val lc = state.liveCoding
        modified = modified || lcEnabled.isSelected != lc.enabled
        modified = modified || lcCharsPerSecond.text.trim() != lc.charsPerSecond.toString()
        modified = modified || lcMaxDuration.text.trim() != lc.maxDurationPerFileMs.toString()
        modified = modified || lcHighlightDuration.text.trim() != lc.highlightDurationMs.toString()
        modified = modified || lcFollowCursor.isSelected != lc.followCursor
        modified = modified || lcPreserveFocus.isSelected != lc.preserveFocus
        modified = modified || lcAnimateNewFiles.isSelected != lc.animateNewFiles
        modified = modified || lcMaxFileSize.text.trim() != lc.maxFileSizeKB.toString()
        modified = modified || parseList(lcExclude.text) != lc.exclude
        return modified
    }

    override fun apply() {
        val state = EverywhereSettingsState.instance
        state.autoStart = autoStartCheckBox.isSelected
        state.port = portField.text.trim().toIntOrNull() ?: 0
        state.profile = profileField.text.trim().ifEmpty { "web" }
        state.apiKey = String(apiKeyField.password).trim()
        state.baseUrl = baseUrlField.text.trim().ifEmpty { "https://api.deepseek.com" }
        state.customDshPath = customDshPathField.text.trim()

        val lc = state.liveCoding
        val wasEnabled = lc.enabled
        lc.enabled = lcEnabled.isSelected
        lc.charsPerSecond = lcCharsPerSecond.text.trim().toIntOrNull()?.coerceAtLeast(10) ?: 600
        lc.maxDurationPerFileMs = lcMaxDuration.text.trim().toIntOrNull()?.coerceAtLeast(0) ?: 5000
        lc.highlightDurationMs = lcHighlightDuration.text.trim().toIntOrNull()?.coerceAtLeast(0) ?: 3000
        lc.followCursor = lcFollowCursor.isSelected
        lc.preserveFocus = lcPreserveFocus.isSelected
        lc.animateNewFiles = lcAnimateNewFiles.isSelected
        lc.maxFileSizeKB = lcMaxFileSize.text.trim().toIntOrNull()?.coerceAtLeast(1) ?: 512
        lc.exclude = parseList(lcExclude.text).toMutableList()
        if (wasEnabled != lc.enabled) LiveCodingService.enabledChanged()
        reset()
    }

    override fun reset() {
        val state = EverywhereSettingsState.instance
        autoStartCheckBox.isSelected = state.autoStart
        portField.text = state.port.toString()
        profileField.text = state.profile
        apiKeyField.text = state.apiKey
        baseUrlField.text = state.baseUrl
        customDshPathField.text = state.customDshPath

        val lc = state.liveCoding
        lcEnabled.isSelected = lc.enabled
        lcCharsPerSecond.text = lc.charsPerSecond.toString()
        lcMaxDuration.text = lc.maxDurationPerFileMs.toString()
        lcHighlightDuration.text = lc.highlightDurationMs.toString()
        lcFollowCursor.isSelected = lc.followCursor
        lcPreserveFocus.isSelected = lc.preserveFocus
        lcAnimateNewFiles.isSelected = lc.animateNewFiles
        lcMaxFileSize.text = lc.maxFileSizeKB.toString()
        lcExclude.text = lc.exclude.joinToString(", ")
    }

    private fun parseList(text: String): List<String> =
        text.split(',').map { it.trim() }.filter { it.isNotEmpty() }

    override fun disposeUIResources() {
        mainPanel = null
    }
}
