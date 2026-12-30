package com.deepseek.everywhere.livecoding

import com.deepseek.everywhere.settings.EverywhereSettingsState
import com.deepseek.everywhere.settings.LiveCodingSettings
import com.intellij.openapi.Disposable
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.application.ModalityState
import com.intellij.openapi.components.Service
import com.intellij.openapi.components.service
import com.intellij.openapi.components.serviceIfCreated
import com.intellij.openapi.diagnostic.Logger
import com.intellij.openapi.editor.Document
import com.intellij.openapi.fileEditor.FileDocumentManager
import com.intellij.openapi.fileEditor.FileDocumentManagerListener
import com.intellij.openapi.project.Project
import com.intellij.openapi.project.ProjectManager
import com.intellij.openapi.util.SystemInfo
import com.intellij.openapi.vfs.VirtualFileManager
import com.intellij.openapi.vfs.newvfs.BulkFileListener
import com.intellij.openapi.vfs.newvfs.events.VFileEvent
import com.intellij.openapi.wm.StatusBar
import com.intellij.openapi.wm.WindowManager
import com.intellij.util.concurrency.AppExecutorUtil
import java.io.IOException
import java.nio.charset.StandardCharsets
import java.nio.file.FileVisitResult
import java.nio.file.Files
import java.nio.file.InvalidPathException
import java.nio.file.Path
import java.nio.file.Paths
import java.nio.file.SimpleFileVisitor
import java.nio.file.attribute.BasicFileAttributes
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.ScheduledFuture
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Live Coding (contrato 3 do UNIFIED.md, porte de vscode/src/liveCoding/extension.js):
 * arquivos do projeto alterados fora do editor são abertos e revelados com animação de digitação.
 *
 * Fila e animação vivem na EDT; cache, debounce e leitura de arquivos em threads de fundo.
 */
@Service(Service.Level.PROJECT)
class LiveCodingService(private val project: Project) : Disposable {
    /** Último conteúdo conhecido de cada arquivo (chave -> texto do disco). É a base do diff. */
    private val cache = ConcurrentHashMap<String, String>()

    /** Arquivos salvos/alterados pela própria IDE há pouco tempo (chave -> timestamp). */
    private val recentlySaved = ConcurrentHashMap<String, Long>()

    /** Debounce de eventos do watcher (chave -> evento pendente). */
    private val pending = HashMap<String, Pending>()

    private class Pending(var future: ScheduledFuture<*>?, val created: Boolean)

    // Somente na EDT.
    private val queue = ArrayDeque<LiveCodingJob>()
    private var running: LiveCodingAnimation? = null

    /** Texto temporário do item da barra de status (ex.: arquivo sendo animado). */
    @Volatile
    var statusText: String? = null
        private set

    @Volatile
    private var root: Path? = null
    private var watcher: ProjectWatcher? = null
    private val started = AtomicBoolean(false)

    @Volatile
    private var disposed = false

    val isEnabled: Boolean get() = settings.enabled
    val cacheSize: Int get() = cache.size

    fun start() {
        if (disposed || !started.compareAndSet(false, true)) return
        val base = project.basePath ?: return
        val rootPath = try {
            Paths.get(base).toAbsolutePath().normalize()
        } catch (e: InvalidPathException) {
            return
        }
        root = rootPath

        ApplicationManager.getApplication().messageBus.connect(this)
            .subscribe(FileDocumentManagerListener.TOPIC, object : FileDocumentManagerListener {
                override fun beforeDocumentSaving(document: Document) {
                    FileDocumentManager.getInstance().getFile(document)?.let { markSaved(it.path) }
                }
            })
        // Escritas feitas pela própria IDE fora do editor (refatorações, "New File"...) também não animam.
        project.messageBus.connect(this).subscribe(VirtualFileManager.VFS_CHANGES, object : BulkFileListener {
            override fun before(events: List<VFileEvent>) {
                for (e in events) if (!e.isFromRefresh) markSaved(e.path)
            }

            override fun after(events: List<VFileEvent>) {
                for (e in events) if (!e.isFromRefresh) markSaved(e.path)
            }
        })

        ApplicationManager.getApplication().executeOnPooledThread {
            if (disposed) return@executeOnPooledThread
            try {
                val w = ProjectWatcher(rootPath, ::isExcluded, ::onFsEvent)
                synchronized(this) {
                    if (disposed) w.close() else watcher = w
                }
            } catch (e: Exception) {
                LOG.warn("Live Coding: não foi possível observar $rootPath", e)
            }
            rebuildCacheNow()
        }
    }

    // -----------------------------------------------------------------------
    // Leitura e filtro de arquivos
    // -----------------------------------------------------------------------

    private fun keyOf(path: Path): String {
        val s = path.toAbsolutePath().normalize().toString()
        return if (SystemInfo.isFileSystemCaseSensitive) s else s.lowercase()
    }

    private fun markSaved(path: String) {
        try {
            recentlySaved[keyOf(Paths.get(path))] = System.currentTimeMillis()
        } catch (_: InvalidPathException) {
        }
    }

    internal fun isExcluded(path: Path): Boolean {
        val r = root ?: return true
        val abs = path.toAbsolutePath().normalize()
        if (!abs.startsWith(r)) return true
        val excluded = settings.exclude.toHashSet()
        return r.relativize(abs).any { excluded.contains(it.toString()) }
    }

    /** Lê um arquivo de texto. Retorna null para pastas, binários ou arquivos grandes demais. */
    private fun readText(path: Path): String? {
        return try {
            val attrs = Files.readAttributes(path, BasicFileAttributes::class.java)
            if (!attrs.isRegularFile) return null
            if (attrs.size() > settings.maxFileSizeKB.toLong() * 1024) return null
            val bytes = Files.readAllBytes(path)
            val probe = minOf(bytes.size, 8000)
            for (i in 0 until probe) if (bytes[i] == 0.toByte()) return null
            val text = String(bytes, StandardCharsets.UTF_8)
            // TextDecoder (VS Code) e o Document do IntelliJ descartam o BOM.
            if (text.startsWith('\uFEFF')) text.substring(1) else text
        } catch (_: IOException) {
            null
        } catch (_: SecurityException) {
            null
        }
    }

    private fun rebuildCacheNow(): Int {
        val r = root ?: return 0
        cache.clear()
        var count = 0
        try {
            Files.walkFileTree(r, object : SimpleFileVisitor<Path>() {
                override fun preVisitDirectory(dir: Path, attrs: BasicFileAttributes): FileVisitResult {
                    if (disposed) return FileVisitResult.TERMINATE
                    return if (dir != r && isExcluded(dir)) FileVisitResult.SKIP_SUBTREE else FileVisitResult.CONTINUE
                }

                override fun visitFile(file: Path, attrs: BasicFileAttributes): FileVisitResult {
                    if (!attrs.isRegularFile || isExcluded(file)) return FileVisitResult.CONTINUE
                    if (++count > CACHE_FILE_LIMIT) return FileVisitResult.TERMINATE
                    val key = keyOf(file)
                    // Pode ter sido atualizado por um evento durante a carga.
                    if (!cache.containsKey(key)) readText(file)?.let { cache.putIfAbsent(key, it) }
                    return FileVisitResult.CONTINUE
                }

                override fun visitFileFailed(file: Path, exc: IOException): FileVisitResult = FileVisitResult.CONTINUE
            })
        } catch (e: IOException) {
            LOG.debug("Live Coding: falha ao indexar $r", e)
        }
        return cache.size
    }

    /** Comando "Recarregar estado": refaz o cache em segundo plano e avisa na barra de status. */
    fun rebuildCache() {
        ApplicationManager.getApplication().executeOnPooledThread {
            val n = rebuildCacheNow()
            ApplicationManager.getApplication().invokeLater({
                StatusBar.Info.set("Live Coding: $n arquivos indexados", project)
            }, project.disposed)
        }
    }

    // -----------------------------------------------------------------------
    // Eventos do sistema de arquivos
    // -----------------------------------------------------------------------

    private fun onFsEvent(path: Path, kind: ProjectWatcher.Kind) {
        if (disposed) return
        val key = keyOf(path)
        if (kind == ProjectWatcher.Kind.DELETED) {
            cache.remove(key)
            val prefix = key + path.fileSystem.separator
            cache.keys.removeIf { it.startsWith(prefix) }
            return
        }
        if (!settings.enabled) return
        synchronized(pending) {
            val old = pending[key]
            old?.future?.cancel(false)
            val p = Pending(null, kind == ProjectWatcher.Kind.CREATED || (old?.created ?: false))
            pending[key] = p
            p.future = AppExecutorUtil.getAppScheduledExecutorService().schedule({
                synchronized(pending) { if (pending[key] === p) pending.remove(key) }
                try {
                    handleChange(path, key, p.created)
                } catch (e: Exception) {
                    LOG.warn("Live Coding: erro ao tratar $path", e)
                }
            }, DEBOUNCE_MS, TimeUnit.MILLISECONDS)
        }
    }

    private fun handleChange(path: Path, key: String, created: Boolean) {
        if (disposed) return
        val newText = readText(path) ?: return

        val savedAt = recentlySaved[key]
        if (savedAt != null && System.currentTimeMillis() - savedAt < SELF_SAVE_WINDOW_MS) {
            // Alteração feita pelo próprio usuário na IDE: só atualiza a base.
            cache[key] = newText
            return
        }

        var oldText = cache[key]
        if (oldText == null && created && settings.animateNewFiles) oldText = ""
        cache[key] = newText
        if (oldText == newText) return

        ApplicationManager.getApplication().invokeLater({ enqueue(path, oldText, newText) }, ModalityState.nonModal(), project.disposed)
    }

    private fun enqueue(path: Path, oldText: String?, newText: String) {
        if (disposed || !settings.enabled) return
        // Junta com uma animação ainda na fila para o mesmo arquivo.
        val queued = queue.firstOrNull { it.path == path }
        if (queued != null) {
            queued.newText = newText
            return
        }
        running?.let { if (it.path == path) it.cancel() }
        queue.addLast(LiveCodingJob(path, oldText, newText))
        pump()
    }

    private fun pump() {
        if (running != null || disposed) return
        val job = queue.removeFirstOrNull() ?: return
        val animation = LiveCodingAnimation(
            project = project,
            job = job,
            queueSize = { queue.size },
            setStatus = ::updateStatus,
            onDone = {
                running = null
                updateStatus(null)
                pump()
            },
        )
        running = animation
        animation.start()
    }

    // -----------------------------------------------------------------------
    // Comandos e barra de status
    // -----------------------------------------------------------------------

    fun toggle() {
        settings.enabled = !settings.enabled
        enabledChanged()
    }

    fun skip() {
        running?.skip()
    }

    val isAnimating: Boolean get() = running != null

    internal fun onEnabledChanged() {
        if (!settings.enabled) {
            queue.clear()
            running?.cancel()
            synchronized(pending) {
                pending.values.forEach { it.future?.cancel(false) }
                pending.clear()
            }
        }
        updateStatus(null)
    }

    private fun updateStatus(text: String?) {
        statusText = text
        if (project.isDisposed) return
        WindowManager.getInstance().getStatusBar(project)?.updateWidget(LiveCodingStatusBarWidgetFactory.ID)
    }

    override fun dispose() {
        disposed = true
        synchronized(this) {
            watcher?.close()
            watcher = null
        }
        synchronized(pending) {
            pending.values.forEach { it.future?.cancel(false) }
            pending.clear()
        }
        queue.clear()
        running?.cancel()
    }

    companion object {
        const val CACHE_FILE_LIMIT = 5000
        const val DEBOUNCE_MS = 150L
        const val SELF_SAVE_WINDOW_MS = 2000L
        private val LOG = Logger.getInstance(LiveCodingService::class.java)

        internal val settings: LiveCodingSettings get() = EverywhereSettingsState.instance.liveCoding

        fun getInstance(project: Project): LiveCodingService = project.service()

        /** Liga/desliga em todos os projetos abertos (a configuração é global). */
        fun enabledChanged() {
            for (p in ProjectManager.getInstance().openProjects) {
                if (!p.isDisposed) p.serviceIfCreated<LiveCodingService>()?.onEnabledChanged()
            }
        }
    }
}

internal class LiveCodingJob(val path: Path, val oldText: String?, @Volatile var newText: String)
