package studio.sculk.command.paper

import com.mojang.brigadier.Message
import com.mojang.brigadier.StringReader
import com.mojang.brigadier.arguments.BoolArgumentType
import com.mojang.brigadier.arguments.DoubleArgumentType
import com.mojang.brigadier.arguments.IntegerArgumentType
import com.mojang.brigadier.arguments.LongArgumentType
import com.mojang.brigadier.arguments.StringArgumentType
import com.mojang.brigadier.builder.ArgumentBuilder
import com.mojang.brigadier.context.CommandContext
import com.mojang.brigadier.context.StringRange
import com.mojang.brigadier.exceptions.CommandSyntaxException
import com.mojang.brigadier.exceptions.SimpleCommandExceptionType
import com.mojang.brigadier.suggestion.Suggestions
import com.mojang.brigadier.suggestion.SuggestionsBuilder
import com.mojang.brigadier.tree.LiteralCommandNode
import io.papermc.paper.command.brigadier.CommandSourceStack
import io.papermc.paper.command.brigadier.Commands
import io.papermc.paper.command.brigadier.MessageComponentSerializer
import io.papermc.paper.command.brigadier.argument.ArgumentTypes
import io.papermc.paper.command.brigadier.argument.CustomArgumentType
import net.kyori.adventure.text.Component
import studio.sculk.SculkFailure
import studio.sculk.SculkResult
import studio.sculk.command.ArgumentShape
import studio.sculk.command.ArgumentType
import studio.sculk.command.BuiltinArgument
import studio.sculk.command.CommandExecutor
import studio.sculk.command.CommandMessages
import studio.sculk.command.CommandNode
import studio.sculk.command.CommandResult
import studio.sculk.command.CommandSpec
import studio.sculk.command.FlagsArgument
import studio.sculk.command.Suggestion
import studio.sculk.command.SuggestionProvider
import studio.sculk.command.compilesToLiterals
import studio.sculk.command.suggestOrExplain
import studio.sculk.text.Text
import java.lang.reflect.Method
import java.util.Optional
import java.util.concurrent.CompletableFuture
import java.util.concurrent.ConcurrentHashMap
import com.mojang.brigadier.suggestion.Suggestion as BrigadierSuggestion
import studio.sculk.command.Suggestions as SculkSuggestions

/**
 * Compiles a spec into Paper's Brigadier tree, one node per spec node, each with that node's requirement; [execute] runs an
 * executor and [provide] runs a suggestion provider (by default none runs, for a tree compiled without a plugin scope).
 * An argument Paper cannot read natively fails with [messages]'
 * invalid-argument template, rendered with [text] and turned into a Brigadier message by [toMessage], which also carries
 * suggestion tooltips.
 */
internal class PaperTreeCompiler(
    private val text: Text = Text.DEFAULT,
    private val messages: CommandMessages = CommandMessages.DEFAULT,
    private val toMessage: (Component) -> Message = { MessageComponentSerializer.message().serialize(it) },
    private val provide: (SuggestionProvider, SculkSuggestions) -> CompletableFuture<List<Suggestion>> = { _, _ ->
        CompletableFuture.completedFuture(emptyList())
    },
    private val execute: (CommandExecutor, List<Bound>, CommandContext<CommandSourceStack>) -> Int,
) {
    fun compile(spec: CommandSpec): LiteralCommandNode<CommandSourceStack> {
        // The root of a command spec is always a literal node.
        @Suppress("UNCHECKED_CAST")
        return compileNode(spec.root, null, emptyList()).single().build() as LiteralCommandNode<CommandSourceStack>
    }

    /**
     * The Brigadier nodes for [node]: one per word for a literal and its aliases, which is how Brigadier spells an alias;
     * one per choice for a choice the client validates as literals; otherwise one argument node.
     */
    private fun compileNode(node: CommandNode, parent: CommandNode?, path: List<Bound>): List<ArgumentBuilder<CommandSourceStack, *>> =
        when (node) {
            is CommandNode.Literal -> (listOf(node.name) + node.aliases).map { word -> finish(Commands.literal(word), node, path) }

            is CommandNode.Argument<*> -> {
                val type = node.type
                if (type is BuiltinArgument.ChoiceArgument<*> && type.compilesToLiterals) {
                    (parent?.wordsOf(node) ?: type.choices).map { (word, value) ->
                        finish(Commands.literal(word), node, path + Bound(node, value))
                    }
                } else {
                    val argument = Commands.argument(node.name, nativeType(node))
                    node.suggestions?.let { provider ->
                        argument.suggests { context, suggestions -> suggest(provider, node, context, suggestions) }
                    }
                    listOf(finish(argument, node, path + Bound(node, null, parent?.flags)))
                }
            }
        }

    private fun finish(
        builder: ArgumentBuilder<CommandSourceStack, *>,
        node: CommandNode,
        here: List<Bound>,
    ): ArgumentBuilder<CommandSourceStack, *> {
        val requirement = node.requirement
        builder.requires(Feedback.requires(requirement))
        node.executor?.let { executor ->
            builder.executes { context ->
                refuseMisreadFlags(here, context)
                execute(executor, here, context)
            }
        }
        node.routes.forEach { child -> compileNode(child, node, here).forEach(builder::then) }
        return builder
    }

    /**
     * Refuses a flag with a mistake in it, such as `--amount many`, that a word in front of the flags read instead. Flags
     * without one never get here: their route comes first.
     */
    private fun refuseMisreadFlags(path: List<Bound>, context: CommandContext<CommandSourceStack>) {
        path.forEachIndexed { index, bound ->
            val flags = bound.flags?.takeIf { it !== bound.node } ?: return@forEachIndexed
            val type = flags.type as? FlagsArgument ?: return@forEachIndexed
            // Only arguments may follow an optional one, so from here on the path and the parsed nodes end together.
            val start = context.nodes[context.nodes.size - path.size + index].range.start
            val written = context.input.substring(start)
            val sender = PaperCommandSource(context.source)
            if (!type.opens(written) || !flags.requirement.test(sender)) return@forEachIndexed
            val refused = type.parse(written, sender) as? SculkFailure.InvalidInput ?: return@forEachIndexed
            val at = StringReader(context.input).apply { cursor = start }
            throw invalid(flags.name, refused.expected, refused.received, at, messages.of(sender))
        }
    }

    // The same message CommandDispatcher gives, so a localised template reaches Paper's syntax errors too.
    private fun invalid(
        name: String,
        expected: String,
        found: String,
        at: StringReader?,
        messages: CommandMessages,
    ): CommandSyntaxException {
        val refused = SimpleCommandExceptionType(toMessage(CommandResult.InvalidArgument(name, expected, found).message(text, messages)))
        return if (at == null) refused.create() else refused.createWithContext(at)
    }

    private fun nativeType(node: CommandNode.Argument<*>): com.mojang.brigadier.arguments.ArgumentType<*> = when (val type = node.type) {
        is PaperArgument<*, *> -> type.native

        is BuiltinArgument.BooleanArgument -> BoolArgumentType.bool()

        is BuiltinArgument.IntegerArgument -> IntegerArgumentType.integer(type.min, type.max)

        is BuiltinArgument.LongArgument -> LongArgumentType.longArg(type.min, type.max)

        is BuiltinArgument.DoubleArgument -> DoubleArgumentType.doubleArg(type.min, type.max)

        is BuiltinArgument.StringArgument -> if (type.maxLength == Int.MAX_VALUE && type.pattern == null) {
            stringType(type.shape)
        } else {
            Converted(node, type)
        }

        is BuiltinArgument.UuidArgument -> ArgumentTypes.uuid()

        is BuiltinArgument.KeyArgument -> ArgumentTypes.key()

        is OfflinePlayerArgument -> PlayerName(node, type)

        else -> Converted(node, type)
    }

    private fun suggest(
        provider: SuggestionProvider,
        node: CommandNode,
        context: CommandContext<CommandSourceStack>,
        builder: SuggestionsBuilder,
    ): CompletableFuture<Suggestions> {
        val sender = PaperCommandSource(context.source)
        // Brigadier asks every node at the cursor, those the sender may not use included.
        if (!node.requirement.test(sender)) return builder.buildFuture()
        val suggestions = SculkSuggestions.of(sender, builder.remaining, builder.input, text)
        return provide(provider, suggestions).thenApply { offered -> builder.offer(offered) }
    }

    // Built directly, not through suggest(), which drops a value equal to the typed text, as an explained refusal is.
    private fun SuggestionsBuilder.offer(offered: List<Suggestion>): Suggestions {
        if (offered.isEmpty()) return build()
        val range = StringRange.between(start, input.length)
        val entries = offered.map { BrigadierSuggestion(range, it.text, it.tooltip?.let(toMessage)) }
        return Suggestions(range, entries.sortedWith { a, b -> a.compareToIgnoreCase(b) })
    }

    /**
     * A player's name read as a plain word and kept as written: it is resolved once, when the command runs, so the parse
     * Brigadier repeats on every keystroke never looks anyone up.
     */
    private inner class PlayerName(private val node: CommandNode.Argument<*>, private val type: OfflinePlayerArgument) :
        CustomArgumentType.Converted<String, String> {
        override fun getNativeType(): com.mojang.brigadier.arguments.ArgumentType<String> = StringArgumentType.word()

        override fun convert(nativeType: String): String = nativeType

        override fun <S : Any> listSuggestions(context: CommandContext<S>, builder: SuggestionsBuilder): CompletableFuture<Suggestions> {
            val stack = context.source as? CommandSourceStack ?: return builder.buildFuture()
            val sender = PaperCommandSource(stack)
            if (!node.requirement.test(sender)) return builder.buildFuture()
            val suggestions = SculkSuggestions.of(sender, builder.remaining, builder.input, text)
            type.suggest(suggestions)
            return CompletableFuture.completedFuture(builder.offer(suggestions.offered))
        }
    }

    /**
     * A Sculk argument type carried as a string: the client sees a plain string, the server converts
     * it with the type's own rules, and a failure reaches the player as a normal syntax error.
     */
    private inner class Converted<T : Any>(private val node: CommandNode.Argument<*>, private val type: ArgumentType<T>) :
        CustomArgumentType.Converted<T, String> {
        override fun getNativeType(): com.mojang.brigadier.arguments.ArgumentType<String> = stringType(type.shape)

        override fun convert(nativeType: String): T =
            throw invalid(node.name, "${type.expected}, read with a sender", "'$nativeType'", null, messages)

        override fun <S : Any> convert(nativeType: String, source: S): T = read(nativeType, source, null)

        // The reader goes back to where the value starts, so the player's error carries vanilla's <--[HERE] marker there.
        override fun <S : Any> parse(reader: StringReader, source: S): T {
            val start = reader.cursor
            val written = getNativeType().parse(reader)
            return read(written, source, StringReader(reader).apply { cursor = start })
        }

        private fun <S : Any> read(written: String, source: S, at: StringReader?): T {
            val stack =
                commandSourceOf(source) ?: throw invalid(node.name, "${type.expected}, read with a sender", "'$written'", at, messages)
            val sender = PaperCommandSource(stack)
            return when (val parsed = type.parse(written, sender)) {
                is SculkResult.Success -> parsed.value
                is SculkFailure.InvalidInput -> throw invalid(node.name, parsed.expected, parsed.received, at, messages.of(sender))
                is SculkFailure -> throw invalid(node.name, type.expected, "'$written'", at, messages.of(sender))
            }
        }

        override fun <S : Any> listSuggestions(context: CommandContext<S>, builder: SuggestionsBuilder): CompletableFuture<Suggestions> {
            val stack = context.source as? CommandSourceStack ?: return builder.buildFuture()
            val sender = PaperCommandSource(stack)
            if (!node.requirement.test(sender)) return builder.buildFuture()
            val suggestions = SculkSuggestions.of(sender, builder.remaining, builder.input, text)
            suggestOrExplain(node.name, type, suggestions, messages.of(suggestions.source))
            return CompletableFuture.completedFuture(builder.offer(suggestions.offered))
        }
    }
}

/**
 * The sender behind a parse [source]. Up to 26.3 Paper parses with the `CommandSourceStack`; from 26.4 it parses with
 * Minecraft's `ParseContext`, whose `legacyCommandSourceStack()` is that stack. Null when neither is available.
 */
internal fun commandSourceOf(source: Any): CommandSourceStack? {
    if (source is CommandSourceStack) return source
    val accessor = LEGACY_STACK.computeIfAbsent(source.javaClass) { type ->
        Optional.ofNullable(runCatching { type.getMethod("legacyCommandSourceStack") }.getOrNull())
    }
    return accessor.map { it.invoke(source) as? CommandSourceStack }.orElse(null)
}

private val LEGACY_STACK = ConcurrentHashMap<Class<*>, Optional<Method>>()

/**
 * An argument on the path to an executor. A choice compiled to literals has its [literal] value fixed by the word the
 * sender wrote; null means the value is read from the parsed context. [flags] may be written in this argument's place.
 */
internal class Bound(val node: CommandNode.Argument<*>, val literal: Any?, val flags: CommandNode.Argument<*>? = null)

private fun stringType(shape: ArgumentShape): StringArgumentType = when (shape) {
    ArgumentShape.WORD -> StringArgumentType.word()
    ArgumentShape.QUOTABLE -> StringArgumentType.string()
    ArgumentShape.GREEDY -> StringArgumentType.greedyString()
}
