package studio.sculk.command

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import studio.sculk.annotation.SculkExperimental
import studio.sculk.docs.DocsHistory
import studio.sculk.docs.DocsManifest

@OptIn(SculkExperimental::class)
class CommandDocsTest {
    private val spec = command("homes", "h") {
        description = "Your homes."
        permission(HomePermissions.use)
        executes { reply("<muted>Your homes.") }
        literal("clear") {
            description = "Remove every home of a player."
            permission(HomePermissions.admin)
            player { reply("<success>Cleared.") }
        }
    }

    @Test
    fun `every form is documented with the innermost permission on its path and whether the console may run it`() {
        val forms = DocsManifest.build {
            commands(listOf(spec), history = mapOf("/homes clear" to DocsHistory(since = "2.1.0")))
        }.commands
        assertEquals(listOf("/homes", "/homes clear"), forms.map { it.usage })
        assertEquals(listOf("homes.use", "homes.admin"), forms.map { it.permission })
        assertEquals(listOf(true, false), forms.map { it.console })
        assertEquals(listOf("h"), forms.first().aliases)
        assertEquals("Remove every home of a player.", forms.last().description)
        assertEquals(listOf(DocsHistory.NONE, DocsHistory(since = "2.1.0")), forms.map { it.history })
    }
}
