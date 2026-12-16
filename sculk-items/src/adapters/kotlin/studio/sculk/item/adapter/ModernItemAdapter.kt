package studio.sculk.item.adapter

import io.papermc.paper.datacomponent.DataComponentType
import io.papermc.paper.datacomponent.DataComponentTypes
import io.papermc.paper.datacomponent.item.TooltipDisplay
import org.bukkit.inventory.ItemStack
import studio.sculk.item.ItemAdapter
import studio.sculk.item.TooltipPart

/**
 * Paper 1.21.5 and later: one `TooltipDisplay` component hides the tooltip or named components, and
 * `UNBREAKABLE` carries no value. Instantiated by name only, after a probe found `TooltipDisplay`.
 */
internal class ModernItemAdapter : ItemAdapter {
    override fun unbreakable(stack: ItemStack) {
        stack.setData(DataComponentTypes.UNBREAKABLE)
    }

    override fun hide(
        stack: ItemStack,
        tooltip: Boolean,
        parts: Set<TooltipPart>,
        components: Set<DataComponentType>,
        splitLines: Boolean?,
        keepText: Boolean,
    ) {
        val hidden: MutableSet<DataComponentType> = parts.mapTo(LinkedHashSet()) { part ->
            when (part) {
                TooltipPart.ENCHANTMENTS -> DataComponentTypes.ENCHANTMENTS
                TooltipPart.ATTRIBUTES -> DataComponentTypes.ATTRIBUTE_MODIFIERS
                TooltipPart.UNBREAKABLE -> DataComponentTypes.UNBREAKABLE
                TooltipPart.DYED_COLOR -> DataComponentTypes.DYED_COLOR
            }
        }
        // A stack a spec was read from may already hide some; the spec adds to them.
        val current = stack.getData(DataComponentTypes.TOOLTIP_DISPLAY)
        current?.let { hidden += it.hiddenComponents() }
        if (keepText) hidden -= DataComponentTypes.LORE
        hidden += components
        val whole = tooltip || (!keepText && current?.hideTooltip() == true)
        val builder = TooltipDisplay.tooltipDisplay().hideTooltip(whole).hiddenComponents(hidden)
        // split_lines is 26.4 API, above this source set's 26.3; the caller has probed it.
        if (splitLines !=
            null
        ) {
            TooltipDisplay.Builder::class.java.getMethod("splitLines", Boolean::class.javaPrimitiveType).invoke(builder, splitLines)
        }
        stack.setData(DataComponentTypes.TOOLTIP_DISPLAY, builder.build())
    }
}
