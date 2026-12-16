@file:OptIn(SculkExperimental::class)

package studio.sculk.config

import kotlinx.serialization.builtins.serializer
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertInstanceOf
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertSame
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import org.junit.jupiter.api.io.TempDir
import studio.sculk.SculkFailure
import studio.sculk.annotation.SculkExperimental
import studio.sculk.execution.SculkScope
import studio.sculk.getOrThrow
import studio.sculk.io.DurableFiles
import studio.sculk.testkit.FakeExecutor
import java.io.IOException
import java.nio.file.Path
import java.util.concurrent.CompletableFuture
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.io.path.exists
import kotlin.io.path.readText
import kotlin.io.path.writeText
import kotlin.time.Duration.Companion.milliseconds

/** Several files that load, reload and watch as one: every file applied, or none. */
class ConfigSetTest {
    @TempDir
    lateinit var directory: Path

    private val executor = FakeExecutor()
    private val scope = SculkScope.root("config-set-test", executor) { throw AssertionError("a watcher coroutine failed", it) }

    @AfterEach
    fun close() = scope.close()

    private class Files(val main: ConfigFile<Settings>, val menus: ConfigFile<MenuSettings>)

    private val main get() = directory.resolve("config.yml")
    private val menus get() = directory.resolve("menus.yml")

    private fun load(): ConfigSet<Files> = ConfigSet.load {
        Files(main = file(main), menus = file(menus) { version = 1 })
    }.getOrThrow()

    @Test
    fun `an editor reads the previous snapshot while a writer is validating`() {
        val entered = CountDownLatch(1)
        val release = CountDownLatch(1)
        main.writeText("max-players: \${LIMIT}\n")
        val config = SculkConfig.load<Settings>(main) {
            environment = { "17" }
            validate {
                if (it.maxPlayers == 20) {
                    entered.countDown()
                    assertTrue(release.await(10, TimeUnit.SECONDS))
                }
            }
        }.getOrThrow()
        val writer = CompletableFuture.supplyAsync { config.save(config.value.copy(maxPlayers = 20)) }
        try {
            assertTrue(entered.await(5, TimeUnit.SECONDS))
            CompletableFuture.runAsync {
                assertEquals("\${LIMIT}", config.fields().single { it.path == "max-players" }.current)
                assertTrue(config.collections().any { it.path == "worlds" })
                assertEquals(17, config.get("max-players", Int.serializer()).getOrThrow())
                assertEquals("\${LIMIT}", config.fields(emptyList()).getOrThrow().single { it.path == "max-players" }.current)
            }.get(5, TimeUnit.SECONDS)
        } finally {
            release.countDown()
        }
        writer.get(5, TimeUnit.SECONDS).getOrThrow()
        assertEquals(20, config.value.maxPlayers)
    }

    @Test
    fun `a late edit after the first replacement aborts the second and restores the first`() {
        val set = load()
        val original = "# before\nmax-players: 6\n"
        main.writeText(original)
        menus.writeText("rows: 4\n")
        val edit = "# hand edited\nrows: 5\n"
        val result = set.reloadWith { from, to ->
            DurableFiles.moveAtomically(from, to)
            if (to == main) menus.writeText(edit)
        }
        assertEquals("menus.yml", (result as ConfigConflict).file)
        assertEquals(original, main.readText())
        assertEquals(edit, menus.readText())
        assertEquals(100, set.files.main.value.maxPlayers)
        assertEquals(3, set.files.menus.value.rows)
    }

    @Test
    fun `a failed second replacement restores earlier bytes without publishing any changes`() {
        val set = load()
        val before = main.readText()
        val other = menus.readText()
        java.nio.file.Files.delete(main)
        menus.writeText("rows: 4\r\n")
        var notices = 0
        set.files.main.onChange { notices++ }
        set.onReload { notices++ }
        val failure = set.reloadWith { from, to ->
            if (to == menus) throw IOException("second replacement refused")
            DurableFiles.moveAtomically(from, to)
        }
        assertInstanceOf(SculkFailure.OperationFailed::class.java, failure)
        assertTrue(!main.exists())
        assertEquals("rows: 4\r\n", menus.readText())
        assertEquals(0, notices)
        assertEquals(100, set.files.main.value.maxPlayers)
        assertEquals(3, set.files.menus.value.rows)
        main.writeText(before)
        menus.writeText(other)
        set.files.main.save(set.files.main.value.copy(maxPlayers = 8)).getOrThrow()
    }

    @Test
    fun `rollback restores an upgraded file unless the operator has edited it since replacement`() {
        val set = load()
        val original = "# cap\r\nmax-players: 7\r\n"
        val edit = "# newer\nmax-players: 9\n"
        for (changed in listOf(false, true)) {
            main.writeText(original)
            menus.writeText("rows: 5\n")
            val failure = set.reloadWith { from, to ->
                if (to == menus) {
                    assertTrue(main.readText() != original)
                    if (changed) main.writeText(edit)
                    throw IOException("second replacement refused")
                }
                DurableFiles.moveAtomically(from, to)
            }
            assertInstanceOf(SculkFailure.OperationFailed::class.java, failure)
            if (changed) assertTrue("config.yml" in (failure as SculkFailure).describe())
            assertEquals(if (changed) edit else original, main.readText())
            assertEquals("rows: 5\n", menus.readText())
            assertEquals(100, set.files.main.value.maxPlayers)
            assertEquals(3, set.files.menus.value.rows)
        }
    }

    @Test
    fun `an edit or creation while another file validates refuses the whole reload`() {
        for (missing in listOf(false, true)) {
            val entered = CountDownLatch(1)
            val release = CountDownLatch(1)
            var pause = false
            val set = ConfigSet.load {
                Files(
                    file(main),
                    file(menus) {
                        validate {
                            if (pause) {
                                entered.countDown()
                                assertTrue(release.await(10, TimeUnit.SECONDS))
                            }
                        }
                    },
                )
            }.getOrThrow()
            val installed = set.files.main.value
            if (missing) java.nio.file.Files.delete(main) else main.writeText("max-players: 5\n")
            pause = true
            val reload = CompletableFuture.supplyAsync { set.reload() }
            val edit = "# operator\r\nmax-players: 7\r\n"
            try {
                assertTrue(entered.await(5, TimeUnit.SECONDS))
                main.writeText(edit)
            } finally {
                release.countDown()
            }
            assertInstanceOf(ConfigConflict::class.java, reload.get(5, TimeUnit.SECONDS))
            assertEquals(edit, main.readText())
            assertSame(installed, set.files.main.value)
        }
    }

    @Test
    fun `loading generates every file and hands back the plugin's own holder of them`() {
        val set = load()

        assertTrue(main.exists() && menus.exists())
        assertEquals(100, set.files.main.value.maxPlayers)
        assertEquals(listOf(set.files.main, set.files.menus), set.all)
    }

    @Test
    fun `a file that does not load fails the set, naming its file and key`() {
        menus.writeText("rows: many\n")

        val failure = ConfigSet.load { Files(main = file(main), menus = file(menus)) }

        assertEquals("menus.yml", (failure as InvalidConfig).file)
        assertEquals("rows", failure.path)
    }

    @Test
    fun `a reload with one broken file changes no file and says which one failed`() {
        val set = load()
        main.writeText(main.readText().replace("max-players: 100", "max-players: 7"))
        menus.writeText(menus.readText().replace("rows: 3", "rows: many"))

        val failure = set.reload()

        assertEquals("menus.yml", (failure as InvalidConfig).file)
        assertEquals(100, set.files.main.value.maxPlayers, "a file was applied although another failed")
        assertSame(failure, set.lastFailure)
    }

    @Test
    fun `a reload applies every file, runs each file's listeners and the set's reload listeners once`() {
        val set = load()
        val events = CopyOnWriteArrayList<String>()
        set.files.main.onChange { events += "main ${it.maxPlayers}" }
        set.onReload { events += "reload" }
        set.onChanged { events += "changed ${it.path.fileName}" }
        main.writeText(main.readText().replace("max-players: 100", "max-players: 7"))
        menus.writeText(menus.readText().replace("rows: 3", "rows: 4"))

        set.reload().getOrThrow()

        assertEquals(7, set.files.main.value.maxPlayers)
        assertEquals(4, set.files.menus.value.rows)
        assertEquals(listOf("main 7", "reload"), events)
        assertNull(set.lastFailure)
    }

    @Test
    fun `a reload that fixes the broken file clears the last failure`() {
        val set = load()
        menus.writeText("rows: many\n")
        set.reload()
        menus.writeText("rows: 5\n")

        set.reload().getOrThrow()

        assertNull(set.lastFailure)
        assertEquals(5, set.files.menus.value.rows)
    }

    @Test
    fun `one file saved on its own runs the change listeners with that file, then the reload listeners`() {
        val set = load()
        val events = CopyOnWriteArrayList<String>()
        set.onChanged { events += "changed ${it.path.fileName}" }
        set.onReload { events += "reload" }

        set.files.menus.save(set.files.menus.value.copy(rows = 2)).getOrThrow()

        assertEquals(listOf("changed menus.yml", "reload"), events)
    }

    @Test
    fun `a reload rejected by a listener still runs every listener and rethrows the first error`() {
        val set = load()
        val ran = CopyOnWriteArrayList<String>()
        set.onReload { error("listener bug") }
        set.onReload { ran += "second" }

        val error = assertThrows<IllegalStateException> { set.reload() }

        assertEquals("listener bug", error.message)
        assertEquals(listOf("second"), ran)
    }

    @Test
    fun `a file named twice is a wiring bug`() {
        assertThrows<IllegalArgumentException> {
            ConfigSet.load { listOf(file<Settings>(main), file<Settings>(main)) }
        }
    }

    @Test
    fun `a watched edit to one file reloads it alone, and a refused one becomes the last failure`() {
        val set = load()
        val changed = CopyOnWriteArrayList<String>()
        val failures = CopyOnWriteArrayList<String>()
        set.onChanged { changed += it.path.fileName.toString() }
        set.watch(scope, DEBOUNCE) { file, _ -> failures += file.path.fileName.toString() }.getOrThrow().use {
            menus.writeText(menus.readText().replace("rows: 3", "rows: many"))
            awaitUntil { failures.isNotEmpty() }
            assertEquals(listOf("menus.yml"), failures)
            assertInstanceOf(InvalidConfig::class.java, set.lastFailure)

            menus.writeText(menus.readText().replace("rows: many", "rows: 6"))
            awaitUntil { changed.isNotEmpty() }
        }

        assertEquals(listOf("menus.yml"), changed)
        assertEquals(6, set.files.menus.value.rows)
        assertNull(set.lastFailure)
    }

    @Test
    fun `a set closed stops watching and keeps its values`() {
        val set = load()

        set.close()

        assertThrows<IllegalStateException> { set.watch(scope) { _, _ -> } }
        assertEquals(100, set.files.main.value.maxPlayers)
        assertNull(set.lastFailure)
    }

    private fun awaitUntil(condition: () -> Boolean) {
        val deadline = System.currentTimeMillis() + TIMEOUT_MILLIS
        while (!condition() && System.currentTimeMillis() < deadline) {
            Thread.sleep(POLL_MILLIS)
            executor.tick()
        }
    }

    private companion object {
        val DEBOUNCE = 50.milliseconds
        const val POLL_MILLIS = 20L
        const val TIMEOUT_MILLIS = 5_000L
    }
}
