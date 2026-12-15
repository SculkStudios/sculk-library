package studio.sculk.command

import net.kyori.adventure.text.Component
import studio.sculk.SculkFailure
import studio.sculk.SculkHandle
import studio.sculk.SculkResult
import studio.sculk.annotation.SculkExperimental
import studio.sculk.annotation.SculkStable
import studio.sculk.execution.SculkScope
import studio.sculk.text.Text
import studio.sculk.time.SculkClock
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap

/**
 * How a platform matches the command's own name, the first word typed. Words after it always match
 * exactly, as Brigadier's literals do.
 */
@SculkStable
public enum class LabelCase {
    /** `/ECO` is not `/eco`: Paper and Folia 26, and Brigadier. */
    EXACT,

    /** `/ECO` runs `/eco`: Paper 1.21, whose `dispatchCommand` looks the label up in its command map first, and Velocity. */
    IGNORE_CASE,
}

/**
 * Runs command specs directly, without a server: parses input the way the platform trees do,
 * checks requirements, runs middleware and the executor, and answers the sender. This is how
 * commands are unit-tested, and the reference the platform compilers are checked against.
 *
 * The executor runs in the calling coroutine; a platform dispatches to the sender's context first.
 * Every context it builds carries [text], [messages] and [clock], so `cooldown` and `confirm` answer
 * in [messages]' words and measure their windows on [clock]; pass a `FakeClock` to drive them in a test.
 * [labelCase] says how the command's own name is matched; pass the platform's, such as
 * `PaperCommands.labelCase`, to model it.
 */
@SculkStable
public class CommandDispatcher(
    public val text: Text = Text.DEFAULT,
    public val messages: CommandMessages = CommandMessages.DEFAULT,
    public val clock: SculkClock = SculkClock.SYSTEM,
    public val labelCase: LabelCase = LabelCase.EXACT,
) : CommandRegistry {
    private val byLabel = ConcurrentHashMap<String, CommandSpec>()

    /** Handlers for exceptions no command handles itself. */
    public val errors: CommandErrors = CommandErrors()

    override val commands: List<CommandSpec> get() = byLabel.values.distinct().sortedBy { it.name }

    /** Adds [spec] under its name and aliases. A label taken by another command is a wiring bug and throws. */
    public fun register(spec: CommandSpec) {
        (listOf(spec.name) + spec.aliases).forEach { label ->
            val previous = byLabel.putIfAbsent(label, spec)
            check(previous == null || previous === spec) { "/$label is already registered by /${previous?.name}." }
        }
    }

    /**
     * Adds [spec] as [register] does, owned by [scope]: closing the handle, or the scope, removes its
     * name and aliases again. A label taken by another command throws, and nothing is added.
     */
    @SculkExperimental
    public fun register(spec: CommandSpec, scope: SculkScope): SculkHandle {
        val labels = listOf(spec.name) + spec.aliases
        val added = labels.filter { byLabel[it] !== spec }
        try {
            register(spec)
        } catch (taken: IllegalStateException) {
            added.forEach { byLabel.remove(it, spec) }
            throw taken
        }
        return scope.resources.ownedHandle { labels.forEach { byLabel.remove(it, spec) } }
    }

    /** Parses and runs [input] for [source], answering the sender as a server would, and returns the outcome. */
    public suspend fun execute(source: CommandSource, input: String): CommandResult {
        val result = run(source, input.removePrefix("/"))
        result.message(text, messages.of(source))?.let(source.audience::sendMessage)
        return result
    }

    private suspend fun run(source: CommandSource, input: String): CommandResult {
        val reader = CommandReader(input)
        val typed = reader.readWord()
        // Registered labels are lower case, so lowercasing the typed one matches it without regard to case.
        val label = if (labelCase == LabelCase.IGNORE_CASE) typed.lowercase(Locale.ROOT) else typed
        val spec = byLabel[label]?.takeIf { it.root.requirement.test(source) }
            ?: return CommandResult.UnknownCommand(input, 0, closestWord(label, labels(source))?.let { replaceWord(input, 0, it) })
        return when (val match = match(spec.root, reader, source, LinkedHashMap())) {
            is Match.Complete -> match.executor.run(
                CommandContext(source, input, label, match.values, text, messages.of(source), clock),
                errors,
            )

            is Match.Incomplete -> CommandResult.Incomplete(usage(spec, source).firstOrNull() ?: "/$label")

            is Match.Invalid ->
                CommandResult.InvalidArgument(match.argument, match.failure.expected, match.failure.received, input, match.position)

            is Match.Unknown -> {
                val typed = CommandReader(input, match.position).readWord()
                val closest = closestWord(typed, match.node?.let { words(it, source) }.orEmpty())
                CommandResult.UnknownCommand(input, match.position, closest?.let { replaceWord(input, match.position, it) })
            }
        }
    }

    // Worked out only for input that fails: a command that runs never pays for the suggestion.
    private fun words(node: CommandNode, source: CommandSource): List<String> = node.children.filterIsInstance<CommandNode.Literal>()
        .filter { it.requirement.test(source) }
        .flatMap { listOf(it.name) + it.aliases }

    /** The labels [source] may use. */
    private fun labels(source: CommandSource): Set<String> = byLabel.filterValues { it.root.requirement.test(source) }.keys

    /** The completions for the last word of [input], as the client would list them. */
    public suspend fun suggest(source: CommandSource, input: String): List<String> = suggestions(source, input).map { it.text }

    /**
     * The completions for the last word of [input] with their tooltips, sorted as the client sorts
     * them. Suggestion providers run in the calling coroutine.
     */
    public suspend fun suggestions(source: CommandSource, input: String): List<Suggestion> {
        val typed = input.removePrefix("/")
        val offered = if (' ' !in typed) {
            byLabel.filter { (label, spec) -> label.startsWith(typed.lowercase()) && spec.root.requirement.test(source) }
                .keys.map { Suggestion(it) }
        } else {
            val spec = byLabel[typed.substringBefore(' ').lowercase()]?.takeIf { it.root.requirement.test(source) } ?: return emptyList()
            completions(spec.root, CommandReader(typed, typed.indexOf(' ')), source)
        }
        return offered.distinctBy { it.text }.sortedWith(compareBy(String.CASE_INSENSITIVE_ORDER) { it.text })
    }

    private suspend fun completions(node: CommandNode, reader: CommandReader, source: CommandSource): List<Suggestion> {
        if (!reader.skipSeparator()) return emptyList()
        val start = reader.cursor
        val partial = reader.remaining
        return node.routes.filter { it.requirement.test(source) }.flatMap { child ->
            reader.reset(start)
            val quoted = reader.atQuote()
            val token = read(child, reader) ?: return@flatMap emptyList()
            when {
                !reader.canRead -> offers(child, partial, source, reader.input)

                child is CommandNode.Literal && child.matches(token) -> completions(child, reader, source)

                child is CommandNode.Argument<*> && parse(
                    child,
                    token,
                    quoted,
                    source,
                ) is SculkResult.Success -> completions(child, reader, source)

                else -> emptyList()
            }
        }
    }

    private suspend fun offers(node: CommandNode, partial: String, source: CommandSource, input: String): List<Suggestion> = when (node) {
        is CommandNode.Literal -> (listOf(node.name) + node.aliases).filter { it.startsWith(partial.lowercase()) }.map { Suggestion(it) }

        is CommandNode.Argument<*> -> {
            val suggestions = Suggestions(source, partial, input, text)
            val provider = node.suggestions
            when {
                provider != null -> provider.suggest(suggestions)
                node.type.checkedByClient() -> node.type.suggest(suggestions)
                else -> suggestOrExplain(node.name, node.type, suggestions, messages.of(source))
            }
            suggestions.offered
        }
    }

    /** One line per runnable path that [source] may use; see [CommandSpec.usage]. */
    public fun usage(spec: CommandSpec, source: CommandSource): List<String> = spec.usage(source)

    /**
     * Reads input below [node] into [values], which holds what the path so far parsed. A branch that does not complete takes
     * its own value out again, so one map serves the whole walk and the complete match hands it on.
     */
    private fun match(
        node: CommandNode,
        reader: CommandReader,
        source: CommandSource,
        values: MutableMap<ArgumentDeclaration, Any?>,
    ): Match {
        if (!reader.canRead) {
            val executor = node.executor ?: return Match.Incomplete(reader.cursor)
            return Match.Complete(executor, values)
        }
        if (!reader.skipSeparator()) return Match.Unknown(reader.cursor, null)
        val start = reader.cursor
        var best: Match = Match.Unknown(start, node)
        for (child in node.parseOrder) {
            if (!child.requirement.test(source)) continue
            reader.reset(start)
            val quoted = reader.atQuote()
            val token = read(child, reader) ?: continue
            val next = when (child) {
                is CommandNode.Literal -> if (child.matches(token)) {
                    match(child, reader, source, values)
                } else {
                    continue
                }

                is CommandNode.Argument<*> -> when (val parsed = parse(child, token, quoted, source)) {
                    is SculkResult.Success -> {
                        val declaration = child.handle.declaration
                        val previous = values.put(declaration, parsed.value)
                        match(child, reader, source, values).also {
                            if (it !is Match.Complete) {
                                if (previous == null) values.remove(declaration) else values[declaration] = previous
                            }
                        }
                    }

                    is SculkFailure.InvalidInput -> Match.Invalid(start, child.name, parsed)

                    is SculkFailure -> Match.Invalid(
                        start,
                        child.name,
                        SculkFailure.InvalidInput("argument", child.type.expected, "'$token'"),
                    )
                }
            }
            if (next is Match.Complete) return next
            if (next.position >= best.position) best = next
        }
        return best
    }

    /** The text [node] would consume at the cursor, or null when it cannot (an unclosed quote). */
    private fun read(node: CommandNode, reader: CommandReader): String? = when (node) {
        is CommandNode.Literal -> reader.readWord()

        is CommandNode.Argument<*> -> when (node.type.shape) {
            ArgumentShape.WORD -> reader.readWord()
            ArgumentShape.QUOTABLE -> reader.readQuotable()
            ArgumentShape.GREEDY -> reader.readRest()
        }
    }

    /**
     * Parses [token] as a server would. A platform reads a word, and the unquoted form of a quotable
     * string, with Brigadier's unquoted reader, which stops at any character outside `A-Z a-z 0-9 _ - . +`.
     */
    private fun parse(node: CommandNode.Argument<*>, token: String, quoted: Boolean, source: CommandSource): SculkResult<Any> {
        val type = node.type
        val unquoted = type.shape == ArgumentShape.WORD || (type.shape == ArgumentShape.QUOTABLE && !quoted)
        if (unquoted && !type.readsNatively() && !token.all(::isUnquotedChar)) {
            return SculkFailure.InvalidInput("argument", "${type.expected}, using only letters, digits and _ - . +", "'$token'")
        }
        return type.parse(token, source)
    }

    // Paper reads keys natively, `minecraft:stone` included; Velocity's word refuses the colon (see KeyArgument).
    private fun ArgumentType<*>.readsNatively(): Boolean = this is NativeArgument || this is BuiltinArgument.KeyArgument

    private fun CommandReader.atQuote(): Boolean = canRead && (peek() == '"' || peek() == '\'')

    private sealed class Match(val position: Int) {
        class Complete(val executor: CommandExecutor, val values: Map<ArgumentDeclaration, Any?>) : Match(Int.MAX_VALUE)

        class Incomplete(position: Int) : Match(position)

        class Invalid(position: Int, val argument: String, val failure: SculkFailure.InvalidInput) : Match(position)

        /** Nothing reads the input at [position]; the literals of [node] are what the sender could have meant there. */
        class Unknown(position: Int, val node: CommandNode?) : Match(position)
    }
}

/** What happened when a command ran. Every outcome except [Success] has a message for the sender. */
@SculkStable
public sealed class CommandResult {
    /** What the sender is told, rendered with [text] from [messages]; null when there is nothing to say. */
    public abstract fun message(text: Text, messages: CommandMessages): Component?

    /** The executor ran to the end; the sender is told nothing. */
    @SculkStable
    public data object Success : CommandResult() {
        override fun message(text: Text, messages: CommandMessages): Component? = null
    }

    /** The executor stopped with [CommandContext.fail]. */
    @SculkStable
    public class Failed(public val reason: Component) : CommandResult() {
        override fun message(text: Text, messages: CommandMessages): Component = reason
    }

    /**
     * Nothing reads [input] from [position]: a label nobody registered, at 0, or a word no branch
     * takes. [didYouMean] is the input with that word replaced by the nearest one the sender may use.
     */
    @SculkStable
    public class UnknownCommand(public val input: String, public val position: Int = 0, public val didYouMean: String? = null) :
        CommandResult() {
        override fun message(text: Text, messages: CommandMessages): Component = lines(
            text.render(messages.unknownCommand),
            if (position > 0) errorContext(input, position, text, messages) else null,
            didYouMean?.let { didYouMean(it, text, messages) },
        )
    }

    /** Input ended where nothing runs; [usage] is the first runnable form. */
    @SculkStable
    public class Incomplete(public val usage: String) : CommandResult() {
        override fun message(text: Text, messages: CommandMessages): Component = text.render(messages.incompleteCommand, "usage" to usage)
    }

    /** [argument] refused what the sender wrote; with [input], [position] is where the refused text starts, -1 when unknown. */
    @SculkStable
    public class InvalidArgument(
        public val argument: String,
        public val expected: String,
        public val found: String,
        public val input: String = "",
        public val position: Int = -1,
    ) : CommandResult() {
        override fun message(text: Text, messages: CommandMessages): Component = lines(
            text.render(messages.invalidArgument, "argument" to "<$argument>", "expected" to expected, "found" to found),
            if (position >= 0) errorContext(input, position, text, messages) else null,
        )
    }

    /** The command has no body for the sender's kind; [accepts] is who may run it. */
    @SculkStable
    public class WrongSender(accepts: Set<SenderKind>) : CommandResult() {
        public val accepts: Set<SenderKind> = accepts.toSet()

        override fun message(text: Text, messages: CommandMessages): Component = when {
            accepts == setOf(SenderKind.PLAYER) -> text.render(messages.playersOnly)
            accepts.isNotEmpty() && accepts.all { it == SenderKind.CONSOLE || it == SenderKind.REMOTE } -> text.render(messages.consoleOnly)
            else -> text.render(messages.wrongSender, "senders" to accepts.joinToString(" and ") { it.describe() })
        }

        override fun equals(other: Any?): Boolean = other is WrongSender && other.accepts == accepts

        override fun hashCode(): Int = accepts.hashCode()

        override fun toString(): String = "WrongSender($accepts)"
    }

    private companion object {
        fun lines(first: Component, vararg more: Component?): Component =
            more.filterNotNull().fold(first) { message, line -> message.append(Component.newline()).append(line) }
    }

    /** The executor threw [cause], and an `onError` handler answered the sender. */
    @SculkStable
    public class Handled(public val cause: Exception) : CommandResult() {
        override fun message(text: Text, messages: CommandMessages): Component? = null
    }

    /** The executor threw; the sender saw a generic message, and [cause] belongs in the log. */
    @SculkStable
    public class Error(public val cause: Exception) : CommandResult() {
        override fun message(text: Text, messages: CommandMessages): Component = text.render(messages.internalError)
    }
}
