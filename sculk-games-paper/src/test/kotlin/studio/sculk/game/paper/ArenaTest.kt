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
import java.nio.file.FileAlreadyExistsException
import java.nio.file.Path
import kotlin.io.path.createDirectories
import kotlin.io.path.exists
import kotlin.io.path.readText
import kotlin.io.path.writeText

class ArenaTest {
    private val world = WorldKey("test:arena")

    private fun point(x: Double) = ArenaPoint(x, 64.0, 0.0)

    @Test
    fun `players spawn at the arena's spawns in turn by the order they joined`() {
        val arena = Arena("a", ArenaSpec("a", listOf(point(1.0), point(2.0))), world) { _, _ -> }
        GameTester(gameSpec<String>("ffa", "lobby") { players(1, 8) }).use { test ->
            val spawns = listOf("A", "B", "C").map { name -> arena.spawnFor(test.game, test.join(name)).x }
            assertEquals(listOf(1.0, 2.0, 1.0), spawns)
        }
    }

    @Test
    fun `team players spawn at their team's spawns, falling back to the arena's for a team without any`() {
        val spec = ArenaSpec("a", listOf(point(0.0)), teamSpawns = mapOf("red" to listOf(point(10.0), point(11.0))))
        val arena = Arena("a", spec, world) { _, _ -> }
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

        assertThrows(FileAlreadyExistsException::class.java) { ArenaFiles.copyTemplate(template, taken) }
        assertEquals("someone else's", taken.resolve("level.dat").readText())
    }

    @Test
    fun `a sweep deletes marked copies that are not loaded and nothing else`(@TempDir dir: Path) {
        val template = dir.resolve("template").createDirectories()
        template.resolve("level.dat").writeText("level")
        val worlds = dir.resolve("worlds")
        val leftover = worlds.resolve("skyfall-copy-1").also { ArenaFiles.copyTemplate(template, it) }
        val loaded = worlds.resolve("skyfall-copy-2").also { ArenaFiles.copyTemplate(template, it) }
        val unmarked = worlds.resolve("skyfall-copy-3").createDirectories()

        ArenaFiles.sweep(worlds, setOf(loaded.toAbsolutePath().normalize()))

        assertFalse(leftover.exists())
        assertTrue(loaded.exists())
        assertTrue(unmarked.exists())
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
}
