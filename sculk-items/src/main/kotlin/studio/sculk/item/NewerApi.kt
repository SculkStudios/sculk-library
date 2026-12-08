@file:OptIn(SculkExperimental::class)

package studio.sculk.item

import io.papermc.paper.datacomponent.DataComponentBuilder
import io.papermc.paper.datacomponent.DataComponentType
import io.papermc.paper.datacomponent.DataComponentTypes
import io.papermc.paper.datacomponent.item.DamageResistant
import io.papermc.paper.datacomponent.item.Equippable
import io.papermc.paper.datacomponent.item.Tool
import io.papermc.paper.datacomponent.item.consumable.ItemUseAnimation
import io.papermc.paper.registry.RegistryAccess
import io.papermc.paper.registry.RegistryKey
import io.papermc.paper.registry.set.RegistryKeySet
import io.papermc.paper.registry.tag.Tag
import io.papermc.paper.registry.tag.TagKey
import net.kyori.adventure.key.Key
import org.bukkit.Color
import org.bukkit.inventory.ItemStack
import studio.sculk.annotation.SculkExperimental
import java.lang.reflect.Method

/**
 * Members whose presence differs across the supported Paper range, reached by reflection because
 * main code compiles against the 1.21.4 floor. Each is probed once, by name, without initialising
 * `DataComponentTypes`, so the probes also answer in unit tests with no server.
 */
internal object NewerApi {
    private val bool: Class<*> = java.lang.Boolean.TYPE
    private const val TOOLTIP_DISPLAY_TYPE = "io.papermc.paper.datacomponent.item.TooltipDisplay"

    private fun method(owner: Class<*>, name: String, vararg parameters: Class<*>): Method? =
        runCatching { owner.getMethod(name, *parameters) }.getOrNull()

    // Equippable gained these in Minecraft 1.21.5 and 1.21.6; the first anchor with them is 1.21.11.
    private val equipOnInteract by lazy { method(Equippable.Builder::class.java, "equipOnInteract", bool) }
    private val canBeSheared by lazy { method(Equippable.Builder::class.java, "canBeSheared", bool) }

    // A Key until 26.3, a Sound from 26.4 (ComponentSounds).
    private val shearSound by lazy {
        Equippable.Builder::class.java.methods.firstOrNull { it.name == "shearSound" && it.parameterCount == 1 }
    }
    private val toolCreative by lazy { method(Tool.Builder::class.java, "canDestroyBlocksInCreative", bool) }

    val hasEquippableExtras: Boolean get() = equipOnInteract != null && canBeSheared != null && shearSound != null
    val hasToolCreative: Boolean get() = toolCreative != null

    // 1.21.11 renamed the trident's animation from SPEAR to TRIDENT and gave SPEAR to the new spear.
    val hasSpearAnimation: Boolean by lazy { ItemUseAnimation.entries.any { it.name == "TRIDENT" } }

    // Valued on 1.21.4 and a flag from 1.21.5: a direct field reference compiled against the floor
    // names the valued type and fails to link on a newer server.
    val unbreakableType: DataComponentType by lazy { DataComponentTypes::class.java.getField("UNBREAKABLE").get(null) as DataComponentType }

    // MAP_COLOR and MapItemColor are gone in 26.3.
    val hasMapColor: Boolean by lazy { runCatching { DataComponentTypes::class.java.getField("MAP_COLOR") }.isSuccess }

    fun animation(animation: UseAnimation): ItemUseAnimation = ItemUseAnimation.valueOf(
        when {
            animation == UseAnimation.TRIDENT && !hasSpearAnimation -> "SPEAR"
            else -> animation.name
        },
    )

    fun animation(animation: ItemUseAnimation): UseAnimation = when {
        animation.name == "SPEAR" && !hasSpearAnimation -> UseAnimation.TRIDENT
        else -> UseAnimation.valueOf(animation.name)
    }

    fun equippableExtras(builder: Equippable.Builder, equippable: studio.sculk.item.Equippable) {
        equipOnInteract?.invoke(builder, equippable.equipOnInteract)
        canBeSheared?.invoke(builder, equippable.canBeSheared)
        equippable.shearSound?.let { ComponentSounds.set(Equippable.Builder::class.java, builder, "shearSound", it) }
    }

    /** The newer fields of [equippable], or the defaults where this server lacks them. */
    fun equippableExtras(equippable: Equippable): Triple<Boolean, Boolean, Key?> {
        val type = Equippable::class.java
        val interact = method(type, "equipOnInteract")?.invoke(equippable) as? Boolean ?: false
        val sheared = method(type, "canBeSheared")?.invoke(equippable) as? Boolean ?: false
        val sound = if (method(type, "shearSound") != null) ComponentSounds.get(type, equippable, "shearSound") else null
        return Triple(interact, sheared, sound)
    }

    fun toolCreative(builder: Tool.Builder, value: Boolean) {
        toolCreative?.invoke(builder, value)
    }

    fun toolCreative(tool: Tool): Boolean = method(Tool::class.java, "canDestroyBlocksInCreative")?.invoke(tool) as? Boolean ?: true

    // Up to 1.21.11 the factory takes a TagKey; from 26.1 a RegistryKeySet, which a registered tag is.
    fun damageResistant(tag: Key): DamageResistant {
        val key = RegistryKey.DAMAGE_TYPE.tagKey(tag)
        val byTagKey = method(DamageResistant::class.java, "damageResistant", TagKey::class.java)
        val argument: Any = if (byTagKey != null) key else RegistryAccess.registryAccess().getRegistry(RegistryKey.DAMAGE_TYPE).getTag(key)
        val factory = byTagKey ?: requireNotNull(method(DamageResistant::class.java, "damageResistant", RegistryKeySet::class.java)) {
            "this server's DamageResistant takes neither a TagKey nor a RegistryKeySet"
        }
        return factory.invoke(null, argument) as DamageResistant
    }

    fun damageResistantTag(value: DamageResistant): Key? = when (val types = method(DamageResistant::class.java, "types")?.invoke(value)) {
        is TagKey<*> -> types.key()
        is Tag<*> -> types.tagKey().key()
        else -> null
    }

    // tooltip_display.split_lines exists from 26.4.
    val hasSplitLines: Boolean by lazy {
        runCatching {
            Class.forName("$TOOLTIP_DISPLAY_TYPE\$Builder").getMethod("splitLines", bool)
        }.isSuccess
    }

    fun splitLines(stack: ItemStack): Boolean? {
        if (!hasSplitLines) return null
        // Reflection loses the component's type argument; the value is only read back through it.
        @Suppress("UNCHECKED_CAST")
        val type = DataComponentTypes::class.java.getField("TOOLTIP_DISPLAY").get(null) as DataComponentType.Valued<Any>
        val display = stack.getData(type) ?: return null
        // Through the public interface: Paper's implementation class is not accessible.
        return Class.forName(TOOLTIP_DISPLAY_TYPE).getMethod("splitLines").invoke(display) as Boolean
    }

    fun setMapColor(stack: ItemStack, color: Color) {
        val type = Class.forName("io.papermc.paper.datacomponent.item.MapItemColor")
        val builder = type.getMethod("mapItemColor").invoke(null) as DataComponentBuilder<*>
        Class.forName("${type.name}\$Builder").getMethod("color", Color::class.java).invoke(builder, color)
        stack.setData(mapColorType(), requireNotNull(builder.build()))
    }

    fun mapColor(stack: ItemStack): Color? {
        if (!hasMapColor) return null
        val value = stack.getData(mapColorType()) ?: return null
        return Class.forName("io.papermc.paper.datacomponent.item.MapItemColor").getMethod("color").invoke(value) as? Color
    }

    private fun mapColorType(): DataComponentType.Valued<Any> {
        // Reflection loses the component's type argument; values are only passed back through it.
        @Suppress("UNCHECKED_CAST")
        return DataComponentTypes::class.java.getField("MAP_COLOR").get(null) as DataComponentType.Valued<Any>
    }
}
