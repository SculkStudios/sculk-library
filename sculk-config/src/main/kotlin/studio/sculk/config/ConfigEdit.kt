package studio.sculk.config

import kotlinx.serialization.KSerializer
import studio.sculk.annotation.SculkExperimental

/**
 * One change [ConfigFile.check] and [ConfigFile.update] make to a configuration: a setting's new value, or an entry
 * of a list or map added, removed, moved or renamed. A change set is a list of edits applied in order, each to the
 * result of the ones before it, so an index or key names the entry as the earlier edits left it; then the whole
 * result is checked as a load checks a file, and saved or refused as one.
 *
 * Paths are those [ConfigField.path] and [ConfigCollection.path] give: keys joined by `.` and list indices in
 * brackets, `wheel-rewards[2].weight`. A map key other than letters, digits, `-` and `_` is quoted, with `\"` and
 * `\\` inside the quotes: `site-rewards."vote.1"[0].chance`. Any key may be quoted. Text in an edit, a value or a
 * key, is literal: `${NAME}` in it is kept as written and never read from the environment.
 *
 * When an edit cannot be applied, the failure is an [InvalidConfig] naming the path: a setting the configuration does
 * not have, an index past the end of its list, a key already taken.
 */
@SculkExperimental
public sealed interface ConfigEdit {
    /** The path the edit addresses. */
    public val path: String

    /**
     * Sets the setting at [path], one of [ConfigFile.fields], to [value], as [ConfigFile.update] with a map does: on a
     * setting that may be null, `null` or empty text clears it.
     */
    @SculkExperimental
    public class Set(override val path: String, public val value: String) : ConfigEdit {
        override fun toString(): String = "Set($path)"
    }

    /**
     * Adds an entry at [path]: an index of a list, from 0 to its size, which moves that entry and the ones after it
     * along, or a key a map does not have yet, which goes last. On a section that may be null and is, it sets the
     * section to its defaults; on a list or map that may be null and is, it creates it with the one entry.
     *
     * A section entry is built from its class's defaults, with empty text, zero (or the bottom of its range), false,
     * the first choice or an empty list for a property that has no default; set its settings in later edits of the
     * same change set. An entry that is a single value takes [value], literal text, or when it is null the same empty
     * value, or null where entries may be null. A [value] for an entry that is a section, a list or a map is refused.
     */
    @SculkExperimental
    public class Insert(override val path: String, public val value: String? = null) : ConfigEdit {
        override fun toString(): String = "Insert($path)"
    }

    /**
     * Replaces the section, entry, list, map or value at [path], which must exist, with [value] as [serializer] writes
     * it, for an editor that builds a whole entry at once, such as one read from an item. The place must hold what
     * [serializer] reads, as [ConfigFile.holds] says, and null only where it may be null. Text in [value] is literal.
     */
    @SculkExperimental
    public class Replace<E>(override val path: String, public val serializer: KSerializer<E>, public val value: E) : ConfigEdit {
        override fun toString(): String = "Replace($path)"
    }

    /** Adds a copy of the entry at [from] at [path], which [Insert] would accept; both must hold the same type. */
    @SculkExperimental
    public class Copy(public val from: String, override val path: String) : ConfigEdit {
        override fun toString(): String = "Copy($from -> $path)"
    }

    /** Removes the entry at [path], an index of a list or a key of a map. */
    @SculkExperimental
    public class Remove(override val path: String) : ConfigEdit {
        override fun toString(): String = "Remove($path)"
    }

    /** Moves the entry at [path], of a list or a map, to position [to], counted from 0 among the entries as they are. */
    @SculkExperimental
    public class Move(override val path: String, public val to: Int) : ConfigEdit {
        override fun toString(): String = "Move($path -> $to)"
    }

    /** Renames the map entry at [path] to [key], which the map must not have yet, keeping its place and its comments. */
    @SculkExperimental
    public class Rename(override val path: String, public val key: String) : ConfigEdit {
        override fun toString(): String = "Rename($path)"
    }

    /** Sets the setting, section, list or map at [path], one that may be null, to null. */
    @SculkExperimental
    public class Clear(override val path: String) : ConfigEdit {
        override fun toString(): String = "Clear($path)"
    }

    /**
     * Refuses the change set unless the collection at [path] still holds what it held when [ConfigCollection.unchanged]
     * made this: the same entries in the same order with the same values. Put it first, so an index an editor showed
     * cannot address an entry another change has moved since. Secrets are not compared.
     */
    @SculkExperimental
    public class Unchanged internal constructor(override val path: String, internal val fingerprint: String) : ConfigEdit {
        override fun toString(): String = "Unchanged($path)"
    }
}
