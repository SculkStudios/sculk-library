package studio.sculk.command

import studio.sculk.SculkFailure
import studio.sculk.SculkResult
import studio.sculk.annotation.SculkInternal

/** What an input leads to: [executor] with the values of the arguments on its [path], in order, or the [refusal] when it is null. */
@SculkInternal
public class CommandReading internal constructor(
    public val executor: CommandExecutor?,
    public val path: Map<CommandNode.Argument<*>, Any>,
    public val refusal: CommandResult?,
)

/**
 * Reads input against a command's tree as [CommandDispatcher] does, trying each route until one completes. A platform
 * whose own tree cannot tell two routes apart, because it carries both as text, asks this which one was meant.
 */
@SculkInternal
public object CommandMatcher {
    /** Reads [input], without its slash, as the arguments of [spec] for [source]; the first word is the label it was run as. */
    public fun read(spec: CommandSpec, input: String, source: CommandSource): CommandReading {
        val reader = CommandReader(input)
        val label = reader.readWord()
        return when (val match = match(spec.root, reader, source, LinkedHashMap())) {
            is Match.Complete -> CommandReading(match.executor, match.path, null)

            is Match.Incomplete -> refused(CommandResult.Incomplete(spec.usage(source).firstOrNull() ?: "/$label"))

            is Match.Invalid -> refused(
                CommandResult.InvalidArgument(match.argument, match.failure.expected, match.failure.received, input, match.position),
            )

            is Match.Unknown -> {
                val typed = CommandReader(input, match.position).readWord()
                val closest = closestWord(typed, match.node?.let { words(it, source) }.orEmpty())
                refused(CommandResult.UnknownCommand(input, match.position, closest?.let { replaceWord(input, match.position, it) }))
            }
        }
    }

    private fun refused(result: CommandResult) = CommandReading(null, emptyMap(), result)

    // Worked out only for input that fails: a command that runs never pays for the suggestion.
    private fun words(node: CommandNode, source: CommandSource): List<String> = node.children.filterIsInstance<CommandNode.Literal>()
        .filter { it.requirement.test(source) }
        .flatMap { listOf(it.name) + it.aliases }

    /**
     * Reads input below [node] into [path], which holds what the route so far parsed. A branch that does not complete takes
     * its own value out again, so one map serves the whole walk and the complete match hands it on.
     */
    private fun match(
        node: CommandNode,
        reader: CommandReader,
        source: CommandSource,
        path: LinkedHashMap<CommandNode.Argument<*>, Any>,
    ): Match {
        if (!reader.canRead) {
            val executor = node.executor ?: return Match.Incomplete(reader.cursor)
            return Match.Complete(executor, path)
        }
        if (!reader.skipSeparator()) return Match.Unknown(reader.cursor, null)
        val start = reader.cursor
        var best: Match = Match.Unknown(start, node)
        for (child in routes(node, reader, source)) {
            if (!child.requirement.test(source)) continue
            reader.reset(start)
            val quoted = atQuote(reader)
            val token = read(child, reader) ?: continue
            val next = when (child) {
                is CommandNode.Literal -> if (child.matches(token)) {
                    match(child, reader, source, path)
                } else {
                    continue
                }

                is CommandNode.Argument<*> -> when (val parsed = parse(child, token, quoted, source)) {
                    is SculkResult.Success -> {
                        path[child] = parsed.value
                        match(child, reader, source, path).also { if (it !is Match.Complete) path.remove(child) }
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

    /** The routes to try: the flags alone where one of them is written, so a mistake in it is never read as another argument. */
    private fun routes(node: CommandNode, reader: CommandReader, source: CommandSource): List<CommandNode> {
        val flags = node.flags ?: return node.parseOrder
        val opened = (flags.type as? FlagsArgument)?.opens(reader.remaining) == true && flags.requirement.test(source)
        return if (opened) listOf(flags) else node.parseOrder
    }

    /** The text [node] would consume at the cursor, or null when it cannot (an unclosed quote). */
    internal fun read(node: CommandNode, reader: CommandReader): String? = when (node) {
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
    internal fun parse(node: CommandNode.Argument<*>, token: String, quoted: Boolean, source: CommandSource): SculkResult<Any> {
        val type = node.type
        val unquoted = type.shape == ArgumentShape.WORD || (type.shape == ArgumentShape.QUOTABLE && !quoted)
        if (unquoted && !type.readsNatively() && !token.all(::isUnquotedChar)) {
            return SculkFailure.InvalidInput("argument", "${type.expected}, using only letters, digits and _ - . +", "'$token'")
        }
        return type.parse(token, source)
    }

    // Paper reads keys natively, `minecraft:stone` included; Velocity's word refuses the colon (see KeyArgument).
    private fun ArgumentType<*>.readsNatively(): Boolean = this is NativeArgument || this is BuiltinArgument.KeyArgument

    internal fun atQuote(reader: CommandReader): Boolean = reader.canRead && (reader.peek() == '"' || reader.peek() == '\'')

    private sealed class Match(val position: Int) {
        class Complete(val executor: CommandExecutor, val path: Map<CommandNode.Argument<*>, Any>) : Match(Int.MAX_VALUE)

        class Incomplete(position: Int) : Match(position)

        class Invalid(position: Int, val argument: String, val failure: SculkFailure.InvalidInput) : Match(position)

        /** Nothing reads the input at [position]; the literals of [node] are what the sender could have meant there. */
        class Unknown(position: Int, val node: CommandNode?) : Match(position)
    }
}
