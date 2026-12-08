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
import com.mojang.brigadier.suggestion.Suggestions
import com.mojang.brigadier.suggestion.SuggestionsBuilder
import com.velocitypowered.api.command.BrigadierCommand
import com.velocitypowered.api.command.VelocityBrigadierMessage
import studio.sculk.command.ArgumentShape
import studio.sculk.command.ArgumentType
import studio.sculk.command.BuiltinArgument
import studio.sculk.command.CommandExecutor
import studio.sculk.command.CommandNode
import studio.sculk.command.CommandSource
import studio.sculk.command.CommandSpec
import studio.sculk.command.Suggestion
import studio.sculk.command.SuggestionProvider
import studio.sculk.text.Text
import java.util.concurrent.CompletableFuture
import com.mojang.brigadier.arguments.ArgumentType as BrigadierType
import com.velocitypowered.api.command.CommandSource as VelocitySource
import studio.sculk.command.Suggestions as SculkSuggestions

/**
 * Compiles a spec into a Velocity Brigadier tree, one node per spec node, each with that node's requirement; [execute] runs
 * an executor and [provide] a suggestion provider (by default none runs, for a tree compiled without a plugin scope).
 */
internal class VelocityTreeCompiler(
    private val sourceOf: (VelocitySource) -> CommandSource,
    private val text: Text = Text.DEFAULT,
    private val provide: (SuggestionProvider, SculkSuggestions) -> CompletableFuture<List<Suggestion>> = { _, _ ->
        CompletableFuture.completedFuture(emptyList())
    },
    private val execute: (CommandExecutor, List<CommandNode.Argument<*>>, CommandContext<VelocitySource>) -> Int,
) {
    fun compile(spec: CommandSpec): LiteralArgumentBuilder<VelocitySource> {
        @Suppress("UNCHECKED_CAST")
        return compileNode(spec.root, emptyList()) as LiteralArgumentBuilder<VelocitySource>
    }

    /** A literal's aliases become sibling literals with the same subtree, which is how Brigadier spells an alias. */
    private fun compileWithAliases(node: CommandNode, path: List<CommandNode.Argument<*>>): List<ArgumentBuilder<VelocitySource, *>> =
        if (node is CommandNode.Literal) {
            (listOf(node.name) + node.aliases).map { word -> compileNode(node, path, word) }
        } else {
            listOf(compileNode(node, path))
        }

    private fun compileNode(
        node: CommandNode,
        path: List<CommandNode.Argument<*>>,
        word: String = node.name,
    ): ArgumentBuilder<VelocitySource, *> {
        val here = if (node is CommandNode.Argument<*>) path + node else path
        val builder: ArgumentBuilder<VelocitySource, *> = when (node) {
            is CommandNode.Literal -> BrigadierCommand.literalArgumentBuilder(word)
            is CommandNode.Argument<*> -> argumentBuilder(node)
        }
        val requirement = node.requirement
        builder.requires { source -> requirement.test(sourceOf(source)) }
        node.executor?.let { executor -> builder.executes { context -> execute(executor, here, context) } }
        node.children.forEach { child -> compileWithAliases(child, here).forEach(builder::then) }
        return builder
    }

    private fun argumentBuilder(node: CommandNode.Argument<*>): RequiredArgumentBuilder<VelocitySource, *> {
        val builder = BrigadierCommand.requiredArgumentBuilder(node.name, nativeType(node.type))
        return builder.suggests { context, builder ->
            val suggestions = SculkSuggestions.of(sourceOf(context.source), builder.remaining, builder.input, text)
            val provider = node.suggestions
            val offered = if (provider != null) {
                provide(provider, suggestions)
            } else {
                node.type.suggest(suggestions)
                CompletableFuture.completedFuture(suggestions.offered)
            }
            offered.thenApply { builder.offer(it) }
        }
    }

    private fun SuggestionsBuilder.offer(offered: List<Suggestion>): Suggestions {
        offered.forEach { suggestion ->
            val tooltip = suggestion.tooltip
            if (tooltip == null) suggest(suggestion.text) else suggest(suggestion.text, VelocityBrigadierMessage.tooltip(tooltip))
        }
        return build()
    }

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
