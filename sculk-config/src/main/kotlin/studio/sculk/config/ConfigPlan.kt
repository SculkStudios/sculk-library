package studio.sculk.config

import studio.sculk.annotation.SculkExperimental

/**
 * What loading a configuration file would change in it, worked out without writing anything: see
 * [SculkConfig.plan] and [ConfigFile.plan]. Values the operator wrote are never included, so a plan
 * is safe to log even when the file holds secrets.
 */
@SculkExperimental
public class ConfigPlan internal constructor(
    /** The file's name. */
    public val file: String,
    /**
     * The version the file is at, or null when it does not exist and would be generated from the defaults. For a file
     * without a `config-version` key it is [ConfigOptions.assumeVersion], and [versionAssumed] is true.
     */
    public val fromVersion: Int?,
    /** The version a load leaves the file at. */
    public val toVersion: Int,
    /** Every change, migrations first in the order they run, then the keys added. */
    public val changes: List<ConfigChange>,
    /** Keys the file has and the type does not read; a load keeps them in the file. */
    public val unknownKeys: List<String>,
    /**
     * Whether a load would write the file. It can without any [changes], only to normalise its
     * layout, and it does not when the result could not be read back, keeping the operator's text.
     */
    public val rewrites: Boolean,
    /** Whether the file has no `config-version` key, so [fromVersion] is the one [ConfigOptions.assumeVersion] gives it. */
    public val versionAssumed: Boolean = false,
    /**
     * Whether a rewrite would also change the layout of what it keeps: the file is not as the plugin
     * writes files, so its indentation, blank lines or wrapped lines would be normalised.
     */
    public val reformats: Boolean = false,
) {
    /** Whether a load would leave the file exactly as it is. */
    public val isEmpty: Boolean get() = !rewrites

    /**
     * Whether a load would back the file up to `<file>.v<fromVersion>.bak` first: before running
     * migrations, and before the first rewrite of a file the plugin did not write, one without a
     * `config-version` or laid out by someone else ([reformats]).
     */
    public val backsUp: Boolean get() = rewrites && fromVersion != null && (fromVersion < toVersion || versionAssumed || reformats)

    /** The plan as lines for a log or a command's reply, one change per line. */
    public fun describe(): String = buildString {
        when {
            fromVersion == null -> append("$file does not exist; it would be generated from the defaults at version $toVersion.")

            isEmpty -> append("$file is up to date at version $toVersion.")

            changes.isEmpty() && fromVersion == toVersion -> {
                append("$file would be rewritten to normalise its layout; no setting changes.")
                if (backsUp) append("\n  the original backed up to $file.v$fromVersion.bak")
            }

            else -> {
                append("$file would change:")
                val assumed = if (versionAssumed) " (assumed: the file has no config-version)" else ""
                if (fromVersion != toVersion) {
                    append("\n  version $fromVersion$assumed -> $toVersion")
                    if (backsUp) append(", the original backed up to $file.v$fromVersion.bak")
                } else if (backsUp) {
                    append("\n  the original backed up to $file.v$fromVersion.bak")
                }
                changes.forEach { append("\n  ").append(it.describe()) }
            }
        }
        unknownKeys.forEach { append("\n  unknown key $it is kept but not read") }
    }

    override fun toString(): String = describe()
}

/** One change a [ConfigPlan] lists. */
@SculkExperimental
public sealed interface ConfigChange {
    /** The dotted key the change is about. */
    public val path: String

    /** The change as one line. */
    public fun describe(): String

    /** A migration from version [migration] moved [from] to [path]. */
    @SculkExperimental
    public class Renamed internal constructor(public val from: String, override val path: String, public val migration: Int) :
        ConfigChange {
        override fun describe(): String = "rename $from -> $path (migration from version $migration)"

        override fun toString(): String = describe()
    }

    /** A migration from version [migration] removed [path]. */
    @SculkExperimental
    public class Removed internal constructor(override val path: String, public val migration: Int) : ConfigChange {
        override fun describe(): String = "remove $path (migration from version $migration)"

        override fun toString(): String = describe()
    }

    /**
     * A migration from version [migration] replaced the value at [path] with one its code worked out from the old.
     * Neither value is included, since either may be a secret.
     */
    @SculkExperimental
    public class Transformed internal constructor(override val path: String, public val migration: Int) : ConfigChange {
        override fun describe(): String = "transform $path (migration from version $migration)"

        override fun toString(): String = describe()
    }

    /** A migration from version [migration] set [path] to [value], text from the plugin's code. */
    @SculkExperimental
    public class Set internal constructor(override val path: String, public val value: String, public val migration: Int) :
        ConfigChange {
        override fun describe(): String = "set $path to $value (migration from version $migration)"

        override fun toString(): String = describe()
    }

    /**
     * [path] is missing and would be added with its default and its `@Comment`. [value] is the
     * default as written, or null for a section or a list.
     */
    @SculkExperimental
    public class Added internal constructor(override val path: String, public val value: String?) : ConfigChange {
        override fun describe(): String = if (value == null) "add $path" else "add $path: $value"

        override fun toString(): String = describe()
    }
}
