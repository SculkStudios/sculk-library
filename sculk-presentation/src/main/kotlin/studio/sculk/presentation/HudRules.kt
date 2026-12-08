package studio.sculk.presentation

import org.bukkit.entity.Player
import studio.sculk.annotation.SculkExperimental

/**
 * One layout and when it shows: in [worlds] (any world when empty), to players with [permission] (anyone when
 * null), while [condition] holds. Evaluated on the player's thread.
 */
@SculkExperimental
public class HudRule internal constructor(
    public val layout: HudLayout,
    public val priority: Int,
    public val worlds: Set<String>,
    public val permission: String?,
    private val condition: ((Player) -> Boolean)?,
) {
    /** Whether this rule applies to [player] now. Call on the player's thread. */
    public fun matches(player: Player): Boolean = (worlds.isEmpty() || player.world.name in worlds) &&
        (permission == null || player.hasPermission(permission)) &&
        (condition?.invoke(player) ?: true)
}

/**
 * Which layout each player sees: the rule of highest priority that matches them, the first declared among
 * equals, or none. Apply them with `Huds.rules`; test them with [layoutFor] and any player.
 */
@SculkExperimental
public class HudRules internal constructor(public val rules: List<HudRule>) {
    private val ordered = rules.withIndex().sortedWith(compareBy({ -it.value.priority }, { it.index })).map { it.value }

    /** The layout [player] sees now, or null when no rule matches. Call on the player's thread. */
    public fun layoutFor(player: Player): HudLayout? = ordered.firstOrNull { it.matches(player) }?.layout
}

/** Builds [HudRules]; see [hudRules]. */
@SculkExperimental
public class HudRulesBuilder internal constructor() {
    private val rules = mutableListOf<HudRule>()

    /** Shows [layout] to the players [build] selects, over every rule of lower [priority]. */
    public fun rule(layout: HudLayout, priority: Int = 0, build: HudRuleBuilder.() -> Unit = {}) {
        rules += HudRuleBuilder().apply(build).build(layout, priority)
    }

    internal fun build(): HudRules = HudRules(rules.toList())
}

/** Selects the players a rule applies to; every selector given must hold. */
@SculkExperimental
public class HudRuleBuilder internal constructor() {
    private val worlds = linkedSetOf<String>()
    private var permission: String? = null
    private var condition: ((Player) -> Boolean)? = null

    /** Only in the worlds named, by their names; call again to add more. */
    public fun world(vararg names: String) {
        worlds += names
    }

    /** Only to players with [node]. Throws [IllegalArgumentException] when it is blank. */
    public fun permission(node: String) {
        require(node.isNotBlank()) { "a permission node must not be blank" }
        permission = node
    }

    /** Only while [test] holds, asked on the player's thread at each check, so it must be quick. */
    public fun condition(test: (Player) -> Boolean) {
        condition = test
    }

    internal fun build(layout: HudLayout, priority: Int): HudRule = HudRule(layout, priority, worlds.toSet(), permission, condition)
}

/**
 * Declares which layout each player sees:
 *
 * ```kotlin
 * val rules = hudRules {
 *     rule(lobbyHud) { world("lobby") }
 *     rule(staffHud, priority = 10) { permission("myplugin.staff") }
 *     rule(pvpHud) { condition { it.world.pvp } }
 * }
 * huds.rules(rules)
 * ```
 */
@SculkExperimental
public fun hudRules(build: HudRulesBuilder.() -> Unit): HudRules = HudRulesBuilder().apply(build).build()
