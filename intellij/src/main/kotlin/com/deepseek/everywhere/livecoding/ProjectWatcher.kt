package com.deepseek.everywhere.livecoding

import com.intellij.openapi.diagnostic.Logger
import com.intellij.openapi.util.SystemInfo
import java.io.Closeable
import java.io.IOException
import java.nio.file.ClosedWatchServiceException
import java.nio.file.FileVisitResult
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.Path
import java.nio.file.SimpleFileVisitor
import java.nio.file.StandardWatchEventKinds
import java.nio.file.WatchEvent
import java.nio.file.WatchKey
import java.nio.file.WatchService
import java.nio.file.attribute.BasicFileAttributes
import java.util.concurrent.ConcurrentHashMap

/**
 * Observa a pasta do projeto recursivamente com java.nio, independente do VFS do IntelliJ
 * (que só é atualizado quando a IDE ganha o foco ou faz refresh).
 *
 * No Windows usa um único registro com FILE_TREE (não trava a renomeação de subpastas);
 * nos outros sistemas registra cada pasta não excluída.
 */
internal class ProjectWatcher(
    private val root: Path,
    private val isExcluded: (Path) -> Boolean,
    private val onEvent: (Path, Kind) -> Unit,
) : Closeable {
    enum class Kind { CREATED, MODIFIED, DELETED }

    private val log = Logger.getInstance(ProjectWatcher::class.java)
    private val watchService: WatchService = root.fileSystem.newWatchService()
    private val keys = ConcurrentHashMap<WatchKey, Path>()
    private val fileTree: Boolean
    private val thread: Thread

    init {
        fileTree = SystemInfo.isWindows && registerFileTree()
        if (!fileTree) registerAll(root)
        thread = Thread(::loop, "Connect EveryWhere Live Coding watcher").apply {
            isDaemon = true
            start()
        }
    }

    private fun registerFileTree(): Boolean {
        return try {
            // com.sun.nio.file.ExtendedWatchEventModifier.FILE_TREE (jdk.unsupported), via reflexão.
            val cls = Class.forName("com.sun.nio.file.ExtendedWatchEventModifier")
            val modifier = cls.getField("FILE_TREE").get(null) as WatchEvent.Modifier
            keys[root.register(watchService, KINDS, modifier)] = root
            true
        } catch (e: Throwable) {
            log.info("Live Coding: FILE_TREE indisponível, registrando pastas uma a uma ($e)")
            false
        }
    }

    private fun registerAll(start: Path) {
        try {
            Files.walkFileTree(start, object : SimpleFileVisitor<Path>() {
                override fun preVisitDirectory(dir: Path, attrs: BasicFileAttributes): FileVisitResult {
                    if (dir != root && isExcluded(dir)) return FileVisitResult.SKIP_SUBTREE
                    try {
                        keys[dir.register(watchService, KINDS)] = dir
                    } catch (e: IOException) {
                        log.debug("Live Coding: não foi possível observar $dir", e)
                    }
                    return FileVisitResult.CONTINUE
                }

                override fun visitFileFailed(file: Path, exc: IOException): FileVisitResult = FileVisitResult.CONTINUE
            })
        } catch (e: IOException) {
            log.debug("Live Coding: falha ao percorrer $start", e)
        }
    }

    /** Pasta criada (ou movida para dentro do projeto): os arquivos dela contam como criados. */
    private fun emitCreatedTree(dir: Path) {
        try {
            Files.walkFileTree(dir, object : SimpleFileVisitor<Path>() {
                override fun preVisitDirectory(d: Path, attrs: BasicFileAttributes): FileVisitResult =
                    if (isExcluded(d)) FileVisitResult.SKIP_SUBTREE else FileVisitResult.CONTINUE

                override fun visitFile(file: Path, attrs: BasicFileAttributes): FileVisitResult {
                    if (attrs.isRegularFile && !isExcluded(file)) onEvent(file, Kind.CREATED)
                    return FileVisitResult.CONTINUE
                }

                override fun visitFileFailed(file: Path, exc: IOException): FileVisitResult = FileVisitResult.CONTINUE
            })
        } catch (_: IOException) {
        }
    }

    private fun loop() {
        while (true) {
            val key = try {
                watchService.take()
            } catch (_: ClosedWatchServiceException) {
                return
            } catch (_: InterruptedException) {
                return
            }
            try {
                val dir = keys[key]
                if (dir != null) {
                    for (event in key.pollEvents()) {
                        val kind = event.kind()
                        if (kind == StandardWatchEventKinds.OVERFLOW) continue
                        val child = dir.resolve(event.context() as Path)
                        if (isExcluded(child)) continue
                        when (kind) {
                            StandardWatchEventKinds.ENTRY_CREATE -> {
                                if (Files.isDirectory(child, LinkOption.NOFOLLOW_LINKS)) {
                                    if (!fileTree) registerAll(child)
                                    emitCreatedTree(child)
                                } else {
                                    onEvent(child, Kind.CREATED)
                                }
                            }
                            StandardWatchEventKinds.ENTRY_MODIFY -> onEvent(child, Kind.MODIFIED)
                            StandardWatchEventKinds.ENTRY_DELETE -> onEvent(child, Kind.DELETED)
                        }
                    }
                }
                if (!key.reset()) keys.remove(key)
            } catch (_: ClosedWatchServiceException) {
                return
            } catch (e: Exception) {
                log.warn("Live Coding: erro no watcher", e)
            }
        }
    }

    override fun close() {
        try {
            watchService.close()
        } catch (_: IOException) {
        }
        thread.interrupt()
    }

    private companion object {
        val KINDS: Array<WatchEvent.Kind<*>> = arrayOf(
            StandardWatchEventKinds.ENTRY_CREATE,
            StandardWatchEventKinds.ENTRY_MODIFY,
            StandardWatchEventKinds.ENTRY_DELETE,
        )
    }
}
