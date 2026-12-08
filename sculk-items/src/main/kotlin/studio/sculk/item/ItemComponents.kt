package studio.sculk.item

import io.papermc.paper.datacomponent.DataComponentType
import io.papermc.paper.datacomponent.DataComponentTypes
import io.papermc.paper.registry.set.RegistryKeySet
import io.papermc.paper.registry.tag.Tag
import net.kyori.adventure.key.Key
import net.kyori.adventure.text.Component
import org.bukkit.Color
import org.bukkit.Keyed
import org.bukkit.Material
import org.bukkit.inventory.ItemStack
import org.bukkit.potion.PotionEffect
import studio.sculk.annotation.SculkExperimental
import kotlin.math.roundToLong
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import io.papermc.paper.datacomponent.item.Consumable as PaperConsumable
import io.papermc.paper.datacomponent.item.Equippable as PaperEquippable
import io.papermc.paper.datacomponent.item.consumable.ConsumeEffect as PaperConsumeEffect

/**
 * What a stack carries, read through the same types an [ItemSpec] writes: the read side of the item
 * API, for menus, diffs, tests and stacks from other plugins. A snapshot taken by [of]: later changes
 * to the stack do not show. Values the server fills from the material's defaults read like set ones;
 * [isOverridden] tells them apart. A value Sculk's types cannot hold (a profile name Minecraft would
 * not accept, a book above Sculk's limits) reads as null; [find] still returns Paper's value.
 */
@SculkExperimental
public class ItemComponents private constructor(private val stack: ItemStack) {
    public val type: Material get() = stack.type
    public val amount: Int get() = stack.amount

    /** Every component the stack has, its material's defaults included. */
    public val types: Set<DataComponentType> get() = stack.dataTypes

    /** Whether the stack has [type], set on it or as its material's default. */
    public fun has(type: DataComponentType): Boolean = stack.hasData(type)

    /** Paper's value of [type], or null when the stack does not have it. */
    public fun <T : Any> find(type: DataComponentType.Valued<T>): T? = stack.getData(type)

    /** Whether the stack sets or removes [type] itself rather than taking its material's default. */
    public fun isOverridden(type: DataComponentType): Boolean = stack.isDataOverridden(type)

    public val name: Component? get() = stack.getData(DataComponentTypes.ITEM_NAME)
    public val customName: Component? get() = stack.getData(DataComponentTypes.CUSTOM_NAME)
    public val lore: List<Component> get() = stack.getData(DataComponentTypes.LORE)?.lines().orEmpty()
    public val unbreakable: Boolean get() = stack.hasData(NewerApi.unbreakableType)
    public val glider: Boolean get() = stack.hasData(DataComponentTypes.GLIDER)
    public val tooltipStyle: Key? get() = stack.getData(DataComponentTypes.TOOLTIP_STYLE)
    public val enchantable: Int? get() = stack.getData(DataComponentTypes.ENCHANTABLE)?.value()
    public val damageResistant: Key? get() = stack.getData(DataComponentTypes.DAMAGE_RESISTANT)?.let(NewerApi::damageResistantTag)

    /** Whether the client wraps long tooltip lines, when the stack's `tooltip_display` says; null before 26.4 or without one. */
    public val splitLines: Boolean? get() = NewerApi.splitLines(stack)

    /** Null on Minecraft 26.3, which has no map colour. */
    public val mapColor: Color? get() = NewerApi.mapColor(stack)
    public val useRemainder: ItemStack? get() = stack.getData(DataComponentTypes.USE_REMAINDER)?.transformInto()
    public val container: List<ItemStack> get() = stack.getData(DataComponentTypes.CONTAINER)?.contents().orEmpty()
    public val bundle: List<ItemStack> get() = stack.getData(DataComponentTypes.BUNDLE_CONTENTS)?.contents().orEmpty()
    public val chargedProjectiles: List<ItemStack> get() = stack.getData(DataComponentTypes.CHARGED_PROJECTILES)?.projectiles().orEmpty()

    public val consumable: Consumable?
        get() = stack.getData(DataComponentTypes.CONSUMABLE)?.let { value ->
            Consumable(
                seconds(value.consumeSeconds()),
                NewerApi.animation(value.animation()),
                // Optional from 26.4, where an unset sound plays the default.
                ComponentSounds.get(PaperConsumable::class.java, value, "sound") ?: Key.key("minecraft:entity.generic.eat"),
                value.hasConsumeParticles(),
                value.consumeEffects().mapNotNull(::consumeEffect),
            )
        }

    public val food: Food?
        get() = stack.getData(DataComponentTypes.FOOD)?.let { Food(it.nutrition(), it.saturation(), it.canAlwaysEat()) }

    public val useCooldown: UseCooldown?
        get() = stack.getData(DataComponentTypes.USE_COOLDOWN)?.let { UseCooldown(seconds(it.seconds()), it.cooldownGroup()) }

    public val equippable: Equippable?
        get() = stack.getData(DataComponentTypes.EQUIPPABLE)?.let { value ->
            val (interact, sheared, shearSound) = NewerApi.equippableExtras(value)
            Equippable(
                slot = value.slot(),
                equipSound = ComponentSounds.get(PaperEquippable::class.java, value, "equipSound"),
                assetId = value.assetId(),
                cameraOverlay = value.cameraOverlay(),
                allowedEntities = value.allowedEntities()?.values()?.mapTo(LinkedHashSet()) { it.key() },
                dispensable = value.dispensable(),
                swappable = value.swappable(),
                damageOnHurt = value.damageOnHurt(),
                equipOnInteract = interact,
                canBeSheared = sheared,
                shearSound = shearSound,
            )
        }

    public val tool: Tool?
        get() = stack.getData(DataComponentTypes.TOOL)?.let { value ->
            val rules = value.rules().mapNotNull { rule ->
                keySet(rule.blocks())?.let { Tool.Rule(it, rule.speed(), rule.correctForDrops().toBoolean()) }
            }
            Tool(rules, value.defaultMiningSpeed(), value.damagePerBlock(), NewerApi.toolCreative(value))
        }

    /** The attribute modifiers, the material's defaults included when the stack sets none. */
    public val attributes: List<ItemAttribute>
        get() = stack.getData(DataComponentTypes.ATTRIBUTE_MODIFIERS)?.modifiers().orEmpty().map { entry ->
            val modifier = entry.modifier()
            ItemAttribute(entry.attribute().key, modifier.amount, modifier.operation, entry.group, modifier.key)
        }

    public val deathProtection: DeathProtection?
        get() = stack.getData(DataComponentTypes.DEATH_PROTECTION)?.let { DeathProtection(it.deathEffects().mapNotNull(::consumeEffect)) }

    public val repairable: KeySet? get() = stack.getData(DataComponentTypes.REPAIRABLE)?.let { keySet(it.types()) }

    public val profile: Profile?
        get() = stack.getData(DataComponentTypes.PROFILE)?.let { value ->
            val textures = value.properties().firstOrNull { it.name == "textures" }
            runCatching { Profile(value.name(), value.uuid(), textures?.value, textures?.signature) }.getOrNull()
        }

    public val potion: Potion?
        get() = stack.getData(DataComponentTypes.POTION_CONTENTS)?.let { value ->
            Potion(value.potion()?.key, value.customColor(), value.customEffects().map(::statusEffect), value.customName())
        }

    public val writtenBook: WrittenBook?
        get() = stack.getData(DataComponentTypes.WRITTEN_BOOK_CONTENT)?.let { value ->
            runCatching { WrittenBook(value.title().raw(), value.author(), value.pages().map { it.raw() }, value.generation()) }.getOrNull()
        }

    public val writableBook: WritableBook?
        get() = stack.getData(DataComponentTypes.WRITABLE_BOOK_CONTENT)?.let { value ->
            runCatching { WritableBook(value.pages().map { it.raw() }) }.getOrNull()
        }

    override fun toString(): String = "ItemComponents($stack)"

    @SculkExperimental
    public companion object {
        /** A snapshot of what [stack] carries. Copies [stack]; needs a running server. */
        public fun of(stack: ItemStack): ItemComponents = ItemComponents(stack.clone())

        private fun seconds(value: Float): Duration = (value.toDouble() * MS_PER_SECOND).roundToLong().milliseconds

        private const val MS_PER_SECOND = 1000.0

        private fun statusEffect(effect: PotionEffect): StatusEffect = StatusEffect(
            effect.type.key,
            if (effect.isInfinite) Duration.INFINITE else (effect.duration * StatusEffect.TICK_MS).milliseconds,
            effect.amplifier,
            effect.isAmbient,
            effect.hasParticles(),
            effect.hasIcon(),
        )

        private fun consumeEffect(effect: PaperConsumeEffect): ConsumeEffect? = when (effect) {
            is PaperConsumeEffect.ApplyStatusEffects -> ConsumeEffect.ApplyEffects(
                effect.effects().map(::statusEffect),
                effect.probability(),
            )

            is PaperConsumeEffect.RemoveStatusEffects -> ConsumeEffect.RemoveEffects(
                effect.removeEffects().values().mapTo(LinkedHashSet()) {
                    it.key()
                },
            )

            is PaperConsumeEffect.ClearAllStatusEffects -> ConsumeEffect.ClearEffects

            is PaperConsumeEffect.TeleportRandomly -> ConsumeEffect.TeleportRandomly(effect.diameter())

            is PaperConsumeEffect.PlaySound -> ComponentSounds.get(
                PaperConsumeEffect.PlaySound::class.java,
                effect,
                "sound",
            )?.let(ConsumeEffect::PlaySound)

            else -> null
        }

        private fun <T : Keyed> keySet(set: RegistryKeySet<T>): KeySet? = when {
            set is Tag<*> -> KeySet.tag(set.tagKey().key())
            set.isEmpty -> null
            else -> KeySet.of(set.values().mapTo(LinkedHashSet()) { it.key() })
        }
    }
}
