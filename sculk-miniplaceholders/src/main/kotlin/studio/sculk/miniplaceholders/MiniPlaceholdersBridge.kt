package studio.sculk.miniplaceholders

import net.kyori.adventure.audience.Audience
import net.kyori.adventure.text.minimessage.tag.resolver.TagResolver
import studio.sculk.SculkHandle
import studio.sculk.SculkResult
import studio.sculk.annotation.SculkExperimental
import studio.sculk.integration.IntegrationLoader
import studio.sculk.placeholder.PlaceholderRegistry

/**
 * MiniPlaceholders in both directions, as tag resolvers. Get one with [miniPlaceholders].
 *
 * Both sides speak MiniMessage tags, so nothing is converted: an exported Sculk placeholder is
 * resolved by Sculk's own resolver, and an imported MiniPlaceholders tag by its expansion. A tag
 * resolves the same everywhere: `shop:balance` is `<shop_balance>` in a Sculk template and in any
 * plugin reading MiniPlaceholders.
 *
 * An imported tag is treated as a value, since expansions often carry what a player wrote, such as a
 * nickname: markup it would splice into the template (`Tag.preProcessParsed`) is shown as text, and
 * click, hover and insertion are removed from what it inserts, so `<click:run_command:'/op Eve'>` in
 * a nickname never becomes a live click. A tag that would rewrite the template around it is not
 * resolved. An expansion named in `miniPlaceholders(trustedExpansions)` is inserted as it is.
 *
 * Threading: resolvers run on the rendering thread, as `PlaceholderRegistry` describes; an imported
 * expansion's own rules apply to its placeholders. Every member may be called from any thread.
 */
@SculkExperimental
public interface MiniPlaceholdersBridge {
    /**
     * Registers a MiniPlaceholders expansion named [namespace] holding every placeholder of
     * [registry] in that namespace, present or registered later: global, audience and relational, each
     * resolved by Sculk. `shop:open` becomes `<shop_open>`, and a relational `team:pair` becomes
     * `<team_rel_pair>`, seeing MiniPlaceholders's audience as the viewer and its relational audience
     * as the target.
     *
     * MiniPlaceholders fixes an expansion's names when it is built, so a new name replaces the
     * expansion; a line another plugin renders in that moment shows the namespace's tags as written.
     * Registering a name again, as a reload does, replaces nothing.
     *
     * Lasts until the handle closes. A namespace with no placeholders, or one another expansion
     * holds, fails with `SculkFailure.InvalidInput`.
     */
    public fun export(registry: PlaceholderRegistry, namespace: String): SculkResult<SculkHandle>

    /** Every expansion's global placeholders. */
    public fun resolver(): TagResolver

    /** Global placeholders, and audience placeholders for [audience]. */
    public fun resolver(audience: Audience): TagResolver

    /**
     * Global placeholders, audience placeholders for [target], and relational placeholders for the
     * pair, with [viewer] as MiniPlaceholders's audience and [target] as its relational audience.
     */
    public fun resolver(viewer: Audience, target: Audience): TagResolver
}

/**
 * MiniPlaceholders, when its plugin is installed on this Paper server or Velocity proxy; otherwise a
 * `SculkFailure.MissingIntegration`. Declare MiniPlaceholders as a soft dependency and shade this
 * module, as the guide explains. [trustedExpansions] names the expansions whose tags are inserted as
 * they are, markup and click events included; trust only expansions whose values no player writes.
 */
@SculkExperimental
public fun miniPlaceholders(trustedExpansions: Set<String> = emptySet()): SculkResult<MiniPlaceholdersBridge> = IntegrationLoader.load(
    integration = "MiniPlaceholders",
    probe = "io.github.miniplaceholders.api.MiniPlaceholders",
    anchor = MiniPlaceholdersBridge::class.java,
    adapter = "MiniPlaceholdersAdapter",
    type = MiniPlaceholdersBridge::class.java,
    arguments = listOf(Set::class.java to trustedExpansions.toSet()),
)
