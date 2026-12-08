package studio.sculk.command.velocity

import com.mojang.brigadier.arguments.BoolArgumentType
import com.mojang.brigadier.arguments.DoubleArgumentType
import com.mojang.brigadier.arguments.IntegerArgumentType
import com.mojang.brigadier.arguments.LongArgumentType
import com.mojang.brigadier.arguments.StringArgumentType
import com.mojang.brigadier.builder.ArgumentBuilder
import com.mojang.brigadier.builder.LiteralArgumentBuilder
import com.mojang.brigadier.builder.RequiredArgumentBuilder
import com.mojang.brigadier.context.CommandContext
import com.mojang.brigadier.context.StringRange
import com.mojang.brigadier.suggestion.Suggestions
import com.mojang.brigadier.suggestion.SuggestionsBuilder
import com.velocitypowered.api.command.BrigadierCommand
import com.velocitypowered.api.command.VelocityBrigadierMessage
import studio.sculk.command.ArgumentShape
import studio.sculk.command.ArgumentType
import studio.sculk.command.BuiltinArgument
import studio.sculk.command.CommandExecutor
import studio.sculk.command.CommandMessages
import studio.sculk.command.CommandNode
import studio.sculk.command.CommandSource
import studio.sculk.command.CommandSpec
import studio.sculk.command.Suggestion
import studio.sculk.command.SuggestionProvider
import studio.sculk.command.compilesToLiterals
import studio.sculk.command.suggestOrExplain
import studio.sculk.text.Text
import java.util.concurrent.CompletableFuture
import com.mojang.brigadier.arguments.ArgumentType as BrigadierType
import com.mojang.brigadier.suggestion.Suggestion as BrigadierSuggestion
import com.velocitypowered.api.command.CommandSource as VelocitySource
import studio.sculk.command.Suggestions as SculkSuggestions

/**
 * Compiles a spec into a Velocity Brigadier tree, one node per spec node, each with that node's requirement; [execute] runs
 * an executor and [provide] a suggestion provider (by default none runs, for a tree compiled without a plugin scope). An
 * argument the client receives as a string explains a refused value as it is typed with [messages]' invalid-argument
 * template.
 */
internal class VelocityTreeCompiler(
    private val sourceOf: (VelocitySource) -> CommandSource,
    private val text: Text = Text.DEFAULT,
    private val messages: CommandMessages = CommandMessages.DEFAULT,
    private val provide: (SuggestionProvider, SculkSuggestions) -> CompletableFuture<List<Suggestion>> = { _, _ ->
        CompletableFuture.completedFuture(emptyList())
    },
    private val execute: (CommandExecutor, List<Bound>, CommandContext<VelocitySource>) -> Int,
) {
    fun compile(spec: CommandSpec): LiteralArgumentBuilder<VelocitySource> {
        // The root of a command spec is always a literal node.
        @Suppress("UNCHECKED_CAST")
        return compileNode(spec.root, emptyList()).single() as LiteralArgumentBuilder<VelocitySource>
    }

    /**
     * The Brigadier nodes for [node]: one per word for a literal and its aliases, which is how Brigadier spells an alias;
     * one per choice for a choice the client validates as literals; otherwise one argument node.
     */
    private fun compileNode(node: CommandNode, path: List<Bound>): List<ArgumentBuilder<VelocitySource, *>> = when (node) {
        is CommandNode.Literal -> (listOf(node.name) + node.aliases).map { word ->
            finish(BrigadierCommand.literalArgumentBuilder(word), node, path)
        }

        is CommandNode.Argument<*> -> {
            val type = node.type
            if (type is BuiltinArgument.ChoiceArgument<*> && type.compilesToLiterals) {
                type.choices.map { (word, value) -> finish(BrigadierCommand.literalArgumentBuilder(word), node, path + Bound(node, value)) }
            } else {
                listOf(finish(argumentBuilder(node), node, path + Bound(node, null)))
            }
        }
    }

    private fun finish(
        builder: ArgumentBuilder<VelocitySource, *>,
        node: CommandNode,
        here: List<Bound>,
    ): ArgumentBuilder<VelocitySource, *> {
        val requirement = node.requirement
        builder.requires { source -> requirement.test(sourceOf(source)) }
        node.executor?.let { executor -> builder.executes { context -> execute(executor, here, context) } }
        node.routes.forEach { child -> compileNode(child, here).forEach(builder::then) }
        return builder
    }

    private fun argumentBuilder(node: CommandNode.Argument<*>): RequiredArgumentBuilder<VelocitySource, *> {
        val builder = BrigadierCommand.requiredArgumentBuilder(node.name, nativeType(node.type))
        return builder.suggests { context, builder ->
            val suggestions = SculkSuggestions.of(sourceOf(context.source), builder.remaining, builder.input, text)
            val provider = node.suggestions
            val offered = when {
                provider != null -> provide(provider, suggestions)

                node.type.isNative -> {
                    node.type.suggest(suggestions)
                    CompletableFuture.completedFuture(suggestions.offered)
                }

                else -> {
                    suggestOrExplain(node.name, node.type, suggestions, messages.of(suggestions.source))
                    CompletableFuture.completedFuture(suggestions.offered)
                }
            }
            offered.thenApply { builder.offer(it) }
        }
    }

    // Built directly, not through suggest(), which drops a value equal to the typed text, as an explained refusal is.
    private fun SuggestionsBuilder.offer(offered: List<Suggestion>): Suggestions {
        if (offered.isEmpty()) return build()
        val range = StringRange.between(start, input.length)
        val entries = offered.map { BrigadierSuggestion(range, it.text, it.tooltip?.let(VelocityBrigadierMessage::tooltip)) }
        return Suggestions(range, entries.sortedWith { a, b -> a.compareToIgnoreCase(b) })
    }

    private val ArgumentType<*>.isNative: Boolean
        get() = this is BuiltinArgument.BooleanArgument ||
            this is BuiltinArgument.IntegerArgument ||
            this is BuiltinArgument.LongArgument ||
            this is BuiltinArgument.DoubleArgument ||
            (this is BuiltinArgument.StringArgument && maxLength == Int.MAX_VALUE && pattern == null)

    private fun nativeType(type: ArgumentType<*>): BrigadierType<*> = when (type) {
        is BuiltinArgument.BooleanArgument -> BoolArgumentType.bool()

        is BuiltinArgument.IntegerArgument -> IntegerArgumentType.integer(type.min, type.max)

        is BuiltinArgument.LongArgument -> LongArgumentType.longArg(type.min, type.max)

        is BuiltinArgument.DoubleArgument -> DoubleArgumentType.doubleArg(type.min, type.max)

        else -> when (type.shape) {
            ArgumentShape.WORD -> StringArgumentType.word()
            ArgumentShape.QUOTABLE -> StringArgumentType.string()
            ArgumentShape.GREEDY -> StringArgumentType.greedyString()
        }
    }
}

/**
 * An argument on the path to an executor. A choice compiled to literals has its [literal] value fixed by the word the
 * sender wrote; null means the value is read from the parsed context.
 */
internal class Bound(val node: CommandNode.Argument<*>, val literal: Any?)
