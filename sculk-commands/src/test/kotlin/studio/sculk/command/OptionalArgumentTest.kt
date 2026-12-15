package studio.sculk.command

import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import studio.sculk.testkit.FakeCommandSource

class OptionalArgumentTest {
    private val steve = FakeCommandSource("Steve")
    private val given = mutableListOf<String>()

    private val give = command("give") {
        val target = word("player").optional { source.name }.suggests("Alex", "Steve")
        val item = word("item").suggests("diamond", "dirt")
        val amount = integer("amount", min = 1)
        executes { given += "${this[target]} ${this[item]} ${this[amount]}" }
    }
    private val dispatcher = CommandDispatcher().apply { register(give) }

    @Test
    fun `an optional argument in the middle is read when given and defaults to the sender when left out`() = runTest {
        assertEquals(CommandResult.Success, dispatcher.execute(steve, "give diamond 3"))
        assertEquals(CommandResult.Success, dispatcher.execute(steve, "give Alex dirt 1"))
        assertEquals(CommandResult.Success, dispatcher.execute(FakeCommandSource("Alex"), "give diamond 2"))
        assertEquals(listOf("Steve diamond 3", "Alex dirt 1", "Alex diamond 2"), given)
    }

    @Test
    fun `the first word is completed as either the optional argument or the one after it, and help shows the full form`() = runTest {
        assertEquals(listOf("Alex", "diamond", "dirt", "Steve"), dispatcher.suggest(steve, "give "))
        assertEquals(listOf("diamond", "dirt"), dispatcher.suggest(steve, "give Alex d"))
        assertEquals(listOf("/give [player] <item> <amount>"), give.usage(steve))
    }

    @Test
    fun `a default worked out per run reads the context it runs in`() = runTest {
        val seen = mutableListOf<Int>()
        dispatcher.register(
            command("page") {
                val page = integer("page", min = 1).optional { if (source.hasPermission("pages.last")) 9 else 1 }
                executes { seen += this[page] }
            },
        )
        dispatcher.execute(steve, "page")
        steve.grant("pages.last")
        dispatcher.execute(steve, "page")
        dispatcher.execute(steve, "page 4")
        assertEquals(listOf(1, 9, 4), seen)
    }

    @Test
    fun `a default worked out per run is worked out once, for middleware and body alike, and never for a given value`() = runTest {
        var worked = 0
        val seen = mutableListOf<Any?>()
        dispatcher.register(
            command("page") {
                val page = integer("page", min = 1).optional { ++worked }
                use { context, proceed ->
                    seen += context[page]
                    proceed()
                }
                player {
                    seen += this[page]
                    seen += this[page]
                    seen += isPresent(page)
                }
            },
        )
        dispatcher.execute(steve, "page")
        dispatcher.execute(steve, "page 7")
        dispatcher.execute(steve, "page")
        assertEquals(listOf<Any?>(1, 1, 1, false, 7, 7, 7, true, 2, 2, 2, false), seen)
    }

    @Test
    fun `one word fills the first optional argument that reads it, and flags are never read as one`() = runTest {
        val seen = mutableListOf<String>()
        dispatcher.register(
            command("mail") {
                val page = integer("page").optional()
                val target = word("target").optional()
                val reason = word("reason").optional()
                val silent = flag("silent")
                executes { seen += "${this[page]} ${this[target]} ${this[reason]} ${this[silent]}" }
            },
        )
        listOf(
            "mail",
            "mail 5",
            "mail Alex",
            "mail Alex spam",
            "mail 5 Alex",
            "mail --silent",
            "mail Alex --silent",
            "mail 5 Alex spam --silent",
        )
            .forEach { assertEquals(CommandResult.Success, dispatcher.execute(steve, it), it) }
        assertEquals(
            listOf(
                "null null null false",
                "5 null null false",
                "null Alex null false",
                "null Alex spam false",
                "5 Alex null false",
                "null null null true",
                "null Alex null true",
                "5 Alex spam true",
            ),
            seen,
        )
    }

    @Test
    fun `a choice's own word names the choice, whichever optional argument comes first`() = runTest {
        val seen = mutableListOf<String>()
        dispatcher.register(
            command("fly") {
                val target = word("player").optional()
                val mode = choice("mode", mapOf("on" to true, "off" to false), ignoreCase = false).optional()
                executes { seen += "${this[target]} ${this[mode]}" }
            },
        )
        listOf("fly Alex", "fly on", "fly Alex off").forEach { assertEquals(CommandResult.Success, dispatcher.execute(steve, it), it) }
        assertEquals(listOf("Alex null", "null true", "Alex false"), seen)
    }

    @Test
    fun `a long chain of optional arguments keeps a platform's tree small`() {
        fun nodes(node: CommandNode): Int = 1 + node.routes.sumOf(::nodes)
        val spec = command("many") {
            repeat(12) { word("arg$it").optional() }
            flag("silent")
            executes {}
        }
        assertTrue(nodes(spec.root) < 2_000, "${nodes(spec.root)} nodes")
    }
}
