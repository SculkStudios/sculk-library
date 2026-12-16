@file:OptIn(SculkExperimental::class)
@file:JvmName("Items")

package studio.sculk.item

import io.papermc.paper.datacomponent.DataComponentType
import io.papermc.paper.registry.RegistryKey
import net.kyori.adventure.key.Key
import net.kyori.adventure.text.Component
import net.kyori.adventure.text.ComponentLike
import net.kyori.adventure.text.minimessage.tag.resolver.Placeholder
import net.kyori.adventure.text.minimessage.tag.resolver.TagResolver
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer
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
import studio.sculk.annotation.SculkInternal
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
    // Every property in one value, so equals and hashCode cover each without listing it; cheap fields first,
    // since a data class compares in declaration order and menus compare every slot's spec on each redraw.
    @OptIn(SculkExperimental::class)
    private data class State(
        val type: Material,
        val amount: Int,
        val unbreakable: Boolean,
        val hideTooltip: Boolean,
        val hideVanillaLines: Boolean,
        val glint: Boolean?,
        val maxStackSize: Int?,
        val maxDamage: Int?,
        val damage: Int?,
        val rarity: ItemRarity?,
        // Compared by bits, as every float of a spec is, so -0 and 0 differ and NaN equals itself.
        val minimumAttackChargeBits: Int?,
        val name: String?,
        val id: Key?,
        val model: Key?,
        val dyedColor: Color?,
        val customModel: CustomModel?,
        val weapon: Weapon?,
        val blocksAttacks: BlocksAttacks?,
        val attackRange: AttackRange?,
        val swingAnimation: SwingAnimation?,
        val useEffects: UseEffects?,
        val piercingWeapon: PiercingWeapon?,
        val kineticWeapon: KineticWeapon?,
        val glider: Boolean,
        val enchantable: Int?,
        val customName: String?,
        val consumable: Consumable?,
        val food: Food?,
        val useCooldown: UseCooldown?,
        val equippable: Equippable?,
        val tool: Tool?,
        val attributes: List<ItemAttribute>,
        val deathProtection: DeathProtection?,
        val damageResistant: Key?,
        val repairable: KeySet?,
        val profile: Profile?,
        val potion: Potion?,
        val writtenBook: WrittenBook?,
        val writableBook: WritableBook?,
        val tooltipStyle: Key?,
        val hiddenComponents: Set<Key>,
        val mapColor: Color?,
        val splitLines: Boolean?,
        val useRemainder: ItemSpec?,
        val container: List<ItemSpec>,
        val bundle: List<ItemSpec>,
        val chargedProjectiles: List<ItemSpec>,
        val components: List<RawComponent>,
        val base: ItemStack?,
        val lore: List<String>,
        val enchantments: Map<Key, Int>,
        val storedEnchantments: Map<Key, Int>,
        val hidden: Set<TooltipPart>,
        val data: List<PdcValue<*>>,
        val values: Map<String, String>,
        val componentValues: Map<String, Component>,
    )

    @OptIn(SculkExperimental::class)
    private val state = State(
        type = builder.type,
        amount = builder.amount,
        unbreakable = builder.unbreakable,
        hideTooltip = builder.hideTooltip,
        hideVanillaLines = builder.hideVanillaLines,
        glint = builder.glint,
        maxStackSize = builder.maxStackSize,
        maxDamage = builder.maxDamage,
        damage = builder.damage,
        rarity = builder.rarity,
        minimumAttackChargeBits = builder.minimumAttackCharge?.also {
            require(it in 0f..1f) { "minimumAttackCharge must be 0 to 1, was $it" }
        }?.toBits(),
        name = builder.name,
        id = builder.id,
        model = builder.model,
        dyedColor = builder.dyedColor,
        customModel = builder.customModel,
        weapon = builder.weapon,
        blocksAttacks = builder.blocksAttacks,
        attackRange = builder.attackRange,
        swingAnimation = builder.swingAnimation,
        useEffects = builder.useEffects,
        piercingWeapon = builder.piercingWeapon,
        kineticWeapon = builder.kineticWeapon,
        glider = builder.glider,
        enchantable = builder.enchantable,
        customName = builder.customName,
        consumable = builder.consumable,
        food = builder.food,
        useCooldown = builder.useCooldown,
        equippable = builder.equippable,
        tool = builder.tool,
        attributes = builder.attributes.toList(),
        deathProtection = builder.deathProtection,
        damageResistant = builder.damageResistant,
        repairable = builder.repairable,
        profile = builder.profile,
        potion = builder.potion,
        writtenBook = builder.writtenBook,
        writableBook = builder.writableBook,
        tooltipStyle = builder.tooltipStyle,
        hiddenComponents = builder.hiddenComponents.toSet(),
        mapColor = builder.mapColor,
        splitLines = builder.splitLines,
        useRemainder = builder.useRemainder,
        container = builder.container.toList(),
        bundle = builder.bundle.toList(),
        chargedProjectiles = builder.chargedProjectiles.toList(),
        components = builder.components.values.toList(),
        base = builder.base,
        lore = builder.lore.toList(),
        enchantments = builder.enchantments.toMap(),
        storedEnchantments = builder.storedEnchantments.toMap(),
        hidden = builder.hidden.toSet(),
        data = builder.data.toList(),
        values = builder.values.toMap(),
        componentValues = builder.componentValues.toMap(),
    )

    public val type: Material get() = state.type
    public val amount: Int get() = state.amount
    public val name: String? get() = state.name
    public val lore: List<String> get() = state.lore
    public val enchantments: Map<Key, Int> get() = state.enchantments

    /** Enchantments an enchanted book holds for an anvil to apply (`stored_enchantments`), by key and level. */
    @SculkExperimental
    public val storedEnchantments: Map<Key, Int> get() = state.storedEnchantments
    public val glint: Boolean? get() = state.glint
    public val unbreakable: Boolean get() = state.unbreakable
    public val hideTooltip: Boolean get() = state.hideTooltip
    public val hidden: Set<TooltipPart> get() = state.hidden

    /** Whether only the name and lore show; see [ItemSpecBuilder.hideVanillaLines]. */
    @SculkExperimental
    public val hideVanillaLines: Boolean get() = state.hideVanillaLines
    public val model: Key? get() = state.model
    public val customModel: CustomModel? get() = state.customModel
    public val maxStackSize: Int? get() = state.maxStackSize
    public val maxDamage: Int? get() = state.maxDamage
    public val damage: Int? get() = state.damage
    public val rarity: ItemRarity? get() = state.rarity
    public val dyedColor: Color? get() = state.dyedColor

    @SculkExperimental
    public val weapon: Weapon? get() = state.weapon

    @SculkExperimental
    public val blocksAttacks: BlocksAttacks? get() = state.blocksAttacks

    @SculkExperimental
    public val attackRange: AttackRange? get() = state.attackRange

    @SculkExperimental
    public val swingAnimation: SwingAnimation? get() = state.swingAnimation

    @SculkExperimental
    public val useEffects: UseEffects? get() = state.useEffects

    @SculkExperimental
    public val piercingWeapon: PiercingWeapon? get() = state.piercingWeapon

    @SculkExperimental
    public val kineticWeapon: KineticWeapon? get() = state.kineticWeapon

    @SculkExperimental
    public val minimumAttackCharge: Float? get() = state.minimumAttackChargeBits?.let { Float.fromBits(it) }

    /** The name as if renamed in an anvil (`custom_name`): a template like [name], shown instead of it, not italic unless it says so. */
    @SculkExperimental
    public val customName: String? get() = state.customName

    @SculkExperimental
    public val consumable: Consumable? get() = state.consumable

    @SculkExperimental
    public val food: Food? get() = state.food

    @SculkExperimental
    public val useCooldown: UseCooldown? get() = state.useCooldown

    @SculkExperimental
    public val useRemainder: ItemSpec? get() = state.useRemainder

    @SculkExperimental
    public val equippable: Equippable? get() = state.equippable

    @SculkExperimental
    public val glider: Boolean get() = state.glider

    @SculkExperimental
    public val tool: Tool? get() = state.tool

    @SculkExperimental
    public val attributes: List<ItemAttribute> get() = state.attributes

    @SculkExperimental
    public val deathProtection: DeathProtection? get() = state.deathProtection

    @SculkExperimental
    public val damageResistant: Key? get() = state.damageResistant

    @SculkExperimental
    public val repairable: KeySet? get() = state.repairable

    @SculkExperimental
    public val enchantable: Int? get() = state.enchantable

    @SculkExperimental
    public val profile: Profile? get() = state.profile

    @SculkExperimental
    public val potion: Potion? get() = state.potion

    @SculkExperimental
    public val writtenBook: WrittenBook? get() = state.writtenBook

    @SculkExperimental
    public val writableBook: WritableBook? get() = state.writableBook

    @SculkExperimental
    public val container: List<ItemSpec> get() = state.container

    @SculkExperimental
    public val bundle: List<ItemSpec> get() = state.bundle

    @SculkExperimental
    public val chargedProjectiles: List<ItemSpec> get() = state.chargedProjectiles

    @SculkExperimental
    public val tooltipStyle: Key? get() = state.tooltipStyle

    /** Components, by key, whose tooltip lines are hidden; see [ItemSpecBuilder.hide]. */
    @SculkExperimental
    public val hiddenComponents: Set<Key> get() = state.hiddenComponents

    @SculkExperimental
    public val mapColor: Color? get() = state.mapColor

    /** Whether the client wraps long tooltip lines; see [ItemSpecBuilder.splitLines]. */
    @SculkExperimental
    public val splitLines: Boolean? get() = state.splitLines

    /** Components written as given, after every modelled one; see [ItemSpecBuilder.component]. */
    @SculkExperimental
    public val components: List<RawComponent> get() = state.components

    // The stack a spec read by from() starts from; never handed out, so it never changes.
    internal val base: ItemStack? get() = state.base

    /** Marks stacks of this spec as a custom item, see [CustomItems.identify]. */
    public val id: Key? get() = state.id
    public val data: List<PdcValue<*>> get() = state.data

    /**
     * Values the templates read as `<key>`, never parsed: each as its text, also where a component was given,
     * which the templates show with its own colours and style.
     */
    public val values: Map<String, String> get() = state.values

    internal val componentValues: Map<String, Component> get() = state.componentValues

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
     * A new stack built from this spec, with [name] and [lore] rendered by [text] and [resolver]; one of the
     * spec's own [values] wins over a tag of the same name in [resolver]. Any thread; the stack is new and
     * unshared. Throws [IllegalArgumentException] for a spec [check] would reject, including one that sets a
     * component this server does not have: leaving that component out would hand players a different item than
     * the spec describes (a shield that does not block, a sword with the default reach), so a caller that
     * cannot rule this out calls [check] first.
     */
    public fun create(text: Text = Text.DEFAULT, resolver: TagResolver = TagResolver.empty()): ItemStack =
        ItemCompiler.create(this, text, withOwnValues(resolver))

    /** [outside] with this spec's own [values] over it, for a companion module that renders [name] or [lore] itself. */
    @SculkInternal
    public fun withOwnValues(outside: TagResolver): TagResolver =
        // The last resolver that has a tag answers it, so the spec's own values win: they name what this one item shows.
        if (values.isEmpty()) outside else TagResolver.resolver(outside, valueResolver)

    internal val valueResolver: TagResolver by lazy {
        TagResolver.resolver(
            values.map { (key, value) ->
                componentValues[key]?.let { Placeholder.component(key, it) } ?: Placeholder.unparsed(key, value)
            },
        )
    }

    /** A copy with [change] applied on top of this spec. */
    public fun with(change: ItemSpecBuilder.() -> Unit): ItemSpec = ItemSpecBuilder.from(this).apply(change).build()

    // Zero until first computed. A spec never changes once built, so racing threads compute the same
    // value and an int write cannot tear: the String.hashCode idiom, without a lock.
    private var hash: Int = 0

    // state.equals, not ==: == calls Intrinsics.areEqual, whose one equals call site every Kotlin == shares, so
    // the JIT cannot bind State.equals through it; the direct call binds statically, as State is final.
    override fun equals(other: Any?): Boolean =
        this === other || (other is ItemSpec && (hash == 0 || other.hash == 0 || hash == other.hash) && state.equals(other.state))

    override fun hashCode(): Int = hash.takeIf { it != 0 } ?: state.hashCode().also { hash = it }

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
         * Copies on the calling thread: any thread for a stack of its own, the owner's thread for one in a live
         * inventory.
         */
        @SculkExperimental
        public fun from(stack: ItemStack): SculkResult<ItemSpec> {
            if (stack.isEmpty) return SculkFailure.InvalidInput("item stack", "a stack that is not empty", "${stack.type} x${stack.amount}")
            if (stack.amount > MAX_STACK) {
                return SculkFailure.InvalidInput("item stack", "at most $MAX_STACK items", stack.amount.toString())
            }
            val builder = ItemSpecBuilder(stack.type)
            builder.amount = stack.amount
            builder.base = stack.clone()
            return SculkResult.success(builder.build())
        }

        internal fun of(builder: ItemSpecBuilder): ItemSpec = ItemSpec(builder)

        /** A builder for a spec of [type], for Java, which cannot pass [item] a receiver lambda; finish it with [ItemSpecBuilder.build]. */
        @JvmStatic
        public fun builder(type: Material): ItemSpecBuilder = ItemSpecBuilder(type)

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

    /**
     * The item's name, a MiniMessage template; null keeps the material's own name. Minecraft names heads, potions,
     * written books and some other items from what they hold, and a stack read with [ItemSpec.from] may have been renamed;
     * on those the name is written as [customName] too, which shows over it.
     */
    public var name: String? = null
    internal val lore = mutableListOf<String>()
    internal val enchantments = linkedMapOf<Key, Int>()
    internal val storedEnchantments = linkedMapOf<Key, Int>()

    /** Forces the enchantment glint on or off; null leaves it to the enchantments. */
    public var glint: Boolean? = null

    /** Whether the item never takes durability damage. */
    public var unbreakable: Boolean = false

    /**
     * Hides the whole tooltip, name and lore included, even with [hideVanillaLines] set. A player in the creative
     * inventory still sees the name, and on 1.21.4 the lore.
     */
    public var hideTooltip: Boolean = false

    /**
     * Hides the lines Minecraft adds below the name and around the lore: attributes, enchantments, potion effects,
     * armour trim, a bundle's contents. The name and the lore show, as a menu button wants, also on a stack read with
     * [ItemSpec.from] that hid its tooltip or its lore; whatever else such a stack hides stays hidden. Lore hidden here
     * too, with [hide] and `minecraft:lore`, stays hidden from 1.21.5; 1.21.4 has no way to hide it alone and shows it.
     *
     * Minecraft gives no way to hide the text of a smithing template or a disc fragment from 1.21.5, or on 1.21.4 the
     * effect of an ominous bottle and, in creative mode, those of a suspicious stew. To show one of these with no line
     * but your own, use a material without such text, such as paper, and set [model] to the item's key. On 1.21.4 a
     * numbered map has its name written as [customName] too, the only way to hide its number. The lines a player turns on
     * with F3+H, and the warning an operator sees on a block that carries commands, always show.
     */
    @SculkExperimental
    public var hideVanillaLines: Boolean = false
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

    // The values given as components; [values] holds the plain text of each under the same key.
    internal val componentValues = linkedMapOf<String, Component>()

    /** Appends lore lines, each a MiniMessage template; a line that sets no colour is gray, and none is italic unless it says so. */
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
     * `value("player", target.name)`. A [ComponentLike], such as another item's name, is inserted as built.
     */
    public fun value(key: String, value: Any) {
        if (value is ComponentLike) {
            val component = value.asComponent()
            componentValues[key] = component
            values[key] = PlainTextComponentSerializer.plainText().serialize(component)
        } else {
            componentValues.remove(key)
            values[key] = value.toString()
        }
    }

    /** The spec these values describe. Throws [IllegalArgumentException] for values a spec refuses, as [item] does. */
    public fun build(): ItemSpec = ItemSpec.of(this)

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
            hideVanillaLines = spec.hideVanillaLines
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
            componentValues += spec.componentValues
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
