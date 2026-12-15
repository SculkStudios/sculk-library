package studio.sculk.command

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows

class CommandBuilderTest {
    @Test
    fun `the same word twice at one position is refused when declared`() {
        val failure = assertThrows<IllegalStateException> {
            command("warp") {
                literal("set") {}
                literal("SET".lowercase()) {}
            }
        }
        assertEquals("'set' is declared twice after warp.", failure.message)
    }

    @Test
    fun `a literal alias that clashes with another literal is refused`() {
        assertThrows<IllegalStateException> {
            command("eco") {
                literal("give", "add") {}
                literal("add") {}
            }
        }
    }

    @Test
    fun `nothing may follow a greedy argument`() {
        val failure = assertThrows<IllegalStateException> {
            command("say") {
                greedy("message")
                word("extra")
            }
        }
        assertEquals("Nothing can follow the greedy argument <message>.", failure.message)
    }

    @Test
    fun `an optional argument in the middle needs a fixed count of required arguments after it`() {
        val ambiguous = assertThrows<IllegalStateException> {
            command("give") {
                word("player").optional()
                word("item")
                integer("amount").optional()
                executes {}
            }
        }
        assertEquals(
            "<amount> follows the optional <player>, which may be left out, so every argument after <player> must be required " +
                "and read a fixed number of words: no optional, greedy or flag arguments.",
            ambiguous.message,
        )
        assertThrows<IllegalStateException> {
            command("msg") {
                word("player").optional()
                greedy("message")
                executes {}
            }
        }
        assertThrows<IllegalStateException> {
            command("give") {
                word("player").optional().also { executes {} }
                word("item")
                executes {}
            }
        }
    }

    @Test
    fun `two arguments with one name on a path are refused`() {
        assertThrows<IllegalStateException> {
            command("copy") {
                val from = word("name")
                after(from) { literal("to") { word("name") } }
            }
        }
    }

    @Test
    fun `a word declared after an argument branches from the block, not from the argument`() {
        val spec = command("warp") {
            word("name").also { executes {} }
            literal("set") { word("name").also { executes {} } }
        }
        assertEquals(listOf("name", "set"), spec.root.children.map { it.name })
    }

    @Test
    fun `after continues the command from an argument`() {
        val spec = command("eco") {
            val player = word("player")
            after(player) {
                literal("give") { long("amount").also { executes {} } }
            }
        }
        val player = spec.root.children.single()
        assertEquals("give", player.children.single().name)
    }

    @Test
    fun `after refuses an argument from another block`() {
        assertThrows<IllegalStateException> {
            command("x") {
                lateinit var inner: ArgumentRef<String>
                literal("y") { inner = word("a") }
                after(inner) {}
            }
        }
    }

    @Test
    fun `a node has one executor`() {
        assertThrows<IllegalStateException> {
            command("spawn") {
                executes {}
                executes {}
            }
        }
    }

    @Test
    fun `command words are lower case without spaces`() {
        assertThrows<IllegalArgumentException> { command("Spawn") {} }
        assertThrows<IllegalArgumentException> { command("set home") {} }
        assertThrows<IllegalArgumentException> { command("x") { word("Player") } }
    }

    @Test
    fun `aliases are checked before the command's block runs`() {
        var declared = false
        assertThrows<IllegalArgumentException> { command("economy", "Eco") { declared = true } }
        val repeated = assertThrows<IllegalArgumentException> { command("economy", "eco", "economy") { declared = true } }
        assertEquals("'economy' is given twice among 'economy' and its aliases.", repeated.message)
        assertThrows<IllegalArgumentException> { command("eco") { literal("give", "add", "add") {} } }
        assertEquals(false, declared)
    }

    @Test
    fun `a range with min above max is refused`() {
        assertThrows<IllegalArgumentException> { command("x") { integer("n", min = 5, max = 1) } }
    }

    @Test
    fun `a refused range names the input it follows`() {
        val failure = assertThrows<IllegalArgumentException> {
            command("eco") {
                literal("give") {
                    word("player")
                    integer("n", min = 5, max = 1)
                }
            }
        }
        assertEquals("Argument <n> after /eco give <player> has min 5 above max 1; swap them.", failure.message)
    }

    @Test
    fun `a word and an argument of one name at one place are refused, as a server would merge them`() {
        val clashes = listOf<CommandBuilder.() -> Unit>(
            {
                literal("list") { executes {} }
                word("list")
                executes {}
            },
            {
                literal("all", "list") { executes {} }
                word("list")
                executes {}
            },
            {
                word("player").optional()
                word("list").optional()
                executes {}
                literal("list") { executes {} }
            },
        )
        clashes.forEach { body ->
            val refused = assertThrows<IllegalStateException> { command("x", block = body) }
            assertTrue(refused.message.orEmpty().contains("<list>"), refused.message)
        }
        assertThrows<IllegalStateException> {
            command("x") {
                word("flags")
                flag("silent")
            }
        }
        command("x") {
            literal("list") { word("list").also { executes {} } }
        }
    }
}
