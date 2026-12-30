package com.deepseek.everywhere.ui

import org.junit.Assert.assertEquals
import org.junit.Test

class DshIdeFolderTest {
    @Test
    fun `adiciona o parametro preservando token e fragmento`() {
        assertEquals(
            "http://127.0.0.1:3080/?token=abc&dsh-ide-folder=C%3A%5CUsers%5Cme%5Cmy%20proj#x",
            DshIdeFolder.withFolder("http://127.0.0.1:3080/?token=abc#x", "C:\\Users\\me\\my proj"),
        )
    }

    @Test
    fun `substitui parametro existente`() {
        assertEquals(
            "http://h/?a=1&dsh-ide-folder=%2Fnew",
            DshIdeFolder.withFolder("http://h/?dsh-ide-folder=%2Fold&a=1", "/new"),
        )
        assertEquals("http://h/?dsh-ide-folder=%2Fp", DshIdeFolder.withFolder("http://h/", "/p"))
    }

    @Test
    fun `sem pasta nao altera a url`() {
        assertEquals("http://h/?a=1", DshIdeFolder.withFolder("http://h/?a=1", null))
    }

    @Test
    fun `script usa string JSON`() {
        assertEquals(
            "window.__dshIdeSetFolder && window.__dshIdeSetFolder(\"C:\\\\a\\\"b\");",
            DshIdeFolder.setFolderScript("C:\\a\"b"),
        )
    }
}
