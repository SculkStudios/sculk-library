package studio.sculk.command

import studio.sculk.annotation.SculkExperimental
import studio.sculk.annotation.SculkStable
import studio.sculk.permission.Permission
import studio.sculk.permission.PermissionCheck
import studio.sculk.text.Amounts
import java.math.BigDecimal
import kotlin.reflect.KClass
import kotlin.time.Duration

/** Marks the command DSL so an inner block cannot reach an outer builder by accident. */
@SculkStable
@DslMarker
public annotation class CommandDsl

/**
 * Declares a command. Each block stands for one word of the command:
 *
 * - arguments declared in a block form a chain after that word, each following the last, and
 *   [CommandBuilder.executes] runs when input ends at the end of the chain;
 * - [CommandBuilder.literal] branches from the block's own word, whatever was declared before it;
 * - [CommandBuilder.after] branches from an argument, for forms such as `/eco <player> give`.
 *
 * ```kotlin
 * val pay = command("pay") {
 *     permission = "economy.pay"
 *     val target = word("player")
 *     val amount = double("amount", min = 0.01)
 *     player {
 *         reply("<success>Sent <amount> to <target>.", "amount" to this[amount], "target" to this[target])
 *     }
 * }
 * ```
 *
 * The tree is checked as it is built: duplicate words, two arguments at one position, a greedy
 * argument with anything after it, or a required argument after an optional one each throw, since
 * each is a wiring bug. [name] and [aliases] are checked before [block] runs: each is one lower-case
 * word, and none repeats another. The platforms match the name and aliases a sender types without
 * regard to case, and every word after them exactly.
 */
@SculkStable
public fun command(name: String, vararg aliases: String, block: CommandBuilder.() -> Unit): CommandSpec {
    validWords(name, aliases.asList())
    // The aliases are the spec's, registered as labels by the platform, not alternatives inside the tree.
    val builder = CommandBuilder(Draft.literal(name), parent = null).apply(block)
    return CommandSpec(builder.build() as CommandNode.Literal, aliases.toList(), builder.description).also { builder.built = it }
}

/**
 * Describes one command node: its arguments, subcommands, requirement, middleware, error handlers and
 * executor. Built once, on one thread, inside `command { }`; the finished [CommandSpec] is immutable.
 */
@SculkStable
@CommandDsl
public class CommandBuilder internal constructor(private val scope: Draft, private val parent: CommandBuilder?) {
    private var tail: Draft = scope
    private val middleware = mutableListOf<CommandMiddleware>()
    private val errorHandlers = mutableListOf<ErrorHandler<*>>()
    private val branches = mutableListOf<Pair<Draft, CommandBuilder>>()

    // An after() block continues an argument another block owns; its requirement belongs on the
    // nodes it attaches there, never on the shared argument, which its sibling blocks also continue.
    private val continuesArgument = scope.argument != null
    private val attachedHere = mutableListOf<Draft>()

    /**
     * What this command or literal branch does, shown in help beside its forms. An `after` block has
     * no word of its own to describe; describe its arguments with [describe] instead.
     */
    public var description: String? = null

    /**
     * The permission node needed to see and use this command or branch, checked as the platform
     * checks any string. Declare a [Permission] with [permission] instead so its default applies.
     */
    public var permission: String?
        get() = permissionCheck?.node
        set(value) {
            permissionCheck = value?.let(PermissionCheck::node)
        }

    private var permissionCheck: PermissionCheck? = null

    private var condition: ((CommandSource) -> Boolean)? = null

    /**
     * The permission needed to see and use this command or branch: a [Permission] descriptor,
     * whose default applies where nothing sets its node, or a contextual check such as
     * `Fly.use.where(PermissionContext.WORLD, "minecraft:the_nether")`. Replaces any earlier one.
     */
    public fun permission(check: PermissionCheck) {
        permissionCheck = check
    }

    internal var built: CommandSpec? = null

    /** An extra condition for this command or branch, such as a game mode. Senders who fail it never see it. */
    public fun requires(condition: (CommandSource) -> Boolean) {
        check(this.condition == null) { "A branch has one requires block; combine the conditions." }
        this.condition = condition
    }

    /** A fixed word branching from this block's word; [aliases] lead to the same branch. */
    public fun literal(name: String, vararg aliases: String, block: CommandBuilder.() -> Unit) {
        val node = Draft.literal(name, aliases.toList())
        attach(scope, node)
        branches += node to CommandBuilder(node, this).apply(block)
    }

    /**
     * Continues the command after [argument], which must be declared in this block: words and
     * arguments in [block] follow it, as in `/eco <player> give <amount>`. A permission or requires
     * set in [block] guards what [block] declares, never [argument] itself or other blocks after it.
     */
    public fun after(argument: ArgumentRef<*>, block: CommandBuilder.() -> Unit) {
        val node = scope.find(argument.declaration)
            ?: throw IllegalStateException("$argument is not declared in this block; after() continues an argument of the same block.")
        check(node.argument?.type?.shape != ArgumentShape.GREEDY) { "Nothing can follow the greedy argument <${node.name}>." }
        branches += node to CommandBuilder(node, this).apply(block)
    }

    /** An argument of any [type], appended to the chain. */
    public fun <T : Any> argument(name: String, type: ArgumentType<T>): ArgumentRef<T> {
        checkName(name)
        check(tail.argument?.type !is FlagsArgument) { "<$name> follows the flags; declare arguments before flags." }
        check(tail.argument?.type?.shape != ArgumentShape.GREEDY) { "Nothing can follow the greedy argument <${tail.name}>." }
        val declaration = ArgumentDeclaration(name, type)
        val node = Draft.argument(declaration)
        attach(tail, node)
        tail = node
        return ArgumentRef(name, declaration)
    }

    /** `true` or `false`, in lower case. */
    public fun boolean(name: String): ArgumentRef<Boolean> = argument(name, BuiltinArgument.BooleanArgument())

    /** A whole number from [min] to [max], written as digits with an optional leading `-`. */
    public fun integer(name: String, min: Int = Int.MIN_VALUE, max: Int = Int.MAX_VALUE): ArgumentRef<Int> {
        require(min <= max) { "Argument <$name> after ${path()} has min $min above max $max; swap them." }
        return argument(name, BuiltinArgument.IntegerArgument(min, max))
    }

    /** A whole number from [min] to [max], written as [integer] reads one. */
    public fun long(name: String, min: Long = Long.MIN_VALUE, max: Long = Long.MAX_VALUE): ArgumentRef<Long> {
        require(min <= max) { "Argument <$name> after ${path()} has min $min above max $max; swap them." }
        return argument(name, BuiltinArgument.LongArgument(min, max))
    }

    /**
     * An amount written plainly or compactly, `250`, `1.5k` or `2m`, read exactly; see [Arguments.amount].
     * `amount("price", min = BigDecimal.ONE)` refuses `0` and `-5k` with the expected range in the error.
     */
    @SculkExperimental
    public fun amount(
        name: String,
        min: BigDecimal? = null,
        max: BigDecimal? = null,
        amounts: Amounts = Amounts.DEFAULT,
    ): ArgumentRef<BigDecimal> {
        require(min == null || max == null || min <= max) { "Argument <$name> after ${path()} has min $min above max $max; swap them." }
        return argument(name, AmountArgument(min, max, amounts))
    }

    /** A finite number from [min] to [max], written as a plain decimal such as `12`, `-0.5` or `.5`. */
    public fun double(name: String, min: Double = -Double.MAX_VALUE, max: Double = Double.MAX_VALUE): ArgumentRef<Double> {
        require(min <= max) { "Argument <$name> after ${path()} has min $min above max $max; swap them." }
        return argument(name, BuiltinArgument.DoubleArgument(min, max))
    }

    /**
     * One word of letters, digits and `_ - . +`, as a server reads it unquoted, of at most
     * [maxLength] characters and matching [pattern] in full when given. For values with other
     * characters, such as `#ff0000` or a URL, use [string] or [greedy].
     */
    public fun word(name: String, maxLength: Int = Int.MAX_VALUE, pattern: Regex? = null): ArgumentRef<String> =
        argument(name, BuiltinArgument.StringArgument(ArgumentShape.WORD, maxLength, pattern))

    /**
     * A word as [word] reads it, or quoted text that may hold any character, spaces included; at
     * most [maxLength] characters and matching [pattern] in full when given.
     */
    public fun string(name: String, maxLength: Int = Int.MAX_VALUE, pattern: Regex? = null): ArgumentRef<String> =
        argument(name, BuiltinArgument.StringArgument(ArgumentShape.QUOTABLE, maxLength, pattern))

    /** The rest of the input, any characters, at most [maxLength] of them. Must be the last argument. */
    public fun greedy(name: String, maxLength: Int = Int.MAX_VALUE): ArgumentRef<String> =
        argument(name, BuiltinArgument.StringArgument(ArgumentShape.GREEDY, maxLength, null))

    /**
     * One of the keys of [choices], read as its value. Each key is a word as [word] reads it. With
     * [ignoreCase], the default, keys that differ only in case throw and the server checks the word;
     * without it the client underlines a wrong word as it is typed; see [BuiltinArgument.ChoiceArgument].
     */
    public fun <T : Any> choice(name: String, choices: Map<String, T>, ignoreCase: Boolean = true): ArgumentRef<T> =
        argument(name, BuiltinArgument.ChoiceArgument(choices, ignoreCase))

    /**
     * A constant of [E], written as [display] names it, lower case by default: `enum<GameMode>("mode")`
     * reads `survival` as `GameMode.SURVIVAL`. [describe] gives each constant a tooltip template;
     * see [Arguments.enum] for [ignoreCase].
     */
    public inline fun <reified E : Enum<E>> enum(
        name: String,
        ignoreCase: Boolean = true,
        noinline display: (E) -> String = { it.name.lowercase() },
        noinline describe: (E) -> String? = { null },
    ): ArgumentRef<E> = argument(name, Arguments.enum(enumValues<E>().asList(), ignoreCase, display, describe))

    /**
     * One of the keys [choices] gives for the sender, ignoring case, read as its value:
     * `choice("world") { source -> worlds.visibleTo(source) }`. See [Arguments.choice].
     */
    public fun <T : Any> choice(name: String, choices: (CommandSource) -> Map<String, T>): ArgumentRef<T> =
        argument(name, DynamicChoiceArgument(choices))

    /** A UUID in its usual hyphenated form. */
    public fun uuid(name: String): ArgumentRef<java.util.UUID> = argument(name, BuiltinArgument.UuidArgument())

    /** A namespaced key; see [BuiltinArgument.KeyArgument] for how each platform reads it. */
    public fun key(name: String): ArgumentRef<net.kyori.adventure.key.Key> = argument(name, BuiltinArgument.KeyArgument())

    /** A finite duration such as `90s` or `1h30m`, from [min] to [max]; the default [max] leaves it unbounded. */
    public fun duration(name: String, min: Duration = Duration.ZERO, max: Duration = Duration.INFINITE): ArgumentRef<Duration> {
        require(min <= max) { "Argument <$name> after ${path()} has min $min above max $max; swap them." }
        return argument(name, BuiltinArgument.DurationArgument(min, max))
    }

    /**
     * A presence flag after the arguments, `--name` or `-short`; it reads as true when written.
     * Flags come after every argument of the chain and may be written in any order.
     */
    public fun flag(name: String, short: Char? = null, description: String? = null): ArgumentRef<Boolean> =
        declareFlag(name, short, null, default = false, description)

    /**
     * A value flag after the arguments, `--name value`; it reads as null when left out. [type] reads one word. [description]
     * is shown in help and as the flag's suggestion tooltip.
     */
    public fun <T : Any> flag(name: String, type: ArgumentType<T>, short: Char? = null, description: String? = null): ArgumentRef<T?> {
        require(type.shape == ArgumentShape.WORD) { "--$name takes one word, so its type must read a word." }
        return declareFlag(name, short, type, default = null, description)
    }

    private fun <T> declareFlag(name: String, short: Char?, type: ArgumentType<*>?, default: Any?, description: String?): ArgumentRef<T> {
        require(ARGUMENT_NAME.matches(name)) { "Flag name '$name' must be lower-case letters, digits, '-' or '_'." }
        require(short == null || short.isLetter()) { "A short flag is one letter, but was '$short'." }
        val group = tail.argument?.takeIf { it.type is FlagsArgument } ?: run {
            check(tail.argument?.type?.shape != ArgumentShape.GREEDY) { "Flags cannot follow the greedy argument <${tail.name}>." }
            check(tail.executor == null) { "--$name is declared after executes; declare flags before the executor so it sees them." }
            // Platforms carry the flags as an argument of this name, and read arguments by name.
            check(generateSequence(tail) { it.parent }.none { it.argument?.name == FLAGS && isRead(it.argument.type) }) {
                "<$FLAGS> is the name Sculk gives the flags of a command; rename the argument."
            }
            val declaration = ArgumentDeclaration(FLAGS, FlagsArgument()).apply {
                optional = true
                this.default = FlagValues.NONE
            }
            Draft.argument(declaration).also { node ->
                attach(tail, node)
                tail = node
            }.argument
        }
        (group?.type as FlagsArgument).add(FlagDefinition(name, short, type, description))
        val declaration = ArgumentDeclaration(name, type ?: BuiltinArgument.BooleanArgument()).apply {
            this.default = default
            flags = group
        }
        return ArgumentRef(name, declaration)
    }

    /** Makes this argument optional; it reads as null when left out. See the other overload for one in the middle. */
    public fun <T : Any> ArgumentRef<T>.optional(): ArgumentRef<T?> {
        declaration.optional = true
        // The same reference, now read as nullable: T is a subtype of T?.
        @Suppress("UNCHECKED_CAST")
        return this as ArgumentRef<T?>
    }

    /**
     * Makes this argument optional; it reads as [default], worked out for each run, when left out:
     * `player("target").optional { player }` targets the sender. An optional argument may stand in
     * the middle of a command when every argument after it is required and reads a fixed number of
     * words, as in `/give [player] <item>`: the input's length decides whether it was given.
     */
    public fun <T : Any> ArgumentRef<T>.optional(default: CommandContext.() -> T): ArgumentRef<T> {
        declaration.optional = true
        declaration.defaultFrom = default
        return this
    }

    /** Makes this argument optional; it reads as [default] when left out. */
    public fun <T : Any> ArgumentRef<T>.optional(default: T): ArgumentRef<T> {
        declaration.optional = true
        declaration.default = default
        return this
    }

    /**
     * Replaces this argument's completions with [provider], for values that depend on the server or
     * the sender: `suggests { homes.of(source).forEach { add(it.name, "<muted>in <world>", "world" to it.world) } }`.
     * [provider] may suspend; see [SuggestionProvider] for where it runs and when it is dropped.
     */
    public fun <T> ArgumentRef<T>.suggests(provider: suspend Suggestions.() -> Unit): ArgumentRef<T> {
        declaration.suggestions = SuggestionProvider { suggestions -> suggestions.provider() }
        return this
    }

    /** What this argument is, shown in help when the sender hovers over a form that uses it. */
    public fun <T> ArgumentRef<T>.describe(description: String): ArgumentRef<T> {
        declaration.description = description
        return this
    }

    /** Replaces this argument's completions with the fixed [values]. */
    public fun <T> ArgumentRef<T>.suggests(vararg values: String): ArgumentRef<T> {
        val fixed = values.toList()
        declaration.suggestions = SuggestionProvider { suggestions -> suggestions.addAll(fixed) }
        return this
    }

    /**
     * Answers exceptions of [type] thrown by the executors in this block and the blocks inside it, in
     * place of the generic internal-error message; nothing is logged. A handler in an inner block,
     * then the first added here, wins over the registry's.
     */
    public fun <E : Exception> onError(type: KClass<E>, handler: suspend CommandContext.(E) -> Unit) {
        errorHandlers += ErrorHandler(type, handler)
    }

    /** Answers exceptions of [E]; see [onError]. */
    public inline fun <reified E : Exception> onError(noinline handler: suspend CommandContext.(E) -> Unit) {
        onError(E::class, handler)
    }

    /** Wraps every executor in this block and the blocks inside it, outermost first. */
    public fun use(middleware: CommandMiddleware) {
        this.middleware += middleware
    }

    /**
     * Lets each sender run the executors in this block once per [duration], with a window per value
     * of the [per] arguments; senders with [bypass] are never held. Windows live in [store], in memory
     * by default, under this block's path, so blocks sharing a store keep separate windows. See [Cooldown].
     */
    public fun cooldown(duration: Duration, vararg per: ArgumentRef<*>, bypass: String? = null, store: CooldownStore? = null) {
        use(Cooldown(duration, store ?: MemoryCooldownStore(), blockName(), per.toList(), bypass))
    }

    /**
     * Lets each sender run the executors in this block at most [count] times in any [window], counted
     * per value of the [per] arguments; senders with [bypass] are never limited. See [RateLimit].
     */
    public fun rateLimit(count: Int, window: Duration, vararg per: ArgumentRef<*>, bypass: String? = null) {
        use(RateLimit(count, window, blockName(), per.toList(), bypass))
    }

    /** The words and argument names from the command to this block, such as `kit give`. */
    private fun blockName(): String = generateSequence(scope) { it.parent }.map { it.name }.toList().asReversed().joinToString(" ")

    /** Asks for the command to be run twice within [window] before it proceeds; see [Confirmation]. */
    public fun confirm(window: Duration) {
        use(Confirmation(window))
    }

    /**
     * Adds `help [page]`, which lists every form of the command the sender may use, [pageSize] to a
     * page, generated from the tree: a click puts the form in the sender's chat box, and hovering
     * shows its description and arguments. See [CommandHelp]. Only at the top level of a command.
     */
    public fun help(pageSize: Int = CommandHelp.DEFAULT_PAGE_SIZE) {
        check(parent == null) { "help() belongs at the top level of a command." }
        require(pageSize > 0) { "A help page holds at least one entry, but was $pageSize." }
        val root = this
        literal("help") {
            description = "Shows how to use this command"
            val page = integer("page", min = 1).optional(1).describe("Which page to show")
            executes {
                val spec = checkNotNull(root.built) { "The command is still being declared." }
                CommandHelp.page(spec.help(source), this[page], pageSize, spec.name, "/${spec.name} help", text, messages).forEach(::reply)
            }
        }
    }

    /**
     * Runs [body] for any sender when input ends at the end of the chain. With [player], [console]
     * or [entity] at the same place, those senders run their own body instead.
     */
    public fun executes(body: suspend CommandContext.() -> Unit) {
        addHandler(null, "executes", body)
    }

    /**
     * Runs [body] for players when input ends at the end of the chain; [PlayerContext] gives the
     * player without a cast. Other senders get the players-only message unless [executes],
     * [console] or [entity] declares a body for them at the same place.
     */
    public fun player(body: suspend PlayerContext.() -> Unit) {
        addHandler(setOf(SenderKind.PLAYER), "player") { PlayerContext(this).body() }
    }

    /** Runs [body] for the server console and remote consoles (RCON) when input ends at the end of the chain. */
    public fun console(body: suspend CommandContext.() -> Unit) {
        addHandler(setOf(SenderKind.CONSOLE, SenderKind.REMOTE), "console", body)
    }

    /**
     * Runs [body] for entities other than players, such as one under `/execute as`, when input ends
     * at the end of the chain; [EntityContext] gives the entity on Paper. Proxies have no such sender.
     */
    public fun entity(body: suspend EntityContext.() -> Unit) {
        addHandler(setOf(SenderKind.ENTITY), "entity") { EntityContext(this).body() }
    }

    private fun addHandler(kinds: Set<SenderKind>?, declared: String, body: suspend CommandContext.() -> Unit) {
        val pending = tail.executor ?: PendingExecutor(this).also { tail.executor = it }
        check(pending.builder === this) { "<${tail.name}> already has an executor from another block." }
        check(pending.handlers.none { it.kinds == kinds || (kinds != null && it.kinds?.any(kinds::contains) == true) }) {
            "<${tail.name}> already has a body for the senders $declared { } runs for."
        }
        pending.handlers += SenderHandler(kinds, body)
    }

    private fun attach(parent: Draft, node: Draft) {
        val clash = parent.children.firstOrNull { it.clashesWith(node) }
        check(clash == null) {
            if (node.argument != null) {
                "<${node.name}> and <${clash?.name}> would both read the same position after ${parent.name}."
            } else {
                "'${node.name}' is declared twice after ${parent.name}."
            }
        }
        parent.children += node
        node.parent = parent
        if (parent === scope) attachedHere += node
    }

    /** The input declared so far, such as `/eco give <player>`, so an error names the command it is in. */
    private fun path(): String = generateSequence(tail) { it.parent }.toList().asReversed().joinToString(" ", prefix = "/") { node ->
        if (node.argument != null) "<${node.name}>" else node.name
    }

    private fun checkName(name: String) {
        require(ARGUMENT_NAME.matches(name)) { "Argument name '$name' must be lower-case letters, digits, '-' or '_'." }
        val taken = generateSequence(tail) { it.parent }.any { it.argument?.name == name }
        check(!taken) { "Two arguments after ${path()} are both named <$name>; rename one, since help and errors name each argument." }
    }

    internal fun middlewareChain(): List<CommandMiddleware> = parent?.middlewareChain().orEmpty() + middleware

    internal fun errorChain(): List<ErrorHandler<*>> = errorHandlers + parent?.errorChain().orEmpty()

    internal fun build(): CommandNode {
        applyRequirements()
        applyDescriptions()
        return scope.freeze().also(::checkNames)
    }

    // Brigadier keys the nodes at one position by name and merges two of one name, so one would lose its body.
    private fun checkNames(node: CommandNode) {
        val arguments = node.routes.filterIsInstance<CommandNode.Argument<*>>()
        val words = node.routes.filterIsInstance<CommandNode.Literal>().flatMapTo(HashSet()) { it.aliases + it.name }
        arguments.flatMapTo(words) { it.fixedWords.keys }
        arguments.filter { it.fixedWords.isEmpty() }.forEach { argument ->
            check(argument.name !in words) {
                "The word '${argument.name}' and the argument <${argument.name}> may both follow ${node.name}, and a server " +
                    "cannot tell two nodes of one name apart; rename one of them."
            }
        }
        node.children.forEach(::checkNames)
    }

    // A choice the platform spells as words is never read by name.
    private fun isRead(type: ArgumentType<*>): Boolean = !(type is BuiltinArgument.ChoiceArgument<*> && type.compilesToLiterals)

    private fun applyDescriptions() {
        if (continuesArgument) {
            check(description == null) {
                "An after(<${scope.name}>) block has no word to describe; describe <${scope.name}> with describe()."
            }
        } else {
            scope.description = description
        }
        branches.forEach { (_, builder) -> builder.applyDescriptions() }
    }

    private fun applyRequirements() {
        val own = if (permissionCheck == null && condition == null) Requirement.NONE else Requirement(permissionCheck, condition)
        if (continuesArgument) {
            check(own === Requirement.NONE || scope.executor?.builder !== this) {
                "An after(<${scope.name}>) block with a permission or requires cannot run an executor at <${scope.name}> itself; " +
                    "declare that executor where <${scope.name}> is declared."
            }
            attachedHere.forEach { it.requirement = it.requirement.and(own) }
        } else {
            scope.requirement = own.and(scope.requirement)
        }
        branches.forEach { (_, builder) -> builder.applyRequirements() }
    }

    private companion object {
        val ARGUMENT_NAME = Regex("[a-z][a-z0-9_-]*")
        const val FLAGS = "flags"
    }
}

internal class PendingExecutor(val builder: CommandBuilder) {
    val handlers = mutableListOf<SenderHandler>()
}

/** A mutable node while the DSL runs; frozen into [CommandNode] once the whole command is declared. */
internal class Draft private constructor(val name: String, val aliases: List<String>, val argument: ArgumentDeclaration?) {
    val children = mutableListOf<Draft>()
    var parent: Draft? = null
    var executor: PendingExecutor? = null
    var requirement: Requirement = Requirement.NONE
    var description: String? = null

    /** The words this node puts in the platform's tree: its own and its aliases, or a choice's literals. */
    private val words: Set<String>
        get() = when (val type = argument?.type) {
            null -> (aliases + name).toSet()
            is BuiltinArgument.ChoiceArgument<*> -> if (type.compilesToLiterals) type.choices.keys else emptySet()
            else -> emptySet()
        }

    fun clashesWith(other: Draft): Boolean = (argument != null && other.argument != null) || words.any { it in other.words }

    fun find(declaration: ArgumentDeclaration): Draft? =
        if (argument === declaration) this else children.firstNotNullOfOrNull { if (it.argument != null) it.find(declaration) else null }

    fun freeze(): CommandNode {
        checkOptionalChain()
        val frozenChildren = children.map { it.freeze() }
        val runs = executor?.let { it to Requirement.NONE } ?: inheritedFromOptionalChild()
        val compiled = runs?.let { (from, needs) ->
            CommandExecutor(from.builder.middlewareChain(), from.handlers, from, from.builder.errorChain(), needs)
        }
        return if (argument == null) {
            CommandNode.Literal(name, aliases, frozenChildren, compiled, requirement, description)
        } else {
            CommandNode.Argument(
                ArgumentRef<Any?>(argument.name, argument),
                argument.type,
                argument.suggestions,
                frozenChildren,
                compiled,
                requirement,
                argument.description,
            )
        }
    }

    /**
     * A node runs the executor of an optional argument after it, as if the sender stopped here. It comes with what the
     * arguments left out require: the platform checks a node only when the input reaches it.
     */
    private fun inheritedFromOptionalChild(): Pair<PendingExecutor, Requirement>? {
        val next = children.singleOrNull { it.argument != null } ?: return null
        if (next.argument?.optional != true) return null
        next.executor?.let { return it to next.requirement }
        return next.inheritedFromOptionalChild()?.let { (from, needs) -> from to next.requirement.and(needs) }
    }

    private fun checkOptionalChain() {
        if (argument?.optional != true) return
        check(children.none { it.argument == null }) { "A word cannot follow the optional <$name>." }
        if (children.none { it.argument?.optional == false }) return
        check(executor == null) { "A required argument follows the optional <$name>, so input cannot end at <$name>." }
        // Leaving <name> out shifts every later argument one place; only a fixed count of later arguments tells the two apart.
        var next: Draft? = children.single()
        while (next != null) {
            val later = checkNotNull(next.argument)
            check(!later.optional && later.type.shape != ArgumentShape.GREEDY && later.type !is FlagsArgument) {
                "<${later.name}> follows the optional <$name>, which may be left out, so every argument after <$name> must be " +
                    "required and read a fixed number of words: no optional, greedy or flag arguments."
            }
            check(next.children.size <= 1 && next.children.all { it.argument != null }) {
                "<${later.name}> follows the optional <$name>, so nothing may branch after it."
            }
            next = next.children.singleOrNull()
        }
    }

    companion object {
        fun literal(name: String, aliases: List<String> = emptyList()): Draft {
            validWords(name, aliases)
            return Draft(name, aliases, null)
        }

        fun argument(declaration: ArgumentDeclaration): Draft = Draft(declaration.name, emptyList(), declaration)
    }
}

internal fun validWord(word: String) {
    require(word.isNotEmpty() && word.none { it.isWhitespace() } && word == word.lowercase()) {
        "Command word '$word' must be lower case with no spaces."
    }
}

/** [name] and its [aliases] are each a valid word, and no two are the same. */
internal fun validWords(name: String, aliases: List<String>) {
    validWord(name)
    aliases.forEach(::validWord)
    val repeated = (listOf(name) + aliases).groupBy { it }.filterValues { it.size > 1 }.keys
    require(repeated.isEmpty()) { "'${repeated.first()}' is given twice among '$name' and its aliases." }
}
