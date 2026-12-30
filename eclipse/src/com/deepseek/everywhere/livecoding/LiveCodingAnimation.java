package com.deepseek.everywhere.livecoding;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

import org.eclipse.core.filebuffers.FileBuffers;
import org.eclipse.core.filebuffers.ITextFileBuffer;
import org.eclipse.core.filebuffers.ITextFileBufferManager;
import org.eclipse.core.filebuffers.LocationKind;
import org.eclipse.core.filesystem.EFS;
import org.eclipse.core.filesystem.IFileStore;
import org.eclipse.core.resources.IFile;
import org.eclipse.core.runtime.Adapters;
import org.eclipse.jface.text.BadLocationException;
import org.eclipse.jface.text.DocumentEvent;
import org.eclipse.jface.text.IDocument;
import org.eclipse.jface.text.IDocumentListener;
import org.eclipse.jface.text.IRegion;
import org.eclipse.jface.text.ITextOperationTarget;
import org.eclipse.jface.text.ITextPresentationListener;
import org.eclipse.jface.text.ITextViewer;
import org.eclipse.jface.text.ITextViewerExtension2;
import org.eclipse.jface.text.ITextViewerExtension4;
import org.eclipse.jface.text.ITextViewerExtension5;
import org.eclipse.jface.text.Region;
import org.eclipse.jface.text.TextPresentation;
import org.eclipse.swt.SWT;
import org.eclipse.swt.custom.LineBackgroundListener;
import org.eclipse.swt.custom.StyleRange;
import org.eclipse.swt.custom.StyledText;
import org.eclipse.swt.events.DisposeListener;
import org.eclipse.swt.events.PaintListener;
import org.eclipse.swt.graphics.Color;
import org.eclipse.swt.graphics.Font;
import org.eclipse.swt.graphics.FontData;
import org.eclipse.swt.graphics.GC;
import org.eclipse.swt.graphics.Point;
import org.eclipse.swt.graphics.RGB;
import org.eclipse.swt.widgets.Display;
import org.eclipse.ui.IEditorInput;
import org.eclipse.ui.IEditorPart;
import org.eclipse.ui.IPartListener2;
import org.eclipse.ui.IWorkbenchPage;
import org.eclipse.ui.IWorkbenchPartReference;
import org.eclipse.ui.IWorkbenchWindow;
import org.eclipse.ui.PartInitException;
import org.eclipse.ui.PlatformUI;
import org.eclipse.ui.ide.FileStoreEditorInput;
import org.eclipse.ui.ide.IDE;
import org.eclipse.ui.part.FileEditorInput;
import org.eclipse.ui.texteditor.ITextEditor;

import com.deepseek.everywhere.console.EverywhereConsole;

/**
 * Uma animação de Live Coding num editor de texto. Roda inteira na thread de UI.
 * O documento nunca é modificado: o texto ainda não revelado fica invisível (cor do texto igual
 * à do fundo), o revelado ganha fundo verde, as linhas alteradas ganham fundo de linha e um cursor
 * "▌" é desenhado na posição de revelação.
 */
final class LiveCodingAnimation {

    private static final int TICK_MS = 25;
    private static final int WAIT_POLL_MS = 50;
    private static final int WAIT_TIMEOUT_MS = 2000;
    private static final int REVERT_AFTER_MS = 100;
    private static final String CURSOR = "\u258C"; // ▌

    private final LiveCodingService service;
    private final LiveCodingService.Job job;
    private final LiveCodingSettings settings;
    private final int speedup;

    private boolean cancelled;
    private boolean skipped;
    private boolean released;   // a fila já foi liberada
    private boolean animating;  // laço de ticks em andamento
    private boolean cleaned;

    private IWorkbenchPage page;
    private IEditorPart part;
    private ITextEditor editor;
    private IDocument document;
    private ITextViewer viewer;
    private StyledText widget;
    private String text;
    private long waitStart;
    private boolean reverted;

    private List<LineDiff.Edit> edits;
    private int totalChars;
    private double durationMs;
    private long startTime;
    private int spanStart;
    private int spanEnd;
    private int frontier;
    private int lastCursorLine = -1;
    private boolean firstTick = true;
    private boolean widgetGone;

    // Estado desenhado (offsets do modelo)
    private final List<int[]> hidden = new ArrayList<>();
    private final List<int[]> typed = new ArrayList<>();
    private final List<int[]> lines = new ArrayList<>();
    private final List<Marker> removed = new ArrayList<>();
    private int cursorOffset = -1;
    private boolean presentationSeen;
    private boolean documentChanged;
    private StyleRange[] baseStyles;

    private Color typedColor;
    private Color lineColor;
    private Color removedColor;
    private Color hiddenColor;
    private Color cursorColor;
    private Font italicFont;

    private record Marker(int offset, String label) {}

    private final ITextPresentationListener presentationListener = this::applyPresentation;
    private final LineBackgroundListener lineBackgroundListener = event -> {
        if (lines.isEmpty() || lineColor == null) return;
        int model = toModelOffset(event.lineOffset);
        if (model < 0) return;
        try {
            int line = document.getLineOfOffset(model);
            for (int[] l : lines) {
                if (line >= l[0] && line <= l[1]) {
                    event.lineBackground = lineColor;
                    return;
                }
            }
        } catch (BadLocationException ignored) {
        }
    };
    private final PaintListener paintListener = event -> paint(event.gc);
    private final DisposeListener disposeListener = event -> {
        cancelled = true;
        widgetGone = true;
        cleanup();
    };
    private final IDocumentListener documentListener = new IDocumentListener() {
        @Override
        public void documentAboutToBeChanged(DocumentEvent event) {}

        @Override
        public void documentChanged(DocumentEvent event) {
            if (document.get().equals(text)) return; // recarga com o mesmo conteúdo
            documentChanged = true;
            if (animating) cancelled = true; // o usuário editou o documento
            else cleanup(); // destaque com offsets que não valem mais
        }
    };
    private final IPartListener2 partListener = new IPartListener2() {
        @Override
        public void partClosed(IWorkbenchPartReference ref) {
            if (ref.getPart(false) == part) {
                cancelled = true;
                widgetGone = true;
                cleanup();
            }
        }

        @Override
        public void partHidden(IWorkbenchPartReference ref) {
            if (ref.getPart(false) == part && animating) cancelled = true;
        }
    };

    LiveCodingAnimation(LiveCodingService service, LiveCodingService.Job job, LiveCodingSettings settings, int speedup) {
        this.service = service;
        this.job = job;
        this.settings = settings;
        this.speedup = speedup;
    }

    Path path() {
        return job.path;
    }

    void cancel() {
        cancelled = true;
    }

    void skip() {
        skipped = true;
    }

    // -----------------------------------------------------------------------
    // Abrir o arquivo e esperar o editor refletir o disco
    // -----------------------------------------------------------------------

    void start() {
        IWorkbenchWindow window = PlatformUI.getWorkbench().getActiveWorkbenchWindow();
        if (window == null && PlatformUI.getWorkbench().getWorkbenchWindowCount() > 0) {
            window = PlatformUI.getWorkbench().getWorkbenchWindows()[0];
        }
        page = window != null ? window.getActivePage() : null;
        if (page == null) {
            release();
            return;
        }

        IFile file = LiveCodingService.findWorkspaceFile(job.path);
        if (file != null && !file.exists()) file = null; // fora da árvore do workspace: abre pelo EFS
        IFileStore store = EFS.getLocalFileSystem().getStore(job.path.toUri());
        IEditorInput input = file != null ? new FileEditorInput(file) : new FileStoreEditorInput(store);

        IEditorPart existing = page.findEditor(input);
        if ((existing != null && existing.isDirty()) || isBufferDirty(file, store)) {
            warnDirty();
            release();
            return;
        }

        boolean activate = !settings.preserveFocus();
        try {
            if (file != null) {
                part = IDE.openEditor(page, file, activate);
            } else {
                String editorId = IDE.getEditorDescriptorForFileStore(store, false).getId();
                part = page.openEditor(input, editorId, activate);
            }
        } catch (PartInitException | RuntimeException e) {
            EverywhereConsole.log("[Live Coding] Não foi possível abrir " + job.path + ": " + e.getMessage());
            release();
            return;
        }

        editor = Adapters.adapt(part, ITextEditor.class);
        // Sem base conhecida ou editor que não é de texto: apenas abre o arquivo.
        if (editor == null || job.oldText == null || editor.getDocumentProvider() == null) {
            release();
            return;
        }
        document = editor.getDocumentProvider().getDocument(editor.getEditorInput());
        if (document == null) {
            release();
            return;
        }
        waitStart = System.currentTimeMillis();
        waitForDisk();
    }

    private static boolean isBufferDirty(IFile file, IFileStore store) {
        try {
            ITextFileBufferManager manager = FileBuffers.getTextFileBufferManager();
            ITextFileBuffer buffer = file != null
                    ? manager.getTextFileBuffer(file.getFullPath(), LocationKind.IFILE)
                    : manager.getFileStoreTextFileBuffer(store);
            return buffer != null && buffer.isDirty();
        } catch (RuntimeException e) {
            return false;
        }
    }

    private void warnDirty() {
        service.showStatusMessage("\u26A0 Live Coding: " + job.path.getFileName() + " tem alterações não salvas", 4000);
    }

    /** Espera o documento do editor ter o conteúdo novo do disco (até 2 s). */
    private void waitForDisk() {
        if (cancelled || isEditorGone()) {
            release();
            return;
        }
        if (document.get().equals(job.newText)) {
            begin();
            return;
        }
        if (editor.isDirty()) {
            warnDirty();
            release();
            return;
        }
        long elapsed = System.currentTimeMillis() - waitStart;
        if (!reverted && elapsed >= REVERT_AFTER_MS) {
            // O buffer não acompanhou o refresh (ex.: arquivo fora do workspace): recarrega do disco.
            reverted = true;
            try {
                editor.doRevertToSaved();
            } catch (RuntimeException e) {
                EverywhereConsole.log("[Live Coding] Falha ao recarregar " + job.path + ": " + e.getMessage());
            }
            if (document.get().equals(job.newText)) {
                begin();
                return;
            }
        }
        if (elapsed >= WAIT_TIMEOUT_MS) {
            release(); // não refletiu o disco: fica só aberto
            return;
        }
        Display.getCurrent().timerExec(WAIT_POLL_MS, this::waitForDisk);
    }

    private boolean isEditorGone() {
        return part == null || part.getSite() == null || page.findEditor(part.getEditorInput()) == null;
    }

    // -----------------------------------------------------------------------
    // Animação
    // -----------------------------------------------------------------------

    private void begin() {
        text = document.get();
        edits = LineDiff.computeEdits(job.oldText, text);
        Object target = editor.getAdapter(ITextOperationTarget.class);
        if (edits.isEmpty() || !(target instanceof ITextViewer textViewer)) {
            release();
            return;
        }
        viewer = textViewer;
        widget = viewer.getTextWidget();
        if (widget == null || widget.isDisposed()) {
            release();
            return;
        }

        for (LineDiff.Edit e : edits) totalChars += e.end() - e.start();
        double natural = (double) totalChars / settings.charsPerSecond() * 1000.0;
        durationMs = Math.min(natural, settings.maxDurationPerFileMs()) / speedup;
        spanStart = edits.get(0).start();
        spanEnd = edits.get(edits.size() - 1).end();
        frontier = spanStart;

        for (LineDiff.Edit e : edits) {
            if (e.removedLines() > 0) {
                String label = e.removedLines() > 1
                        ? "\u2212 " + e.removedLines() + " linhas removidas"
                        : "\u2212 1 linha removida";
                removed.add(new Marker(e.start(), label));
            } else if (e.end() == e.start() && !e.removedText().isEmpty()) {
                removed.add(new Marker(e.start(), "\u2212 trecho removido"));
            }
        }

        createColors();
        if (viewer instanceof ITextViewerExtension4 ext4) ext4.addTextPresentationListener(presentationListener);
        widget.addLineBackgroundListener(lineBackgroundListener);
        widget.addPaintListener(paintListener);
        widget.addDisposeListener(disposeListener);
        document.addDocumentListener(documentListener);
        page.addPartListener(partListener);

        animating = true;
        startTime = System.currentTimeMillis();
        tick();
    }

    private void tick() {
        if (cleaned) return;
        if (cancelled) {
            endAnimation();
            return;
        }
        double progress = skipped || durationMs <= 0
                ? 1.0
                : Math.min(1.0, (System.currentTimeMillis() - startTime) / durationMs);
        long budget = Math.round(totalChars * progress);

        hidden.clear();
        typed.clear();
        lines.clear();
        int cursor = -1;
        for (LineDiff.Edit e : edits) {
            int len = e.end() - e.start();
            int shown = (int) Math.min(len, budget);
            budget -= shown;
            if (shown > 0) {
                typed.add(new int[] {e.start(), e.start() + shown});
                addLines(e.start(), e.start() + shown);
            }
            if (shown < len) {
                hidden.add(new int[] {e.start() + shown, e.end()});
                if (cursor < 0) cursor = e.start() + shown;
            }
        }
        cursorOffset = cursor;

        // Só a faixa entre a revelação anterior e a atual mudou de estilo.
        int newFrontier = cursor >= 0 ? cursor : spanEnd;
        if (firstTick) {
            firstTick = false;
            refreshPresentation(spanStart, spanEnd); // primeiro tick: esconde todo o texto novo
        } else if (newFrontier != frontier) {
            refreshPresentation(frontier, newFrontier);
        }
        frontier = newFrontier;

        if (settings.followCursor() && cursor >= 0) {
            try {
                int line = document.getLineOfOffset(cursor);
                if (line != lastCursorLine) {
                    lastCursorLine = line;
                    viewer.revealRange(cursor, 0);
                }
            } catch (BadLocationException ignored) {
            }
        }
        if (widget.isDisposed() || widgetGone) {
            endAnimation();
            return;
        }
        widget.redraw();

        if (progress >= 1.0) {
            endAnimation();
            return;
        }
        Display.getCurrent().timerExec(TICK_MS, this::tick);
    }

    private void addLines(int start, int end) {
        try {
            lines.add(new int[] {document.getLineOfOffset(start), document.getLineOfOffset(Math.max(start, end - 1))});
        } catch (BadLocationException ignored) {
        }
    }

    /** Fim do laço: tira texto escondido e cursor, mantém o destaque por highlightDurationMs. */
    private void endAnimation() {
        animating = false;
        hidden.clear();
        cursorOffset = -1;
        if (!cleaned && widget != null && !widget.isDisposed()) {
            refreshPresentation(spanStart, spanEnd);
            widget.redraw();
        }
        release();
        int keep = cancelled ? 0 : settings.highlightDurationMs();
        if (keep <= 0) cleanup();
        else Display.getCurrent().timerExec(keep, this::cleanup);
    }

    private void cleanup() {
        if (cleaned) return;
        cleaned = true;
        animating = false;
        hidden.clear();
        typed.clear();
        lines.clear();
        removed.clear();
        cursorOffset = -1;
        try {
            if (widget != null && !widget.isDisposed() && !widgetGone) {
                refreshPresentation(spanStart, spanEnd); // devolve a coloração original
                widget.removeLineBackgroundListener(lineBackgroundListener);
                widget.removePaintListener(paintListener);
                widget.removeDisposeListener(disposeListener);
                widget.redraw();
            }
            if (viewer instanceof ITextViewerExtension4 ext4) ext4.removeTextPresentationListener(presentationListener);
            if (document != null) document.removeDocumentListener(documentListener);
            if (page != null) page.removePartListener(partListener);
        } catch (RuntimeException e) {
            EverywhereConsole.log("[Live Coding] Erro ao limpar destaque: " + e);
        } finally {
            disposeColors();
            release();
        }
    }

    private void release() {
        if (released) return;
        released = true;
        service.animationDone(this);
    }

    // -----------------------------------------------------------------------
    // Estilos
    // -----------------------------------------------------------------------

    /**
     * Pede ao viewer para reaplicar a apresentação na faixa (offsets do modelo). A coloração de
     * sintaxe é recalculada e {@link #applyPresentation} acrescenta os estilos da animação por cima.
     * Sem PresentationReconciler (ninguém responde à invalidação), aplica uma apresentação própria.
     */
    private void refreshPresentation(int from, int to) {
        if (viewer == null || widget == null || widget.isDisposed() || widgetGone) return;
        int length = document.getLength();
        int start = Math.max(0, Math.min(Math.min(from, to), length));
        int end = Math.max(0, Math.min(Math.max(from, to), length));
        if (end <= start) return;
        presentationSeen = false;
        if (viewer instanceof ITextViewerExtension2 ext2) ext2.invalidateTextPresentation(start, end - start);
        if (!presentationSeen) applyOwnPresentation(start, end);
    }

    /**
     * Sem resposta síncrona de um PresentationReconciler: reaplica os estilos originais da faixa
     * (capturados antes do primeiro tick) e deixa {@link #applyPresentation} acrescentar os da animação.
     */
    private void applyOwnPresentation(int start, int end) {
        if (baseStyles == null) baseStyles = snapshotStyles(spanStart, Math.min(spanEnd, document.getLength()));
        TextPresentation presentation = new TextPresentation(new Region(start, end - start), 64);
        presentation.setDefaultStyleRange(new StyleRange(start, end - start, null, null));
        if (!documentChanged) {
            for (StyleRange base : baseStyles) {
                int s = Math.max(base.start, start);
                int e = Math.min(base.start + base.length, end);
                if (e <= s) continue;
                StyleRange copy = (StyleRange) base.clone();
                copy.start = s;
                copy.length = e - s;
                presentation.addStyleRange(copy);
            }
        }
        viewer.changeTextPresentation(presentation, false);
    }

    /** Estilos atuais do widget na faixa, em offsets do modelo. */
    private StyleRange[] snapshotStyles(int start, int end) {
        if (end <= start) return new StyleRange[0];
        try {
            int ws = toWidgetOffset(start);
            int we = toWidgetOffset(end);
            if (ws < 0 || we < ws || we > widget.getCharCount()) return new StyleRange[0];
            StyleRange[] ranges = widget.getStyleRanges(ws, we - ws);
            List<StyleRange> out = new ArrayList<>(ranges.length);
            for (StyleRange r : ranges) {
                int model = toModelOffset(r.start);
                if (model < 0) continue;
                StyleRange copy = (StyleRange) r.clone();
                copy.start = model;
                out.add(copy);
            }
            return out.toArray(StyleRange[]::new);
        } catch (RuntimeException e) {
            return new StyleRange[0];
        }
    }

    /** ITextPresentationListener: a apresentação está em offsets do modelo. */
    private void applyPresentation(TextPresentation presentation) {
        presentationSeen = true;
        IRegion extent = presentation.getExtent();
        if (extent == null) return;
        int from = extent.getOffset();
        int to = from + extent.getLength();
        for (int[] r : typed) merge(presentation, r, from, to, null, typedColor);
        for (int[] r : hidden) merge(presentation, r, from, to, hiddenColor, hiddenColor);
    }

    private static void merge(TextPresentation presentation, int[] r, int from, int to, Color fg, Color bg) {
        int s = Math.max(r[0], from);
        int e = Math.min(r[1], to);
        if (e > s) presentation.mergeStyleRange(new StyleRange(s, e - s, fg, bg));
    }

    private void paint(GC gc) {
        if (widget == null || widget.isDisposed()) return;
        Font original = gc.getFont();
        try {
            if (cursorOffset >= 0) {
                int w = toWidgetOffset(cursorOffset);
                if (w >= 0 && w <= widget.getCharCount()) {
                    Point p = widget.getLocationAtOffset(w);
                    gc.setForeground(cursorColor);
                    gc.drawString(CURSOR, p.x, p.y, true);
                }
            }
            if (!removed.isEmpty()) {
                double charWidth = gc.getFontMetrics().getAverageCharacterWidth();
                gc.setFont(italicFont);
                gc.setForeground(removedColor);
                for (Marker m : removed) {
                    int w = toWidgetOffset(Math.min(m.offset(), document.getLength()));
                    if (w < 0 || w > widget.getCharCount()) continue;
                    int widgetLine = widget.getLineAtOffset(w);
                    int lineEnd = widget.getOffsetAtLine(widgetLine) + widget.getLine(widgetLine).length();
                    Point p = widget.getLocationAtOffset(lineEnd);
                    gc.drawString(m.label(), p.x + (int) Math.round(2 * charWidth), p.y, true);
                }
            }
        } catch (RuntimeException ignored) {
            // offsets fora do intervalo durante uma edição: o próximo repaint corrige
        } finally {
            gc.setFont(original);
        }
    }

    private int toWidgetOffset(int modelOffset) {
        if (viewer instanceof ITextViewerExtension5 ext5) return ext5.modelOffset2WidgetOffset(modelOffset);
        return modelOffset - viewer.getVisibleRegion().getOffset();
    }

    private int toModelOffset(int widgetOffset) {
        if (viewer instanceof ITextViewerExtension5 ext5) return ext5.widgetOffset2ModelOffset(widgetOffset);
        return widgetOffset + viewer.getVisibleRegion().getOffset();
    }

    private void createColors() {
        Display display = widget.getDisplay();
        RGB bg = widget.getBackground().getRGB();
        boolean dark = (bg.red * 299 + bg.green * 587 + bg.blue * 114) / 1000 < 128;
        // Equivalentes opacos de diffEditor.insertedTextBackground / insertedLineBackground (VS Code).
        typedColor = new Color(display, blend(bg, new RGB(156, 204, 44), 0.36));
        lineColor = new Color(display, blend(bg, new RGB(155, 185, 85), 0.20));
        removedColor = new Color(display, dark ? new RGB(241, 76, 76) : new RGB(229, 20, 0));
        hiddenColor = new Color(display, bg);
        cursorColor = new Color(display, widget.getForeground().getRGB());
        FontData[] data = widget.getFont().getFontData();
        for (FontData d : data) d.setStyle(d.getStyle() | SWT.ITALIC);
        italicFont = new Font(display, data);
    }

    private void disposeColors() {
        // Color não precisa de dispose desde o SWT 4.17; a fonte sim.
        if (italicFont != null && !italicFont.isDisposed()) italicFont.dispose();
        italicFont = null;
    }

    private static RGB blend(RGB base, RGB over, double alpha) {
        return new RGB(
                (int) Math.round(base.red * (1 - alpha) + over.red * alpha),
                (int) Math.round(base.green * (1 - alpha) + over.green * alpha),
                (int) Math.round(base.blue * (1 - alpha) + over.blue * alpha));
    }
}
