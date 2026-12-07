package studio.sculk.web

import studio.sculk.annotation.SculkExperimental
import studio.sculk.time.SculkClock
import java.util.concurrent.ConcurrentHashMap
import kotlin.time.Duration

/**
 * At most [requests] requests per [per] from one client address, with bursts up to [requests]: a
 * token bucket per address that refills evenly. A request over the limit gets 429 with
 * `Retry-After`, before auth and before its body is read.
 */
@SculkExperimental
public class RateLimit(public val requests: Int, public val per: Duration) {
    init {
        require(requests >= 1) { "A rate limit allows at least one request, not $requests." }
        require(per.isPositive() && per.isFinite()) { "A rate limit's period is positive and finite, not $per." }
    }

    override fun toString(): String = "RateLimit($requests per $per)"
}

/** The buckets of one [RateLimit]. Bounded: past [MAX_CLIENTS] addresses, the full buckets are dropped first. */
internal class RateLimiter(private val limit: RateLimit, private val clock: SculkClock) {
    private class Bucket(var tokens: Double, var updatedNanos: Long)

    private val buckets = ConcurrentHashMap<String, Bucket>()
    private val nanosPerToken = limit.per.inWholeNanoseconds.toDouble() / limit.requests

    /** Null when [client] may proceed, else the whole seconds until it may try again, at least 1. */
    fun acquire(client: String): Long? {
        val now = clock.monotonicNanos()
        if (buckets.size >= MAX_CLIENTS) prune(now)
        val bucket = buckets.computeIfAbsent(client) { Bucket(limit.requests.toDouble(), now) }
        synchronized(bucket) {
            refill(bucket, now)
            if (bucket.tokens >= 1.0) {
                bucket.tokens -= 1.0
                return null
            }
            val waitNanos = (1.0 - bucket.tokens) * nanosPerToken
            return maxOf(1L, kotlin.math.ceil(waitNanos / NANOS_PER_SECOND).toLong())
        }
    }

    private fun refill(bucket: Bucket, now: Long) {
        val elapsed = now - bucket.updatedNanos
        if (elapsed > 0) {
            bucket.tokens = minOf(limit.requests.toDouble(), bucket.tokens + elapsed / nanosPerToken)
            bucket.updatedNanos = now
        }
    }

    private fun prune(now: Long) {
        buckets.entries.removeIf { (_, bucket) ->
            synchronized(bucket) {
                refill(bucket, now)
                bucket.tokens >= limit.requests
            }
        }
        // Every client still limited: forget the oldest half rather than grow without bound.
        if (buckets.size >= MAX_CLIENTS) {
            buckets.entries.sortedBy { it.value.updatedNanos }.take(MAX_CLIENTS / 2).forEach { buckets.remove(it.key) }
        }
    }

    companion object {
        const val MAX_CLIENTS = 10_000
        private const val NANOS_PER_SECOND = 1_000_000_000.0
    }
}
