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
import com.velocitypowered.api.command.BrigadierCommand
import studio.sculk.command.ArgumentShape
import studio.sculk.command.ArgumentType
import studio.sculk.command.BuiltinArgument
import studio.sculk.command.CommandExecutor
import studio.sculk.command.CommandNode
import studio.sculk.command.CommandSource
import studio.sculk.command.CommandSpec
import com.mojang.brigadier.arguments.ArgumentType as BrigadierType
import com.velocitypowered.api.command.CommandSource as VelocitySource

/** Compiles a spec into a Velocity Brigadier tree, one node per spec node, each with that node's requirement; [execute] runs an executor. */
internal class VelocityTreeCompiler(
    private val sourceOf: (VelocitySource) -> CommandSource,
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
        return builder.suggests { context, suggestions ->
            val source = sourceOf(context.source)
            val offered = node.suggestions?.suggest(suggestions.remaining, source) ?: node.type.suggest(suggestions.remaining, source)
            offered.forEach(suggestions::suggest)
            suggestions.buildFuture()
        }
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
