package studio.sculk.placeholderapi

import me.clip.placeholderapi.PlaceholderAPI
import me.clip.placeholderapi.expansion.PlaceholderExpansion
import me.clip.placeholderapi.expansion.Relational
import net.kyori.adventure.text.Component
import net.kyori.adventure.text.minimessage.tag.resolver.TagResolver
import org.bukkit.OfflinePlayer
import org.bukkit.entity.Player
import studio.sculk.SculkFailure
import studio.sculk.SculkHandle
import studio.sculk.SculkResult
import studio.sculk.paper.PaperRuntime
import studio.sculk.placeholder.PlaceholderKey
import studio.sculk.placeholder.PlaceholderRegistry
import java.util.logging.Level

/** The [PlaceholderApiBridge] over the real plugin; loaded by name only once PlaceholderAPI's classes are present. */
internal class PlaceholderApiAdapter(private val runtime: PaperRuntime) : PlaceholderApiBridge {
    private val reader = StringReader()

    override fun export(
        registry: PlaceholderRegistry,
        namespace: String,
        escaping: ExportEscaping,
        aliases: List<PlaceholderAlias>,
        unknown: (params: String) -> String?,
        noAudience: (key: PlaceholderKey) -> String?,
    ): SculkResult<SculkHandle> = export(registry, namespace, false, escaping, aliases, unknown, noAudience)

    override fun export(
        registry: PlaceholderRegistry,
        namespace: String,
        ignoreCase: Boolean,
        escaping: ExportEscaping,
        aliases: List<PlaceholderAlias>,
        unknown: (params: String) -> String?,
        noAudience: (key: PlaceholderKey) -> String?,
    ): SculkResult<SculkHandle> {
        require(NAMESPACE.matches(namespace)) {
            "PlaceholderAPI identifier '$namespace' must be a Sculk placeholder namespace: lower-case letters, digits or '-'."
        }
        if (PlaceholderAPI.isRegistered(namespace)) {
            return SculkFailure.InvalidInput("PlaceholderAPI identifier", "one no other expansion holds", namespace)
        }
        val export = PlaceholderExport(registry, namespace, escaping, aliases, unknown, noAudience, ignoreCase) { placeholder, failure ->
            runtime.plugin.logger.log(Level.WARNING, "Placeholder ${placeholder.key} failed for PlaceholderAPI.", failure)
        }
        val expansion = SculkExpansion(export, runtime)
        if (!expansion.register()) return SculkFailure.InvalidInput("PlaceholderAPI identifier", "one PlaceholderAPI accepts", namespace)
        return SculkResult.success(runtime.scope.resources.own(SculkHandle.once { expansion.unregister() }))
    }

    override fun resolver(player: OfflinePlayer?): TagResolver = PapiTagResolver(reader, player, null)

    override fun resolver(viewer: Player, target: Player): TagResolver = PapiTagResolver(reader, viewer, viewer to target)

    private companion object {
        val NAMESPACE = Regex("[a-z0-9-]+")
    }
}

/** One namespace of Sculk placeholders as a PlaceholderAPI expansion; kept across `/papi reload`. */
private class SculkExpansion(private val export: PlaceholderExport, private val runtime: PaperRuntime) :
    PlaceholderExpansion(),
    Relational {
    override fun getIdentifier(): String = export.namespace

    override fun getAuthor(): String = runtime.plugin.pluginMeta.authors.joinToString().ifEmpty { runtime.plugin.name }

    override fun getVersion(): String = runtime.plugin.pluginMeta.version

    override fun getRequiredPlugin(): String = runtime.plugin.name

    override fun persist(): Boolean = true

    // An offline player is asked about by id: only placeholders registered offline = true answer for one.
    override fun onRequest(player: OfflinePlayer?, params: String): String? {
        val online = player?.player
        if (player == null || online != null) return export.request(online, params)
        return export.requestOffline(player.uniqueId, player.name, params)
    }

    override fun onPlaceholderRequest(one: Player?, two: Player?, identifier: String): String? {
        if (one == null || two == null) return null
        return export.relational(one, two, identifier)
    }
}

/**
 * Reads through PlaceholderAPI's string API, turning its legacy colour codes into a component.
 * Not `PAPIComponents`: as of 2.12.3 it inserts an expansion's `§` codes as literal text.
 */
private class StringReader : PapiReader {
    override fun read(player: OfflinePlayer?, identifier: String): Component =
        PlaceholderExport.LEGACY.deserialize(PlaceholderAPI.setPlaceholders(player, "%$identifier%"))

    override fun relational(viewer: Player, target: Player, identifier: String): Component =
        PlaceholderExport.LEGACY.deserialize(PlaceholderAPI.setRelationalPlaceholders(viewer, target, "%rel_$identifier%"))
}
