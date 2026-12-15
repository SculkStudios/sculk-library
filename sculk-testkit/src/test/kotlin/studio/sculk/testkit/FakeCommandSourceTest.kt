package studio.sculk.testkit

import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import studio.sculk.annotation.SculkExperimental
import studio.sculk.command.CommandResult
import studio.sculk.command.command
import studio.sculk.permission.Permission
import studio.sculk.permission.PermissionCheck
import studio.sculk.permission.PermissionDefault
import studio.sculk.permission.PermissionGroup
import studio.sculk.permission.PermissionResolver
import studio.sculk.permission.hasPermission

private object VotePermissions : PermissionGroup("votes") {
    val points = permission("points", "See your points", PermissionDefault.EVERYONE)
    val pointsOthers = permission("points.others", "See another player's points", PermissionDefault.EVERYONE)
    val reload = permission("admin.reload", "Reload the configuration")
    val reset = permission("admin.reset", "Reset a player's points")
    val admin = permission("admin", "Every admin command", children = listOf(reload, reset))
}

@OptIn(SculkExperimental::class)
class FakeCommandSourceTest {
    private val resolver = PermissionResolver(VotePermissions.permissions)

    private fun player(vararg permissions: String) =
        FakeCommandSource("Steve", permissions = permissions.toSet()).apply { registered = VotePermissions.permissions }

    // What PermissionResolver decides for a non-operator that sets exactly [values].
    private fun resolved(permission: Permission, values: Map<String, Boolean>): Boolean =
        resolver.holds(permission, operator = false) { values[it] }

    @Test
    fun `a denial refuses a node whose default grants everyone`() {
        val steve = FakeCommandSource()
        assertTrue(steve.hasPermission(VotePermissions.pointsOthers))
        steve.deny(VotePermissions.pointsOthers.node)
        assertFalse(steve.hasPermission(VotePermissions.pointsOthers))
        assertFalse(steve.hasPermission(VotePermissions.pointsOthers.node))
        assertTrue(steve.hasPermission(VotePermissions.points), "a denial reaches only the node it names")
    }

    @Test
    fun `a denial wins over every node granted by a star`() {
        val console = FakeCommandSource.console()
        console.deny("votes.admin.reset")
        assertFalse(console.hasPermission(VotePermissions.reset))
        assertFalse(console.hasPermission("votes.admin.reset"))
        assertTrue(console.hasPermission(VotePermissions.reload))
    }

    @Test
    fun `a grant replaces a denial and revoking clears either`() {
        val steve = FakeCommandSource()
        steve.deny("votes.points")
        steve.grant("votes.points")
        assertTrue(steve.hasPermission(VotePermissions.points))
        steve.deny("votes.points")
        steve.revoke("votes.points")
        assertTrue(steve.hasPermission(VotePermissions.points), "with nothing set the everyone default decides again")
    }

    @Test
    fun `a granted parent reaches a registered child as PermissionResolver decides`() {
        val admin = player("votes.admin")
        assertTrue(resolved(VotePermissions.reload, mapOf("votes.admin" to true)))
        assertTrue(admin.hasPermission(VotePermissions.reload))
        assertTrue(admin.hasPermission("votes.admin.reload"), "a raw node is checked as its registered descriptor")
    }

    @Test
    fun `an explicit denial of a child beats the grant its parent passes down`() {
        val admin = player("votes.admin").apply { deny("votes.admin.reset") }
        val values = mapOf("votes.admin" to true, "votes.admin.reset" to false)
        assertFalse(resolved(VotePermissions.reset, values))
        assertFalse(admin.hasPermission(VotePermissions.reset))
        assertEquals(resolved(VotePermissions.reload, values), admin.hasPermission(VotePermissions.reload))
        assertTrue(admin.hasPermission(VotePermissions.reload))
    }

    @Test
    fun `a denied parent gives its registered children the opposite of their declared value`() {
        val everyone = Permission("votes.*", default = PermissionDefault.NOBODY, children = mapOf("votes.points" to true))
        val steve = FakeCommandSource().apply {
            registered = VotePermissions.permissions + everyone
            deny("votes.*")
        }
        val decided = PermissionResolver(VotePermissions.permissions + everyone)
            .holds(VotePermissions.points, operator = false) { node -> if (node == "votes.*") false else null }
        assertFalse(decided)
        assertFalse(steve.hasPermission(VotePermissions.points))
    }

    @Test
    fun `without registered descriptors a parent grant reaches no child`() {
        val admin = FakeCommandSource(permissions = setOf("votes.admin"))
        assertFalse(admin.hasPermission(VotePermissions.reload))
        assertFalse(admin.hasPermission("votes.admin.reload"))
        assertTrue(admin.hasPermission("votes.admin"))
    }

    @Test
    fun `registering one node as two different descriptors is refused`() {
        val steve = FakeCommandSource()
        steve.registered = VotePermissions.permissions + VotePermissions.permissions
        assertEquals(VotePermissions.permissions, steve.registered)
        assertThrows<IllegalStateException> { steve.registered = listOf(VotePermissions.points, Permission("votes.points")) }
    }

    @Test
    fun `a command tester runs what a granted parent reaches and refuses what a denial takes away`() = runTest {
        val spec = command("votes") {
            permission(VotePermissions.points)
            executes { reply("You have 5 points.") }
            literal("reload") {
                permission(VotePermissions.reload)
                executes { reply("Reloaded.") }
            }
            literal("others") {
                permission(VotePermissions.pointsOthers)
                executes { reply("Alex has 3 points.") }
            }
        }
        val commands = CommandTester(spec)
        val admin = player("votes.admin")
        commands.run(admin, "votes reload").succeeds().replies("Reloaded.")
        admin.deny("votes.points.others")
        commands.run(admin, "votes others").endsAs(CommandResult.UnknownCommand::class)
        commands.run(admin, "votes").succeeds()
    }

    @Test
    fun `any admin child is held through a granted parent and lost when every child is denied`() {
        val anyAdmin = PermissionCheck.anyOf(VotePermissions.reload, VotePermissions.reset)
        val steve = player()
        assertFalse(steve.hasPermission(anyAdmin))
        steve.grant("votes.admin")
        assertTrue(steve.hasPermission(anyAdmin), "the parent passes both children down")
        steve.deny("votes.admin.reload")
        assertTrue(steve.hasPermission(anyAdmin))
        steve.deny("votes.admin.reset")
        assertFalse(steve.hasPermission(anyAdmin))
        assertTrue(FakeCommandSource.console().hasPermission(VotePermissions.anyChild()))
    }
}
