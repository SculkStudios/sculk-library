@file:OptIn(SculkExperimental::class)

package studio.sculk.item

import io.papermc.paper.datacomponent.DataComponentType
import io.papermc.paper.registry.RegistryKey
import net.kyori.adventure.key.Key
import net.kyori.adventure.text.minimessage.tag.resolver.Placeholder
import net.kyori.adventure.text.minimessage.tag.resolver.TagResolver
import org.bukkit.Color
import org.bukkit.Material
import org.bukkit.attribute.AttributeModifier
import org.bukkit.enchantments.Enchantment
import org.bukkit.inventory.EquipmentSlotGroup
import org.bukkit.inventory.ItemRarity
import org.bukkit.inventory.ItemStack
import studio.sculk.SculkFailure
import studio.sculk.SculkResult
import studio.sculk.annotation.SculkExperimental
import studio.sculk.annotation.SculkStable
import studio.sculk.failureOrNull
import studio.sculk.pdc.PdcKey
import studio.sculk.pdc.PdcValue
import studio.sculk.registry.Availability
import studio.sculk.text.Text

/** Parts of an item's tooltip a spec can hide. */
@SculkStable
public enum class TooltipPart {
    /** The enchantment lines. */
    ENCHANTMENTS,

    /** The attribute modifier lines, such as attack damage. */
    ATTRIBUTES,

    /** The "Unbreakable" line. */
    UNBREAKABLE,

    /** The "Dyed" line of dyed leather and wolf armour. */
    DYED_COLOR,
}

/** Custom model data as the 1.21.4+ item model definitions read it: lists of each kind. */
@SculkStable
public class CustomModel(
    floats: List<Float> = emptyList(),
    flags: List<Boolean> = emptyList(),
    strings: List<String> = emptyList(),
    colors: List<Color> = emptyList(),
) {
    public val floats: List<Float> = floats.toList()
    public val flags: List<Boolean> = flags.toList()
    public val strings: List<String> = strings.toList()
    public val colors: List<Color> = colors.toList()

    override fun equals(other: Any?): Boolean =
        other is CustomModel && other.floats == floats && other.flags == flags && other.strings == strings && other.colors == colors

    override fun hashCode(): Int = listOf(floats, flags, strings, colors).hashCode()

    override fun toString(): String = "CustomModel(floats=$floats, flags=$flags, strings=$strings, colors=$colors)"
}

/**
 * An item described as data and compiled to data components by [create], the same way on every
 * supported Paper version (on 1.21.4 tooltip parts are hidden through the components' own flags,
 * from 1.21.5 through `TooltipDisplay`). Equal by value, so a spec can be a map key or compared in
 * tests without a server.
 *
 * [name] and [lore] are trusted MiniMessage templates, rendered with the theme of the [Text] passed
 * to [create]; values reach them only as placeholders, from the spec's own [values] or the resolver
 * passed there. Lore lines are not italic unless the template says so.
 *
 * A spec is checked where it is built for everything that needs no server, including the limits
 * past which a client would refuse the item and disconnect (stack size, lore lines, text length,
 * enchantment levels, book pages, nested contents); [check] covers the rest: the material and every
 * registry entry the spec names, and the components or fields a server lacks (the combat set
 * [weapon] to [minimumAttackCharge] before Paper 1.21.11; see each type for others).
 *
 * A spec read from a stack by [from] keeps every component of that stack, including those Sculk
 * does not model and those Paper does not expose; its properties then change the stack on top.
 */
@SculkStable
public class ItemSpec private constructor(builder: ItemSpecBuilder) {
    public val type: Material = builder.type
    public val amount: Int = builder.amount
    public val name: String? = builder.name
    public val lore: List<String> = builder.lore.toList()
    public val enchantments: Map<Key, Int> = builder.enchantments.toMap()

    /** Enchantments an enchanted book holds for an anvil to apply (`stored_enchantments`), by key and level. */
    @SculkExperimental
    public val storedEnchantments: Map<Key, Int> = builder.storedEnchantments.toMap()
    public val glint: Boolean? = builder.glint
    public val unbreakable: Boolean = builder.unbreakable
    public val hideTooltip: Boolean = builder.hideTooltip
    public val hidden: Set<TooltipPart> = builder.hidden.toSet()
    public val model: Key? = builder.model
    public val customModel: CustomModel? = builder.customModel
    public val maxStackSize: Int? = builder.maxStackSize
    public val maxDamage: Int? = builder.maxDamage
    public val damage: Int? = builder.damage
    public val rarity: ItemRarity? = builder.rarity
    public val dyedColor: Color? = builder.dyedColor

    @SculkExperimental
    public val weapon: Weapon? = builder.weapon

    @SculkExperimental
    public val blocksAttacks: BlocksAttacks? = builder.blocksAttacks

    @SculkExperimental
    public val attackRange: AttackRange? = builder.attackRange

    @SculkExperimental
    public val swingAnimation: SwingAnimation? = builder.swingAnimation

    @SculkExperimental
    public val useEffects: UseEffects? = builder.useEffects

    @SculkExperimental
    public val piercingWeapon: PiercingWeapon? = builder.piercingWeapon

    @SculkExperimental
    public val kineticWeapon: KineticWeapon? = builder.kineticWeapon

    @SculkExperimental
    public val minimumAttackCharge: Float? = builder.minimumAttackCharge?.also {
        require(it in 0f..1f) { "minimumAttackCharge must be 0 to 1, was $it" }
    }

    /** The name as if renamed in an anvil (`custom_name`): a template like [name], shown instead of it, not italic unless it says so. */
    @SculkExperimental
    public val customName: String? = builder.customName

    @SculkExperimental
    public val consumable: Consumable? = builder.consumable

    @SculkExperimental
    public val food: Food? = builder.food

    @SculkExperimental
    public val useCooldown: UseCooldown? = builder.useCooldown

    @SculkExperimental
    public val useRemainder: ItemSpec? = builder.useRemainder

    @SculkExperimental
    public val equippable: Equippable? = builder.equippable

    @SculkExperimental
    public val glider: Boolean = builder.glider

    @SculkExperimental
    public val tool: Tool? = builder.tool

    @SculkExperimental
    public val attributes: List<ItemAttribute> = builder.attributes.toList()

    @SculkExperimental
    public val deathProtection: DeathProtection? = builder.deathProtection

    @SculkExperimental
    public val damageResistant: Key? = builder.damageResistant

    @SculkExperimental
    public val repairable: KeySet? = builder.repairable

    @SculkExperimental
    public val enchantable: Int? = builder.enchantable

    @SculkExperimental
    public val profile: Profile? = builder.profile

    @SculkExperimental
    public val potion: Potion? = builder.potion

    @SculkExperimental
    public val writtenBook: WrittenBook? = builder.writtenBook

    @SculkExperimental
    public val writableBook: WritableBook? = builder.writableBook

    @SculkExperimental
    public val container: List<ItemSpec> = builder.container.toList()

    @SculkExperimental
    public val bundle: List<ItemSpec> = builder.bundle.toList()

    @SculkExperimental
    public val chargedProjectiles: List<ItemSpec> = builder.chargedProjectiles.toList()

    @SculkExperimental
    public val tooltipStyle: Key? = builder.tooltipStyle

    /** Components, by key, whose tooltip lines are hidden; see [ItemSpecBuilder.hide]. */
    @SculkExperimental
    public val hiddenComponents: Set<Key> = builder.hiddenComponents.toSet()

    @SculkExperimental
    public val mapColor: Color? = builder.mapColor

    /** Whether the client wraps long tooltip lines; see [ItemSpecBuilder.splitLines]. */
    @SculkExperimental
    public val splitLines: Boolean? = builder.splitLines

    /** Components written as given, after every modelled one; see [ItemSpecBuilder.component]. */
    @SculkExperimental
    public val components: List<RawComponent> = builder.components.values.toList()

    // The stack a spec read by from() starts from; never handed out, so it never changes.
    internal val base: ItemStack? = builder.base

    /** Marks stacks of this spec as a custom item, see [CustomItems.identify]. */
    public val id: Key? = builder.id
    public val data: List<PdcValue<*>> = builder.data.toList()

    /** Values the templates read as `<key>`, inserted as plain text and never parsed. */
    public val values: Map<String, String> = builder.values.toMap()

    // Every item this one carries, at any depth: the bound on what one stack makes a client decode.
    private val nested: Int = (container + bundle + chargedProjectiles + listOfNotNull(useRemainder)).sumOf { 1 + it.nested }

    init {
        require(amount in 1..MAX_STACK) { "amount must be 1 to $MAX_STACK, was $amount" }
        name?.let { require(it.isNotBlank()) { "name must not be blank" } }
        customName?.let { require(it.isNotBlank()) { "customName must not be blank" } }
        require(lore.size <= MAX_LORE) { "The $type item spec has ${lore.size} lore lines; a client shows at most $MAX_LORE." }
        (listOfNotNull(name, customName) + lore + values.values).forEach { text ->
            require(text.length <= MAX_TEXT) { "a name, lore line or value has at most $MAX_TEXT characters, one has ${text.length}" }
        }
        enchantable?.let { require(it >= 1) { "enchantable must be 1 or more, was $it" } }
        require(attributes.map { it.attribute to it.id }.distinct().size == attributes.size) {
            "two modifiers of one attribute need different ids"
        }
        require(container.size <= MAX_CONTAINER) { "a container holds at most $MAX_CONTAINER stacks, the spec has ${container.size}" }
        require(bundle.size <= MAX_BUNDLE) { "a bundle holds at most $MAX_BUNDLE stacks, the spec has ${bundle.size}" }
        require(chargedProjectiles.size <= MAX_PROJECTILES) {
            "a crossbow holds at most $MAX_PROJECTILES projectiles, the spec has ${chargedProjectiles.size}"
        }
        require(nested <= MAX_NESTED) { "an item carries at most $MAX_NESTED items inside it, this one $nested" }
        base?.let { require(it.type == type) { "a spec read from a stack keeps its material ${it.type}" } }
        enchantments.forEach { (key, level) ->
            require(level in 1..MAX_ENCHANTMENT_LEVEL) { "enchantment $key level must be 1 to 255, was $level" }
        }
        storedEnchantments.forEach { (key, level) ->
            require(level in 1..MAX_ENCHANTMENT_LEVEL) { "stored enchantment $key level must be 1 to 255, was $level" }
        }
        maxStackSize?.let { require(it in 1..MAX_STACK) { "maxStackSize must be 1 to $MAX_STACK, was $it" } }
        require(amount <= (maxStackSize ?: MAX_STACK)) { "amount $amount exceeds maxStackSize $maxStackSize" }
        maxDamage?.let { require(it >= 1) { "maxDamage must be positive, was $it" } }
        damage?.let { value ->
            require(value >= 0) { "damage must not be negative, was $value" }
            maxDamage?.let { require(value <= it) { "damage $value exceeds maxDamage $it" } }
        }
        require(maxDamage == null || maxStackSize == null || maxStackSize == 1) { "a damageable item cannot stack; maxStackSize must be 1" }
        require(data.map { it.key.key }.distinct().size == data.size) { "each persistent data key may appear once" }
        values.keys.forEach { key -> require(TAG_NAME.matches(key)) { "a value's key is a tag name of a-z, 0-9, '_' and '-', not '$key'" } }
    }

    /**
     * Whether the running server can build this spec. An [SculkFailure.UnsupportedCapability] when
     * the spec sets a component the server does not have (see the class description), naming the
     * properties to drop; otherwise an [SculkFailure.InvalidInput] when the material is not an item,
     * or an enchantment, a damage type or a damage type tag of [blocksAttacks] is not registered.
     * Specs from configuration go through this before [create]. Needs a running server.
     */
    public fun check(): SculkResult<ItemSpec> {
        ItemCompiler.unsupported(this)?.let { return it }
        if (!type.isItem) return SculkFailure.InvalidInput("item type", "a material that is an item", type.name)
        val unknown = (enchantments.keys + storedEnchantments.keys).filter { ItemCompiler.enchantment(it) == null }
        if (unknown.isNotEmpty()) {
            return SculkFailure.InvalidInput(
                "enchantments",
                "registered enchantments",
                unknown.joinToString(),
                availability(RegistryKey.ENCHANTMENT, unknown),
            )
        }
        val damageTypes = ItemCompiler.unknownDamageTypes(this)
        if (damageTypes.isNotEmpty()) {
            return SculkFailure.InvalidInput("blocksAttacks damage types", "registered damage types and tags", damageTypes.joinToString())
        }
        val entries = ComponentWriter.unknownEntries(this)
        if (entries.isNotEmpty()) {
            return SculkFailure.InvalidInput(
                "item registry entries",
                "registered entries and tags",
                entries.joinToString(),
            )
        }
        (container + bundle + chargedProjectiles + listOfNotNull(useRemainder)).forEach { inner ->
            inner.check().failureOrNull()?.let { return it }
        }
        return SculkResult.success(this)
    }

    // "needs Minecraft 26.2 and later" for the keys a newer or older supported version has.
    private fun availability(registry: RegistryKey<*>, keys: Collection<Key>): String? = keys.mapNotNull { key ->
        Availability.of(registry.key(), key)?.let { "${key.asString()} needs ${it.describe()}." }
    }.joinToString(" ").ifEmpty { null }

    /**
     * A new stack built from this spec, with [name] and [lore] rendered by [text] and [resolver].
     * Any thread; the stack is new and unshared. Throws [IllegalArgumentException] for a spec
     * [check] would reject, including one that sets a component this server does not have: leaving
     * that component out would hand players a different item than the spec describes (a shield that
     * does not block, a sword with the default reach), so a caller that cannot rule this out calls
     * [check] first.
     */
    public fun create(text: Text = Text.DEFAULT, resolver: TagResolver = TagResolver.empty()): ItemStack =
        ItemCompiler.create(this, text, if (values.isEmpty()) resolver else TagResolver.resolver(valueResolver, resolver))

    // The spec's own values come first: they name what this one item shows.
    private val valueResolver: TagResolver by lazy {
        TagResolver.resolver(values.map { (key, value) -> Placeholder.unparsed(key, value) })
    }

    /** A copy with [change] applied on top of this spec. */
    public fun with(change: ItemSpecBuilder.() -> Unit): ItemSpec = ItemSpecBuilder.from(this).apply(change).build()

    // Zero until first computed. A spec never changes once built, so racing threads compute the same
    // value and an int write cannot tear: the String.hashCode idiom, without a lock.
    private var hash: Int = 0

    // Menus compare every slot's spec on each redraw, so this allocates nothing and checks cheap fields first.
    @OptIn(SculkExperimental::class)
    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is ItemSpec) return false
        if (hash != 0 && other.hash != 0 && hash != other.hash) return false
        return type == other.type &&
            amount == other.amount &&
            unbreakable == other.unbreakable &&
            hideTooltip == other.hideTooltip &&
            glint == other.glint &&
            maxStackSize == other.maxStackSize &&
            maxDamage == other.maxDamage &&
            damage == other.damage &&
            rarity == other.rarity &&
            sameFloat(minimumAttackCharge, other.minimumAttackCharge) &&
            name == other.name &&
            id == other.id &&
            model == other.model &&
            dyedColor == other.dyedColor &&
            customModel == other.customModel &&
            weapon == other.weapon &&
            blocksAttacks == other.blocksAttacks &&
            attackRange == other.attackRange &&
            swingAnimation == other.swingAnimation &&
            useEffects == other.useEffects &&
            piercingWeapon == other.piercingWeapon &&
            kineticWeapon == other.kineticWeapon &&
            glider == other.glider &&
            enchantable == other.enchantable &&
            customName == other.customName &&
            consumable == other.consumable &&
            food == other.food &&
            useCooldown == other.useCooldown &&
            equippable == other.equippable &&
            tool == other.tool &&
            attributes == other.attributes &&
            deathProtection == other.deathProtection &&
            damageResistant == other.damageResistant &&
            repairable == other.repairable &&
            profile == other.profile &&
            potion == other.potion &&
            writtenBook == other.writtenBook &&
            writableBook == other.writableBook &&
            tooltipStyle == other.tooltipStyle &&
            hiddenComponents == other.hiddenComponents &&
            mapColor == other.mapColor &&
            splitLines == other.splitLines &&
            useRemainder == other.useRemainder &&
            container == other.container &&
            bundle == other.bundle &&
            chargedProjectiles == other.chargedProjectiles &&
            components == other.components &&
            base == other.base &&
            lore == other.lore &&
            enchantments == other.enchantments &&
            storedEnchantments == other.storedEnchantments &&
            hidden == other.hidden &&
            data == other.data &&
            values == other.values
    }

    @OptIn(SculkExperimental::class)
    override fun hashCode(): Int {
        var result = hash
        if (result == 0) {
            result = type.hashCode()
            result = 31 * result + amount
            result = 31 * result + name.hashCode()
            result = 31 * result + lore.hashCode()
            result = 31 * result + enchantments.hashCode()
            result = 31 * result + storedEnchantments.hashCode()
            result = 31 * result + glint.hashCode()
            result = 31 * result + unbreakable.hashCode()
            result = 31 * result + hideTooltip.hashCode()
            result = 31 * result + hidden.hashCode()
            result = 31 * result + model.hashCode()
            result = 31 * result + customModel.hashCode()
            result = 31 * result + (maxStackSize ?: 0)
            result = 31 * result + (maxDamage ?: 0)
            result = 31 * result + (damage ?: 0)
            result = 31 * result + rarity.hashCode()
            result = 31 * result + dyedColor.hashCode()
            result = 31 * result + weapon.hashCode()
            result = 31 * result + blocksAttacks.hashCode()
            result = 31 * result + attackRange.hashCode()
            result = 31 * result + swingAnimation.hashCode()
            result = 31 * result + useEffects.hashCode()
            result = 31 * result + piercingWeapon.hashCode()
            result = 31 * result + kineticWeapon.hashCode()
            result = 31 * result + minimumAttackCharge.hashCode()
            result = 31 * result + glider.hashCode()
            result = 31 * result + (enchantable ?: 0)
            result = 31 * result + customName.hashCode()
            result = 31 * result + consumable.hashCode()
            result = 31 * result + food.hashCode()
            result = 31 * result + useCooldown.hashCode()
            result = 31 * result + useRemainder.hashCode()
            result = 31 * result + equippable.hashCode()
            result = 31 * result + tool.hashCode()
            result = 31 * result + attributes.hashCode()
            result = 31 * result + deathProtection.hashCode()
            result = 31 * result + damageResistant.hashCode()
            result = 31 * result + repairable.hashCode()
            result = 31 * result + profile.hashCode()
            result = 31 * result + potion.hashCode()
            result = 31 * result + writtenBook.hashCode()
            result = 31 * result + writableBook.hashCode()
            result = 31 * result + container.hashCode()
            result = 31 * result + bundle.hashCode()
            result = 31 * result + chargedProjectiles.hashCode()
            result = 31 * result + tooltipStyle.hashCode()
            result = 31 * result + hiddenComponents.hashCode()
            result = 31 * result + mapColor.hashCode()
            result = 31 * result + splitLines.hashCode()
            result = 31 * result + components.hashCode()
            result = 31 * result + base.hashCode()
            result = 31 * result + id.hashCode()
            result = 31 * result + data.hashCode()
            result = 31 * result + values.hashCode()
            hash = result
        }
        return result
    }

    override fun toString(): String = "ItemSpec(${type.name}" + (id?.let { ", id=$it" } ?: "") + (name?.let { ", name=$it" } ?: "") + ")"

    @SculkStable
    public companion object {
        /** The largest stack size Minecraft allows for any item. */
        public const val MAX_STACK: Int = 99

        public const val MAX_LORE: Int = 256

        public const val MAX_ENCHANTMENT_LEVEL: Int = 255

        /** The longest name, lore line or value, in characters: Minecraft's limit for one string. */
        @SculkExperimental
        public const val MAX_TEXT: Int = 32767

        /** Minecraft's limit for the stacks one container item holds. */
        @SculkExperimental
        public const val MAX_CONTAINER: Int = 256

        /** The most stacks a bundle spec holds: a bundle never holds more than 64 items. */
        @SculkExperimental
        public const val MAX_BUNDLE: Int = 64

        /** The most projectiles a crossbow spec holds: three, as with Multishot. */
        @SculkExperimental
        public const val MAX_PROJECTILES: Int = 3

        /** The most items one item carries inside it at any depth, so one stack cannot outgrow a packet. */
        @SculkExperimental
        public const val MAX_NESTED: Int = 1024

        /**
         * A spec that recreates [stack] exactly, every component kept: those Sculk does not model,
         * those Paper does not expose and its persistent data, so items of other plugins (Nexo,
         * ItemsAdder) survive. Its other properties are unset; [with] changes the item on top of the
         * stack and [ItemComponents.of] reads what the stack has. An [SculkFailure.InvalidInput] for
         * an empty stack or one of more than [MAX_STACK]. Copies [stack]; needs a running server.
         */
        @SculkExperimental
        public fun from(stack: ItemStack): SculkResult<ItemSpec> {
            if (stack.isEmpty) return SculkFailure.InvalidInput("item stack", "a stack that is not empty", "${stack.type} x${stack.amount}")
            if (stack.amount >
                MAX_STACK
            ) {
                return SculkFailure.InvalidInput("item stack", "at most $MAX_STACK items", stack.amount.toString())
            }
            val builder = ItemSpecBuilder(stack.type)
            builder.amount = stack.amount
            builder.base = stack.clone()
            return SculkResult.success(builder.build())
        }

        internal fun of(builder: ItemSpecBuilder): ItemSpec = ItemSpec(builder)

        private val TAG_NAME = Regex("[a-z0-9_-]+")
    }
}

/** Marks the item DSL so a nested block cannot reach an outer builder by accident. */
@SculkStable
@DslMarker
public annotation class ItemDsl

/** Builds an [ItemSpec]; see [item]. */
@SculkStable
@ItemDsl
public class ItemSpecBuilder internal constructor(
    /** The material; it must be an item, which [ItemSpec.check] confirms on a running server. */
    public var type: Material,
) {
    /** How many the stack holds, 1 to [ItemSpec.MAX_STACK] and at most [maxStackSize]. */
    public var amount: Int = 1

    /** The item's name, a MiniMessage template; null keeps the material's own name. */
    public var name: String? = null
    internal val lore = mutableListOf<String>()
    internal val enchantments = linkedMapOf<Key, Int>()
    internal val storedEnchantments = linkedMapOf<Key, Int>()

    /** Forces the enchantment glint on or off; null leaves it to the enchantments. */
    public var glint: Boolean? = null

    /** Whether the item never takes durability damage. */
    public var unbreakable: Boolean = false

    /** Hides the whole tooltip, name included. */
    public var hideTooltip: Boolean = false
    internal val hidden = linkedSetOf<TooltipPart>()

    /** The item model, by its key in a resource pack; null keeps the material's. */
    public var model: Key? = null

    /** The custom model data item model definitions read; null sets none. */
    public var customModel: CustomModel? = null

    /** How many stack together, 1 to [ItemSpec.MAX_STACK]; null keeps the material's. A damageable item takes 1. */
    public var maxStackSize: Int? = null

    /** The durability, at least 1; null keeps the material's. */
    public var maxDamage: Int? = null

    /** The damage already taken, 0 to [maxDamage]. */
    public var damage: Int? = null

    /** The rarity, which colours the name; null keeps the material's. */
    public var rarity: ItemRarity? = null

    /** The dye colour of dyeable items such as leather armour. */
    public var dyedColor: Color? = null

    /** How the item works as a weapon; null keeps the material's. Paper 1.21.11 and later, see [ItemSpec.check]. */
    @SculkExperimental
    public var weapon: Weapon? = null

    /** Lets the item block attacks like a shield; null keeps the material's. Paper 1.21.11 and later. */
    @SculkExperimental
    public var blocksAttacks: BlocksAttacks? = null

    /** How far attacks with the item reach; null keeps the material's. Paper 1.21.11 and later. */
    @SculkExperimental
    public var attackRange: AttackRange? = null

    /** The arm animation of an attack; null keeps the material's. Paper 1.21.11 and later. */
    @SculkExperimental
    public var swingAnimation: SwingAnimation? = null

    /** What using the item does to its holder; null keeps the material's. Paper 1.21.11 and later. */
    @SculkExperimental
    public var useEffects: UseEffects? = null

    /** Makes attacks hit every entity along their reach; null keeps the material's. Paper 1.21.11 and later. */
    @SculkExperimental
    public var piercingWeapon: PiercingWeapon? = null

    /** A charged attack while moving, like a spear's; null keeps the material's. Paper 1.21.11 and later. */
    @SculkExperimental
    public var kineticWeapon: KineticWeapon? = null

    /**
     * The attack charge, 0 to 1 of a full attack cooldown, the holder needs before the item attacks;
     * null keeps the material's. Paper 1.21.11 and later.
     */
    @SculkExperimental
    public var minimumAttackCharge: Float? = null

    /** The name as if renamed in an anvil (`custom_name`), a MiniMessage template shown instead of [name]; null sets none. */
    @SculkExperimental
    public var customName: String? = null

    /** Makes the item usable to the end, as food or a potion is; null keeps the material's. */
    @SculkExperimental
    public var consumable: Consumable? = null

    /** What eating it restores; it also needs a [consumable]. Null keeps the material's. */
    @SculkExperimental
    public var food: Food? = null

    /** A cooldown after each use; null keeps the material's. */
    @SculkExperimental
    public var useCooldown: UseCooldown? = null

    /** What the item becomes once used up, as a potion leaves a bottle; null keeps the material's. */
    @SculkExperimental
    public var useRemainder: ItemSpec? = null

    /** Lets the item be worn; null keeps the material's. */
    @SculkExperimental
    public var equippable: Equippable? = null

    /** Lets the item glide as an elytra does while worn in the chest slot (with [equippable]). */
    @SculkExperimental
    public var glider: Boolean = false

    /** Makes the item a mining tool; null keeps the material's. */
    @SculkExperimental
    public var tool: Tool? = null
    internal val attributes = mutableListOf<ItemAttribute>()

    /** Saves the holder from death as a totem does; null keeps the material's. */
    @SculkExperimental
    public var deathProtection: DeathProtection? = null

    /** A damage type tag, such as `minecraft:is_fire`, whose damage the item as a dropped entity ignores; null keeps the material's. */
    @SculkExperimental
    public var damageResistant: Key? = null

    /** The items that repair this one in an anvil; null keeps the material's. */
    @SculkExperimental
    public var repairable: KeySet? = null

    /** How well the item enchants at a table, 1 or more (diamond is 10, gold 25); null keeps the material's. */
    @SculkExperimental
    public var enchantable: Int? = null

    /** The player a head shows; see [Profile] for how skins resolve. Null keeps the material's. */
    @SculkExperimental
    public var profile: Profile? = null

    /** What a potion, tipped arrow or splash potion holds; null keeps the material's. */
    @SculkExperimental
    public var potion: Potion? = null

    /** A written book's content; null keeps the material's. */
    @SculkExperimental
    public var writtenBook: WrittenBook? = null

    /** A book and quill's pages; null keeps the material's. */
    @SculkExperimental
    public var writableBook: WritableBook? = null
    internal val container = mutableListOf<ItemSpec>()
    internal val bundle = mutableListOf<ItemSpec>()
    internal val chargedProjectiles = mutableListOf<ItemSpec>()

    /** The tooltip's background and frame, `assets/<namespace>/textures/gui/sprites/tooltip/<path>_*`; null keeps the default. */
    @SculkExperimental
    public var tooltipStyle: Key? = null
    internal val hiddenComponents = linkedSetOf<Key>()

    /** A filled map's ink colour. Minecraft 26.3 removed it: there [ItemSpec.check] reports it unsupported. */
    @SculkExperimental
    public var mapColor: Color? = null

    /**
     * Whether the client wraps tooltip lines too long for the screen (`tooltip_display.split_lines`,
     * Minecraft 26.4); false keeps each line whole. Null leaves Minecraft's default. Older servers
     * have no such field: there [ItemSpec.check] reports it unsupported.
     */
    @SculkExperimental
    public var splitLines: Boolean? = null
    internal val components = linkedMapOf<DataComponentType, RawComponent>()
    internal var base: ItemStack? = null

    /** Marks stacks of this spec as the custom item [id], see [CustomItems]. */
    public var id: Key? = null
    internal val data = mutableListOf<PdcValue<*>>()
    internal val values = linkedMapOf<String, String>()

    /** Appends lore lines, each a MiniMessage template. */
    public fun lore(vararg lines: String) {
        lore += lines
    }

    /** Replaces the lore. */
    public fun lore(lines: List<String>) {
        lore.clear()
        lore += lines
    }

    /** Adds [enchantment] at [level], replacing an earlier level for it. Unrestricted: any level up to 255 on any item. */
    public fun enchant(enchantment: Key, level: Int = 1) {
        enchantments[enchantment] = level
    }

    /** [enchant] by the enchantment itself; reading a registered enchantment needs a running server. */
    public fun enchant(enchantment: Enchantment, level: Int = 1) {
        enchant(enchantment.key, level)
    }

    /** Stores [enchantment] at [level] in an enchanted book, replacing an earlier level for it; an anvil applies it to another item. */
    @SculkExperimental
    public fun storeEnchantment(enchantment: Key, level: Int = 1) {
        storedEnchantments[enchantment] = level
    }

    /** Hides [parts] of the tooltip. */
    public fun hide(vararg parts: TooltipPart) {
        hidden += parts
    }

    /**
     * Hides the tooltip lines of the [components], by key, such as `minecraft:potion_contents`;
     * [ItemSpec.check] confirms each exists. On Paper 1.21.4, which has no `tooltip_display`, a
     * component with its own `show_in_tooltip` flag is hidden through it and any other hides every
     * additional line (`hide_additional_tooltip`), which is more than asked.
     */
    @SculkExperimental
    public fun hide(vararg components: Key) {
        hiddenComponents += components
    }

    /** [hide] by component type. */
    @SculkExperimental
    public fun hide(vararg types: DataComponentType) {
        types.forEach { hiddenComponents += it.key() }
    }

    /**
     * Adds a modifier of [amount] to [attribute] while the item is in [slot]. Writing any modifier
     * replaces the material's own, as in Minecraft: a sword given luck loses its attack damage
     * unless the spec adds that too. Two modifiers of one attribute need different [id]s.
     */
    @SculkExperimental
    public fun attribute(
        attribute: Key,
        amount: Double,
        operation: AttributeModifier.Operation = AttributeModifier.Operation.ADD_NUMBER,
        slot: EquipmentSlotGroup = EquipmentSlotGroup.ANY,
        id: Key? = null,
    ) {
        attributes +=
            if (id == null) ItemAttribute(attribute, amount, operation, slot) else ItemAttribute(attribute, amount, operation, slot, id)
    }

    /** Fills a shulker box or other container item with [items], in slot order. */
    @SculkExperimental
    public fun container(vararg items: ItemSpec) {
        container.clear()
        container += items
    }

    /** Fills a bundle with [items]. */
    @SculkExperimental
    public fun bundle(vararg items: ItemSpec) {
        bundle.clear()
        bundle += items
    }

    /** Loads a crossbow with [projectiles], at most three. */
    @SculkExperimental
    public fun chargedProjectiles(vararg projectiles: ItemSpec) {
        chargedProjectiles.clear()
        chargedProjectiles += projectiles
    }

    /**
     * Writes [value] to [type] exactly as given, after every component the spec models, replacing
     * what a property wrote to the same type; tooltip hiding and persistent data come later still.
     * An escape hatch for components Sculk does not model: Sculk checks nothing about [value], so
     * staying within Minecraft's limits is the caller's job.
     */
    @SculkExperimental
    public fun <T : Any> component(type: DataComponentType.Valued<T>, value: T) {
        components[type] = RawComponent.Valued(type, value)
    }

    /** Sets the flag component [type], such as `DataComponentTypes.GLIDER`; see the valued overload. */
    @SculkExperimental
    public fun component(type: DataComponentType.NonValued) {
        components[type] = RawComponent.Flag(type)
    }

    /** Removes [type] from the item, including a default the material has, such as its attribute modifiers. */
    @SculkExperimental
    public fun remove(type: DataComponentType) {
        components[type] = RawComponent.Removed(type)
    }

    /** Stores [value] under [key] in the stack's persistent data. */
    public fun <T : Any> data(key: PdcKey<T>, value: T) {
        data.removeAll { it.key.key == key.key }
        data += PdcValue(key, value)
    }

    /**
     * Gives the templates `<key>` as [value]'s text, unparsed, so a player's name or a price can
     * appear in [name] or [lore] without becoming markup: `name = "<primary><player>"` with
     * `value("player", target.name)`.
     */
    public fun value(key: String, value: Any) {
        values[key] = value.toString()
    }

    internal fun build(): ItemSpec = ItemSpec.of(this)

    internal companion object {
        @OptIn(SculkExperimental::class)
        fun from(spec: ItemSpec): ItemSpecBuilder = ItemSpecBuilder(spec.type).apply {
            amount = spec.amount
            name = spec.name
            lore += spec.lore
            enchantments += spec.enchantments
            storedEnchantments += spec.storedEnchantments
            glint = spec.glint
            unbreakable = spec.unbreakable
            hideTooltip = spec.hideTooltip
            hidden += spec.hidden
            model = spec.model
            customModel = spec.customModel
            maxStackSize = spec.maxStackSize
            maxDamage = spec.maxDamage
            damage = spec.damage
            rarity = spec.rarity
            dyedColor = spec.dyedColor
            weapon = spec.weapon
            blocksAttacks = spec.blocksAttacks
            attackRange = spec.attackRange
            swingAnimation = spec.swingAnimation
            useEffects = spec.useEffects
            piercingWeapon = spec.piercingWeapon
            kineticWeapon = spec.kineticWeapon
            minimumAttackCharge = spec.minimumAttackCharge
            customName = spec.customName
            consumable = spec.consumable
            food = spec.food
            useCooldown = spec.useCooldown
            useRemainder = spec.useRemainder
            equippable = spec.equippable
            glider = spec.glider
            tool = spec.tool
            attributes += spec.attributes
            deathProtection = spec.deathProtection
            damageResistant = spec.damageResistant
            repairable = spec.repairable
            enchantable = spec.enchantable
            profile = spec.profile
            potion = spec.potion
            writtenBook = spec.writtenBook
            writableBook = spec.writableBook
            container += spec.container
            bundle += spec.bundle
            chargedProjectiles += spec.chargedProjectiles
            tooltipStyle = spec.tooltipStyle
            hiddenComponents += spec.hiddenComponents
            mapColor = spec.mapColor
            splitLines = spec.splitLines
            spec.components.forEach { components[it.type] = it }
            base = spec.base
            id = spec.id
            data += spec.data
            values += spec.values
        }
    }
}

/**
 * Describes an item:
 *
 * ```kotlin
 * val blade = item(Material.DIAMOND_SWORD) {
 *     name = "<gradient:#7f5af0:#2cb67d>Sculk Blade"
 *     lore("<muted>Hums when the Warden is near.")
 *     enchant(Enchantment.SHARPNESS, 5)
 *     hide(TooltipPart.ENCHANTMENTS)
 *     unbreakable = true
 * }
 * player.inventory.addItem(blade.create())
 * ```
 */
@SculkStable
public fun item(type: Material, build: ItemSpecBuilder.() -> Unit = {}): ItemSpec = ItemSpecBuilder(type).apply(build).build()
