package studio.sculk.command.paper.adapter

import io.papermc.paper.command.brigadier.argument.ArgumentTypes
import io.papermc.paper.command.brigadier.argument.AxisSet
import io.papermc.paper.command.brigadier.argument.predicate.BlockInWorldPredicate
import io.papermc.paper.command.brigadier.argument.resolvers.AngleResolver
import io.papermc.paper.command.brigadier.argument.resolvers.ColumnBlockPositionResolver
import io.papermc.paper.command.brigadier.argument.resolvers.ColumnFinePositionResolver
import net.kyori.adventure.text.format.TextColor
import org.bukkit.Axis
import studio.sculk.command.paper.BlockColumn
import studio.sculk.command.paper.BlockPredicate
import studio.sculk.command.paper.Column
import studio.sculk.command.paper.NewerArgumentAdapter
import studio.sculk.command.paper.NewerArgumentType

/** Paper 1.21.11 and later: column positions, angles, axes, hex colours and block predicates. Instantiated by name only. */
internal class PaperNewerArgumentAdapter : NewerArgumentAdapter {
    override fun blockColumn(): NewerArgumentType<BlockColumn> = NewerArgumentType(ArgumentTypes.columnBlockPosition()) { raw, stack ->
        val column = (raw as ColumnBlockPositionResolver).resolve(stack)
        BlockColumn(column.blockX(), column.blockZ())
    }

    override fun column(centerIntegers: Boolean): NewerArgumentType<Column> =
        NewerArgumentType(ArgumentTypes.columnFinePosition(centerIntegers)) { raw, stack ->
            val column = (raw as ColumnFinePositionResolver).resolve(stack)
            Column(column.x(), column.z())
        }

    override fun angle(): NewerArgumentType<Float> =
        NewerArgumentType(ArgumentTypes.angle()) { raw, stack -> (raw as AngleResolver).resolve(stack) }

    override fun axes(): NewerArgumentType<Set<Axis>> = NewerArgumentType(ArgumentTypes.axes()) { raw, _ -> (raw as AxisSet).toSet() }

    override fun hexColor(): NewerArgumentType<TextColor> = NewerArgumentType(ArgumentTypes.hexColor()) { raw, _ -> raw as TextColor }

    override fun blockPredicate(): NewerArgumentType<BlockPredicate> = NewerArgumentType(ArgumentTypes.blockInWorldPredicate()) { raw, _ ->
        val predicate = raw as BlockInWorldPredicate
        BlockPredicate { block -> predicate.testBlock(block, false).asBoolean() }
    }
}
