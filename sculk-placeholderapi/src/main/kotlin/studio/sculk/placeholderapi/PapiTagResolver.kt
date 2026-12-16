package studio.sculk.placeholderapi

import net.kyori.adventure.audience.Audience
import net.kyori.adventure.text.Component
import net.kyori.adventure.text.minimessage.Context
import net.kyori.adventure.text.minimessage.MiniMessage
import net.kyori.adventure.text.minimessage.tag.Tag
import net.kyori.adventure.text.minimessage.tag.resolver.ArgumentQueue
import net.kyori.adventure.text.minimessage.tag.resolver.TagResolver
import net.kyori.adventure.text.serializer.legacy.LegacyComponentSerializer
import org.bukkit.OfflinePlayer
import org.bukkit.entity.Player
import studio.sculk.SculkFailure
import studio.sculk.SculkResult
import studio.sculk.placeholder.AudiencePlaceholder
import studio.sculk.placeholder.GlobalPlaceholder
import studio.sculk.placeholder.PlaceholderKey
import studio.sculk.placeholder.PlaceholderRegistry
import studio.sculk.placeholder.RelationalPlaceholder
import studio.sculk.placeholder.SculkPlaceholder
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import kotlin.coroutines.cancellation.CancellationException

/** Reads PlaceholderAPI placeholders as components. Implemented over PlaceholderAPI and loaded by name. */
internal interface PapiReader {
    /** `%identifier%` for [player]; the text unchanged when no expansion claims it. */
    fun read(player: OfflinePlayer?, identifier: String): Component

    /** `%rel_identifier%` for the pair. */
    fun relational(viewer: Player, target: Player, identifier: String): Component
}

/**
 * The `<papi:'id'>` and `<papi_rel:'id'>` tags. The identifier is the tag's one argument, taken from
 * the trusted template; the value is inserted as a component and never parsed.
 */
internal class PapiTagResolver(
    private val reader: PapiReader,
    private val player: OfflinePlayer?,
    private val pair: Pair<Player, Player>?,
) : TagResolver {
    override fun has(name: String): Boolean =
        name == PlaceholderApiBridge.TAG || (name == PlaceholderApiBridge.RELATIONAL_TAG && pair != null)

    override fun resolve(name: String, arguments: ArgumentQueue, ctx: Context): Tag? {
        if (!has(name)) return null
        val identifier = arguments.popOr("<$name> needs the placeholder's name, such as <$name:'player_name'>.").value()
        if (identifier.isBlank() || '%' in identifier) {
            throw ctx.newException("<$name> takes a placeholder name without % signs, but got '$identifier'.", arguments)
        }
        val component = if (name == PlaceholderApiBridge.TAG) {
            reader.read(player, identifier)
        } else {
            val (viewer, target) = checkNotNull(pair)
            reader.relational(viewer, target, identifier)
        }
        return Tag.selfClosingInserting(component)
    }
}

/**
 * Answers PlaceholderAPI's requests for one namespace of a [registry]: `params` is what follows the
 * identifier, a placeholder name with `:`-separated arguments. Null leaves the placeholder as written;
 * [unknown] and [noAudience] answer, escaped as a value is, where this export would otherwise return null
 * for an unknown name, a refused argument or an audience placeholder with no player to answer for.
 */
internal class PlaceholderExport(
    private val registry: PlaceholderRegistry,
    val namespace: String,
    private val escaping: ExportEscaping,
    private val aliases: List<PlaceholderAlias>,
    private val unknown: (String) -> String?,
    private val noAudience: (PlaceholderKey) -> String?,
    private val ignoreCase: Boolean,
    private val unescaped: Set<String>,
    private val report: (SculkPlaceholder<*>, Throwable) -> Unit,
) {
    init {
        require(NAMESPACE.matches(namespace)) {
            "PlaceholderAPI identifier '$namespace' must be a Sculk placeholder namespace: lower-case letters, digits or '-'."
        }
    }

    private val known = ConcurrentHashMap<String, SculkPlaceholder<*>>()

    fun request(audience: Audience?, params: String): String? {
        val (placeholder, arguments) = find(params) ?: return unknown(params)?.let(::escape)
        return answer(placeholder) {
            when (placeholder) {
                is GlobalPlaceholder<*> -> show(params, placeholder, placeholder.value(arguments))

                is AudiencePlaceholder<*> -> when (audience) {
                    null -> absent(placeholder)
                    else -> show(params, placeholder, placeholder.value(audience, arguments))
                }

                is RelationalPlaceholder<*> -> null
            }
        }
    }

    /** [request] for the offline player with [uniqueId]: an audience placeholder answers only when it answers offline. */
    fun requestOffline(uniqueId: UUID, name: String?, params: String): String? {
        val (placeholder, arguments) = find(params) ?: return unknown(params)?.let(::escape)
        return answer(placeholder) {
            when (placeholder) {
                is GlobalPlaceholder<*> -> show(params, placeholder, placeholder.value(arguments))

                is AudiencePlaceholder<*> -> when {
                    placeholder.answersOffline -> show(params, placeholder, placeholder.value(uniqueId, name, arguments))
                    else -> absent(placeholder)
                }

                is RelationalPlaceholder<*> -> null
            }
        }
    }

    fun relational(viewer: Audience, target: Audience, params: String): String? {
        val (placeholder, arguments) = find(params) ?: return unknown(params)?.let(::escape)
        if (placeholder !is RelationalPlaceholder<*>) return null
        return answer(placeholder) { show(params, placeholder, placeholder.value(viewer, target, arguments)) }
    }

    private fun absent(placeholder: SculkPlaceholder<*>): String? = noAudience(placeholder.key)?.let(::escape)

    private fun find(params: String): Pair<SculkPlaceholder<*>, List<String>>? =
        named(params) ?: aliases.firstNotNullOfOrNull { alias -> alias.rewrite(params, ignoreCase)?.let(::named) }

    private fun named(params: String): Pair<SculkPlaceholder<*>, List<String>>? {
        val parts = params.split(':')
        val name = if (ignoreCase) parts.first().lowercase() else parts.first()
        val tag = "${namespace}_$name"
        val placeholder = known[tag]?.takeUnless { it.isClosed }
            ?: registry.registered.firstOrNull { it.key.tag == tag }?.also { known[tag] = it }
            ?: return null
        return placeholder to parts.drop(1)
    }

    private inline fun answer(placeholder: SculkPlaceholder<*>, compute: () -> String?): String? = try {
        compute()
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (failure: Exception) {
        report(placeholder, failure)
        null
    }

    // The value came from this placeholder, so it is of the type its format takes.
    @Suppress("UNCHECKED_CAST")
    private fun show(params: String, placeholder: SculkPlaceholder<*>, value: SculkResult<Any?>): String? = when (value) {
        is SculkResult.Success -> {
            val line = LEGACY.serialize((placeholder as SculkPlaceholder<Any>).render(value.value))
            if (placeholder.key.name in unescaped) line else escape(line)
        }

        is SculkFailure.InvalidInput -> unknown(params)?.let(::escape)

        is SculkFailure -> null
    }

    // Legacy codes never contain '<' or '\', so escaping the serialised line touches only the value's text.
    private fun escape(line: String): String = when (escaping) {
        ExportEscaping.MINIMESSAGE -> MiniMessage.miniMessage().escapeTags(line)
        ExportEscaping.NONE -> line
    }

    companion object {
        private val NAMESPACE = Regex("[a-z0-9-]+")

        // Section signs with Bukkit's §x hex form: what PlaceholderAPI consumers parse.
        val LEGACY: LegacyComponentSerializer = LegacyComponentSerializer.builder()
            .character(LegacyComponentSerializer.SECTION_CHAR)
            .hexColors()
            .useUnusualXRepeatedCharacterHexFormat()
            .build()
    }
}
