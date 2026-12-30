package com.deepseek.everywhere.livecoding

import org.junit.After
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.nio.file.Files
import java.nio.file.Path
import java.util.concurrent.CopyOnWriteArrayList

class ProjectWatcherTest {
    private lateinit var root: Path
    private lateinit var watcher: ProjectWatcher
    private val events = CopyOnWriteArrayList<Pair<Path, ProjectWatcher.Kind>>()

    @Before
    fun setUp() {
        root = Files.createTempDirectory("lc-watch").toRealPath()
        Files.createDirectories(root.resolve("src/sub"))
        Files.createDirectories(root.resolve("node_modules/pkg"))
        watcher = ProjectWatcher(root, { p -> root.relativize(p).any { it.toString() == "node_modules" } }) { p, k ->
            events.add(p to k)
        }
    }

    @After
    fun tearDown() {
        watcher.close()
        root.toFile().deleteRecursively()
    }

    private fun waitFor(cond: () -> Boolean): Boolean {
        val deadline = System.currentTimeMillis() + 5000
        while (System.currentTimeMillis() < deadline) {
            if (cond()) return true
            Thread.sleep(50)
        }
        return cond()
    }

    @Test
    fun `eventos em subpastas e exclusoes`() {
        val file = root.resolve("src/sub/a.txt")
        Files.writeString(file, "x")
        assertTrue(waitFor { events.any { it.first == file } })

        Files.writeString(root.resolve("node_modules/pkg/i.js"), "x")
        Files.writeString(root.resolve("src/b.txt"), "y")
        assertTrue(waitFor { events.any { it.first == root.resolve("src/b.txt") } })
        assertFalse(events.any { it.first.toString().contains("node_modules") })

        Files.delete(file)
        assertTrue(waitFor { events.any { it.first == file && it.second == ProjectWatcher.Kind.DELETED } })
    }

    @Test
    fun `pasta nova e renomear subpasta observada`() {
        val dir = root.resolve("src/novo")
        Files.createDirectories(dir)
        Thread.sleep(300)
        val f = dir.resolve("c.txt")
        Files.writeString(f, "z")
        assertTrue(waitFor { events.any { it.first == f } })

        // O watcher não pode impedir a renomeação de pastas do projeto (git checkout, refatorações).
        Files.move(root.resolve("src/sub"), root.resolve("src/sub2"))
        assertTrue(Files.isDirectory(root.resolve("src/sub2")))
    }
}
