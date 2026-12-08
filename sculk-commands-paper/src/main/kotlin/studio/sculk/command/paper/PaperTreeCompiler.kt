package studio.sculk.command.paper

import com.mojang.brigadier.Message
import com.mojang.brigadier.arguments.BoolArgumentType
import com.mojang.brigadier.arguments.DoubleArgumentType
import com.mojang.brigadier.arguments.IntegerArgumentType
import com.mojang.brigadier.arguments.LongArgumentType
import com.mojang.brigadier.arguments.StringArgumentType
import com.mojang.brigadier.builder.ArgumentBuilder
import com.mojang.brigadier.context.CommandContext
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
import studio.sculk.command.Suggestion
import studio.sculk.command.SuggestionProvider
import studio.sculk.text.Text
import java.util.concurrent.CompletableFuture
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
    private val execute: (CommandExecutor, List<CommandNode.Argument<*>>, CommandContext<CommandSourceStack>) -> Int,
) {
    fun compile(spec: CommandSpec): LiteralCommandNode<CommandSourceStack> {
        @Suppress("UNCHECKED_CAST")
        return compileNode(spec.root, emptyList()).build() as LiteralCommandNode<CommandSourceStack>
    }

    /** A literal's aliases become sibling literals with the same subtree, which is how Brigadier spells an alias. */
    private fun compileWithAliases(node: CommandNode, path: List<CommandNode.Argument<*>>): List<ArgumentBuilder<CommandSourceStack, *>> =
        if (node is CommandNode.Literal) {
            (listOf(node.name) + node.aliases).map { word -> compileNode(node, path, word) }
        } else {
            listOf(compileNode(node, path))
        }

    private fun compileNode(
        node: CommandNode,
        path: List<CommandNode.Argument<*>>,
        word: String = node.name,
    ): ArgumentBuilder<CommandSourceStack, *> {
        val here = if (node is CommandNode.Argument<*>) path + node else path
        val builder = when (node) {
            is CommandNode.Literal -> Commands.literal(word)

            is CommandNode.Argument<*> -> Commands.argument(node.name, nativeType(node)).also { argument ->
                node.suggestions?.let { provider -> argument.suggests { context, suggestions -> suggest(provider, context, suggestions) } }
            }
        }
        val requirement = node.requirement
        builder.requires { stack -> requirement.test(PaperCommandSource(stack)) }
        node.executor?.let { executor -> builder.executes { context -> execute(executor, here, context) } }
        node.children.forEach { child -> compileWithAliases(child, here).forEach(builder::then) }
        return builder
    }

    private fun nativeType(node: CommandNode.Argument<*>): com.mojang.brigadier.arguments.ArgumentType<*> = when (val type = node.type) {
        is PaperArgument<*, *> -> type.native

        is BuiltinArgument.BooleanArgument -> BoolArgumentType.bool()

        is BuiltinArgument.IntegerArgument -> IntegerArgumentType.integer(type.min, type.max)

        is BuiltinArgument.LongArgument -> LongArgumentType.longArg(type.min, type.max)

        is BuiltinArgument.DoubleArgument -> DoubleArgumentType.doubleArg(type.min, type.max)

        is BuiltinArgument.StringArgument -> if (type.maxLength == Int.MAX_VALUE &&
            type.pattern == null
        ) {
            stringType(type.shape)
        } else {
            Converted(node.name, type)
        }

        is BuiltinArgument.UuidArgument -> ArgumentTypes.uuid()

        is BuiltinArgument.KeyArgument -> ArgumentTypes.key()

        else -> Converted(node.name, type)
    }

    private fun suggest(
        provider: SuggestionProvider,
        context: CommandContext<CommandSourceStack>,
        builder: SuggestionsBuilder,
    ): CompletableFuture<Suggestions> {
        val suggestions = SculkSuggestions.of(PaperCommandSource(context.source), builder.remaining, builder.input, text)
        return provide(provider, suggestions).thenApply { offered -> builder.offer(offered) }
    }

    private fun SuggestionsBuilder.offer(offered: List<Suggestion>): Suggestions {
        offered.forEach { suggestion ->
            val tooltip = suggestion.tooltip
            if (tooltip == null) suggest(suggestion.text) else suggest(suggestion.text, toMessage(tooltip))
        }
        return build()
    }

    /**
     * A Sculk argument type carried as a string: the client sees a plain string, the server converts
     * it with the type's own rules, and a failure reaches the player as a normal syntax error.
     */
    private inner class Converted<T : Any>(private val name: String, private val type: ArgumentType<T>) :
        CustomArgumentType.Converted<T, String> {
        override fun getNativeType(): com.mojang.brigadier.arguments.ArgumentType<String> = stringType(type.shape)

        override fun convert(nativeType: String): T = throw invalid("${type.expected}, read with a sender", "'$nativeType'")

        override fun <S : Any> convert(nativeType: String, source: S): T =
            when (val parsed = type.parse(nativeType, PaperCommandSource(source as CommandSourceStack))) {
                is SculkResult.Success -> parsed.value
                is SculkFailure.InvalidInput -> throw invalid(parsed.expected, parsed.received)
                is SculkFailure -> throw invalid(type.expected, "'$nativeType'")
            }

        override fun <S : Any> listSuggestions(context: CommandContext<S>, builder: SuggestionsBuilder): CompletableFuture<Suggestions> {
            val stack = context.source as? CommandSourceStack ?: return builder.buildFuture()
            val suggestions = SculkSuggestions.of(PaperCommandSource(stack), builder.remaining, builder.input, text)
            type.suggest(suggestions)
            return CompletableFuture.completedFuture(builder.offer(suggestions.offered))
        }

        // The same message CommandDispatcher gives, so a localised template reaches Paper's syntax errors too.
        private fun invalid(expected: String, found: String): CommandSyntaxException =
            SimpleCommandExceptionType(toMessage(CommandResult.InvalidArgument(name, expected, found).message(text, messages))).create()
    }
}

private fun stringType(shape: ArgumentShape): StringArgumentType = when (shape) {
    ArgumentShape.WORD -> StringArgumentType.word()
    ArgumentShape.QUOTABLE -> StringArgumentType.string()
    ArgumentShape.GREEDY -> StringArgumentType.greedyString()
}
