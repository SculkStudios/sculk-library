package studio.sculk.item

import com.destroystokyo.paper.profile.ProfileProperty
import io.papermc.paper.datacomponent.DataComponentType
import io.papermc.paper.datacomponent.DataComponentTypes
import io.papermc.paper.datacomponent.item.BundleContents
import io.papermc.paper.datacomponent.item.ChargedProjectiles
import io.papermc.paper.datacomponent.item.Enchantable
import io.papermc.paper.datacomponent.item.FoodProperties
import io.papermc.paper.datacomponent.item.ItemAttributeModifiers
import io.papermc.paper.datacomponent.item.ItemContainerContents
import io.papermc.paper.datacomponent.item.PotionContents
import io.papermc.paper.datacomponent.item.Repairable
import io.papermc.paper.datacomponent.item.ResolvableProfile
import io.papermc.paper.datacomponent.item.UseRemainder
import io.papermc.paper.datacomponent.item.WritableBookContent
import io.papermc.paper.datacomponent.item.WrittenBookContent
import io.papermc.paper.registry.RegistryAccess
import io.papermc.paper.registry.RegistryKey
import io.papermc.paper.registry.set.RegistryKeySet
import io.papermc.paper.registry.set.RegistrySet
import net.kyori.adventure.key.Key
import net.kyori.adventure.text.minimessage.tag.resolver.TagResolver
import net.kyori.adventure.util.TriState
import org.bukkit.Keyed
import org.bukkit.NamespacedKey
import org.bukkit.Registry
import org.bukkit.attribute.AttributeModifier
import org.bukkit.inventory.ItemStack
import org.bukkit.potion.PotionEffect
import studio.sculk.annotation.SculkExperimental
import studio.sculk.registry.Availability
import studio.sculk.text.Text
import kotlin.time.DurationUnit
import io.papermc.paper.datacomponent.item.Consumable as PaperConsumable
import io.papermc.paper.datacomponent.item.DeathProtection as PaperDeathProtection
import io.papermc.paper.datacomponent.item.Equippable as PaperEquippable
import io.papermc.paper.datacomponent.item.Tool as PaperTool
import io.papermc.paper.datacomponent.item.UseCooldown as PaperUseCooldown
import io.papermc.paper.datacomponent.item.consumable.ConsumeEffect as PaperConsumeEffect

/** Writes the components every supported version has, with [NewerApi] for the members that differ. */
@OptIn(SculkExperimental::class)
internal object ComponentWriter {
    // A spawner draws its hint, and a painting in creative its random variant, without the component that hides the line.
    private val DRAWN_WHILE_ABSENT: List<Key> = listOf("block_entity_data", "painting/variant").map { Key.key("minecraft", it) }

    // The lore itself, the component that does the hiding, and those most stacks carry that never draw a line.
    private val LINELESS: Set<Key> = setOf(
        "lore", "tooltip_display", "tooltip_style", "item_name", "custom_name", "item_model", "custom_model_data", "rarity",
        "max_stack_size", "repair_cost", "break_sound", "enchantment_glint_override", "custom_data",
    ).mapTo(HashSet()) { Key.key("minecraft", it) }

    private fun <T : Keyed> registry(key: RegistryKey<T>): Registry<T> = RegistryAccess.registryAccess().getRegistry(key)

    /** What [spec] names that this server has not registered: keys as `key`, tags as `#key`, each with its kind. */
    fun unknownEntries(spec: ItemSpec): List<String> = buildList {
        fun <T : Keyed> keys(kind: String, key: RegistryKey<T>, keys: Collection<Key>) {
            if (keys.isEmpty()) return
            val known = registry(key)
            keys.filter { known.get(it) == null }.forEach { missing ->
                val needs = Availability.of(key.key(), missing)?.let { " (needs ${it.describe()})" }.orEmpty()
                add("$kind ${missing.asString()}$needs")
            }
        }

        fun <T : Keyed> set(kind: String, key: RegistryKey<T>, set: KeySet) {
            val tag = set.tag
            if (tag == null) {
                keys(kind, key, set.keys)
            } else if (!registry(key).hasTag(key.tagKey(tag))) {
                add("$kind tag #${tag.asString()}")
            }
        }
        val effects = spec.consumable?.effects.orEmpty().effectTypes() +
            spec.deathProtection?.effects.orEmpty().effectTypes() +
            spec.potion?.effects.orEmpty().map { it.type }
        keys("effect", RegistryKey.MOB_EFFECT, effects.distinct())
        spec.potion?.base?.let { keys("potion", RegistryKey.POTION, listOf(it)) }
        keys("attribute", RegistryKey.ATTRIBUTE, spec.attributes.map { it.attribute }.distinct())
        spec.equippable?.allowedEntities?.let { keys("entity type", RegistryKey.ENTITY_TYPE, it) }
        spec.tool?.rules?.forEach { set("block", RegistryKey.BLOCK, it.blocks) }
        spec.repairable?.let { set("item", RegistryKey.ITEM, it) }
        spec.damageResistant?.let { tag ->
            if (!registry(RegistryKey.DAMAGE_TYPE).hasTag(RegistryKey.DAMAGE_TYPE.tagKey(tag))) add("damage type tag #${tag.asString()}")
        }
        keys("data component", RegistryKey.DATA_COMPONENT_TYPE, spec.hiddenComponents)
    }

    /** The data component types [keys] name; [ItemSpec.check] has confirmed each exists. */
    fun componentTypes(keys: Set<Key>): Set<DataComponentType> {
        val types = registry(RegistryKey.DATA_COMPONENT_TYPE)
        return keys.mapTo(LinkedHashSet()) { requireNotNull(types.get(it)) { "no data component $it" } }
    }

    /**
     * Every component whose lines [stack]'s tooltip may show besides its name and lore. Taken from the
     * stack rather than a list of known ones, so a component a later version adds is covered too.
     */
    fun vanillaLines(stack: ItemStack): Set<DataComponentType> {
        val types = stack.dataTypes.filterTo(LinkedHashSet()) { it.key() !in LINELESS }
        val known = registry(RegistryKey.DATA_COMPONENT_TYPE)
        DRAWN_WHILE_ABSENT.mapNotNullTo(types) { known.get(it) }
        return types
    }

    fun write(stack: ItemStack, spec: ItemSpec, text: Text, resolver: TagResolver) {
        spec.consumable?.let { stack.setData(DataComponentTypes.CONSUMABLE, consumable(it)) }
        spec.food?.let {
            stack.setData(
                DataComponentTypes.FOOD,
                FoodProperties.food().nutrition(it.nutrition).saturation(it.saturation).canAlwaysEat(it.canAlwaysEat).build(),
            )
        }
        spec.useCooldown?.let {
            stack.setData(
                DataComponentTypes.USE_COOLDOWN,
                PaperUseCooldown.useCooldown(it.duration.seconds()).cooldownGroup(it.group).build(),
            )
        }
        spec.useRemainder?.let { stack.setData(DataComponentTypes.USE_REMAINDER, UseRemainder.useRemainder(it.create(text, resolver))) }
        spec.equippable?.let { stack.setData(DataComponentTypes.EQUIPPABLE, equippable(it)) }
        if (spec.glider) stack.setData(DataComponentTypes.GLIDER)
        spec.tool?.let { stack.setData(DataComponentTypes.TOOL, tool(it)) }
        if (spec.attributes.isNotEmpty()) stack.setData(DataComponentTypes.ATTRIBUTE_MODIFIERS, attributes(spec.attributes))
        spec.deathProtection?.let {
            stack.setData(DataComponentTypes.DEATH_PROTECTION, PaperDeathProtection.deathProtection(it.effects.map(::consumeEffect)))
        }
        spec.damageResistant?.let { stack.setData(DataComponentTypes.DAMAGE_RESISTANT, NewerApi.damageResistant(it)) }
        spec.repairable?.let { stack.setData(DataComponentTypes.REPAIRABLE, Repairable.repairable(keySet(RegistryKey.ITEM, it))) }
        spec.enchantable?.let { stack.setData(DataComponentTypes.ENCHANTABLE, Enchantable.enchantable(it)) }
        spec.profile?.let { stack.setData(DataComponentTypes.PROFILE, profile(it)) }
        spec.potion?.let { stack.setData(DataComponentTypes.POTION_CONTENTS, potion(it)) }
        spec.writtenBook?.let { book ->
            // Resolved, so the server never runs a page's selector, score or NBT components for a reader.
            val content = WrittenBookContent.writtenBookContent(book.title, book.author)
                .addPages(book.pages)
                .generation(book.generation)
                .resolved(true)
                .build()
            stack.setData(DataComponentTypes.WRITTEN_BOOK_CONTENT, content)
        }
        spec.writableBook?.let {
            stack.setData(DataComponentTypes.WRITABLE_BOOK_CONTENT, WritableBookContent.writeableBookContent().addPages(it.pages).build())
        }
        if (spec.container.isNotEmpty()) {
            stack.setData(
                DataComponentTypes.CONTAINER,
                ItemContainerContents.containerContents(
                    spec.container.map {
                        it.create(text, resolver)
                    },
                ),
            )
        }
        if (spec.bundle.isNotEmpty()) {
            stack.setData(DataComponentTypes.BUNDLE_CONTENTS, BundleContents.bundleContents(spec.bundle.map { it.create(text, resolver) }))
        }
        if (spec.chargedProjectiles.isNotEmpty()) {
            stack.setData(
                DataComponentTypes.CHARGED_PROJECTILES,
                ChargedProjectiles.chargedProjectiles(spec.chargedProjectiles.map { it.create(text, resolver) }),
            )
        }
        spec.tooltipStyle?.let { stack.setData(DataComponentTypes.TOOLTIP_STYLE, it) }
        spec.mapColor?.let { NewerApi.setMapColor(stack, it) }
    }

    /** Writes the raw components of [spec] in the order they were set. */
    fun writeRaw(stack: ItemStack, spec: ItemSpec) {
        spec.components.forEach { component ->
            when (component) {
                is RawComponent.Valued<*> -> component.writeTo(stack)
                is RawComponent.Flag -> stack.setData(component.type)
                is RawComponent.Removed -> stack.unsetData(component.type)
            }
        }
    }

    private fun <T : Any> RawComponent.Valued<T>.writeTo(stack: ItemStack) {
        stack.setData(type, value)
    }

    private fun consumable(consumable: Consumable): PaperConsumable {
        val builder = PaperConsumable.consumable()
            .consumeSeconds(consumable.duration.seconds())
            .animation(NewerApi.animation(consumable.animation))
            .hasConsumeParticles(consumable.particles)
            .addEffects(consumable.effects.map(::consumeEffect))
        ComponentSounds.set(PaperConsumable.Builder::class.java, builder, "sound", consumable.sound)
        return builder.build()
    }

    fun consumeEffect(effect: ConsumeEffect): PaperConsumeEffect = when (effect) {
        is ConsumeEffect.ApplyEffects -> PaperConsumeEffect.applyStatusEffects(effect.effects.map(::potionEffect), effect.probability)

        is ConsumeEffect.RemoveEffects -> PaperConsumeEffect.removeEffects(
            RegistrySet.keySet(RegistryKey.MOB_EFFECT, effect.types.map { RegistryKey.MOB_EFFECT.typedKey(it) }),
        )

        ConsumeEffect.ClearEffects -> PaperConsumeEffect.clearAllStatusEffects()

        is ConsumeEffect.TeleportRandomly -> PaperConsumeEffect.teleportRandomlyEffect(effect.diameter)

        is ConsumeEffect.PlaySound ->
            ComponentSounds.set(PaperConsumeEffect::class.java, null, "playSoundConsumeEffect", effect.sound) as PaperConsumeEffect
    }

    private fun potionEffect(effect: StatusEffect): PotionEffect {
        val type = requireNotNull(registry(RegistryKey.MOB_EFFECT).get(effect.type)) { "no status effect ${effect.type} is registered" }
        return PotionEffect(type, effect.ticks, effect.amplifier, effect.ambient, effect.particles, effect.icon)
    }

    private fun equippable(equippable: Equippable): PaperEquippable {
        val builder = PaperEquippable.equippable(equippable.slot)
            .dispensable(equippable.dispensable)
            .swappable(equippable.swappable)
            .damageOnHurt(equippable.damageOnHurt)
        equippable.equipSound?.let { ComponentSounds.set(PaperEquippable.Builder::class.java, builder, "equipSound", it) }
        equippable.assetId?.let { builder.assetId(it) }
        equippable.cameraOverlay?.let { builder.cameraOverlay(it) }
        equippable.allowedEntities?.let { entities ->
            builder.allowedEntities(RegistrySet.keySet(RegistryKey.ENTITY_TYPE, entities.map { RegistryKey.ENTITY_TYPE.typedKey(it) }))
        }
        // Only when set: an older server has none of them, and their defaults are its behaviour.
        if (equippable.usesNewerFields) NewerApi.equippableExtras(builder, equippable)
        return builder.build()
    }

    private fun tool(tool: Tool): PaperTool {
        val builder = PaperTool.tool()
            .defaultMiningSpeed(tool.defaultMiningSpeed)
            .damagePerBlock(tool.damagePerBlock)
            .addRules(
                tool.rules.map {
                    PaperTool.rule(keySet(RegistryKey.BLOCK, it.blocks), it.speed, TriState.byBoolean(it.correctForDrops))
                },
            )
        if (!tool.canDestroyBlocksInCreative) NewerApi.toolCreative(builder, false)
        return builder.build()
    }

    private fun attributes(attributes: List<ItemAttribute>): ItemAttributeModifiers {
        val builder = ItemAttributeModifiers.itemAttributes()
        val registry = registry(RegistryKey.ATTRIBUTE)
        attributes.forEach { attribute ->
            val type = requireNotNull(registry.get(attribute.attribute)) { "no attribute ${attribute.attribute} is registered" }
            val id = NamespacedKey(attribute.id.namespace(), attribute.id.value())
            builder.addModifier(type, AttributeModifier(id, attribute.amount, attribute.operation, attribute.slot), attribute.slot)
        }
        return builder.build()
    }

    private fun profile(profile: Profile): ResolvableProfile {
        val builder = ResolvableProfile.resolvableProfile()
        profile.name?.let { builder.name(it) }
        profile.uuid?.let { builder.uuid(it) }
        profile.texture?.let { builder.addProperty(ProfileProperty("textures", it, profile.signature)) }
        return builder.build()
    }

    private fun potion(potion: Potion): PotionContents {
        val builder = PotionContents.potionContents()
        potion.base?.let { builder.potion(requireNotNull(registry(RegistryKey.POTION).get(it)) { "no potion $it is registered" }) }
        potion.color?.let { builder.customColor(it) }
        potion.customName?.let { builder.customName(it) }
        builder.addCustomEffects(potion.effects.map(::potionEffect))
        return builder.build()
    }

    private fun <T : Keyed> keySet(key: RegistryKey<T>, set: KeySet): RegistryKeySet<T> {
        val tag = set.tag ?: return RegistrySet.keySet(key, set.keys.map { key.typedKey(it) })
        return registry(key).getTag(key.tagKey(tag))
    }

    private fun kotlin.time.Duration.seconds(): Float = toDouble(DurationUnit.SECONDS).toFloat()
}
