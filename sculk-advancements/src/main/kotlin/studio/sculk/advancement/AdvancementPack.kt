package studio.sculk.advancement

import com.google.gson.GsonBuilder
import com.google.gson.JsonArray
import com.google.gson.JsonElement
import com.google.gson.JsonObject
import io.papermc.paper.plugin.bootstrap.BootstrapContext
import io.papermc.paper.plugin.lifecycle.event.types.LifecycleEvents
import net.kyori.adventure.key.Key
import net.kyori.adventure.text.Component
import net.kyori.adventure.text.serializer.gson.GsonComponentSerializer
import studio.sculk.SculkFailure
import studio.sculk.SculkResult
import studio.sculk.annotation.SculkExperimental
import studio.sculk.item.ItemSpec
import studio.sculk.paper.PaperProbes
import java.io.IOException
import java.nio.file.Files
import java.nio.file.Path
import kotlin.io.path.createDirectories
import kotlin.io.path.writeText

/** The criterion every Sculk advancement has: it never triggers by itself, so only a grant completes it. */
internal const val GRANTED: String = "granted"

/**
 * Registers [advancements] as a datapack the server loads with its own, so they exist from the first
 * world load on and survive `/minecraft:reload`. Called from a `PluginBootstrap`, which only a
 * `paper-plugin.yml` plugin has; a `plugin.yml` plugin cannot add advancements this way, and
 * [Advancements.grant] tells it so when the key is missing.
 *
 * The pack is written under the plugin's data folder in `generated/advancements`, replaced on every
 * start. Fails with [SculkFailure.InvalidInput] when two specs share a key or a parent within the
 * pack does not exist, and [SculkFailure.OperationFailed] when the pack cannot be written.
 */
@SculkExperimental
public fun BootstrapContext.registerAdvancements(advancements: List<AdvancementSpec>): SculkResult<Unit> {
    AdvancementPack.check(advancements)?.let { return it }
    val folder = dataDirectory.resolve("generated").resolve("advancements")
    val written = SculkResult.catching("write the advancement datapack at $folder") {
        AdvancementPack.write(folder, advancements, AdvancementPack.texturePaths, GsonComponentSerializer.gson()::serializeToTree)
    }
    if (written is SculkFailure) return written
    val id = AdvancementPack.packId(configuration.name)
    lifecycleManager.registerEventHandler(LifecycleEvents.DATAPACK_DISCOVERY) { event -> event.registrar().discoverPack(folder, id) }
    return SculkResult.ok()
}

internal object AdvancementPack {
    // Datapack advancement backgrounds became asset ids in 1.21.5, when the tooltip_display component
    // also appeared; its presence tells which form this server reads.
    val texturePaths: Boolean by lazy {
        !PaperProbes.classExists("io.papermc.paper.datacomponent.item.TooltipDisplay")
    }

    private val gson = GsonBuilder().setPrettyPrinting().disableHtmlEscaping().create()

    // pack_format and supported_formats for 1.21.4 to 1.21.8, min_format and max_format from 1.21.9.
    private const val PACK_META = """{"pack":{"description":"Advancements","pack_format":61,""" +
        """"supported_formats":[61,999],"min_format":61,"max_format":999}}"""

    fun check(advancements: List<AdvancementSpec>): SculkFailure? {
        val keys = advancements.map { it.key }
        val twice = keys.groupingBy { it }.eachCount().filterValues { it > 1 }.keys
        if (twice.isNotEmpty()) {
            return SculkFailure.InvalidInput("advancements", "each key once", twice.joinToString { it.asString() })
        }
        val own = keys.mapTo(HashSet()) { it.namespace() }
        val missing = advancements.mapNotNull { it.parent }.filter { it.namespace() in own && it !in keys }
        if (missing.isNotEmpty()) {
            return SculkFailure.InvalidInput("advancement parents", "advancements in the pack", missing.joinToString { it.asString() })
        }
        return null
    }

    fun packId(plugin: String): String = plugin.lowercase().replace(Regex("[^a-z0-9_.-]"), "_") + "-advancements"

    /** Writes the pack to [folder], removing what an earlier start wrote there. Throws [IOException]. */
    fun write(folder: Path, advancements: List<AdvancementSpec>, texturePaths: Boolean, text: (Component) -> JsonElement) {
        if (Files.exists(folder)) {
            Files.walk(folder).use { paths -> paths.sorted(Comparator.reverseOrder()).forEach(Files::delete) }
        }
        folder.createDirectories()
        folder.resolve("pack.mcmeta").writeText(PACK_META)
        advancements.forEach { spec ->
            val file = folder.resolve("data").resolve(spec.key.namespace()).resolve("advancement").resolve("${spec.key.value()}.json")
            file.parent.createDirectories()
            file.writeText(gson.toJson(json(spec, texturePaths, text)))
        }
    }

    fun json(spec: AdvancementSpec, texturePaths: Boolean, text: (Component) -> JsonElement): JsonObject = JsonObject().apply {
        spec.parent?.let { addProperty("parent", it.asString()) }
        add(
            "display",
            JsonObject().apply {
                add("icon", icon(spec.icon))
                add("title", text(spec.title))
                add("description", text(spec.description))
                addProperty("frame", spec.frame.name.lowercase())
                spec.background?.let { addProperty("background", background(it, texturePaths)) }
                addProperty("show_toast", spec.toast)
                addProperty("announce_to_chat", spec.announce)
                addProperty("hidden", spec.hidden)
            },
        )
        add("criteria", JsonObject().apply { add(GRANTED, JsonObject().apply { addProperty("trigger", "minecraft:impossible") }) })
        add("requirements", JsonArray().apply { add(JsonArray().apply { add(GRANTED) }) })
    }

    fun background(asset: Key, texturePaths: Boolean): String =
        if (texturePaths) "${asset.namespace()}:textures/${asset.value()}.png" else asset.asString()

    // Only what draws the icon: the format of these components is the same on every supported version.
    private fun icon(spec: ItemSpec): JsonObject = JsonObject().apply {
        addProperty("id", spec.type.key.asString())
        val components = JsonObject()
        spec.model?.let { components.addProperty("minecraft:item_model", it.asString()) }
        spec.glint?.let { components.addProperty("minecraft:enchantment_glint_override", it) }
        spec.customModel?.let { model ->
            components.add(
                "minecraft:custom_model_data",
                JsonObject().apply {
                    add("floats", JsonArray().apply { model.floats.forEach(::add) })
                    add("flags", JsonArray().apply { model.flags.forEach(::add) })
                    add("strings", JsonArray().apply { model.strings.forEach(::add) })
                    add("colors", JsonArray().apply { model.colors.forEach { add(it.asRGB()) } })
                },
            )
        }
        if (components.size() > 0) add("components", components)
    }
}
