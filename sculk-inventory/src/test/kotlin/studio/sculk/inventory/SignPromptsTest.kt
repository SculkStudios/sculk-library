@file:OptIn(SculkExperimental::class)

package studio.sculk.inventory

import org.bukkit.Location
import org.bukkit.World
import org.bukkit.entity.Player
import org.bukkit.event.Listener
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import studio.sculk.SculkFailure
import studio.sculk.annotation.SculkExperimental
import studio.sculk.getOrThrow

/** Sign prompts driven through [Menus] by a [FakeServer] and an adapter that records what a client would see. */
class SignPromptsTest {
    private class FakeSigns(private val world: World) : SignAdapter {
        val opened = mutableListOf<List<String>>()
        val restored = mutableListOf<Location>()
        lateinit var edited: (Player, Int, Int, Int, List<String>) -> Boolean
        private var next = 0

        override fun open(player: Player, lines: List<String>): Location {
            opened += lines
            return Location(world, next++.toDouble(), 60.0, 0.0)
        }

        override fun restore(player: Player, at: Location) {
            restored += at
        }

        override fun listener(edited: (player: Player, x: Int, y: Int, z: Int, lines: List<String>) -> Boolean): Listener {
            this.edited = edited
            return object : Listener {}
        }
    }

    private val server = FakeServer.start()
    private val scope = server.scope("signs-test")
    private val signs = FakeSigns(server.world).also { SignAdapters.forced = it }
    private val menus = Menus(server.plugin, server.tasks, scope)
    private val steve = server.player("Steve")
    private val seen = mutableListOf<String>()

    @AfterEach
    fun stop() {
        SignAdapters.forced = null
        if (!scope.isClosed) scope.close()
        server.tick()
        server.close()
    }

    private fun prompt(name: String, maxLength: Int = 8) = signPrompt {
        lines = listOf("", "^^^")
        this.maxLength = maxLength
        onAnswer { _, lines -> seen += "$name answered $lines" }
        onCancel { seen += "$name cancelled" }
    }

    @Test
    fun `the lines a sign opens with are cleaned as what the player types is`() {
        open(
            signPrompt {
                lines = listOf("\u00a7aName\u0007", "😀")
                onAnswer { _, lines -> seen += "$lines" }
            },
        )
        assertEquals(listOf(listOf("aName", "😀")), signs.opened)
    }

    private fun open(prompt: SignPrompt) {
        menus.sign(steve.player, prompt).getOrThrow()
        server.tick()
    }

    @Test
    fun `an edit of the prompt's sign answers once with plain, bounded lines and shows the real block again`() {
        open(prompt("first"))
        assertEquals(listOf(listOf("", "^^^")), signs.opened)
        assertTrue(signs.edited(steve.player, 0, 60, 0, listOf("<red>§12\u0007", "a very long line", "😀".repeat(9))))
        server.tick()
        assertFalse(signs.edited(steve.player, 0, 60, 0, listOf("again")))
        server.tick()
        assertEquals(listOf("first answered [<red>12, a very l, ${"😀".repeat(8)}, ]"), seen)
        assertEquals(1, signs.restored.size)
    }

    @Test
    fun `an edit of another sign is left to the server and answers nothing`() {
        open(prompt("first"))
        assertFalse(signs.edited(steve.player, 5, 60, 0, listOf("x")))
        server.tick()
        assertEquals(emptyList<String>(), seen)
    }

    @Test
    fun `a player leaving mid-prompt cancels it, and their late edit answers nothing`() {
        open(prompt("first"))
        steve.quit()
        assertFalse(signs.edited(steve.player, 0, 60, 0, listOf("late")))
        server.tick()
        assertEquals(listOf("first cancelled"), seen)
    }

    @Test
    fun `a newer prompt cancels the one before it and only the newer sign answers`() {
        open(prompt("first"))
        open(prompt("second"))
        assertFalse(signs.edited(steve.player, 0, 60, 0, listOf("old")))
        assertTrue(signs.edited(steve.player, 1, 60, 0, listOf("new")))
        server.tick()
        assertEquals(listOf("first cancelled", "second answered [new, , , ]"), seen)
    }

    @Test
    fun `closing the menus cancels an open prompt and a later edit answers nothing`() {
        open(prompt("first"))
        scope.close()
        server.tick()
        assertFalse(signs.edited(steve.player, 0, 60, 0, listOf("late")))
        server.tick()
        assertEquals(listOf("first cancelled"), seen)
    }

    @Test
    fun `a failing answer handler is logged and does not escape the edit`() {
        menus.sign(steve.player, signPrompt { onAnswer { _, _ -> error("boom") } }).getOrThrow()
        server.tick()
        assertTrue(signs.edited(steve.player, 0, 60, 0, listOf("x")))
        server.tick()
        assertTrue(server.logged.any { it.startsWith("SEVERE: A sign prompt answer failed") }, server.logged.toString())
    }

    @Test
    fun `without a client-only sign editor a prompt is refused as unsupported`() {
        SignAdapters.forced = null
        val old = Menus(server.plugin, server.tasks, server.scope("old-server"))
        val result = old.sign(steve.player, prompt("first"))
        assertTrue(result is SculkFailure.UnsupportedCapability, result.toString())
    }

    @Test
    fun `a prompt refuses initial lines it could not show`() {
        assertThrows<IllegalArgumentException> {
            signPrompt {
                lines = List(5) { "" }
                onAnswer { _, _ -> }
            }
        }
        assertThrows<IllegalArgumentException> {
            signPrompt {
                lines = listOf("too long")
                maxLength = 3
                onAnswer { _, _ -> }
            }
        }
    }
}
