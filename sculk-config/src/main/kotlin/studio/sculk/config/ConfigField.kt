package studio.sculk.config

import studio.sculk.annotation.SculkExperimental
import studio.sculk.annotation.SculkStable

/**
 * One setting of a configuration that an editor can change: a scalar at [path] (`shop.max-items`, or inside
 * an entry of a list or map, `wheel-rewards[2].weight`; see [ConfigEdit] for how paths are written),
 * with what the file's comments say about it, its bounds, and its [current] value as the file
 * writes it. A secret's value is never shown: [current] is empty for it. A setting the file reads
 * from the environment shows its placeholder, such as `${DB_HOST}`, never the variable's value.
 */
@SculkStable
public class ConfigField internal constructor(
    public val path: String,
    public val kind: Kind,
    comment: List<String>,
    /** The bounds from `@Range` or `@DecimalRange`, if any. */
    public val range: ClosedFloatingPointRange<Double>?,
    choices: List<String>,
    public val notBlank: Boolean,
    public val secret: Boolean,
    public val current: String,
    /** Whether the file sets this through an environment placeholder, which [current] then holds; edit it in the file. */
    @property:SculkExperimental
    public val fromEnvironment: Boolean,
    // Whether the property takes null, so an editor's `null` or empty text clears it rather than setting that text.
    internal val nullable: Boolean,
) {
    public val comment: List<String> = comment.toList()

    /** For [Kind.CHOICE], the values the file accepts. */
    public val choices: List<String> = choices.toList()

    /**
     * What a setting holds, and so how an editor offers it: [TEXT] for text and secrets, [TOGGLE] for
     * true or false, [WHOLE] for an integer, [DECIMAL] for a floating-point number, and [CHOICE] for
     * one of [choices].
     */
    @SculkStable
    public enum class Kind { TEXT, TOGGLE, WHOLE, DECIMAL, CHOICE }

    override fun toString(): String = "ConfigField($path, $kind, ${if (secret) "secret" else current})"
}
