package com.deepseek.everywhere.livecoding

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.random.Random

/** Mesmos casos de vscode/tests/liveCoding/diff.test.js. */
class LiveCodingDiffTest {
    /** Reconstrói o texto antigo a partir do novo, desfazendo as edições. */
    private fun undo(newText: String, edits: List<LiveCodingDiff.Edit>): String {
        var out = newText
        for (e in edits.reversed()) out = out.substring(0, e.start) + e.removedText + out.substring(e.end)
        return out
    }

    @Test
    fun `textos iguais nao geram edicoes`() {
        assertEquals(emptyList<LiveCodingDiff.Edit>(), LiveCodingDiff.computeEdits("a\nb\n", "a\nb\n"))
    }

    @Test
    fun `arquivo novo anima tudo`() {
        val edits = LiveCodingDiff.computeEdits("", "linha 1\nlinha 2\n")
        assertEquals(listOf(0 to 16), edits.map { it.start to it.end })
    }

    @Test
    fun `mudanca dentro de uma linha anima so o trecho alterado`() {
        val edits = LiveCodingDiff.computeEdits("const x = 1;\n", "const x = 42;\n")
        assertEquals(1, edits.size)
        assertEquals("42", "const x = 42;\n".substring(edits[0].start, edits[0].end))
    }

    @Test
    fun `varios blocos e remocoes`() {
        val oldText = "a\nb\nc\nd\ne\nf\n"
        val newText = "a\nB\nc\ne\nf\ng\n"
        val edits = LiveCodingDiff.computeEdits(oldText, newText)
        assertEquals(oldText, undo(newText, edits))
        assertTrue(edits.any { it.removedLines == 1 })
    }

    @Test
    fun crlf() {
        val oldText = "a\r\nb\r\nc\r\n"
        val newText = "a\r\nx\r\ny\r\nc\r\n"
        assertEquals(oldText, undo(newText, LiveCodingDiff.computeEdits(oldText, newText)))
    }

    @Test
    fun `aleatorio - edicoes sempre reconstroem o texto antigo`() {
        val words = listOf("foo", "bar", "baz", "", "  x", "qux")
        val rnd = Random(20261028)
        fun gen() = List(rnd.nextInt(12)) { words[rnd.nextInt(words.size)] }.joinToString("\n")
        repeat(300) {
            val oldText = gen()
            val newText = gen()
            assertEquals(oldText, undo(newText, LiveCodingDiff.computeEdits(oldText, newText)))
        }
    }

    @Test
    fun `acima do limite de celulas vira um bloco unico`() {
        val oldText = (0 until 2100).joinToString("") { "a$it\n" }
        val newText = (0 until 2100).joinToString("") { "b$it\n" }
        val hunks = LiveCodingDiff.diffLines(LiveCodingDiff.splitLines(oldText), LiveCodingDiff.splitLines(newText))
        assertEquals(listOf(LiveCodingDiff.Hunk(0, 2100, 0, 2100)), hunks)
        assertEquals(oldText, undo(newText, LiveCodingDiff.computeEdits(oldText, newText)))
    }
}
