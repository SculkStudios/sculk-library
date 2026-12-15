package studio.sculk.command

import studio.sculk.annotation.SculkExperimental
import studio.sculk.annotation.SculkInternal
import studio.sculk.annotation.SculkStable
import studio.sculk.permission.PermissionCheck
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.coroutines.cancellation.CancellationException

/**
 * A command as data: a tree of literal and argument nodes, each optionally executable. Built by
 * [command]; compiled by the platform modules into the server's own command tree, and interpreted
 * directly by [CommandDispatcher] for tests. Immutable.
 */
@SculkStable
public class CommandSpec internal constructor(
    public val root: CommandNode.Literal,
    aliases: List<String>,
    public val description: String?,
) {
    public val name: String get() = root.name
    public val aliases: List<String> = aliases.toList()

    /** One line per runnable path that [source] may use: `/pay <player> <amount>`, with optional arguments in brackets. */
    public fun usage(source: CommandSource): List<String> = help(source).map { it.usage }

    /**
     * One entry per runnable path that [source] may use, in declaration order: its usage line, what
     * it does, and what each argument on it is. A form's description is that of the deepest word on
     * it that has one, so forms share their branch's description and fall back to the command's.
     */
    public fun help(source: CommandSource): List<HelpEntry> = walk { it.requirement.test(source) }.map { it.second }

    /** Every runnable path through nodes that pass [visible], with its help entry, in declaration order. */
    internal fun walk(visible: (CommandNode) -> Boolean): List<Pair<List<CommandNode>, HelpEntry>> = buildList {
        fun visit(node: CommandNode, path: List<CommandNode>) {
            if (!visible(node)) return
            val here = path + node
            val executor = node.executor
            val delegatesToOptional = node.children.any { child ->
                child is CommandNode.Argument<*> && child.handle.isOptional && child.executor?.origin === executor?.origin
            }
            if (executor != null && !delegatesToOptional) add(here to HelpEntry.of(this@CommandSpec, here, executor))
            node.children.forEach { visit(it, here) }
        }
        visit(root, emptyList())
    }

    /**
     * The whole tree as text, one node a line, indented by depth, for snapshot tests and reviews:
     * words with their aliases, arguments with what they expect, `?` on optional ones, the
     * permission each node needs in brackets, and `runs <senders>` where input may end.
     *
     * ```
     * /eco (alias economy) [eco.use]
     *   <player: a word> runs anyone
     *     give [eco.admin]
     *       <amount: a whole number of at least 1> runs anyone
     * ```
     */
    public fun tree(): String = buildString {
        fun line(node: CommandNode, depth: Int) {
            repeat(depth) { append("  ") }
            when (node) {
                is CommandNode.Literal -> {
                    append(if (depth == 0) "/${node.name}" else node.name)
                    val aliases = if (depth == 0) this@CommandSpec.aliases else node.aliases
                    if (aliases.isNotEmpty()) append(" (alias ").append(aliases.joinToString(", ")).append(')')
                }

                is CommandNode.Argument<*> -> {
                    append('<').append(node.name).append(": ").append(node.type.expected).append('>')
                    if (node.handle.isOptional) append('?')
                }
            }
            node.requirement.permission?.let { append(" [").append(it).append(']') }
            node.executor?.let { executor ->
                val accepts = executor.accepts
                append(" runs ").append(
                    if (accepts.size == SenderKind.entries.size) {
                        "anyone"
                    } else {
                        accepts.joinToString(", ") { it.describe() }
                    },
                )
            }
            append('\n')
            node.children.forEach { line(it, depth + 1) }
        }
        line(root, 0)
    }

    /**
     * This command held behind [gate], for a command declared before what it uses exists: it is
     * registered and shown like any other, but until the gate opens every form answers the gate's
     * reply and runs nothing, its `suggests` providers and dynamic choices offer nothing, and a
     * dynamic choice accepts any word, so the sender reads the reply rather than a refusal. Other
     * argument types parse and complete as usual, so a type of the plugin's own must not read what
     * the gate waits for. Once the gate is open it runs as this command does.
     */
    @SculkExperimental
    public fun gated(gate: CommandGate): CommandSpec = CommandSpec(GatedTree(gate).literal(root), aliases, description)

    override fun toString(): String = "CommandSpec(/$name)"
}

/** One node of a command tree. */
@SculkStable
public sealed class CommandNode {
    /** The literal word, or the argument's name. */
    public abstract val name: String
    public abstract val children: List<CommandNode>

    /** Runs when input ends at this node; null when this node only leads further. */
    public abstract val executor: CommandExecutor?

    /** Who may see and use this node and everything below it. */
    public abstract val requirement: Requirement

    /**
     * The nodes input may continue with here, in the order a parser tries them. An optional argument
     * may be left out, so a required argument or the flags after it come first, as if the sender
     * skipped it, then [children], then an optional argument after it: one word fills the first
     * optional argument that reads it. A node reached by skipping others also requires what they do.
     * Parsers and compilers walk these; help walks [children].
     */
    public val routes: List<CommandNode> by lazy {
        val sooner = mutableListOf<CommandNode>()
        val later = mutableListOf<CommandNode>()

        // Positional arguments are reached past one left out only: every further step would double the tree of a server.
        fun skip(left: CommandNode, needs: Requirement, first: Boolean) {
            if (left !is Argument<*> || !left.handle.isOptional) return
            val required = needs.and(left.requirement)
            left.children.forEach { next ->
                val flags = next is Argument<*> && next.type is FlagsArgument
                val optional = next is Argument<*> && next.handle.isOptional && !flags
                if (first || flags) (if (optional) later else sooner) += next.requiring(required)
                if (optional) skip(next, required, first = false)
            }
        }
        children.forEach { skip(it, Requirement.NONE, first = true) }
        sooner + children + later
    }

    /** This node, for senders who also meet [needs]. */
    private fun requiring(needs: Requirement): CommandNode = when {
        needs === Requirement.NONE -> this
        this is Literal -> Literal(name, aliases, children, executor, needs.and(requirement), description)
        this is Argument<*> -> requiring(this, needs)
        else -> this
    }

    private fun <T : Any> requiring(node: Argument<T>, needs: Requirement): Argument<T> =
        Argument(node.handle, node.type, node.suggestions, node.children, node.executor, needs.and(node.requirement), node.description)

    // [routes] with fixed words first, a choice's included, as Brigadier matches them; worked out once, as the tree never changes.
    internal val parseOrder: List<CommandNode> by lazy {
        routes.sortedBy {
            if (it is Literal) {
                0
            } else if (it is Argument<*> && it.fixedWords.isNotEmpty()) {
                1
            } else {
                2
            }
        }
    }

    /** The flags that may be written here, past any optional arguments left out; null when there are none. */
    @SculkInternal
    public val flags: Argument<*>? by lazy { routes.firstOrNull { it is Argument<*> && it.type is FlagsArgument } as? Argument<*> }

    /**
     * The words a platform's tree holds for [choice], one of [routes], each with its value; empty for an argument the
     * tree reads as a value. A word of this node's own, or of an optional choice tried before, leads there instead:
     * Brigadier merges nodes of one name, which would put one's body behind the other's requirement.
     */
    @SculkInternal
    public fun wordsOf(choice: Argument<*>): Map<String, Any> {
        val words = choice.fixedWords
        if (words.isEmpty()) return words
        val taken = routes.filterIsInstance<Literal>().flatMapTo(HashSet()) { it.aliases + it.name }
        if (choice.handle.isOptional && choice !in children) {
            routes.takeWhile { it !== choice }.filterIsInstance<Argument<*>>().forEach { taken += it.fixedWords.keys }
        }
        return words - taken
    }

    /** What this word or argument is for, shown in help; null when it has no description of its own. */
    public abstract val description: String?

    /** A fixed word, always lower case. Matching is case-sensitive, as Brigadier's literals are. */
    @SculkStable
    public class Literal internal constructor(
        override val name: String,
        aliases: List<String>,
        children: List<CommandNode>,
        override val executor: CommandExecutor?,
        override val requirement: Requirement,
        override val description: String? = null,
    ) : CommandNode() {
        /** Other words that lead to this node; help shows only [name]. */
        public val aliases: List<String> = aliases.toList()

        override val children: List<CommandNode> = children.toList()

        /** True when [word] is exactly this literal or one of its aliases; `ADD` does not match `add`. */
        public fun matches(word: String): Boolean = word == name || word in aliases

        override fun toString(): String = "Literal($name)"
    }

    /** A typed value, read with [type]; [suggestions] replaces the type's own completions when set. */
    @SculkStable
    public class Argument<T : Any> internal constructor(
        public val handle: ArgumentRef<*>,
        public val type: ArgumentType<T>,
        public val suggestions: SuggestionProvider?,
        children: List<CommandNode>,
        override val executor: CommandExecutor?,
        override val requirement: Requirement,
        override val description: String? = null,
    ) : CommandNode() {
        override val name: String get() = handle.name
        override val children: List<CommandNode> = children.toList()

        /** The words a choice puts in the platform's tree instead of an argument. */
        internal val fixedWords: Map<String, Any>
            get() = (type as? BuiltinArgument.ChoiceArgument<*>)?.takeIf { it.compilesToLiterals }?.choices.orEmpty()

        override fun toString(): String = "Argument($name: ${type.expected})"
    }
}

/**
 * A typed reference to an argument, read in an executor with `this[ref]`. An optional
 * argument's reference reads its default, or null, when the sender left it out.
 */
@SculkStable
public class ArgumentRef<out T> internal constructor(public val name: String, internal val declaration: ArgumentDeclaration) {
    /** True when the sender may leave this argument out. */
    public val isOptional: Boolean get() = declaration.optional

    override fun toString(): String = "<$name>"
}

internal class ArgumentDeclaration(val name: String, val type: ArgumentType<*>) {
    var optional = false
    var default: Any? = null

    /** A default worked out for each run, such as the sender's own name; wins over [default]. */
    var defaultFrom: (CommandContext.() -> Any)? = null

    fun defaultFor(context: CommandContext): Any? = defaultFrom?.invoke(context) ?: default
    var suggestions: SuggestionProvider? = null
    var description: String? = null

    /** For a flag: the trailing flags argument it is read from. */
    var flags: ArgumentDeclaration? = null
}

/**
 * What runs a command: one body per kind of sender, with middleware wrapped around it, outermost
 * first. A body declared for a sender's own kind wins over one declared for every sender.
 */
@SculkStable
public class CommandExecutor internal constructor(
    middleware: List<CommandMiddleware>,
    handlers: List<SenderHandler>,
    // The declaration this executor came from; a node that inherits an optional child's executor shares it.
    internal val origin: Any,
    errorHandlers: List<ErrorHandler<*>> = emptyList(),
    // What the optional arguments left out require of the sender, when this executor is inherited from one of them.
    internal val requirement: Requirement = Requirement.NONE,
) {
    public val middleware: List<CommandMiddleware> = middleware.toList()

    /** The handlers declared with `onError` here and in the blocks around it, nearest first. */
    public val errorHandlers: List<ErrorHandler<*>> = errorHandlers.toList()

    internal val handlers: List<SenderHandler> = handlers.toList()

    /** The kinds of sender this executor runs for. */
    public val accepts: Set<SenderKind>
        get() = when {
            handlers.any { it.kinds == null } -> SenderKind.entries.toSet()
            else -> handlers.flatMapTo(LinkedHashSet()) { it.kinds.orEmpty() }
        }

    /**
     * Runs the middleware and the body for [context]'s sender in the calling coroutine and reports
     * the outcome. A sender no body accepts gets [CommandResult.WrongSender] before any middleware
     * runs, and one who may not use the optional argument they left out [CommandResult.UnknownCommand],
     * as if the input could not end there; [CommandContext.fail] and exceptions become results; cancellation propagates. An
     * exception that one of [errorHandlers], or else of [registry], handles becomes
     * [CommandResult.Handled]; a handler that throws in turn leaves [CommandResult.Error].
     */
    public suspend fun run(context: CommandContext, registry: CommandErrors? = null): CommandResult {
        if (!requirement.test(context.source)) return CommandResult.UnknownCommand(context.input, context.input.length)
        val kind = context.source.kind
        val handler = handlers.firstOrNull { it.kinds?.contains(kind) == true }
            ?: handlers.firstOrNull { it.kinds == null }
            ?: return CommandResult.WrongSender(accepts)
        return try {
            proceed(context, 0, handler)
            CommandResult.Success
        } catch (failed: CommandFailedException) {
            CommandResult.Failed(failed.reason)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            handle(context, error, registry)
        }
    }

    private suspend fun handle(context: CommandContext, error: Exception, registry: CommandErrors?): CommandResult {
        val handler = (errorHandlers + registry?.all.orEmpty()).firstOrNull { it.handles(error) } ?: return CommandResult.Error(error)
        return try {
            handler.handle(context, error)
            CommandResult.Handled(error)
        } catch (failed: CommandFailedException) {
            CommandResult.Failed(failed.reason)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (again: Exception) {
            error.addSuppressed(again)
            CommandResult.Error(error)
        }
    }

    private suspend fun proceed(context: CommandContext, index: Int, handler: SenderHandler) {
        if (index == middleware.size) {
            handler.body(context)
            return
        }
        val proceeded = AtomicBoolean()
        val middleware = middleware[index]
        middleware.intercept(context) {
            check(proceeded.compareAndSet(false, true)) {
                "$middleware called proceed twice; a middleware continues a command at most once."
            }
            proceed(context, index + 1, handler)
        }
    }
}

/** A body for the senders of [kinds], or for every sender when null. */
internal class SenderHandler(val kinds: Set<SenderKind>?, val body: suspend CommandContext.() -> Unit)

/**
 * A permission check and an extra condition; a sender who fails either never sees the node. A
 * contextual [check] can change as the sender moves; platforms resend command trees for the
 * [PermissionCheck.contextKeys] it reads.
 */
@SculkStable
public class Requirement internal constructor(
    public val check: PermissionCheck?,
    private val condition: ((CommandSource) -> Boolean)?,
    private val also: Requirement? = null,
) {
    /** The node [check] asks about, however the permission was declared. */
    public val permission: String? get() = check?.node

    /**
     * Every permission check a sender must pass here: [check] and those of the branches that lead to
     * this node through `after`, which share no node of their own.
     */
    @SculkExperimental
    public val checks: List<PermissionCheck> get() = listOfNotNull(check) + also?.checks.orEmpty()

    /** Whether [source] passes the permission check, the condition and every requirement this one was joined with. */
    public fun test(source: CommandSource): Boolean =
        (check == null || check.test(source)) && (condition == null || condition(source)) && (also == null || also.test(source))

    /** A requirement that holds when both this and [other] do. */
    internal fun and(other: Requirement): Requirement = when {
        other === NONE -> this
        this === NONE -> other
        else -> Requirement(check, condition, also?.and(other) ?: other)
    }

    @SculkStable
    public companion object {
        public val NONE: Requirement = Requirement(null, null)
    }
}
