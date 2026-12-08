package studio.sculk.command

import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Assertions.assertEquals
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
}
