package studio.sculk.item

import io.papermc.paper.datacomponent.DataComponentType
import io.papermc.paper.datacomponent.DataComponentTypes
import io.papermc.paper.datacomponent.item.DyedItemColor
import io.papermc.paper.datacomponent.item.ItemAttributeModifiers
import io.papermc.paper.datacomponent.item.ItemEnchantments
import io.papermc.paper.datacomponent.item.ShownInTooltip
import io.papermc.paper.datacomponent.item.Unbreakable
import org.bukkit.inventory.ItemStack

/**
 * Paper 1.21.4, before the 1.21.5 tooltip rework: each component carries its own `showInTooltip`
 * flag and the whole tooltip hides through `HIDE_TOOLTIP`. Only [ItemCompiler] instantiates this,
 * and only when `TooltipDisplay` is absent, because these members no longer exist above 1.21.4.
 */
internal class LegacyItemAdapter : ItemAdapter {
    override fun unbreakable(stack: ItemStack) {
        stack.setData(DataComponentTypes.UNBREAKABLE, Unbreakable.unbreakable(true))
    }

    // splitLines is always null here: ItemCompiler refuses it on servers without the field.
    override fun hide(
        stack: ItemStack,
        tooltip: Boolean,
        parts: Set<TooltipPart>,
        components: Set<DataComponentType>,
        splitLines: Boolean?,
        keepText: Boolean,
    ) {
        if (tooltip) {
            stack.setData(DataComponentTypes.HIDE_TOOLTIP)
        } else if (keepText) {
            if (stack.hasData(DataComponentTypes.HIDE_TOOLTIP)) stack.unsetData(DataComponentTypes.HIDE_TOOLTIP)
            nameMap(stack)
        }
        components.forEach { type -> hideComponent(stack, type) }
        parts.forEach { part ->
            when (part) {
                TooltipPart.ENCHANTMENTS -> stack.getData(DataComponentTypes.ENCHANTMENTS)?.let { current ->
                    stack.setData(
                        DataComponentTypes.ENCHANTMENTS,
                        ItemEnchantments.itemEnchantments().addAll(current.enchantments()).showInTooltip(false).build(),
                    )
                }

                // The stack reports its type's default modifiers too, so hiding them keeps them in effect.
                TooltipPart.ATTRIBUTES -> stack.getData(DataComponentTypes.ATTRIBUTE_MODIFIERS)?.let { current ->
                    val hidden = ItemAttributeModifiers.itemAttributes().showInTooltip(false)
                    current.modifiers().forEach { entry -> hidden.addModifier(entry.attribute(), entry.modifier()) }
                    stack.setData(DataComponentTypes.ATTRIBUTE_MODIFIERS, hidden.build())
                }

                TooltipPart.UNBREAKABLE -> if (stack.hasData(DataComponentTypes.UNBREAKABLE)) {
                    stack.setData(DataComponentTypes.UNBREAKABLE, Unbreakable.unbreakable(false))
                }

                TooltipPart.DYED_COLOR -> stack.getData(DataComponentTypes.DYED_COLOR)?.let { current ->
                    stack.setData(
                        DataComponentTypes.DYED_COLOR,
                        DyedItemColor.dyedItemColor().color(current.color()).showInTooltip(false).build(),
                    )
                }
            }
        }
    }

    // 1.21.4 writes a map's number under its name, whatever the map hides, unless the map has a custom name. The one given
    // is what it shows already, which another component may decide, such as a book's title, or nothing at all.
    private fun nameMap(stack: ItemStack) {
        if (!stack.hasData(DataComponentTypes.MAP_ID) || stack.hasData(DataComponentTypes.CUSTOM_NAME)) return
        stack.setData(DataComponentTypes.CUSTOM_NAME, ItemCompiler.plainStyle(stack.effectiveName()))
    }

    // A component with its own flag hides through it; any other has only the catch-all for the
    // lines an item adds below its name, which hides more than the one component.
    private fun hideComponent(stack: ItemStack, type: DataComponentType) {
        if (type is DataComponentType.Valued<*>) {
            // Read and written back through the same component type.
            @Suppress("UNCHECKED_CAST")
            val valued = type as DataComponentType.Valued<Any>
            val current = stack.getData(valued)
            if (current is ShownInTooltip<*>) {
                stack.setData(valued, requireNotNull(current.showInTooltip(false)))
                return
            }
        }
        stack.setData(DataComponentTypes.HIDE_ADDITIONAL_TOOLTIP)
    }
}
