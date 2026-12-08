@file:OptIn(SculkExperimental::class)

package studio.sculk.item

import io.papermc.paper.registry.RegistryKey
import net.kyori.adventure.text.minimessage.MiniMessage
import net.kyori.adventure.text.serializer.gson.GsonComponentSerializer
import studio.sculk.SculkFailure
import studio.sculk.SculkResult
import studio.sculk.annotation.SculkExperimental
import studio.sculk.registry.Registries
import studio.sculk.registry.RegistryNames

/**
 * Imports items saved by other tools: XSeries' XItemStack sections and Bukkit's
 * `ItemStack.serialize()` form (`type`, `amount`, `meta`), as a YAML file holds them. Unlike
 * [ItemConfig.read] it never fails for a key or value it cannot carry over: it leaves it out and
 * names it in [Imported.dropped], so a migration can show the operator what to redo by hand.
 * Text saved as JSON components becomes a MiniMessage template; `&` codes become one too.
 */
@SculkExperimental
public object ItemImport {
    /** The [spec] an import produced and the [dropped] keys and values it could not carry over, as `key (reason)`. */
    @SculkExperimental
    public class Imported(public val spec: ItemSpec, public val dropped: List<String>) {
        override fun toString(): String = "Imported($spec, dropped=$dropped)"
    }

    /**
     * [section] as a spec. An [SculkFailure.InvalidInput] only when no item can be made at all: no
     * material, or one this server does not have. Registry names resolve against the running server.
     */
    public fun read(section: Map<String, Any?>): SculkResult<Imported> = read(section) { Registries.names(it) }

    internal fun read(section: Map<String, Any?>, names: (RegistryKey<*>) -> RegistryNames): SculkResult<Imported> {
        val dropped = mutableListOf<String>()
        val shape = if (isBukkit(section)) fromBukkit(section, dropped) else section
        val read = ItemReader(shape, names, lenient = true).read()
        return when (val spec = read.spec) {
            is SculkResult.Success -> SculkResult.success(Imported(spec.value, dropped + read.dropped))
            is SculkFailure -> spec
        }
    }

    private fun isBukkit(section: Map<String, Any?>): Boolean =
        "meta" in section || "v" in section || section["=="] == "org.bukkit.inventory.ItemStack"

    // Bukkit's meta keys, renamed to the ItemConfig keys that carry the same component.
    private val RENAMED = mapOf(
        "enchants" to "enchants",
        "stored-enchants" to "stored-enchants",
        "Unbreakable" to "unbreakable",
        "ItemFlags" to "flags",
        "Damage" to "damage",
        "custom-model-data" to "custom-model-data",
        "max-stack-size" to "max-stack-size",
        "rarity" to "rarity",
        "item-model" to "item-model",
        "tooltip-style" to "tooltip-style",
        "hide-tooltip" to "hide-tooltip",
        "enchantment-glint-override" to "glint",
    )
    private val IGNORED = setOf("==", "meta-type")

    private fun fromBukkit(section: Map<String, Any?>, dropped: MutableList<String>): Map<String, Any?> {
        val out = LinkedHashMap<String, Any?>()
        out["material"] = section["type"]
        section["amount"]?.let { out["amount"] = it }
        val meta = section["meta"] as? Map<*, *> ?: return out
        for ((rawKey, value) in meta) {
            val key = rawKey.toString()
            when {
                key in IGNORED -> Unit
                key == "display-name" -> text(value)?.let { out["custom-name"] = it } ?: dropped.add("meta.$key (not text)")
                key == "item-name" -> text(value)?.let { out["name"] = it } ?: dropped.add("meta.$key (not text)")
                key == "lore" -> out["lore"] = (value as? List<*>).orEmpty().map { text(it) ?: "" }
                key == "color" -> colour(value)?.let { out["color"] = it } ?: dropped.add("meta.$key (not a colour)")
                key == "skull-owner" && value is String -> out["head"] = value
                key == "attribute-modifiers" -> out["attributes"] = attributes(value, dropped)
                key in RENAMED -> out[RENAMED.getValue(key)] = value
                else -> dropped += "meta.$key (no Sculk form)"
            }
        }
        return out
    }

    // Since 1.13 Bukkit saves names and lore as JSON components; older files hold legacy text.
    private fun text(value: Any?): String? {
        val text = value as? String ?: return null
        val trimmed = text.trim()
        if (!trimmed.startsWith("{") && !trimmed.startsWith("[") && !trimmed.startsWith("\"")) return text
        return runCatching { MiniMessage.miniMessage().serialize(GsonComponentSerializer.gson().deserialize(trimmed)) }.getOrNull()
    }

    private fun colour(value: Any?): String? = when (value) {
        is Map<*, *> -> {
            val parts = listOf("RED", "GREEN", "BLUE").map { (value[it] as? Number)?.toInt() }
            if (parts.all { it != null && it in 0..255 }) parts.joinToString(", ") else null
        }

        is Number -> "#%06x".format(value.toInt() and 0xFFFFFF)

        else -> null
    }

    private fun attributes(value: Any?, dropped: MutableList<String>): List<Map<String, Any?>> {
        val byAttribute =
            value as? Map<*, *> ?: return emptyList<Map<String, Any?>>().also { dropped += "meta.attribute-modifiers (not a section)" }
        return byAttribute.flatMap { (attribute, modifiers) ->
            (modifiers as? List<*>).orEmpty().mapNotNull { modifier ->
                val fields = modifier as? Map<*, *>
                val amount = fields?.get("amount")
                if (fields == null || amount == null) {
                    dropped += "meta.attribute-modifiers.$attribute (unreadable modifier)"
                    return@mapNotNull null
                }
                linkedMapOf(
                    "attribute" to attribute.toString(),
                    "amount" to amount,
                    "operation" to (OPERATIONS.getOrNull((fields["operation"] as? Number)?.toInt() ?: 0) ?: fields["operation"]),
                    "slot" to (fields["slot"] ?: "any"),
                    "id" to fields["key"],
                )
            }
        }
    }

    private val OPERATIONS = listOf("add_value", "add_multiplied_base", "add_multiplied_total")
}
