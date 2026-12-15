package studio.sculk.command

import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import studio.sculk.annotation.SculkExperimental
import studio.sculk.permission.PermissionCheck
import studio.sculk.permission.PermissionContext
import studio.sculk.permission.PermissionDefault
import studio.sculk.permission.PermissionGroup
import studio.sculk.testkit.FakeCommandSource

object HomePermissions : PermissionGroup("homes") {
    val use = permission("use", "Teleport home", PermissionDefault.EVERYONE)
    val admin = permission("admin", "Manage other players' homes")
    val build = permission("build", "Set homes in the build world", PermissionDefault.EVERYONE)
}

class CommandPermissionTest {
    private val dispatcher = CommandDispatcher()
    private val steve = FakeCommandSource("Steve")
    private val console = FakeCommandSource.console()

    @Test
    fun `a descriptor's default decides for senders the platform sets nothing for`() = runTest {
        dispatcher.register(
            command("home") {
                permission(HomePermissions.use)
                executes { reply("<success>Welcome home.") }
                literal("clear") {
                    permission(HomePermissions.admin)
                    executes { reply("<success>Cleared.") }
                }
            },
        )
        assertEquals(CommandResult.Success, dispatcher.execute(steve, "home"))
        assertTrue(dispatcher.execute(steve, "home clear") is CommandResult.UnknownCommand)
        assertEquals(CommandResult.Success, dispatcher.execute(console, "home clear"))
        steve.grant("homes.admin")
        assertEquals(CommandResult.Success, dispatcher.execute(steve, "home clear"))
    }

    @Test
    fun `a contextual requirement follows the sender as it moves`() = runTest {
        val spec = command("sethome") {
            permission(HomePermissions.build.where(PermissionContext.WORLD, "minecraft:build"))
            executes { reply("<success>Home set.") }
        }
        dispatcher.register(spec)
        steve.permissionContext = PermissionContext.of(PermissionContext.WORLD to "minecraft:overworld")
        assertTrue(dispatcher.execute(steve, "sethome") is CommandResult.UnknownCommand)
        steve.permissionContext = PermissionContext.of(PermissionContext.WORLD to "minecraft:build")
        assertEquals(CommandResult.Success, dispatcher.execute(steve, "sethome"))
        assertEquals(setOf(PermissionContext.WORLD), spec.root.requirement.check?.contextKeys)
    }

    @Test
    fun `a permission string still declares a raw node`() {
        val spec = command("ban") {
            permission = "mod.ban"
            executes {}
        }
        assertEquals("mod.ban", spec.root.requirement.permission)
        assertEquals(PermissionCheck.node("mod.ban"), spec.root.requirement.check)
        assertEquals(emptyList<String>(), spec.usage(steve))
        assertEquals(listOf("/ban"), spec.usage(console))
    }

    @Test
    fun `the last permission declared for a branch is the one that applies`() {
        val spec = command("warp") {
            permission = "warp.old"
            permission(HomePermissions.use)
            executes {}
        }
        assertEquals(HomePermissions.use, spec.root.requirement.check)
        assertEquals("homes.use", spec.root.requirement.permission)
    }

    private fun eco() = command("eco") {
        permission = "eco.use"
        val target = word("player")
        executes { reply("<success>Looked up <who>.", "who" to this[target]) }
        after(target) {
            permission = "eco.admin"
            literal("give") {
                val amount = integer("amount", min = 1)
                executes { reply("<success>Gave <amount>.", "amount" to this[amount]) }
            }
        }
        after(target) {
            literal("balance") { executes { reply("<success>Balance.") } }
        }
    }

    @Test
    fun `a permission set in one after block is not undone by a later after block on the same argument`() = runTest {
        val spec = eco()
        dispatcher.register(spec)
        val user = FakeCommandSource("User", permissions = setOf("eco.use"))
        assertTrue(dispatcher.execute(user, "eco Steve give 1") is CommandResult.UnknownCommand)
        assertEquals(listOf("balance"), dispatcher.suggest(user, "eco Steve "))
        assertEquals(listOf("/eco <player>", "/eco <player> balance"), spec.usage(user))
        assertEquals(CommandResult.Success, dispatcher.execute(user, "eco Steve balance"))
        user.grant("eco.admin")
        assertEquals(CommandResult.Success, dispatcher.execute(user, "eco Steve give 1"))
        assertEquals(listOf("balance", "give"), dispatcher.suggest(user, "eco Steve "))
    }

    @OptIn(SculkExperimental::class)
    @Test
    fun `an after block's permission guards only what the block declares, not the argument's own executor`() = runTest {
        val spec = eco()
        dispatcher.register(spec)
        val user = FakeCommandSource("User", permissions = setOf("eco.use"))
        assertEquals(CommandResult.Success, dispatcher.execute(user, "eco Steve"))
        val argument = spec.root.children.single()
        assertEquals(Requirement.NONE, argument.requirement)
        val give = argument.children.first { it.name == "give" }
        assertEquals(listOf("eco.admin"), give.requirement.checks.map { it.node })
    }

    @Test
    fun `an after block with a permission cannot run an executor at the shared argument`() {
        assertThrows<IllegalStateException> {
            command("eco") {
                val target = word("player")
                after(target) {
                    permission = "eco.admin"
                    executes {}
                }
            }
        }
    }

    @OptIn(SculkExperimental::class)
    @Test
    fun `leaving out an optional argument never skips the permission of the block that declares it`() = runTest {
        var healed = 0
        val spec = command("heal") {
            val target = word("player")
            after(target) {
                permission = "heal.others"
                val amount = integer("amount").optional()
                val reason = word("reason").optional()
                executes { healed += (this[amount] ?: 20) + (this[reason]?.length ?: 0) }
            }
        }
        for (form in listOf(spec, spec.gated(CommandGate().apply { open() }))) {
            val dispatcher = CommandDispatcher().apply { register(form) }
            val user = FakeCommandSource("User")
            healed = 0
            assertTrue(dispatcher.execute(user, "heal Steve") is CommandResult.UnknownCommand)
            assertEquals(0, healed)
            user.grant("heal.others")
            assertEquals(CommandResult.Success, dispatcher.execute(user, "heal Steve"))
            assertEquals(20, healed)
        }
    }

    @Test
    fun `an argument reached by leaving out the one before it still asks for that one's permission`() = runTest {
        var healed = 0
        val dispatcher = CommandDispatcher().apply {
            register(
                command("heal") {
                    val target = word("player")
                    after(target) {
                        permission = "heal.others"
                        integer("amount").optional()
                        word("reason").optional()
                        flag("silent")
                        executes { healed++ }
                    }
                },
            )
        }
        val user = FakeCommandSource("User")
        listOf("heal Steve 5", "heal Steve sorry", "heal Steve --silent").forEach { input ->
            assertTrue(dispatcher.execute(user, input) !is CommandResult.Success, input)
        }
        assertEquals(0, healed)
        assertEquals(emptyList<String>(), dispatcher.suggest(user, "heal Steve --"))
        user.grant("heal.others")
        listOf("heal Steve 5", "heal Steve sorry", "heal Steve --silent").forEach { input ->
            assertEquals(CommandResult.Success, dispatcher.execute(user, input), input)
        }
        assertEquals(3, healed)
    }

    private object StaffPermissions : PermissionGroup("staff") {
        val kick = permission("kick", "Kick a player")
        val mute = permission("mute", "Mute a player")
    }

    @OptIn(SculkExperimental::class)
    @Test
    fun `a root guarded by any child shows for a holder of one subcommand and not for anyone else`() = runTest {
        dispatcher.register(
            command("staff") {
                permission(StaffPermissions.anyChild())
                literal("kick") {
                    permission(StaffPermissions.kick)
                    executes { reply("<success>Kicked.") }
                }
                literal("mute") {
                    permission(StaffPermissions.mute)
                    executes { reply("<success>Muted.") }
                }
            },
        )
        assertTrue(dispatcher.execute(steve, "staff kick") is CommandResult.UnknownCommand)
        steve.grant("staff.mute")
        assertEquals(CommandResult.Success, dispatcher.execute(steve, "staff mute"))
        assertTrue(dispatcher.execute(steve, "staff kick") is CommandResult.UnknownCommand)
        assertEquals(listOf("/staff mute"), dispatcher.commands.single().usage(steve))
    }
}
