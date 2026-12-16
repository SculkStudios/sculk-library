package studio.sculk.placeholderapi

import studio.sculk.annotation.SculkExperimental

/**
 * A PlaceholderAPI name a plugin used before it moved to Sculk, served by a Sculk placeholder, so the
 * names in servers' scoreboards, holograms and menus keep working. [name] is what follows the
 * namespace's `_`, with `{holes}` that each match one or more characters other than `_` and `:`;
 * [placeholder] is the Sculk placeholder's name and arguments as an export reads them,
 * `name:argument:argument`, with the same holes:
 *
 * ```kotlin
 * PlaceholderAlias("top_{period}_{rank}_name", "top:{period}:{rank}:name")
 * ```
 *
 * serves `%daisyvotes_top_monthly_1_name%` from `daisyvotes:top` with the arguments `monthly`, `1` and
 * `name`. One hole of a name may be written `{hole+}` to hold `_` as well, for ids that come from a file:
 *
 * ```kotlin
 * PlaceholderAlias("goal_{id+}_votes", "goal:{id}:votes") // %daisyvotes_goal_big_one_votes%
 * ```
 *
 * The text around it and the other holes decide where it ends, which is why a name has at most one. Without it
 * a value with an underscore, such as `all_time`, needs its own alias with the value written out. Throws
 * [IllegalArgumentException] for a blank name, one with `%` or `:`, a hole named twice, a second `{hole+}` or one
 * with no text between it and another hole, or a hole in [placeholder] that [name] does not have.
 */
@SculkExperimental
public class PlaceholderAlias(public val name: String, public val placeholder: String) {
    private val holes: List<String> = NAME_HOLE.findAll(name).map { it.groupValues[1] }.toList()
    private val pattern: Regex
    private val insensitive: Regex

    init {
        require(name.isNotBlank() && '%' !in name && ':' !in name) {
            "A PlaceholderAPI name is not blank and has no '%' or ':', but was '$name'."
        }
        require(placeholder.isNotBlank() && '%' !in placeholder) { "A placeholder is not blank and has no '%', but was '$placeholder'." }
        require(holes.size == holes.toSet().size) { "Each hole appears once in '$name'." }
        require(NAME_HOLE.findAll(placeholder).none { it.groupValues[2].isNotEmpty() }) {
            "A '+' belongs to the hole in '$name'; write '$placeholder' without it."
        }
        val unknown = HOLE.findAll(placeholder).map { it.groupValues[1] }.filter { it !in holes }.toList()
        require(unknown.isEmpty()) { "'$placeholder' uses ${unknown.joinToString { "{$it}" }}, which '$name' does not have." }
        val wide = NAME_HOLE.findAll(name).map { it.groupValues[2].isNotEmpty() }.toList()
        require(wide.count { it } <= 1) { "One hole in '$name' may hold '_', as nothing else decides where each of two ends." }
        val texts = NAME_HOLE.split(name)
        // The text at an index stands before the hole of that index.
        val apart = wide.indices.all { it == 0 || texts[it].isNotEmpty() || !(wide[it] || wide[it - 1]) }
        require(apart) { "The hole in '$name' that may hold '_' needs text between it and the next hole." }
        val parts = texts.map(Regex::escape)
        pattern = Regex(
            buildString {
                parts.forEachIndexed { index, literal ->
                    append(literal)
                    if (index < wide.size) append(if (wide[index]) "([^:]+)" else "([^_:]+)")
                }
            },
        )
        insensitive = Regex(pattern.pattern, RegexOption.IGNORE_CASE)
    }

    /** [placeholder] with the holes filled from [params], or null when [params] is not this name. */
    internal fun rewrite(params: String, ignoreCase: Boolean): String? {
        val match = (if (ignoreCase) insensitive else pattern).matchEntire(params) ?: return null
        val values = holes.zip(match.groupValues.drop(1)).toMap()
        return HOLE.replace(placeholder) { hole -> values.getValue(hole.groupValues[1]) }
    }

    override fun equals(other: Any?): Boolean = other is PlaceholderAlias && other.name == name && other.placeholder == placeholder

    override fun hashCode(): Int = 31 * name.hashCode() + placeholder.hashCode()

    override fun toString(): String = "PlaceholderAlias($name -> $placeholder)"

    private companion object {
        val HOLE = Regex("""\{([A-Za-z0-9]+)}""")

        /** A hole as a name writes it, with the `+` of one that may hold `_`. */
        val NAME_HOLE = Regex("""\{([A-Za-z0-9]+)(\+?)}""")
    }
}
