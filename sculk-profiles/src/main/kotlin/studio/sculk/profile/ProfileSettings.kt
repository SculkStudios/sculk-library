package studio.sculk.profile

import studio.sculk.annotation.SculkExperimental
import java.net.URI
import kotlin.time.Duration
import kotlin.time.Duration.Companion.hours
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds

/**
 * How [Profiles] look accounts up and how long they keep answers.
 *
 * A lookup that has not finished after [requestTimeout], waits included, fails with
 * [studio.sculk.SculkFailure.Timeout]. An account found is kept for [cacheFor], and a name or UUID no
 * account has for [absentFor]; at most [maximumSize] of each are kept. When Mojang answers
 * `429 Too Many Requests`, lookups pause for the time it asks, or a doubling backoff up to a minute when it
 * names none; a lookup that would have to wait longer than [maxRateLimitWait] fails at once with
 * [ProfileLookupFailed] saying when to retry. [apiUrl] and [sessionUrl] are Mojang's; tests point them at
 * a local server. Durations are positive and finite, sizes at least one, URLs http or https; anything
 * else throws [IllegalArgumentException].
 */
@SculkExperimental
public class ProfileSettings(
    public val requestTimeout: Duration = 10.seconds,
    public val cacheFor: Duration = 1.hours,
    public val absentFor: Duration = 10.minutes,
    public val maximumSize: Long = 10_000,
    public val maxRateLimitWait: Duration = 5.seconds,
    public val apiUrl: String = "https://api.mojang.com",
    public val sessionUrl: String = "https://sessionserver.mojang.com",
) {
    init {
        listOf("requestTimeout" to requestTimeout, "cacheFor" to cacheFor, "absentFor" to absentFor).forEach { (name, value) ->
            require(value.isPositive() && value.isFinite()) { "$name is a positive, finite duration, not $value." }
        }
        require(!maxRateLimitWait.isNegative() && maxRateLimitWait.isFinite()) {
            "maxRateLimitWait is zero or a positive, finite duration, not $maxRateLimitWait."
        }
        require(maximumSize >= 1) { "maximumSize is at least 1, not $maximumSize." }
        listOf("apiUrl" to apiUrl, "sessionUrl" to sessionUrl).forEach { (name, url) ->
            val scheme = runCatching { URI(url).scheme }.getOrNull()
            require(scheme == "http" || scheme == "https") { "$name is an http or https URL, not '$url'." }
        }
    }

    override fun equals(other: Any?): Boolean = other is ProfileSettings && other.toString() == toString()

    override fun hashCode(): Int = toString().hashCode()

    override fun toString(): String =
        "ProfileSettings(requestTimeout=$requestTimeout, cacheFor=$cacheFor, absentFor=$absentFor, maximumSize=$maximumSize, " +
            "maxRateLimitWait=$maxRateLimitWait, apiUrl=$apiUrl, sessionUrl=$sessionUrl)"
}
