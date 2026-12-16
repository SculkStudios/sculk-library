@file:OptIn(SculkExperimental::class)

package studio.sculk.item

import io.papermc.paper.registry.RegistryKey
import kotlinx.serialization.KSerializer
import kotlinx.serialization.descriptors.SerialDescriptor
import kotlinx.serialization.encoding.Decoder
import kotlinx.serialization.encoding.Encoder
import kotlinx.serialization.modules.SerializersModule
import net.kyori.adventure.key.Key
import org.bukkit.Color
import org.bukkit.Material
import org.bukkit.attribute.AttributeModifier
import org.bukkit.inventory.EquipmentSlotGroup
import org.bukkit.inventory.ItemRarity
import studio.sculk.SculkFailure
import studio.sculk.SculkResult
import studio.sculk.annotation.SculkExperimental
import studio.sculk.config.ConfigSection
import studio.sculk.registry.Registries
import studio.sculk.registry.RegistryNames
import studio.sculk.text.LegacyText
import java.util.Locale

/**
 * [ItemSpec]s in configuration files, in a shape an operator can write and read:
 *
 * ```yaml
 * reward:
 *   material: diamond_sword          # any name Registries.parse reads: DIAMOND_SWORD, Diamond Sword
 *   amount: 1
 *   name: "<gradient:#7f5af0:#2cb67d>Sculk Blade"
 *   lore: ["<muted>Hums when the Warden is near."]
 *   enchants: { sharpness: 5, DAMAGE_UNDEAD: 2 }
 *   glint: true
 *   unbreakable: true
 *   head: Notch                       # on player_head: a name, UUID, skin URL or Base64 texture
 *   flags: [enchantments, minecraft:trim]
 *   custom-model-data: { floats: [7.0], strings: [warden] }
 *   attributes:
 *     - { attribute: attack_damage, amount: 8, operation: add_value, slot: mainhand }
 * ```
 *
 * The keys are a superset of XSeries' XItemStack, so its files load: `glow`, `skull`, `enchants`,
 * `stored-enchants`, `flags` such as `HIDE_ENCHANTS`, `custom-model-data` as a number, `lore` as one
 * string with line breaks, and names with `&` colour codes, which [LegacyText] converts when a line
 * has codes and no `<`. Keys match without regard to case, `-` or `_`.
 *
 * [read] is strict: a key it does not know is an error naming the closest known key, so a typo is
 * caught at load. [ItemImport] reads the rest of XItemStack's keys and Bukkit's `ItemStack.serialize`
 * leniently and reports what it drops. Registry names (enchantments, attributes) are resolved against
 * the running server, so reading needs one; the material needs none.
 */
@SculkExperimental
public object ItemConfig {
    /** The spec the section [section] describes, or an [SculkFailure.InvalidInput] naming the first key that is wrong. */
    public fun read(section: Map<String, Any?>): SculkResult<ItemSpec> = read(section, ServerNames)

    internal fun read(section: Map<String, Any?>, names: (RegistryKey<*>) -> RegistryNames): SculkResult<ItemSpec> =
        ItemReader(section, names, lenient = false).read().let { it.spec }

    /**
     * [spec] as a section [read] turns back into an equal spec, keys in the order the class
     * description shows. An [SculkFailure.InvalidInput] naming the properties that have no
     * configuration form: a spec read from a stack, raw components, persistent data, values and
     * the components the shape above does not cover, such as combat, food and containers.
     */
    public fun write(spec: ItemSpec): SculkResult<Map<String, Any?>> = ItemWriter.write(spec)

    /** Reads and writes an [ItemSpec] through [read] and [write]; register it with [serializers]. */
    public val serializer: KSerializer<ItemSpec> = ItemSpecSerializer

    /** A module with [serializer] for `@Contextual ItemSpec` properties: `serializers = ItemConfig.serializers`. */
    public val serializers: SerializersModule = SerializersModule { contextual(ItemSpec::class, ItemSpecSerializer) }

    private object ServerNames : (RegistryKey<*>) -> RegistryNames {
        override fun invoke(registry: RegistryKey<*>): RegistryNames = Registries.names(registry)
    }
}

private object ItemSpecSerializer : KSerializer<ItemSpec> {
    override val descriptor: SerialDescriptor = ConfigSection.descriptor

    override fun deserialize(decoder: Decoder): ItemSpec =
        when (val read = ItemConfig.read(decoder.decodeSerializableValue(ConfigSection))) {
            is SculkResult.Success -> read.value
            is SculkFailure -> throw IllegalArgumentException(read.describe())
        }

    override fun serialize(encoder: Encoder, value: ItemSpec) {
        when (val written = ItemConfig.write(value)) {
            is SculkResult.Success -> encoder.encodeSerializableValue(ConfigSection, written.value)
            is SculkFailure -> throw IllegalArgumentException(written.describe())
        }
    }
}

/** Reads one item section; in [lenient] mode unknown keys and values are dropped and reported instead of failing. */
internal class ItemReader(section: Map<String, Any?>, private val names: (RegistryKey<*>) -> RegistryNames, private val lenient: Boolean) {
    class Read(val spec: SculkResult<ItemSpec>, val dropped: List<String>)

    private class Rejected(val failure: SculkFailure) : RuntimeException(null, null, false, false)

    private val entries: Map<String, Pair<String, Any?>> = section.entries.associate { (key, value) -> normalise(key) to (key to value) }
    private val used = mutableSetOf<String>()
    private val dropped = mutableListOf<String>()

    fun read(): Read {
        val spec = try {
            SculkResult.success(build())
        } catch (rejected: Rejected) {
            rejected.failure
        } catch (invalid: IllegalArgumentException) {
            SculkFailure.InvalidInput("item", "a valid item", invalid.message ?: "an invalid item")
        }
        return Read(spec, dropped.toList())
    }

    private fun build(): ItemSpec {
        val material = material(take("material", "type") ?: fail("material", "a material such as diamond_sword", "nothing"))
        val builder = ItemSpecBuilder(material)
        field("amount") { builder.amount = int("amount", it) }
        field("name", "display-name") { builder.name = template(text("name", it)) }
        field("custom-name") { builder.customName = template(text("custom-name", it)) }
        field("lore") { builder.lore(lines("lore", it).map(::template)) }
        field("enchants", "enchantments") { enchants("enchants", it).forEach { (key, level) -> builder.enchant(key, level) } }
        field("stored-enchants", "stored-enchantments") {
            enchants("stored-enchants", it).forEach { (key, level) -> builder.storeEnchantment(key, level) }
        }
        field("glint", "glow") { builder.glint = bool("glint", it) }
        field("unbreakable") { builder.unbreakable = bool("unbreakable", it) }
        field("hide-tooltip") { builder.hideTooltip = bool("hide-tooltip", it) }
        field("hide-vanilla-lines") { builder.hideVanillaLines = bool("hide-vanilla-lines", it) }
        field("split-lines") { builder.splitLines = bool("split-lines", it) }
        field("flags", "hide") { flags(it, builder) }
        field("item-model", "model") { builder.model = key("item-model", it) }
        field("custom-model-data") { builder.customModel = customModel(it) }
        field("max-stack-size") { builder.maxStackSize = int("max-stack-size", it) }
        field("max-damage") { builder.maxDamage = int("max-damage", it) }
        field("damage", "durability") { builder.damage = int("damage", it) }
        field("rarity") { builder.rarity = rarity(it) }
        field("color", "dyed-color") { builder.dyedColor = color("color", it) }
        field("head", "skull") { head ->
            orDrop("head") {
                when (val profile = Heads.parse(text("head", head))) {
                    is SculkResult.Success -> builder.profile = profile.value
                    is SculkFailure -> throw Rejected(profile)
                }
            }
        }
        field("attributes") { list("attributes", it).forEachIndexed { index, entry -> attribute(index, entry, builder) } }
        field("tooltip-style") { builder.tooltipStyle = key("tooltip-style", it) }
        field("enchantable") { builder.enchantable = int("enchantable", it) }
        field("id") { builder.id = key("id", it) }
        val unknown = entries.keys - used
        if (unknown.isNotEmpty()) {
            if (lenient) {
                unknown.forEach { dropped += entries.getValue(it).first }
            } else {
                val first = entries.getValue(unknown.first()).first
                val closest = RegistryNames.closest(first, KNOWN, 1).firstOrNull()
                fail(first, "a key an item section has", "'$first'", closest?.let { "Did you mean $it?" })
            }
        }
        return builder.build()
    }

    private fun take(vararg aliases: String): Any? {
        for (alias in aliases) {
            val key = normalise(alias)
            val entry = entries[key] ?: continue
            used += key
            return entry.second ?: continue
        }
        return null
    }

    // Each optional key is read on its own, so in lenient mode a bad value drops only that key.
    private inline fun field(vararg aliases: String, read: (Any) -> Unit) {
        val value = take(*aliases) ?: return
        orDrop(aliases.first()) { read(value) }
    }

    private fun fail(key: String, expected: String, received: String, hint: String? = null): Nothing =
        throw Rejected(SculkFailure.InvalidInput("item $key", expected, received, hint))

    // In lenient mode a value that cannot be read is dropped and reported, and the item goes on without it.
    private inline fun <T> orDrop(key: String, block: () -> T): T? = try {
        block()
    } catch (rejected: Rejected) {
        if (!lenient) throw rejected
        dropped += "$key (${rejected.failure.describe()})"
        null
    } catch (invalid: IllegalArgumentException) {
        if (!lenient) throw invalid
        dropped += "$key (${invalid.message})"
        null
    }

    private fun material(value: Any): Material {
        val text = text("material", value)
        val key = when (val resolved = VanillaItems.names.resolve(text)) {
            is SculkResult.Success -> resolved.value
            is SculkFailure -> throw Rejected(resolved)
        }
        return Material.matchMaterial(key.asString()) ?: fail("material", "a material", "'$text'")
    }

    private fun enchants(key: String, value: Any): Map<Key, Int> = map(key, value).entries.mapNotNull { (name, level) ->
        orDrop("$key.$name") { entry(RegistryKey.ENCHANTMENT, "$key.$name", name) to int("$key.$name", level ?: 1) }
    }.toMap()

    private fun entry(registry: RegistryKey<*>, key: String, text: String): Key = when (val resolved = names(registry).resolve(text)) {
        is SculkResult.Success -> resolved.value
        is SculkFailure -> fail(key, "a registered ${registry.key().value()}", "'$text'", resolved.hint)
    }

    private fun flags(value: Any, builder: ItemSpecBuilder) {
        list("flags", value).forEach { raw ->
            val flag = text("flags", raw ?: "")
            orDrop("flags.$flag") {
                if (':' in flag) {
                    builder.hide(key("flags", flag))
                } else {
                    val part = FLAGS[RegistryNames.constant(flag)] ?: fail("flags", "a tooltip part or a component key", "'$flag'")
                    when (part) {
                        is TooltipPart -> builder.hide(part)
                        is Key -> builder.hide(part)
                    }
                }
            }
        }
    }

    private fun customModel(value: Any): CustomModel = when (value) {
        is Number -> CustomModel(floats = listOf(value.toFloat()))

        is String -> value.toFloatOrNull()?.let { CustomModel(floats = listOf(it)) } ?: CustomModel(strings = listOf(value))

        is List<*> -> CustomModel(floats = value.map { decimal("custom-model-data", it).toFloat() })

        is Map<*, *> -> {
            val model = map("custom-model-data", value)
            val known = setOf("floats", "flags", "strings", "colors")
            (model.keys - known).firstOrNull()?.let { fail("custom-model-data.$it", "floats, flags, strings or colors", "'$it'") }
            CustomModel(
                floats = model["floats"]?.let {
                    list("custom-model-data.floats", it)
                }.orEmpty().map { decimal("custom-model-data.floats", it).toFloat() },
                flags = model["flags"]?.let { list("custom-model-data.flags", it) }.orEmpty().map { bool("custom-model-data.flags", it) },
                strings = model["strings"]?.let { list("custom-model-data.strings", it) }.orEmpty().map {
                    text(
                        "custom-model-data.strings",
                        it ?: "",
                    )
                },
                colors = model["colors"]?.let {
                    list("custom-model-data.colors", it)
                }.orEmpty().map { color("custom-model-data.colors", it) },
            )
        }

        else -> fail("custom-model-data", "a number, a text or a section of floats, flags, strings and colors", "'$value'")
    }

    private fun rarity(value: Any): ItemRarity {
        val text = text("rarity", value)
        return ItemRarity.entries.firstOrNull { it.name == RegistryNames.constant(text) }
            ?: fail("rarity", "one of ${ItemRarity.entries.joinToString { it.name.lowercase() }}", "'$text'")
    }

    private fun attribute(index: Int, value: Any?, builder: ItemSpecBuilder) {
        val where = "attributes[$index]"
        orDrop(where) {
            val entry = map(where, value ?: emptyMap<String, Any?>()).mapKeys { normalise(it.key) }
            val name = entry[normalise("attribute")] ?: entry[normalise("AttributeName")] ?: entry["type"]
                ?: fail(where, "an attribute such as attack_damage", "nothing")
            val attribute = entry(RegistryKey.ATTRIBUTE, "$where.attribute", text(where, name))
            val amount = decimal("$where.amount", entry["amount"] ?: fail("$where.amount", "a number", "nothing"))
            val operation = entry["operation"]?.let { operation(where, it) } ?: AttributeModifier.Operation.ADD_NUMBER
            val slot = entry["slot"]?.let { slot(where, it) } ?: EquipmentSlotGroup.ANY
            val id = entry["id"]?.let { key("$where.id", it) }
            builder.attribute(attribute, amount, operation, slot, id)
        }
    }

    private fun operation(where: String, value: Any): AttributeModifier.Operation {
        val text = text("$where.operation", value)
        return OPERATIONS[RegistryNames.constant(text)]
            ?: fail("$where.operation", "add_value, add_multiplied_base or add_multiplied_total", "'$text'")
    }

    private fun slot(where: String, value: Any): EquipmentSlotGroup {
        val text = text("$where.slot", value)
        return EquipmentSlotGroup.getByName(text.lowercase(Locale.ROOT).replace("_", ""))
            ?: EquipmentSlotGroup.getByName(text.lowercase(Locale.ROOT))
            ?: fail("$where.slot", "any, mainhand, offhand, hand, head, chest, legs, feet, armor or body", "'$text'")
    }

    private fun template(text: String): String = if ('<' !in text && LegacyText.isLegacy(text)) LegacyText.toTemplate(text) else text

    private fun text(key: String, value: Any): String = when (value) {
        is String -> value
        is Number, is Boolean -> value.toString()
        else -> fail(key, "text", describe(value))
    }

    private fun lines(key: String, value: Any): List<String> = when (value) {
        is String -> value.split('\n')
        is List<*> -> value.flatMap { text(key, it ?: "").split('\n') }
        else -> fail(key, "a list of lines", describe(value))
    }

    private fun key(key: String, value: Any): Key {
        val text = text(key, value).trim()
        val full = if (':' in text) text else "minecraft:$text"
        if (!Key.parseable(full)) fail(key, "a key such as minecraft:stone", "'$text'")
        return Key.key(full)
    }

    private fun int(key: String, value: Any): Int = when {
        value is Int -> value

        value is Long && value in Int.MIN_VALUE..Int.MAX_VALUE -> value.toInt()

        value is Number && value.toDouble() % 1.0 == 0.0 && value.toDouble() in Int.MIN_VALUE.toDouble()..Int.MAX_VALUE.toDouble() ->
            value.toInt()

        value is String -> value.trim().toIntOrNull() ?: fail(key, "a whole number", "'$value'")

        else -> fail(key, "a whole number", describe(value))
    }

    private fun decimal(key: String, value: Any?): Double {
        val number = when (value) {
            is Number -> value.toDouble()
            is String -> value.trim().toDoubleOrNull()
            else -> null
        }
        return number?.takeIf { it.isFinite() } ?: fail(key, "a number", value?.let(::describe) ?: "nothing")
    }

    private fun bool(key: String, value: Any?): Boolean = when (value) {
        is Boolean -> value
        "true", "yes", "on" -> true
        "false", "no", "off" -> false
        else -> fail(key, "true or false", value?.let(::describe) ?: "nothing")
    }

    private fun color(key: String, value: Any?): Color {
        val text = value?.toString()?.trim() ?: fail(key, "a colour", "nothing")
        val hex = text.removePrefix("#")
        if (value is Number) return Color.fromRGB(value.toInt() and 0xFFFFFF)
        if (hex.length == 6) hex.toIntOrNull(16)?.let { return Color.fromRGB(it) }
        val parts = text.split(',').map { it.trim().toIntOrNull() }
        if (parts.size == 3 && parts.all { it != null && it in 0..255 }) {
            return Color.fromRGB(checkNotNull(parts[0]), checkNotNull(parts[1]), checkNotNull(parts[2]))
        }
        fail(key, "a colour such as #ff8800 or 255, 136, 0", "'$text'")
    }

    private fun list(key: String, value: Any): List<Any?> = value as? List<*> ?: listOf(value)

    private fun map(key: String, value: Any): Map<String, Any?> {
        val section = value as? Map<*, *> ?: fail(key, "a section", describe(value))
        return section.entries.associate { (name, inner) -> name.toString() to inner }
    }

    private fun describe(value: Any): String = when (value) {
        is Map<*, *> -> "a section"
        is List<*> -> "a list"
        else -> "'$value'"
    }

    companion object {
        /** Every key [ItemConfig.read] knows, in the order [ItemConfig.write] writes them. */
        val KNOWN = listOf(
            "material", "amount", "name", "custom-name", "lore", "enchants", "stored-enchants", "glint", "unbreakable", "hide-tooltip",
            "hide-vanilla-lines", "flags", "item-model", "custom-model-data", "max-stack-size", "max-damage", "damage", "rarity", "color",
            "head", "attributes", "tooltip-style", "enchantable", "id",
        )

        private val FLAGS: Map<String, Any> = mapOf(
            "ENCHANTMENTS" to TooltipPart.ENCHANTMENTS,
            "HIDE_ENCHANTS" to TooltipPart.ENCHANTMENTS,
            "ATTRIBUTES" to TooltipPart.ATTRIBUTES,
            "HIDE_ATTRIBUTES" to TooltipPart.ATTRIBUTES,
            "UNBREAKABLE" to TooltipPart.UNBREAKABLE,
            "HIDE_UNBREAKABLE" to TooltipPart.UNBREAKABLE,
            "DYED_COLOR" to TooltipPart.DYED_COLOR,
            "HIDE_DYE" to TooltipPart.DYED_COLOR,
            "HIDE_STORED_ENCHANTS" to Key.key("minecraft:stored_enchantments"),
            "HIDE_ARMOR_TRIM" to Key.key("minecraft:trim"),
            "HIDE_DESTROYS" to Key.key("minecraft:can_break"),
            "HIDE_PLACED_ON" to Key.key("minecraft:can_place_on"),
            "HIDE_POTION_EFFECTS" to Key.key("minecraft:potion_contents"),
        )

        private val OPERATIONS = mapOf(
            "ADD_VALUE" to AttributeModifier.Operation.ADD_NUMBER,
            "ADD_NUMBER" to AttributeModifier.Operation.ADD_NUMBER,
            "ADD_MULTIPLIED_BASE" to AttributeModifier.Operation.ADD_SCALAR,
            "ADD_SCALAR" to AttributeModifier.Operation.ADD_SCALAR,
            "MULTIPLY_BASE" to AttributeModifier.Operation.ADD_SCALAR,
            "ADD_MULTIPLIED_TOTAL" to AttributeModifier.Operation.MULTIPLY_SCALAR_1,
            "MULTIPLY_SCALAR_1" to AttributeModifier.Operation.MULTIPLY_SCALAR_1,
            "MULTIPLY_TOTAL" to AttributeModifier.Operation.MULTIPLY_SCALAR_1,
        )

        fun normalise(key: String): String = key.lowercase(Locale.ROOT).filter { it != '-' && it != '_' && !it.isWhitespace() }
    }
}

/** Writes the configuration form of a spec; see [ItemConfig.write]. */
internal object ItemWriter {
    fun write(spec: ItemSpec): SculkResult<Map<String, Any?>> {
        val unsupported = unsupported(spec)
        if (unsupported.isNotEmpty()) {
            return SculkFailure.InvalidInput(
                "item ${spec.type.key.value()}",
                "a spec configuration can hold",
                "a spec with ${unsupported.joinToString()}",
                hint = "Keep such items in code, or write the properties configuration has.",
            )
        }
        val out = LinkedHashMap<String, Any?>()
        out["material"] = short(spec.type.key)
        if (spec.amount != 1) out["amount"] = spec.amount
        spec.name?.let { out["name"] = it }
        spec.customName?.let { out["custom-name"] = it }
        if (spec.lore.isNotEmpty()) out["lore"] = spec.lore
        if (spec.enchantments.isNotEmpty()) out["enchants"] = spec.enchantments.entries.associate { short(it.key) to it.value }
        if (spec.storedEnchantments.isNotEmpty()) {
            out["stored-enchants"] =
                spec.storedEnchantments.entries.associate { short(it.key) to it.value }
        }
        spec.glint?.let { out["glint"] = it }
        if (spec.unbreakable) out["unbreakable"] = true
        if (spec.hideTooltip) out["hide-tooltip"] = true
        if (spec.hideVanillaLines) out["hide-vanilla-lines"] = true
        spec.splitLines?.let { out["split-lines"] = it }
        val flags = spec.hidden.map { it.name.lowercase(Locale.ROOT) } + spec.hiddenComponents.map { it.asString() }
        if (flags.isNotEmpty()) out["flags"] = flags
        spec.model?.let { out["item-model"] = it.asString() }
        spec.customModel?.let { model ->
            out["custom-model-data"] = linkedMapOf<String, Any?>().apply {
                if (model.floats.isNotEmpty()) put("floats", model.floats.map { it.toDouble() })
                if (model.flags.isNotEmpty()) put("flags", model.flags)
                if (model.strings.isNotEmpty()) put("strings", model.strings)
                if (model.colors.isNotEmpty()) put("colors", model.colors.map(::hex))
            }
        }
        spec.maxStackSize?.let { out["max-stack-size"] = it }
        spec.maxDamage?.let { out["max-damage"] = it }
        spec.damage?.let { out["damage"] = it }
        spec.rarity?.let { out["rarity"] = it.name.lowercase(Locale.ROOT) }
        spec.dyedColor?.let { out["color"] = hex(it) }
        spec.profile?.let { out["head"] = Heads.write(it) }
        if (spec.attributes.isNotEmpty()) out["attributes"] = spec.attributes.map(::attribute)
        spec.tooltipStyle?.let { out["tooltip-style"] = it.asString() }
        spec.enchantable?.let { out["enchantable"] = it }
        spec.id?.let { out["id"] = it.asString() }
        return SculkResult.success(out)
    }

    private fun attribute(modifier: ItemAttribute): Map<String, Any?> = linkedMapOf<String, Any?>().apply {
        put("attribute", short(modifier.attribute))
        put("amount", modifier.amount)
        put("operation", OPERATION_NAMES.getValue(modifier.operation))
        put("slot", modifier.slot.toString())
        if (ItemAttribute(modifier.attribute, modifier.amount, modifier.operation, modifier.slot) != modifier) {
            put("id", modifier.id.asString())
        }
    }

    private fun unsupported(spec: ItemSpec): List<String> = buildList {
        if (spec.base != null) add("a stack it was read from")
        if (spec.components.isNotEmpty()) add("raw components")
        if (spec.data.isNotEmpty()) add("persistent data")
        if (spec.values.isNotEmpty()) add("values")
        mapOf(
            "weapon" to spec.weapon, "blocksAttacks" to spec.blocksAttacks, "attackRange" to spec.attackRange,
            "swingAnimation" to spec.swingAnimation, "useEffects" to spec.useEffects, "piercingWeapon" to spec.piercingWeapon,
            "kineticWeapon" to spec.kineticWeapon, "minimumAttackCharge" to spec.minimumAttackCharge, "consumable" to spec.consumable,
            "food" to spec.food, "useCooldown" to spec.useCooldown, "useRemainder" to spec.useRemainder, "equippable" to spec.equippable,
            "tool" to spec.tool, "deathProtection" to spec.deathProtection, "damageResistant" to spec.damageResistant,
            "repairable" to spec.repairable, "potion" to spec.potion, "writtenBook" to spec.writtenBook,
            "writableBook" to spec.writableBook, "mapColor" to spec.mapColor,
        ).forEach { (name, value) -> if (value != null) add(name) }
        if (spec.profile?.let(Heads::write) == null && spec.profile != null) add("a signed or mixed head profile")
        if (spec.glider) add("glider")
        if (spec.container.isNotEmpty()) add("container")
        if (spec.bundle.isNotEmpty()) add("bundle")
        if (spec.chargedProjectiles.isNotEmpty()) add("chargedProjectiles")
    }

    private val OPERATION_NAMES = mapOf(
        AttributeModifier.Operation.ADD_NUMBER to "add_value",
        AttributeModifier.Operation.ADD_SCALAR to "add_multiplied_base",
        AttributeModifier.Operation.MULTIPLY_SCALAR_1 to "add_multiplied_total",
    )

    private fun short(key: Key): String = if (key.namespace() == Key.MINECRAFT_NAMESPACE) key.value() else key.asString()

    private fun hex(color: Color): String = "#%06x".format(color.asRGB())
}
