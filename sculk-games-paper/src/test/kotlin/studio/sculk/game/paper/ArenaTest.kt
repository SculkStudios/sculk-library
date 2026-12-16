package studio.sculk.game.paper

import net.kyori.adventure.text.format.NamedTextColor
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import studio.sculk.execution.WorldKey
import studio.sculk.game.TeamAssignment
import studio.sculk.game.gameSpec
import studio.sculk.game.testing.GameTester
import java.io.IOException
import java.nio.file.FileAlreadyExistsException
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.attribute.FileTime
import java.time.Instant
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread
import kotlin.io.path.createDirectories
import kotlin.io.path.createFile
import kotlin.io.path.exists
import kotlin.io.path.getLastModifiedTime
import kotlin.io.path.name
import kotlin.io.path.readText
import kotlin.io.path.setLastModifiedTime
import kotlin.io.path.writeText

class ArenaTest {
    private val world = WorldKey("test:arena")

    private fun point(x: Double) = ArenaPoint(x, 64.0, 0.0)

    @Test
    fun `players spawn at the arena's spawns in turn by the order they joined`() {
        val arena = Arena("a", ArenaSpec("a", listOf(point(1.0), point(2.0))), world) { _, _, _ -> }
        GameTester(gameSpec<String>("ffa", "lobby") { players(1, 8) }).use { test ->
            val spawns = listOf("A", "B", "C").map { name -> arena.spawnFor(test.game, test.join(name)).x }
            assertEquals(listOf(1.0, 2.0, 1.0), spawns)
        }
    }

    @Test
    fun `team players spawn at their team's spawns, falling back to the arena's for a team without any`() {
        val spec = ArenaSpec("a", listOf(point(0.0)), teamSpawns = mapOf("red" to listOf(point(10.0), point(11.0))))
        val arena = Arena("a", spec, world) { _, _, _ -> }
        val game = gameSpec<String>("teams", "lobby") {
            players(1, 8)
            teams {
                team("red", "Red", NamedTextColor.RED)
                team("blue", "Blue", NamedTextColor.BLUE)
                assignment = TeamAssignment.ON_JOIN
            }
        }
        GameTester(game).use { test ->
            val players = listOf("A", "B", "C").map(test::join)
            assertEquals(listOf("red", "blue", "red"), players.map { it.team?.id })
            assertEquals(listOf(10.0, 0.0, 11.0), players.map { arena.spawnFor(test.game, it).x })
        }
    }

    @Test
    fun `an arena id is a lower case name and an arena has a spawn`() {
        assertThrows(IllegalArgumentException::class.java) { ArenaSpec("Sky Fall", listOf(point(0.0))) }
        assertThrows(IllegalArgumentException::class.java) { ArenaSpec("skyfall", emptyList()) }
        assertThrows(IllegalArgumentException::class.java) { ArenaSpec("skyfall", listOf(point(0.0)), mapOf("red" to emptyList())) }
    }

    @Test
    fun `a template copy leaves out the world's id and lock and is marked as a copy`(@TempDir dir: Path) {
        val template = dir.resolve("template").createDirectories()
        template.resolve("level.dat").writeText("level")
        template.resolve("uid.dat").writeText("uid")
        template.resolve("session.lock").writeText("lock")
        template.resolve("region").createDirectories().resolve("r.0.0.mca").writeText("chunks")
        val copy = dir.resolve("worlds").resolve("skyfall-copy-1")

        ArenaFiles.copyTemplate(template, copy)

        assertEquals("level", copy.resolve("level.dat").readText())
        assertEquals("chunks", copy.resolve("region").resolve("r.0.0.mca").readText())
        assertFalse(copy.resolve("uid.dat").exists())
        assertFalse(copy.resolve("session.lock").exists())
        assertTrue(copy.resolve(ArenaFiles.MARKER).exists())
    }

    @Test
    fun `a copy never lands on a folder that exists`(@TempDir dir: Path) {
        val template = dir.resolve("template").createDirectories()
        val taken = dir.resolve("taken").createDirectories()
        taken.resolve("level.dat").writeText("someone else's")

        assertFalse(ArenaFiles.copyTemplate(template, taken))
        assertEquals("someone else's", taken.resolve("level.dat").readText())
    }

    @Test
    fun `a template that was a copy itself is copied once, and the copy is marked as new`(@TempDir dir: Path) {
        val template = dir.copy("saved")
        val copy = dir.resolve("worlds").resolve("skyfall-copy-1")

        assertTrue(ArenaFiles.copyTemplate(template, copy))

        assertEquals("saved", copy.resolve("level.dat").readText())
        assertTrue(copy.resolve(ArenaFiles.MARKER).getLastModifiedTime().toInstant() > started)
        assertTrue(template.resolve(ArenaFiles.MARKER).exists())
    }

    @Test
    fun `a copy that fails partway leaves no folder behind and says why`(@TempDir dir: Path) {
        val template = dir.copy("saved")
        val copy = dir.resolve("worlds").resolve("skyfall-copy-1")

        assertThrows(FileAlreadyExistsException::class.java) {
            ArenaFiles.copyTemplate(template, copy) { source, target ->
                Files.copy(source, target)
                throw FileAlreadyExistsException(target.toString())
            }
        }
        assertFalse(copy.exists())
        assertTrue(template.resolve("level.dat").exists())
    }

    private val started = Instant.parse("2026-01-01T12:00:00Z")
    private val kept = mutableListOf<Pair<String, String?>>()

    private fun Path.copy(name: String, marked: Instant = started.minusSeconds(60)): Path = resolve(name).createDirectories().also { copy ->
        copy.resolve("level.dat").writeText(name)
        copy.resolve(ArenaFiles.MARKER).createFile().setLastModifiedTime(FileTime.from(marked))
    }

    private fun sweep(worlds: Path, vararg loaded: Path?, delete: (Path) -> Unit = ArenaFiles::delete) =
        ArenaFiles.sweep(worlds, loaded.toList(), started, delete = delete) { folder, failure -> kept += folder.name to failure.message }

    @Test
    fun `a sweep keeps a template that lies among the copies or inside one`(@TempDir worlds: Path) {
        val template = worlds.copy("saved")
        val inner = worlds.copy("pack").resolve("arenas").createDirectories().copy("pit")
        val leftover = worlds.copy("skyfall-copy-1")

        ArenaFiles.sweep(worlds, emptyList(), started, listOf(template, inner)) { folder, why -> kept += folder.name to why.message }

        assertTrue(template.resolve("level.dat").exists())
        assertTrue(inner.resolve("level.dat").exists())
        assertFalse(leftover.exists())
        assertTrue(kept.isEmpty())
    }

    @Test
    fun `a sweep that decided to delete a leftover never deletes a copy made under its name since`(
        @TempDir worlds: Path,
        @TempDir other: Path,
    ) {
        val name = worlds.copy("skyfall-copy-1")
        val template = other.resolve("template").createDirectories()
        template.resolve("level.dat").writeText("fresh")
        val decided = CountDownLatch(1)
        val proceed = CountDownLatch(1)
        val first = thread(isDaemon = true) {
            sweep(worlds) { copy ->
                decided.countDown()
                proceed.await(WAIT_SECONDS, TimeUnit.SECONDS)
                ArenaFiles.delete(copy)
            }
        }
        assertTrue(decided.await(WAIT_SECONDS, TimeUnit.SECONDS))
        val second = thread(isDaemon = true) {
            sweep(worlds)
            ArenaFiles.copyTemplate(template, name)
        }
        // Either it waits for the first sweep, or it has finished and the first one goes on over what it made.
        while (second.state != Thread.State.BLOCKED && second.isAlive) Thread.onSpinWait()
        proceed.countDown()
        listOf(first, second).forEach { it.join(TimeUnit.SECONDS.toMillis(WAIT_SECONDS)) }
        assertEquals("fresh", name.resolve("level.dat").readText())
        assertTrue(kept.isEmpty())
    }

    @Test
    fun `a sweep deletes marked copies that are not loaded and nothing else`(@TempDir worlds: Path) {
        val leftover = worlds.copy("skyfall-copy-1")
        val loaded = worlds.copy("skyfall-copy-2")
        val unmarked = worlds.resolve("skyfall-copy-3").createDirectories()

        sweep(worlds, loaded)

        assertFalse(leftover.exists())
        assertTrue(loaded.resolve("level.dat").exists())
        assertTrue(unmarked.exists())
        assertTrue(kept.isEmpty())
    }

    @Test
    fun `a sweep keeps a copy whose loaded world keeps its files in a folder inside it`(@TempDir worlds: Path) {
        val nether = worlds.copy("hell-copy-1")
        val end = worlds.copy("void-copy-1")
        val leftover = worlds.copy("hell-copy-10")

        sweep(worlds, nether.resolve("DIM-1"), end.resolve("DIM1"))

        assertTrue(nether.resolve("level.dat").exists())
        assertTrue(end.resolve("level.dat").exists())
        assertFalse(leftover.exists())
    }

    @Test
    fun `a sweep keeps a copy made since the server started, which may be about to load`(@TempDir worlds: Path) {
        val preparing = worlds.copy("skyfall-copy-1", marked = started.plusSeconds(5))

        sweep(worlds)

        assertTrue(preparing.resolve("level.dat").exists())
    }

    @Test
    fun `a sweep deletes nothing while a loaded world's folder is unknown`(@TempDir worlds: Path) {
        val copy = worlds.copy("skyfall-copy-1")

        sweep(worlds, null)

        assertTrue(copy.resolve("level.dat").exists())
        assertEquals(1, kept.size)
    }

    @Test
    fun `a sweep keeps a copy it cannot delete and goes on with the others`(@TempDir worlds: Path) {
        val stuck = worlds.copy("skyfall-copy-1")
        val leftover = worlds.copy("skyfall-copy-2")

        sweep(worlds) { copy -> if (copy == stuck) throw IOException("in use") else ArenaFiles.delete(copy) }

        assertTrue(stuck.resolve("level.dat").exists())
        assertFalse(leftover.exists())
        assertEquals(listOf<Pair<String, String?>>("skyfall-copy-1" to "in use"), kept)
    }

    @Test
    fun `a sweep recognises a loaded world however its path is written`(@TempDir worlds: Path) {
        val loaded = worlds.copy("skyfall-copy-1")

        sweep(worlds, worlds.resolve("other").resolve("..").resolve("skyfall-copy-1"))

        assertTrue(loaded.resolve("level.dat").exists())
    }

    @Test
    fun `deleting a copy removes the folder and everything in it, and a missing one is fine`(@TempDir dir: Path) {
        val folder = dir.resolve("copy").createDirectories()
        folder.resolve("region").createDirectories().resolve("r.0.0.mca").writeText("chunks")

        ArenaFiles.delete(folder)
        ArenaFiles.delete(folder)

        assertFalse(folder.exists())
    }

    @Test
    fun `a return point survives being written to a player's data and refuses anything else`() {
        val point = ReturnPoint(WorldKey("minecraft:overworld"), 1.5, 64.0, -3.25, 90f, -10f)

        assertEquals(point, ReturnPoint.decode(point.encode()))
        assertNull(ReturnPoint.decode("minecraft:overworld|1|2"))
        assertNull(ReturnPoint.decode("minecraft:overworld|x|2|3|4|5"))
    }

    private companion object {
        const val WAIT_SECONDS = 10L
    }
}
