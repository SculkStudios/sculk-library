package studio.sculk.placeholderapi

import net.kyori.adventure.text.minimessage.tag.resolver.TagResolver
import org.bukkit.OfflinePlayer
import org.bukkit.entity.Player
import studio.sculk.SculkFailure
import studio.sculk.SculkHandle
import studio.sculk.SculkResult
import studio.sculk.annotation.SculkExperimental
import studio.sculk.integration.IntegrationLoader
import studio.sculk.paper.PaperIntegrationHost
import studio.sculk.paper.PaperRuntime
import studio.sculk.placeholder.PlaceholderKey
import studio.sculk.placeholder.PlaceholderRegistry

/**
 * PlaceholderAPI in both directions. Get one with [placeholderApi].
 *
 * Sculk placeholders reach PlaceholderAPI through [export]; PlaceholderAPI placeholders reach Sculk
 * templates through [resolver], as the tags [TAG] and [RELATIONAL_TAG]:
 *
 * ```kotlin
 * text.render("<gray>Rank: <papi:'luckperms_primary_group_name'>", papi.resolver(player))
 * ```
 *
 * A PlaceholderAPI value is inserted as a component, read from its legacy colour codes, and never
 * parsed as MiniMessage, so a value a player controls cannot inject tags. The identifier in a tag
 * comes from the template, which is trusted; one containing `%` is refused.
 *
 * Threading: PlaceholderAPI expansions run on the thread that renders, and many read the world or
 * the player. On Folia and Canvas, render a player's line on that player's thread. Exported Sculk
 * placeholders follow `PlaceholderRegistry`'s rules: any thread, never blocking.
 */
@SculkExperimental
public interface PlaceholderApiBridge {
    /**
     * Registers a PlaceholderAPI expansion with identifier [namespace] that serves every placeholder
     * of [registry] in that namespace, present or registered later: `shop:balance` is
     * `%shop_balance%`, with arguments as `%shop_balance:formatted%`, and a relational one is
     * `%rel_shop_rank%`. Values are rendered as the placeholder formats them and written with legacy
     * colour codes. An audience placeholder answers for an online player, and for an offline one, as
     * leaderboard and hologram plugins ask, only when registered with `offline = true`; anything a
     * placeholder cannot answer is left for PlaceholderAPI to show as written.
     *
     * Many plugins parse what PlaceholderAPI returns as MiniMessage, so with [ExportEscaping.MINIMESSAGE],
     * the default, tags in a value are escaped and a player's `<click:run_command:'/op Eve'>` nickname
     * shows as written there. Choose [ExportEscaping.NONE] only for a namespace whose values no player
     * writes and whose readers never parse MiniMessage.
     *
     * A name is matched whole, so a placeholder named `top_monthly_1_name` is `%shop_top_monthly_1_name%`,
     * underscores and digits included. [aliases] keep a migrating plugin's older names, such as the indexed
     * `%daisyvotes_top_monthly_1_name%`, answered by one placeholder with arguments; see
     * [PlaceholderAlias]. A registered name is tried first, then each alias in order.
     *
     * Two fallbacks answer in place of "shown as written", so a migrating plugin keeps its documented
     * output. [unknown] gets what followed the namespace's `_` when no name or alias in the namespace
     * matches it; [noAudience] gets the key of an audience placeholder asked with no player, or for an
     * offline player it does not answer offline. Both run on the thread that asks and must not block;
     * null keeps PlaceholderAPI's "as written", the default. What they return is escaped as a value is:
     *
     * ```kotlin
     * papi.export(registry, "daisyvotes", unknown = { "" }, noAudience = { "0" })
     * ```
     *
     * The expansion lasts until the handle or the runtime's scope closes. Exporting a namespace
     * another expansion already holds fails with [SculkFailure.InvalidInput].
     */
    public fun export(
        registry: PlaceholderRegistry,
        namespace: String,
        escaping: ExportEscaping = ExportEscaping.MINIMESSAGE,
        aliases: List<PlaceholderAlias> = emptyList(),
        unknown: (params: String) -> String? = { null },
        noAudience: (key: PlaceholderKey) -> String? = { null },
    ): SculkResult<SculkHandle>

    /** [TAG] for [player], or for no player when null: `<papi:'server_online'>`. */
    public fun resolver(player: OfflinePlayer?): TagResolver

    /** [TAG] for [viewer], and [RELATIONAL_TAG] for the pair: `<papi_rel:'factions_relation'>` reads `%rel_factions_relation%`. */
    public fun resolver(viewer: Player, target: Player): TagResolver

    @SculkExperimental
    public companion object {
        /** The tag reading one PlaceholderAPI placeholder, named without its `%` signs. */
        public const val TAG: String = "papi"

        /** The tag reading one relational placeholder, named without `%rel_` and `%`. */
        public const val RELATIONAL_TAG: String = "papi_rel"
    }
}

/** How [PlaceholderApiBridge.export] protects what it hands to PlaceholderAPI. */
@SculkExperimental
public enum class ExportEscaping {
    /** Tags in a value are escaped (`\<red>`), so a plugin parsing the result as MiniMessage shows them as text. */
    MINIMESSAGE,

    /** A value is handed over as rendered, `§` colour codes and all, with nothing escaped. */
    NONE,
}

/**
 * PlaceholderAPI for [runtime]'s plugin, when the PlaceholderAPI plugin is installed and enabled;
 * otherwise `SculkFailure.MissingIntegration`. List PlaceholderAPI under `softdepend` and shade this
 * module, as the guide explains.
 */
@SculkExperimental
public fun placeholderApi(runtime: PaperRuntime): SculkResult<PlaceholderApiBridge> = IntegrationLoader.load(
    integration = "PlaceholderAPI",
    probe = "me.clip.placeholderapi.PlaceholderAPI",
    anchor = PlaceholderApiBridge::class.java,
    adapter = "PlaceholderApiAdapter",
    type = PlaceholderApiBridge::class.java,
    host = PaperIntegrationHost,
    arguments = listOf(PaperRuntime::class.java to runtime),
)
