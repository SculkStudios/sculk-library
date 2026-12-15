package studio.sculk.update

import studio.sculk.annotation.SculkExperimental

/**
 * A version as plugins write them, compared the way people read them: `v1.10.0` is newer than `1.9.2`, a
 * pre-release (`2.0.0-beta.1`) is older than its release, build metadata after `+` is ignored, and a missing
 * segment counts as zero, so `1.2` equals `1.2.0`.
 */
@SculkExperimental
public class PluginVersion private constructor(
    public val text: String,
    private val release: List<Int>,
    private val preRelease: List<String>,
) : Comparable<PluginVersion> {
    override fun compareTo(other: PluginVersion): Int {
        for (index in 0 until maxOf(release.size, other.release.size)) {
            val difference = release.getOrElse(index) { 0 }.compareTo(other.release.getOrElse(index) { 0 })
            if (difference != 0) return difference
        }
        return when {
            preRelease.isEmpty() && other.preRelease.isEmpty() -> 0
            preRelease.isEmpty() -> 1
            other.preRelease.isEmpty() -> -1
            else -> comparePreRelease(preRelease, other.preRelease)
        }
    }

    override fun equals(other: Any?): Boolean = other is PluginVersion && compareTo(other) == 0

    override fun hashCode(): Int = release.dropLastWhile { it == 0 }.hashCode() * 31 + preRelease.hashCode()

    override fun toString(): String = text

    @SculkExperimental
    public companion object {
        /** Reads [text]; segments that are not numbers count as zero rather than failing, since any tag may be published. */
        public fun parse(text: String): PluginVersion {
            val trimmed = text.trim().removePrefix("v").removePrefix("V").substringBefore('+')
            val core = trimmed.substringBefore('-')
            val pre = if ('-' in trimmed) trimmed.substringAfter('-').split('.', '-').filter { it.isNotEmpty() } else emptyList()
            return PluginVersion(text.trim(), core.split('.').map { segment -> segment.takeWhile(Char::isDigit).toIntOrNull() ?: 0 }, pre)
        }

        private fun comparePreRelease(left: List<String>, right: List<String>): Int {
            for (index in 0 until maxOf(left.size, right.size)) {
                val a = left.getOrNull(index) ?: return -1
                val b = right.getOrNull(index) ?: return 1
                val x = a.toIntOrNull()
                val y = b.toIntOrNull()
                // Numeric identifiers sort below alphanumeric ones, as in Semantic Versioning.
                val difference = when {
                    x != null && y != null -> x.compareTo(y)
                    x != null -> -1
                    y != null -> 1
                    else -> a.compareTo(b)
                }
                if (difference != 0) return difference
            }
            return 0
        }
    }
}

/** What a check found. */
@SculkExperimental
public sealed interface UpdateStatus {
    /** The version this server runs. */
    public val current: String

    /**
     * The extra fields the source was asked to read ([UpdateSource.Json.extraFields]), by their path, each that the
     * document holds as text: a `minimumSupported` version or a `notice` from the author. Empty for other sources.
     */
    public val fields: Map<String, String> get() = emptyMap()

    /** The running version is the newest published, or newer. */
    @SculkExperimental
    public data class UpToDate(override val current: String, override val fields: Map<String, String> = emptyMap()) : UpdateStatus

    /** [latest] is newer than [current] and can be downloaded from [page]. */
    @SculkExperimental
    public data class Available(
        override val current: String,
        val latest: String,
        val page: String,
        override val fields: Map<String, String> = emptyMap(),
    ) : UpdateStatus
}
