package studio.sculk.command.paper

import io.papermc.paper.command.brigadier.CommandSourceStack
import io.papermc.paper.command.brigadier.Commands
import net.kyori.adventure.text.Component
import net.kyori.adventure.text.ComponentLike
import studio.sculk.annotation.SculkExperimental
import studio.sculk.command.CommandContext
import studio.sculk.command.Requirement
import studio.sculk.permission.AnyOfPermission
import studio.sculk.permission.ContextualPermission
import studio.sculk.permission.Permission
import studio.sculk.permission.PermissionCheck
import studio.sculk.permission.PermissionDefault
import java.lang.invoke.MethodHandle
import java.lang.invoke.MethodHandles
import java.lang.invoke.MethodType
import java.util.function.Predicate

/**
 * Reports [template], rendered with the plugin's theme, as the command's outcome the way vanilla
 * commands do: to the sender unless the `sendCommandFeedback` game rule is off for them, and, with
 * [informAdmins], to every operator as a grey `[Name: message]` line and to the log when the
 * `logAdminCommands` rule allows, so staff see what `/gamemode` or `/give` did. Values are never
 * parsed as markup. Call on the thread that runs the command.
 *
 * Paper 26.3 and later do this through `CommandSourceStack.sendSuccess`; older servers only send the
 * message to the sender, as [CommandContext.reply] does, and inform nobody.
 */
@SculkExperimental
public fun CommandContext.success(template: String, vararg values: Pair<String, Any?>, informAdmins: Boolean = false) {
    success(text.render(template, *values), informAdmins)
}

/** [success] with [message] unchanged; the theme is not applied. */
@SculkExperimental
public fun CommandContext.success(message: Component, informAdmins: Boolean = false) {
    val send = Feedback.sendSuccess
    if (send == null) source.audience.sendMessage(message) else send.invoke(stack, message as ComponentLike, informAdmins)
}

@OptIn(SculkExperimental::class)
internal object Feedback {
    private val lookup = MethodHandles.publicLookup()

    // CommandSourceStack.sendSuccess(ComponentLike, boolean) exists from Paper 26.3.
    val sendSuccess: MethodHandle? by lazy {
        runCatching {
            lookup.findVirtual(
                CommandSourceStack::class.java,
                "sendSuccess",
                MethodType.methodType(Void.TYPE, ComponentLike::class.java, java.lang.Boolean.TYPE),
            )
        }.getOrNull()
    }

    // Commands.restricted(Predicate) exists from Paper 1.21.11, as does the client's confirmation for restricted commands.
    private val restricted: MethodHandle? by lazy {
        runCatching {
            lookup.findStatic(Commands::class.java, "restricted", MethodType.methodType(Predicate::class.java, Predicate::class.java))
        }.getOrNull()
    }

    /**
     * A predicate testing [requirement], marked restricted where the server can say so when its checks name a permission that
     * not everyone holds by default: a client then asks its player before running the command from a
     * clicked chat message, as for vanilla operator commands. A plain node is taken as operator-only,
     * Bukkit's rule for a node no plugin registered.
     */
    fun requires(requirement: Requirement): Predicate<CommandSourceStack> {
        val test = Predicate<CommandSourceStack> { stack -> requirement.test(PaperCommandSource(stack)) }
        val mark = restricted ?: return test
        if (requirement.checks.none(::privileged)) return test
        // Paper's restricted() returns the predicate it is given, typed through reflection.
        @Suppress("UNCHECKED_CAST")
        return mark.invoke(test) as Predicate<CommandSourceStack>
    }

    // Any one member open to everyone opens the whole check, so it is privileged only when every member is.
    private fun privileged(check: PermissionCheck): Boolean {
        if (check is AnyOfPermission) return check.checks.all(::privileged)
        val permission = (check as? Permission) ?: (check as? ContextualPermission)?.permission
        return permission == null ||
            (permission.default != PermissionDefault.EVERYONE && permission.default != PermissionDefault.NON_OPERATORS)
    }
}
