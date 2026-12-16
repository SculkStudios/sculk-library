package studio.sculk.placeholderapi.testing

import net.kyori.adventure.audience.Audience
import net.kyori.adventure.text.Component
import net.kyori.adventure.text.minimessage.tag.resolver.TagResolver
import org.bukkit.OfflinePlayer
import org.bukkit.entity.Player
import studio.sculk.SculkFailure
import studio.sculk.SculkHandle
import studio.sculk.SculkResult
import studio.sculk.annotation.SculkExperimental
import studio.sculk.placeholder.PlaceholderKey
import studio.sculk.placeholder.PlaceholderRegistry
import studio.sculk.placeholderapi.ExportEscaping
import studio.sculk.placeholderapi.PapiReader
import studio.sculk.placeholderapi.PapiTagResolver
import studio.sculk.placeholderapi.PlaceholderAlias
import studio.sculk.placeholderapi.PlaceholderApiBridge
import studio.sculk.placeholderapi.PlaceholderExport
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

/**
 * A [PlaceholderApiBridge] for tests. It runs no expansions: [resolver] answers the values given to
 * [set] and [setRelational], read from legacy colour codes as the real reader reads them, and leaves
 * any other placeholder as written, as PlaceholderAPI does. [export] keeps the export, and [request]
 * asks it exactly as PlaceholderAPI would, through the same code the real expansion uses.
 * Thread-safe.
 */
@SculkExperimental
public class FakePlaceholderApi : PlaceholderApiBridge {
    private val values = ConcurrentHashMap<Pair<String, UUID?>, String>()
    private val relationalValues = ConcurrentHashMap<String, String>()
    private val exports = ConcurrentHashMap<String, PlaceholderExport>()

    /** Makes `%identifier%` read [value] for [player], or for everyone when null. */
    public fun set(identifier: String, value: String, player: UUID? = null) {
        values[identifier to player] = value
    }

    /** Makes `%rel_identifier%` read [value] for every pair. */
    public fun setRelational(identifier: String, value: String) {
        relationalValues[identifier] = value
    }

    /** The namespaces exported and not closed. */
    public val exported: Set<String> get() = exports.keys.toSet()

    override fun export(
        registry: PlaceholderRegistry,
        namespace: String,
        escaping: ExportEscaping,
        aliases: List<PlaceholderAlias>,
        unknown: (params: String) -> String?,
        noAudience: (key: PlaceholderKey) -> String?,
    ): SculkResult<SculkHandle> = export(registry, namespace, false, escaping, aliases, emptySet(), unknown, noAudience)

    override fun export(
        registry: PlaceholderRegistry,
        namespace: String,
        ignoreCase: Boolean,
        escaping: ExportEscaping,
        aliases: List<PlaceholderAlias>,
        unescaped: Set<String>,
        unknown: (params: String) -> String?,
        noAudience: (key: PlaceholderKey) -> String?,
    ): SculkResult<SculkHandle> {
        val export = PlaceholderExport(registry, namespace, escaping, aliases, unknown, noAudience, ignoreCase, unescaped) { _, failure ->
            throw failure
        }
        if (exports.putIfAbsent(namespace, export) != null) {
            return SculkFailure.InvalidInput("PlaceholderAPI identifier", "one no other expansion holds", namespace)
        }
        return SculkResult.success(SculkHandle.once { exports.remove(namespace, export) })
    }

    /** What PlaceholderAPI would get for `%namespace_params%` for [audience]; null when it would be left as written. */
    public fun request(namespace: String, params: String, audience: Audience? = null): String? =
        checkNotNull(exports[namespace]) { "Nothing is exported as $namespace." }.request(audience, params)

    /**
     * What PlaceholderAPI would get for `%namespace_params%` for the offline player with [uniqueId]
     * and [name]; null when it would be left as written.
     */
    public fun requestOffline(namespace: String, params: String, uniqueId: UUID, name: String? = null): String? =
        checkNotNull(exports[namespace]) { "Nothing is exported as $namespace." }.requestOffline(uniqueId, name, params)

    /** What PlaceholderAPI would get for `%rel_namespace_params%` for the pair; null when it would be left as written. */
    public fun requestRelational(namespace: String, params: String, viewer: Audience, target: Audience): String? =
        checkNotNull(exports[namespace]) { "Nothing is exported as $namespace." }.relational(viewer, target, params)

    override fun resolver(player: OfflinePlayer?): TagResolver = PapiTagResolver(Reader(), player, null)

    override fun resolver(viewer: Player, target: Player): TagResolver = PapiTagResolver(Reader(), viewer, viewer to target)

    private inner class Reader : PapiReader {
        override fun read(player: OfflinePlayer?, identifier: String): Component {
            val value = player?.let { values[identifier to it.uniqueId] } ?: values[identifier to null] ?: "%$identifier%"
            return PlaceholderExport.LEGACY.deserialize(value)
        }

        override fun relational(viewer: Player, target: Player, identifier: String): Component =
            PlaceholderExport.LEGACY.deserialize(relationalValues[identifier] ?: "%rel_$identifier%")
    }
}
