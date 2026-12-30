package com.deepseek.everywhere.settings

import com.intellij.util.xmlb.XmlSerializer
import org.junit.Assert.assertEquals
import org.junit.Test

class LiveCodingSettingsTest {
    @Test
    fun `padroes iguais aos das outras IDEs`() {
        val s = LiveCodingSettings()
        assertEquals(true, s.enabled)
        assertEquals(600, s.charsPerSecond)
        assertEquals(5000, s.maxDurationPerFileMs)
        assertEquals(3000, s.highlightDurationMs)
        assertEquals(true, s.followCursor)
        assertEquals(true, s.preserveFocus)
        assertEquals(true, s.animateNewFiles)
        assertEquals(512, s.maxFileSizeKB)
        assertEquals(19, s.exclude.size)
    }

    @Test
    fun `configuracoes do Live Coding sobrevivem a serializacao`() {
        val state = EverywhereSettingsState()
        state.port = 4000
        state.liveCoding.enabled = false
        state.liveCoding.charsPerSecond = 120
        state.liveCoding.exclude = mutableListOf("node_modules", "tmp")

        val element = XmlSerializer.serialize(state)
        val loaded = XmlSerializer.deserialize(element, EverywhereSettingsState::class.java)

        assertEquals(4000, loaded.port)
        assertEquals(false, loaded.liveCoding.enabled)
        assertEquals(120, loaded.liveCoding.charsPerSecond)
        assertEquals(listOf("node_modules", "tmp"), loaded.liveCoding.exclude)
        assertEquals(5000, loaded.liveCoding.maxDurationPerFileMs)
    }
}
