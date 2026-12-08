package studio.sculk.cache

import studio.sculk.annotation.SculkExperimental
import kotlin.time.Duration

/**
 * How long entries live and how many a cache holds.
 *
 * A value expires [expireAfterWrite] after it was stored, or [expireAfterAccess] after it was last
 * read, whichever comes first; null leaves that limit off. An absence (a load that found nothing)
 * is kept for [absentFor] after it was stored, and reads do not extend it; null keeps no absences,
 * so every lookup of a missing key loads again. Values and absences together never exceed
 * [maximumSize]: storing one more evicts another.
 *
 * Durations are positive and finite, and [maximumSize] is at least one; anything else throws
 * [IllegalArgumentException].
 */
@SculkExperimental
public class CacheSettings(
    public val maximumSize: Long,
    public val expireAfterWrite: Duration? = null,
    public val expireAfterAccess: Duration? = null,
    public val absentFor: Duration? = null,
) {
    init {
        require(maximumSize >= 1) { "a cache holds at least one entry, not $maximumSize" }
        requirePositive("expireAfterWrite", expireAfterWrite)
        requirePositive("expireAfterAccess", expireAfterAccess)
        requirePositive("absentFor", absentFor)
    }

    override fun toString(): String =
        "CacheSettings(maximumSize=$maximumSize, expireAfterWrite=$expireAfterWrite, expireAfterAccess=$expireAfterAccess, absentFor=$absentFor)"

    private fun requirePositive(name: String, duration: Duration?) {
        require(duration == null || (duration.isPositive() && duration.isFinite())) {
            "$name is a positive, finite duration or null, not $duration"
        }
    }
}
