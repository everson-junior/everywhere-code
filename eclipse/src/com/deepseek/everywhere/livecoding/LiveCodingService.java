package com.deepseek.everywhere.livecoding;

import java.io.IOException;
import java.net.URI;
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.nio.file.ClosedWatchServiceException;
import java.nio.file.FileVisitResult;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.SimpleFileVisitor;
import java.nio.file.StandardWatchEventKinds;
import java.nio.file.WatchEvent;
import java.nio.file.WatchKey;
import java.nio.file.WatchService;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.ArrayDeque;
import java.util.Deque;
import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;

import org.eclipse.core.filebuffers.FileBuffers;
import org.eclipse.core.filebuffers.IFileBuffer;
import org.eclipse.core.filebuffers.IFileBufferListener;
import org.eclipse.core.filebuffers.ITextFileBuffer;
import org.eclipse.core.filesystem.IFileStore;
import org.eclipse.core.resources.IFile;
import org.eclipse.core.resources.IResource;
import org.eclipse.core.resources.ResourcesPlugin;
import org.eclipse.core.runtime.IPath;
import org.eclipse.jface.action.IStatusLineManager;
import org.eclipse.jface.preference.IPersistentPreferenceStore;
import org.eclipse.jface.preference.IPreferenceStore;
import org.eclipse.jface.util.IPropertyChangeListener;
import org.eclipse.jface.util.PropertyChangeEvent;
import org.eclipse.swt.widgets.Display;
import org.eclipse.ui.IEditorSite;
import org.eclipse.ui.IViewSite;
import org.eclipse.ui.IWorkbenchPage;
import org.eclipse.ui.IWorkbenchPart;
import org.eclipse.ui.IWorkbenchPartSite;
import org.eclipse.ui.IWorkbenchWindow;
import org.eclipse.ui.PlatformUI;
import org.eclipse.ui.commands.ICommandService;

import com.deepseek.everywhere.Activator;
import com.deepseek.everywhere.console.EverywhereConsole;
import com.deepseek.everywhere.preferences.PreferenceConstants;
import com.deepseek.everywhere.service.WorkspaceFolderTracker;

/**
 * Live Coding (UNIFIED.md, contrato 3): quando um arquivo do projeto muda no disco por fora do
 * editor, abre o arquivo e revela o texto alterado com uma animação de digitação.
 *
 * <p>Threads: o watcher roda numa thread própria; leitura de arquivos, cache e refresh do workspace
 * numa thread "worker" única; fila e animações só na thread de UI.</p>
 */
public final class LiveCodingService {

    public static final String CMD_TOGGLE = "com.deepseek.everywhere.liveCoding.toggle";
    public static final String CMD_STATUS = "com.deepseek.everywhere.liveCoding.status";

    static final int CACHE_FILE_LIMIT = 5000;
    static final long DEBOUNCE_MS = 150;
    static final long SELF_SAVE_WINDOW_MS = 2000;
    private static final int BINARY_PROBE_BYTES = 8000;

    private static final LiveCodingService INSTANCE = new LiveCodingService();

    /** Último conteúdo conhecido de cada arquivo (caminho absoluto -> texto). É a base do diff. */
    private final Map<Path, String> cache = new ConcurrentHashMap<>();
    /** Arquivos salvos pelo próprio Eclipse há pouco tempo (caminho -> timestamp). */
    private final Map<Path, Long> recentlySaved = new ConcurrentHashMap<>();
    /** Debounce de eventos do watcher. Protegido por sincronização no próprio mapa. */
    private final Map<Path, Pending> pending = new HashMap<>();

    // Somente thread de UI
    private final Deque<Job> queue = new ArrayDeque<>();
    private LiveCodingAnimation running;
    private boolean started;

    private volatile LiveCodingSettings settings;
    private volatile Path root;
    private volatile Watcher watcher;
    private ScheduledExecutorService worker;
    private Display display;

    private final Consumer<String> folderListener = this::setRoot;
    private final IPropertyChangeListener prefListener = this::onPreferenceChanged;
    private final IFileBufferListener bufferListener = new SaveListener();

    static final class Job {
        final Path path;
        final String oldText; // null: sem base conhecida, só abre o arquivo
        String newText;

        Job(Path path, String oldText, String newText) {
            this.path = path;
            this.oldText = oldText;
            this.newText = newText;
        }
    }

    private static final class Pending {
        ScheduledFuture<?> future;
        final boolean created;

        Pending(boolean created) {
            this.created = created;
        }
    }

    private LiveCodingService() {}

    public static LiveCodingService getInstance() {
        return INSTANCE;
    }

    // -----------------------------------------------------------------------
    // Ciclo de vida
    // -----------------------------------------------------------------------

    /** Inicia o serviço. Thread de UI. */
    public void start() {
        if (started || !PlatformUI.isWorkbenchRunning()) return;
        started = true;
        display = PlatformUI.getWorkbench().getDisplay();
        IPreferenceStore store = Activator.getDefault().getPreferenceStore();
        settings = LiveCodingSettings.read(store);
        worker = Executors.newSingleThreadScheduledExecutor(r -> {
            Thread t = new Thread(r, "Live Coding worker");
            t.setDaemon(true);
            return t;
        });
        store.addPropertyChangeListener(prefListener);
        FileBuffers.getTextFileBufferManager().addFileBufferListener(bufferListener);

        WorkspaceFolderTracker tracker = WorkspaceFolderTracker.getInstance();
        tracker.install();
        tracker.addListener(folderListener);
        setRoot(tracker.getCurrentFolder());
        updateStatus();
    }

    /** Encerra o serviço (desligamento do bundle). */
    public void stop() {
        if (!started) return;
        started = false;
        try {
            Activator activator = Activator.getDefault();
            if (activator != null) activator.getPreferenceStore().removePropertyChangeListener(prefListener);
            FileBuffers.getTextFileBufferManager().removeFileBufferListener(bufferListener);
            WorkspaceFolderTracker.getInstance().removeListener(folderListener);
        } catch (Exception ignored) {
        }
        closeWatcher();
        if (worker != null) worker.shutdownNow();
        queue.clear();
        if (running != null) running.cancel();
    }

    public boolean isEnabled() {
        LiveCodingSettings s = settings;
        return s != null ? s.enabled() : Activator.getDefault().getPreferenceStore().getBoolean(PreferenceConstants.P_LC_ENABLED);
    }

    LiveCodingSettings settings() {
        return settings;
    }

    // -----------------------------------------------------------------------
    // Comandos
    // -----------------------------------------------------------------------

    /** Liga/desliga (configuração persistida). */
    public void toggle() {
        IPreferenceStore store = Activator.getDefault().getPreferenceStore();
        store.setValue(PreferenceConstants.P_LC_ENABLED, !isEnabled());
        if (store instanceof IPersistentPreferenceStore persistent) {
            try {
                persistent.save();
            } catch (IOException e) {
                EverywhereConsole.log("[Live Coding] Falha ao salvar preferência: " + e.getMessage());
            }
        }
    }

    /** Revela de uma vez a animação em andamento. */
    public void skip() {
        if (running != null) running.skip();
    }

    /** Relê a base de comparação (cache) a partir do disco. */
    public void rebuildCacheCommand() {
        if (worker == null) return;
        worker.execute(() -> {
            int count = rebuildCache();
            asyncUi(() -> showStatusMessage("Live Coding: " + count + " arquivos indexados", 3000));
        });
    }

    // -----------------------------------------------------------------------
    // Pasta do projeto, watcher e cache
    // -----------------------------------------------------------------------

    private void setRoot(String folder) {
        if (folder == null || folder.isEmpty() || worker == null) return;
        Path p;
        try {
            p = Path.of(folder).toAbsolutePath().normalize();
        } catch (Exception e) {
            return;
        }
        if (p.equals(root)) return;
        root = p;
        restartWatcher();
    }

    private void restartWatcher() {
        final Path r = root;
        if (r == null || worker == null) return;
        worker.execute(() -> {
            closeWatcher();
            cache.clear();
            if (!Files.isDirectory(r)) return;
            try {
                Watcher w = new Watcher(r);
                watcher = w;
                Thread t = new Thread(w, "Live Coding watcher");
                t.setDaemon(true);
                t.start();
            } catch (IOException e) {
                EverywhereConsole.log("[Live Coding] Não foi possível observar " + r + ": " + e.getMessage());
            }
            rebuildCache();
        });
    }

    private void closeWatcher() {
        Watcher w = watcher;
        watcher = null;
        if (w != null) w.close();
    }

    /** Worker. Lê até {@value #CACHE_FILE_LIMIT} arquivos de texto do projeto. */
    private int rebuildCache() {
        cache.clear();
        final Path r = root;
        if (r == null || !Files.isDirectory(r)) return 0;
        final int[] count = {0};
        try {
            Files.walkFileTree(r, new SimpleFileVisitor<>() {
                @Override
                public FileVisitResult preVisitDirectory(Path dir, BasicFileAttributes attrs) {
                    return !dir.equals(r) && isExcluded(dir) ? FileVisitResult.SKIP_SUBTREE : FileVisitResult.CONTINUE;
                }

                @Override
                public FileVisitResult visitFile(Path file, BasicFileAttributes attrs) {
                    if (count[0] >= CACHE_FILE_LIMIT) return FileVisitResult.TERMINATE;
                    if (!attrs.isRegularFile() || isExcluded(file)) return FileVisitResult.CONTINUE;
                    count[0]++;
                    String text = readText(file);
                    if (text != null) cache.putIfAbsent(file, text);
                    return FileVisitResult.CONTINUE;
                }

                @Override
                public FileVisitResult visitFileFailed(Path file, IOException exc) {
                    return FileVisitResult.CONTINUE;
                }
            });
        } catch (IOException e) {
            EverywhereConsole.log("[Live Coding] Erro ao indexar " + r + ": " + e.getMessage());
        }
        return cache.size();
    }

    /** Um caminho é excluído quando algum segmento relativo à raiz do projeto está na lista. */
    boolean isExcluded(Path path) {
        Path r = root;
        if (r == null || !path.startsWith(r)) return true;
        var exclude = settings.exclude();
        for (Path segment : r.relativize(path)) {
            if (exclude.contains(segment.toString())) return true;
        }
        return false;
    }

    /** Lê um arquivo de texto. Retorna null para pastas, binários ou arquivos grandes demais. */
    String readText(Path path) {
        try {
            BasicFileAttributes attrs = Files.readAttributes(path, BasicFileAttributes.class);
            if (!attrs.isRegularFile()) return null;
            if (attrs.size() > (long) settings.maxFileSizeKB() * 1024L) return null;
            byte[] bytes = Files.readAllBytes(path);
            int probe = Math.min(bytes.length, BINARY_PROBE_BYTES);
            for (int i = 0; i < probe; i++) if (bytes[i] == 0) return null;
            String text = new String(bytes, charsetOf(path));
            // Como o TextDecoder do VS Code e os documentos do Eclipse: sem BOM.
            return text.startsWith("\uFEFF") ? text.substring(1) : text;
        } catch (IOException | RuntimeException e) {
            return null;
        }
    }

    /** Usa a codificação que o Eclipse usa para o arquivo (o documento do editor), senão UTF-8. */
    private static Charset charsetOf(Path path) {
        try {
            IFile file = findWorkspaceFile(path);
            if (file != null) return Charset.forName(file.getCharset(true));
        } catch (Exception ignored) {
        }
        return StandardCharsets.UTF_8;
    }

    /** IFile do workspace para o caminho (pode ainda não existir na árvore do workspace), ou null. */
    static IFile findWorkspaceFile(Path path) {
        try {
            URI uri = path.toUri();
            IFile[] files = ResourcesPlugin.getWorkspace().getRoot().findFilesForLocationURI(uri);
            IFile fallback = null;
            for (IFile f : files) {
                if (f.getProject() == null || !f.getProject().isAccessible()) continue;
                if (f.exists()) return f;
                if (fallback == null) fallback = f;
            }
            return fallback;
        } catch (Exception e) {
            return null;
        }
    }

    // -----------------------------------------------------------------------
    // Eventos do sistema de arquivos
    // -----------------------------------------------------------------------

    /** Thread do watcher. */
    private void onFsEvent(Path path, boolean created) {
        if (!isEnabled() || isExcluded(path)) return;
        ScheduledExecutorService w = worker;
        if (w == null || w.isShutdown()) return;
        synchronized (pending) {
            Pending previous = pending.get(path);
            if (previous != null && previous.future != null) previous.future.cancel(false);
            Pending next = new Pending(created || (previous != null && previous.created));
            pending.put(path, next);
            next.future = w.schedule(() -> {
                synchronized (pending) {
                    pending.remove(path, next);
                }
                handleChange(path, next.created);
            }, DEBOUNCE_MS, TimeUnit.MILLISECONDS);
        }
    }

    private void onFsDelete(Path path) {
        cache.keySet().removeIf(k -> k.startsWith(path));
    }

    /** Worker. */
    private void handleChange(Path path, boolean created) {
        String newText = readText(path);
        if (newText == null) return;

        Long savedAt = recentlySaved.get(path);
        if (savedAt != null && System.currentTimeMillis() - savedAt < SELF_SAVE_WINDOW_MS) {
            // Alteração feita pelo próprio usuário no Eclipse: só atualiza a base.
            cache.put(path, newText);
            return;
        }

        String oldText = cache.get(path);
        if (oldText == null && created && settings.animateNewFiles()) oldText = "";
        cache.put(path, newText);
        if (newText.equals(oldText)) return;

        // Mudanças externas só chegam ao workspace depois de um refresh.
        IFile file = findWorkspaceFile(path);
        if (file != null) {
            try {
                file.refreshLocal(IResource.DEPTH_ZERO, null);
                if (!file.exists()) {
                    // Arquivo numa pasta que o workspace ainda não conhece: atualiza a pasta nova mais alta.
                    IResource missing = file;
                    while (missing.getParent() != null && !missing.getParent().exists()) missing = missing.getParent();
                    if (missing != file) missing.refreshLocal(IResource.DEPTH_INFINITE, null);
                }
            } catch (Exception e) {
                EverywhereConsole.log("[Live Coding] Refresh falhou para " + path + ": " + e.getMessage());
            }
        }
        final String old = oldText;
        asyncUi(() -> enqueue(path, old, newText));
    }

    // -----------------------------------------------------------------------
    // Fila (thread de UI)
    // -----------------------------------------------------------------------

    private void enqueue(Path path, String oldText, String newText) {
        if (!started || !isEnabled()) return;
        // Junta com uma animação ainda na fila para o mesmo arquivo.
        for (Job job : queue) {
            if (job.path.equals(path)) {
                job.newText = newText;
                return;
            }
        }
        if (running != null && running.path().equals(path)) running.cancel();
        queue.add(new Job(path, oldText, newText));
        pump();
    }

    private void pump() {
        if (running != null || !started) return;
        Job job = queue.poll();
        if (job == null) return;
        int speedup = 1 + queue.size(); // fila grande: anima mais rápido
        LiveCodingAnimation animation = new LiveCodingAnimation(this, job, settings, speedup);
        running = animation;
        updateStatus();
        try {
            animation.start();
        } catch (RuntimeException e) {
            EverywhereConsole.log("[Live Coding] Erro na animação: " + e);
            animation.cancel();
            animationDone(animation);
        }
    }

    /** Chamado pela animação quando libera a fila (o destaque pode continuar por mais um tempo). */
    void animationDone(LiveCodingAnimation animation) {
        if (running != animation) return;
        running = null;
        updateStatus();
        asyncUi(this::pump);
    }

    // -----------------------------------------------------------------------
    // Preferências, salvamentos do próprio Eclipse e barra de status
    // -----------------------------------------------------------------------

    private void onPreferenceChanged(PropertyChangeEvent event) {
        String key = event.getProperty();
        if (!key.startsWith("liveCoding.")) return;
        boolean wasEnabled = isEnabled();
        LiveCodingSettings old = settings;
        settings = LiveCodingSettings.read(Activator.getDefault().getPreferenceStore());
        boolean nowEnabled = settings.enabled();
        boolean rescan = old == null || !old.exclude().equals(settings.exclude())
                || old.maxFileSizeKB() != settings.maxFileSizeKB();
        asyncUi(() -> {
            if (wasEnabled && !nowEnabled) {
                queue.clear();
                if (running != null) running.cancel();
            }
            if ((!wasEnabled && nowEnabled) || rescan) restartWatcher();
            updateStatus();
        });
    }

    private void markSaved(IFileBuffer buffer) {
        try {
            IFileStore store = buffer.getFileStore();
            if (store == null) return;
            Path path = Path.of(store.toURI()).toAbsolutePath().normalize();
            recentlySaved.put(path, System.currentTimeMillis());
            if (buffer instanceof ITextFileBuffer text && root != null && !isExcluded(path)) {
                cache.put(path, text.getDocument().get());
            }
        } catch (Exception ignored) {
        }
    }

    /** Salvar no editor (Ctrl+S, Save All, autosave, refactorings) torna o buffer "não sujo". */
    private final class SaveListener implements IFileBufferListener {
        @Override public void dirtyStateChanged(IFileBuffer buffer, boolean isDirty) { if (!isDirty) markSaved(buffer); }
        @Override public void bufferCreated(IFileBuffer buffer) {}
        @Override public void bufferDisposed(IFileBuffer buffer) {}
        @Override public void bufferContentAboutToBeReplaced(IFileBuffer buffer) {}
        @Override public void bufferContentReplaced(IFileBuffer buffer) {}
        @Override public void stateChanging(IFileBuffer buffer) {}
        @Override public void stateValidationChanged(IFileBuffer buffer, boolean isStateValidated) {}
        @Override public void underlyingFileMoved(IFileBuffer buffer, IPath path) {}
        @Override public void underlyingFileDeleted(IFileBuffer buffer) {}
        @Override public void stateChangeFailed(IFileBuffer buffer) {}
    }

    /** Texto do item da barra de status. */
    public String statusText() {
        LiveCodingAnimation r = running;
        if (r != null) return "Live Coding: " + r.path().getFileName();
        return isEnabled() ? "Live Coding: ligado" : "Live Coding: desligado";
    }

    public String statusTooltip() {
        return isEnabled()
                ? "Live Coding ativo: arquivos alterados fora do editor serão abertos e animados. Clique para desligar."
                : "Live Coding desligado. Clique para ligar.";
    }

    void updateStatus() {
        asyncUi(() -> {
            try {
                ICommandService commands = PlatformUI.getWorkbench().getService(ICommandService.class);
                if (commands != null) {
                    commands.refreshElements(CMD_STATUS, null);
                    commands.refreshElements(CMD_TOGGLE, null);
                }
            } catch (Exception ignored) {
            }
        });
    }

    /** Mensagem temporária na linha de status da parte ativa. Thread de UI. */
    void showStatusMessage(String message, int durationMs) {
        IStatusLineManager status = activeStatusLine();
        if (status == null) return;
        status.setMessage(message);
        Display.getCurrent().timerExec(durationMs, () -> {
            try {
                status.setMessage(null);
            } catch (Exception ignored) {
            }
        });
    }

    private static IStatusLineManager activeStatusLine() {
        try {
            IWorkbenchWindow window = PlatformUI.getWorkbench().getActiveWorkbenchWindow();
            IWorkbenchPage page = window != null ? window.getActivePage() : null;
            IWorkbenchPart part = page != null ? page.getActivePart() : null;
            IWorkbenchPartSite site = part != null ? part.getSite() : null;
            if (site instanceof IEditorSite editorSite) return editorSite.getActionBars().getStatusLineManager();
            if (site instanceof IViewSite viewSite) return viewSite.getActionBars().getStatusLineManager();
        } catch (Exception ignored) {
        }
        return null;
    }

    private void asyncUi(Runnable runnable) {
        Display d = display;
        if (d == null || d.isDisposed()) return;
        d.asyncExec(runnable);
    }

    // -----------------------------------------------------------------------
    // Watcher recursivo (java.nio): eventos externos não chegam ao IResourceChangeListener sem refresh
    // -----------------------------------------------------------------------

    private final class Watcher implements Runnable {
        private final Path watchRoot;
        private final WatchService service;
        private final Map<WatchKey, Path> keys = new HashMap<>();
        private volatile boolean closed;

        Watcher(Path watchRoot) throws IOException {
            this.watchRoot = watchRoot;
            this.service = watchRoot.getFileSystem().newWatchService();
        }

        void close() {
            closed = true;
            try {
                service.close();
            } catch (IOException ignored) {
            }
        }

        @Override
        public void run() {
            try {
                registerTree(watchRoot, false);
                while (!closed) {
                    WatchKey key = service.take();
                    Path dir = keys.get(key);
                    if (dir != null) {
                        for (WatchEvent<?> event : key.pollEvents()) handle(dir, event);
                    }
                    if (!key.reset()) keys.remove(key);
                }
            } catch (ClosedWatchServiceException | InterruptedException e) {
                // encerrado
            } catch (Exception e) {
                if (!closed) EverywhereConsole.log("[Live Coding] Watcher parou: " + e);
            }
        }

        private void handle(Path dir, WatchEvent<?> event) {
            WatchEvent.Kind<?> kind = event.kind();
            if (kind == StandardWatchEventKinds.OVERFLOW || !(event.context() instanceof Path name)) return;
            Path child = dir.resolve(name);
            if (kind == StandardWatchEventKinds.ENTRY_DELETE) {
                onFsDelete(child);
            } else if (Files.isDirectory(child, LinkOption.NOFOLLOW_LINKS)) {
                // Pasta nova (ou renomeada): observa e trata os arquivos dela como criados.
                if (kind == StandardWatchEventKinds.ENTRY_CREATE && !isExcluded(child)) registerTree(child, true);
            } else {
                onFsEvent(child, kind == StandardWatchEventKinds.ENTRY_CREATE);
            }
        }

        private void registerTree(Path start, boolean emitFiles) {
            try {
                Files.walkFileTree(start, new SimpleFileVisitor<>() {
                    @Override
                    public FileVisitResult preVisitDirectory(Path dir, BasicFileAttributes attrs) throws IOException {
                        if (closed) return FileVisitResult.TERMINATE;
                        if (!dir.equals(watchRoot) && isExcluded(dir)) return FileVisitResult.SKIP_SUBTREE;
                        keys.put(dir.register(service, StandardWatchEventKinds.ENTRY_CREATE,
                                StandardWatchEventKinds.ENTRY_MODIFY, StandardWatchEventKinds.ENTRY_DELETE), dir);
                        return FileVisitResult.CONTINUE;
                    }

                    @Override
                    public FileVisitResult visitFile(Path file, BasicFileAttributes attrs) {
                        if (emitFiles && attrs.isRegularFile()) onFsEvent(file, true);
                        return FileVisitResult.CONTINUE;
                    }

                    @Override
                    public FileVisitResult visitFileFailed(Path file, IOException exc) {
                        return FileVisitResult.CONTINUE;
                    }
                });
            } catch (ClosedWatchServiceException e) {
                throw e;
            } catch (IOException e) {
                EverywhereConsole.log("[Live Coding] Não foi possível observar " + start + ": " + e.getMessage());
            }
        }
    }
}
