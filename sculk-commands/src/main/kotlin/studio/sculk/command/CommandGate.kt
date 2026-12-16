@file:OptIn(SculkExperimental::class)

package studio.sculk.command

import net.kyori.adventure.text.Component
import net.kyori.adventure.text.minimessage.MiniMessage
import studio.sculk.annotation.SculkExperimental
import studio.sculk.annotation.SculkInternal
import java.util.IdentityHashMap

/**
 * Holds back the commands made with [CommandSpec.gated] until [open] is called. Paper takes commands
 * only until `start()` first suspends, so a plugin whose startup waits on I/O declares its commands
 * gated before that and opens the gate once what they use exists. Until then each sender is answered
 * with the template [reply] gives for them, rendered with the registry's theme, as the outcome of a
 * command that failed. One gate may hold any number of commands, and a plugin may keep several, each
 * opened when what its commands need is ready.
 *
 * **An argument type of the plugin's own still parses while the gate is closed.** The platform parses
 * every argument before the gate can answer, and only Sculk's dynamic choices, `suggests` providers and
 * Paper's `offlinePlayer` lookups are held back. So an [ArgumentType.parse] or [ArgumentType.suggest]
 * of the plugin's own must not read what the gate waits for: read it in the command's body, or offer
 * the values through a dynamic choice, which accepts any word while the gate is closed.
 *
 * A gate opens once and stays open. Thread-safe: open it from any thread; a command already answered
 * is not run later. A start that is refused never opens it: the plugin is disabled on Paper, Folia and
 * Canvas, and its runtime closed on Velocity, which removes its commands.
 */
@SculkExperimental
public class CommandGate(private val template: (CommandSource) -> String = { STARTING }) {
    // Only explicit calls to the original String accessor need a serialised view of a component.
    private class ComponentReply(val render: (CommandSource) -> Component) : (CommandSource) -> String {
        override fun invoke(source: CommandSource): String = MiniMessage.miniMessage().serialize(render(source))
    }

    @Volatile
    private var opened = false

    /** True once [open] has been called. */
    public val isOpen: Boolean get() = opened

    /** Lets the gated commands run from now on. Calling it again does nothing. */
    public fun open() {
        opened = true
    }

    /** The template for [source], or the MiniMessage representation of a [component] reply. */
    public fun reply(source: CommandSource): String = template(source)

    internal fun refuse(context: CommandContext): Nothing {
        if (template is ComponentReply) throw CommandFailedException(template.render(context.source))
        context.fail(reply(context.source))
    }

    override fun toString(): String = if (opened) "CommandGate(open)" else "CommandGate(closed)"

    @SculkExperimental
    public companion object {
        /** Answers on the sender's owner with [reply] as supplied, without parsing its text as markup. */
        public fun component(reply: (CommandSource) -> Component): CommandGate = CommandGate(ComponentReply(reply))

        /** What a gated command answers until its gate opens, unless the gate names another template. */
        public const val STARTING: String = "<warning>The plugin is still starting. Try again in a moment."
    }
}

/**
 * Stands for an argument a platform left unresolved because its command's gate was closed: resolving it
 * may need what the gate waits for. The gated executor answers before any body could read it.
 */
@SculkInternal
public object UnresolvedArgument

/** True when this executor belongs to a gated command whose gate is still closed, so its arguments need not be resolved. */
@SculkInternal
public val CommandExecutor.waitsForGate: Boolean get() = middleware.any { it is GateMiddleware && !it.gate.isOpen }

/** Answers the gate's reply instead of running, while the gate is closed or a value was read while it was. */
internal class GateMiddleware(val gate: CommandGate) : CommandMiddleware {
    override suspend fun intercept(context: CommandContext, proceed: suspend () -> Unit) {
        if (!gate.isOpen || context.holdsUnresolved()) gate.refuse(context)
        proceed()
    }
}

/** Copies a command tree with every executor, suggestion provider and dynamic choice behind [gate]. */
internal class GatedTree(private val gate: CommandGate) {
    // A node that inherits an optional child's executor shares it; the copies must share theirs too.
    private val executors = IdentityHashMap<CommandExecutor, CommandExecutor>()

    fun literal(node: CommandNode.Literal): CommandNode.Literal = CommandNode.Literal(
        node.name,
        node.aliases,
        node.children.map(::node),
        node.executor?.let(::executor),
        node.requirement,
        node.description,
    )

    private fun node(node: CommandNode): CommandNode = when (node) {
        is CommandNode.Literal -> literal(node)
        is CommandNode.Argument<*> -> argument(node)
    }

    private fun <T : Any> argument(node: CommandNode.Argument<T>): CommandNode.Argument<T> {
        val type = node.type
        return CommandNode.Argument(
            node.handle,
            gated(type),
            node.suggestions?.let(::suggestions),
            node.children.map(::node),
            node.executor?.let(::executor),
            node.requirement,
            node.description,
        )
    }

    // The flags' copy is the same type: FlagsArgument reads FlagValues and nothing else.
    @Suppress("UNCHECKED_CAST")
    private fun <T : Any> gated(type: ArgumentType<T>): ArgumentType<T> = when (type) {
        is DynamicChoiceArgument<T> -> type.gated(gate)
        is FlagsArgument -> type.gated(gate) as ArgumentType<T>
        else -> type
    }

    private fun suggestions(provider: SuggestionProvider): SuggestionProvider = SuggestionProvider { suggestions ->
        if (gate.isOpen) provider.suggest(suggestions)
    }

    private fun executor(executor: CommandExecutor): CommandExecutor = executors.getOrPut(executor) {
        CommandExecutor(
            listOf(GateMiddleware(gate)) + executor.middleware,
            executor.handlers,
            executor.origin,
            executor.errorHandlers,
            executor.requirement,
        )
    }
}
