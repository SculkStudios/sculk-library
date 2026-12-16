package studio.sculk.config

import studio.sculk.annotation.SculkExperimental
import studio.sculk.annotation.SculkInternal

/**
 * A list or a map of a configuration, or a section that may be null, as an editor offers it: where it is, what its
 * entries are, and how many it holds, so it can add, remove, move and rename entries through [ConfigEdit]. The
 * settings inside its entries are listed by [ConfigFile.fields] at the paths [entries] begin, and a list or map
 * inside an entry is a collection of its own.
 */
@SculkExperimental
public class ConfigCollection internal constructor(
    /** Where it is, as fields and edits address it. */
    public val path: String,
    /** [Shape.LIST], [Shape.MAP], or [Shape.SECTION] for a section that may be null. */
    public val shape: Shape,
    comment: List<String>,
    /** Whether [ConfigEdit.Clear] may set it to null. Always true for a [Shape.SECTION]. */
    public val nullable: Boolean,
    /** Whether it holds a value; false while it is null, when [ConfigEdit.Insert] at [path] or inside it creates it. */
    public val present: Boolean,
    entries: List<String>,
    keys: List<String>,
    /** What each entry is: a section of settings, a single value, or a list or map of its own. Null for a [Shape.SECTION]. */
    public val entryShape: Shape?,
    /** For entries that are a single value, what they hold, as [ConfigField.kind] says for a setting. */
    public val entryKind: ConfigField.Kind?,
    entryChoices: List<String>,
    /** Whether an entry may be null. */
    public val entriesNullable: Boolean,
    /** For a map, what its keys hold: text, a whole number or one of [keyChoices]. */
    public val keyKind: ConfigField.Kind?,
    keyChoices: List<String>,
    private val fingerprint: String,
) {
    /** What the file's `@Comment` says about it. */
    public val comment: List<String> = comment.toList()

    /** The path of each entry, in the file's order: `rewards[0]` for a list, `rewards.vote-1` for a map. */
    public val entries: List<String> = entries.toList()

    /** For a map, each entry's key, in the file's order; empty otherwise. */
    public val keys: List<String> = keys.toList()

    /** For entries of [ConfigField.Kind.CHOICE], the values an entry accepts. */
    public val entryChoices: List<String> = entryChoices.toList()

    /** For a map whose keys are [ConfigField.Kind.CHOICE], the keys it accepts. */
    public val keyChoices: List<String> = keyChoices.toList()

    /** How many entries it holds. */
    public val size: Int get() = entries.size

    /** The path of the list entry at [index]; an [index] equal to [size] is where [ConfigEdit.Insert] appends. */
    public fun pathOf(index: Int): String {
        require(shape == Shape.LIST) { "$path is a ${shape.name.lowercase()}, not a list; address its entries by key." }
        require(index in 0..size) { "Index $index is outside $path, which has $size entries." }
        return ConfigPaths.index(path, index)
    }

    /** The path of the map entry under [key], quoted where it needs to be; the key need not exist yet. */
    public fun pathOf(key: String): String {
        require(shape == Shape.MAP) { "$path is a ${shape.name.lowercase()}, not a map; address its entries by index." }
        return ConfigPaths.key(path, key)
    }

    /** An edit that refuses its change set unless this collection still holds what it holds now; see [ConfigEdit.Unchanged]. */
    public fun unchanged(): ConfigEdit = ConfigEdit.Unchanged(path, fingerprint)

    /** Whether [other], read at another time, holds the same entries in the same order with the same values; secrets are not compared. */
    @SculkInternal
    public fun holdsSame(other: ConfigCollection): Boolean = path == other.path && fingerprint == other.fingerprint

    /** What a collection, or one of its entries, is. */
    @SculkExperimental
    public enum class Shape { SECTION, LIST, MAP, VALUE }

    override fun toString(): String = "ConfigCollection($path, $shape, $size)"
}
