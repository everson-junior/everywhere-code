package com.deepseek.everywhere.livecoding

import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.application.ModalityState
import com.intellij.openapi.diff.DiffColors
import com.intellij.openapi.editor.Document
import com.intellij.openapi.editor.Editor
import com.intellij.openapi.editor.EditorCustomElementRenderer
import com.intellij.openapi.editor.Inlay
import com.intellij.openapi.editor.ScrollType
import com.intellij.openapi.editor.colors.CodeInsightColors
import com.intellij.openapi.editor.colors.EditorColors
import com.intellij.openapi.editor.colors.EditorFontType
import com.intellij.openapi.editor.event.DocumentEvent
import com.intellij.openapi.editor.event.DocumentListener
import com.intellij.openapi.editor.markup.HighlighterLayer
import com.intellij.openapi.editor.markup.HighlighterTargetArea
import com.intellij.openapi.editor.markup.RangeHighlighter
import com.intellij.openapi.editor.markup.TextAttributes
import com.intellij.openapi.fileEditor.FileDocumentManager
import com.intellij.openapi.fileEditor.FileEditorManager
import com.intellij.openapi.fileEditor.FileEditorManagerListener
import com.intellij.openapi.fileEditor.OpenFileDescriptor
import com.intellij.openapi.project.Project
import com.intellij.openapi.util.Disposer
import com.intellij.openapi.util.text.StringUtil
import com.intellij.openapi.vfs.LocalFileSystem
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.openapi.wm.StatusBar
import com.intellij.ui.ColorUtil
import com.intellij.util.ui.GraphicsUtil
import java.awt.Color
import java.awt.Font
import java.awt.Graphics
import java.awt.Rectangle
import java.nio.file.Path
import javax.swing.Timer

/**
 * Uma animação de Live Coding (função `animate` de extension.js). O documento nunca é alterado:
 * o texto ainda não revelado fica invisível (cor do texto = fundo), o revelado ganha o fundo de
 * "texto inserido", as linhas alteradas ganham o fundo de "linha inserida" e um cursor "▌" anda
 * pela posição da revelação.
 */
internal class LiveCodingAnimation(
    private val project: Project,
    private val job: LiveCodingJob,
    private val queueSize: () -> Int,
    private val setStatus: (String?) -> Unit,
    private val onDone: () -> Unit,
) {
    val path: Path get() = job.path

    private var cancelled = false
    private var skipped = false
    private var finished = false
    private val disposable = Disposer.newDisposable("Live Coding animation")

    fun cancel() {
        cancelled = true
    }

    fun skip() {
        skipped = true
    }

    fun start() {
        ApplicationManager.getApplication().executeOnPooledThread {
            // O VFS pode não ter percebido a mudança (IDE sem foco): refresh síncrono fora da EDT.
            val vf = try {
                LocalFileSystem.getInstance().refreshAndFindFileByNioFile(job.path)?.also { it.refresh(false, false) }
            } catch (e: Exception) {
                null
            }
            ApplicationManager.getApplication().invokeLater({ onRefreshed(vf) }, ModalityState.nonModal(), project.disposed)
        }
    }

    private fun finish() {
        if (finished) return
        finished = true
        Disposer.dispose(disposable)
        onDone()
    }

    private fun onRefreshed(vf: VirtualFile?) {
        if (cancelled || project.isDisposed || vf == null || !vf.isValid || vf.isDirectory) return finish()
        val fdm = FileDocumentManager.getInstance()
        val doc = fdm.getDocument(vf) ?: return finish()
        if (fdm.isDocumentUnsaved(doc)) {
            // O usuário tem alterações não salvas: não mexe no editor dele.
            StatusBar.Info.set("Live Coding: ${vf.name} tem alterações não salvas", project)
            return finish()
        }

        val s = LiveCodingService.settings
        val editor = FileEditorManager.getInstance(project)
            .openTextEditor(OpenFileDescriptor(project, vf), !s.preserveFocus) ?: return finish()

        // Sem base conhecida: apenas abre o arquivo.
        val oldText = job.oldText ?: return finish()
        val expected = StringUtil.convertLineSeparators(job.newText)
        if (!StringUtil.equals(doc.immutableCharSequence, expected) && !fdm.isDocumentUnsaved(doc)) {
            fdm.reloadFromDisk(doc)
        }
        waitForText(doc, expected, 2000) { ok ->
            if (ok && !cancelled && !editor.isDisposed) animate(editor, doc, vf, oldText) else finish()
        }
    }

    /** Espera o documento refletir o conteúdo novo do disco. */
    private fun waitForText(doc: Document, expected: String, timeoutMs: Long, then: (Boolean) -> Unit) {
        if (StringUtil.equals(doc.immutableCharSequence, expected)) return then(true)
        val deadline = System.currentTimeMillis() + timeoutMs
        val timer = Timer(50, null)
        timer.addActionListener {
            val ok = StringUtil.equals(doc.immutableCharSequence, expected)
            if (ok || cancelled || System.currentTimeMillis() >= deadline || project.isDisposed) {
                timer.stop()
                then(ok)
            }
        }
        Disposer.register(disposable) { timer.stop() }
        timer.start()
    }

    // -----------------------------------------------------------------------

    private class EditState(val edit: LiveCodingDiff.Edit) {
        val len = edit.end - edit.start
        var shown = -1
        var typed: RangeHighlighter? = null
        var line: RangeHighlighter? = null
        var hidden: RangeHighlighter? = null
    }

    private fun animate(editor: Editor, doc: Document, vf: VirtualFile, oldText: String) {
        val text = doc.text
        val edits = LiveCodingDiff.computeEdits(StringUtil.convertLineSeparators(oldText), text)
        if (edits.isEmpty()) return finish()

        val s = LiveCodingService.settings
        val totalChars = edits.sumOf { it.end - it.start }
        val cps = maxOf(10, s.charsPerSecond)
        val speedup = 1 + queueSize() // fila grande: anima mais rápido
        val duration = minOf(totalChars.toDouble() / cps * 1000.0, s.maxDurationPerFileMs.toDouble()) / speedup
        val followCursor = s.followCursor

        doc.addDocumentListener(object : DocumentListener {
            override fun documentChanged(event: DocumentEvent) {
                cancelled = true
            }
        }, disposable)
        project.messageBus.connect(disposable).subscribe(FileEditorManagerListener.FILE_EDITOR_MANAGER,
            object : FileEditorManagerListener {
                override fun fileClosed(source: FileEditorManager, file: VirtualFile) {
                    if (file == vf) cancelled = true
                }
            })

        val colors = Colors.of(editor)
        val markup = editor.markupModel
        val inlays = editor.inlayModel

        val removedMarkers = edits
            .filter { it.removedLines > 0 || (it.end == it.start && it.removedText.isNotEmpty()) }
            .mapNotNull { e ->
                val label = when {
                    e.removedLines > 1 -> "− ${e.removedLines} linhas removidas"
                    e.removedLines == 1 -> "− 1 linha removida"
                    else -> "− trecho removido"
                }
                inlays.addAfterLineEndElement(e.start, true, LabelRenderer(label, colors.removed))
            }

        setStatus("⟳ ${vf.name}")

        val states = edits.map { EditState(it) }
        var cursorInlay: Inlay<*>? = null
        var cursorOffset = -1
        var lastCursorLine = -1
        val startedAt = System.currentTimeMillis()
        val timer = Timer(TICK_MS, null)

        fun clearTypedAndLines() {
            for (st in states) {
                st.typed?.dispose()
                st.line?.dispose()
                st.typed = null
                st.line = null
            }
            removedMarkers.forEach { Disposer.dispose(it) }
        }

        fun end() {
            timer.stop()
            // Remove o que esconde texto já; o destaque fica por highlightDurationMs (0 se cancelado).
            for (st in states) {
                st.hidden?.dispose()
                st.hidden = null
            }
            cursorInlay?.let { Disposer.dispose(it) }
            cursorInlay = null
            val keep = if (cancelled) 0 else s.highlightDurationMs
            finish() // libera os listeners e passa para o próximo da fila
            if (keep <= 0 || editor.isDisposed) {
                clearTypedAndLines()
            } else {
                Timer(keep) { clearTypedAndLines() }.apply { isRepeats = false; start() }
            }
        }

        fun tick() {
            if (finished) return
            if (cancelled || editor.isDisposed || project.isDisposed) return end()
            val progress = if (skipped || duration <= 0) 1.0
            else minOf(1.0, (System.currentTimeMillis() - startedAt) / duration)
            var budget = Math.round(totalChars * progress).toInt()
            var cursor = -1

            for (st in states) {
                val e = st.edit
                val shown = minOf(st.len, budget)
                budget -= shown
                if (shown != st.shown) {
                    st.shown = shown
                    st.typed?.dispose()
                    st.line?.dispose()
                    st.hidden?.dispose()
                    st.typed = null
                    st.line = null
                    st.hidden = null
                    if (shown > 0) {
                        st.line = markup.addRangeHighlighter(e.start, e.start + shown, LAYER_LINE,
                            colors.lineAttributes, HighlighterTargetArea.LINES_IN_RANGE).apply {
                            errorStripeMarkColor = colors.stripe
                        }
                        st.typed = markup.addRangeHighlighter(e.start, e.start + shown, LAYER_TYPED,
                            colors.typedAttributes, HighlighterTargetArea.EXACT_RANGE)
                    }
                    if (shown < st.len) {
                        st.hidden = markup.addRangeHighlighter(e.start + shown, e.end, LAYER_HIDDEN,
                            colors.hiddenAttributes, HighlighterTargetArea.EXACT_RANGE)
                    }
                }
                if (shown < st.len && cursor < 0) cursor = e.start + shown
            }

            if (cursor != cursorOffset) {
                cursorOffset = cursor
                cursorInlay?.let { Disposer.dispose(it) }
                cursorInlay = if (cursor >= 0) inlays.addInlineElement(cursor, true, CursorRenderer(colors.cursor)) else null
            }

            if (followCursor && cursor >= 0) {
                val line = doc.getLineNumber(cursor)
                if (line != lastCursorLine) {
                    lastCursorLine = line
                    revealIfOutside(editor, cursor)
                }
            }

            if (progress >= 1) end()
        }

        timer.addActionListener { tick() }
        tick()
        if (!finished) timer.start()
    }

    /** Equivalente a TextEditorRevealType.InCenterIfOutsideViewport. */
    private fun revealIfOutside(editor: Editor, offset: Int) {
        val visible = editor.scrollingModel.visibleArea
        val y = editor.offsetToXY(offset).y
        if (y < visible.y || y + editor.lineHeight > visible.y + visible.height) {
            editor.scrollingModel.scrollTo(editor.offsetToLogicalPosition(offset), ScrollType.CENTER)
        }
    }

    // -----------------------------------------------------------------------
    // Cores e renderizadores
    // -----------------------------------------------------------------------

    private class Colors(
        val lineAttributes: TextAttributes,
        val typedAttributes: TextAttributes,
        val hiddenAttributes: TextAttributes,
        val stripe: Color,
        val cursor: Color,
        val removed: Color,
    ) {
        companion object {
            fun of(editor: Editor): Colors {
                val scheme = editor.colorsScheme
                val background = scheme.defaultBackground
                val dark = ColorUtil.isDark(background)
                val inserted = scheme.getAttributes(DiffColors.DIFF_INSERTED)
                val lineColor = inserted?.backgroundColor ?: if (dark) Color(0x2E4A33) else Color(0xD6F0D6)
                val stripe = inserted?.errorStripeColor ?: if (dark) Color(0x4E8A57) else Color(0x5FB95F)
                // Texto revelado: tom mais forte que o fundo da linha (como insertedTextBackground no VS Code).
                val typedColor = ColorUtil.mix(lineColor, stripe, 0.35)
                val cursor = scheme.getColor(EditorColors.CARET_COLOR) ?: scheme.defaultForeground
                val removed = scheme.getAttributes(CodeInsightColors.ERRORS_ATTRIBUTES)?.effectColor
                    ?: if (dark) Color(0xF48771) else Color(0xE51400)
                return Colors(
                    lineAttributes = TextAttributes(null, lineColor, null, null, Font.PLAIN),
                    typedAttributes = TextAttributes(null, typedColor, null, null, Font.PLAIN),
                    // Texto ainda não "digitado": letra da cor do fundo, sem efeitos.
                    hiddenAttributes = TextAttributes(background, background, null, null, Font.PLAIN),
                    stripe = stripe,
                    cursor = cursor,
                    removed = removed,
                )
            }
        }
    }

    /** Cursor "▌" (meia célula preenchida), inline na posição da revelação. */
    private class CursorRenderer(private val color: Color) : EditorCustomElementRenderer {
        override fun calcWidthInPixels(inlay: Inlay<*>): Int {
            val editor = inlay.editor
            return editor.contentComponent.getFontMetrics(editor.colorsScheme.getFont(EditorFontType.PLAIN)).charWidth('m')
        }

        override fun paint(inlay: Inlay<*>, g: Graphics, targetRegion: Rectangle, textAttributes: TextAttributes) {
            g.color = color
            g.fillRect(targetRegion.x, targetRegion.y, maxOf(2, targetRegion.width / 2), targetRegion.height)
        }
    }

    /** Rótulo em itálico depois do fim da linha ("− N linhas removidas"). */
    private class LabelRenderer(private val text: String, private val color: Color) : EditorCustomElementRenderer {
        private fun font(editor: Editor): Font = editor.colorsScheme.getFont(EditorFontType.ITALIC)

        private fun margin(editor: Editor): Int =
            2 * editor.contentComponent.getFontMetrics(font(editor)).charWidth('m')

        override fun calcWidthInPixels(inlay: Inlay<*>): Int {
            val editor = inlay.editor
            return margin(editor) + editor.contentComponent.getFontMetrics(font(editor)).stringWidth(text)
        }

        override fun paint(inlay: Inlay<*>, g: Graphics, targetRegion: Rectangle, textAttributes: TextAttributes) {
            val editor = inlay.editor
            GraphicsUtil.setupAntialiasing(g)
            g.font = font(editor)
            g.color = color
            g.drawString(text, targetRegion.x + margin(editor), targetRegion.y + editor.ascent)
        }
    }

    private companion object {
        const val TICK_MS = 25
        const val LAYER_LINE = HighlighterLayer.SELECTION - 3
        const val LAYER_TYPED = HighlighterLayer.SELECTION - 2
        const val LAYER_HIDDEN = HighlighterLayer.SELECTION - 1
    }
}
