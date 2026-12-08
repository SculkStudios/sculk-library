package studio.sculk.web

import studio.sculk.annotation.SculkExperimental
import studio.sculk.time.SculkClock
import java.net.Inet6Address
import java.net.InetAddress
import java.net.UnknownHostException
import java.util.concurrent.ConcurrentHashMap
import kotlin.time.Duration

/**
 * At most [requests] requests per [per] from one client, with bursts up to [requests]: a token
 * bucket per client that refills evenly. A request over the limit gets 429 with `Retry-After`,
 * before auth and before its body is read.
 *
 * A client is an IPv4 address, or the first [ipv6Prefix] bits of an IPv6 one: a single host is
 * usually given a whole /64, so counting each address apart would let it rotate through fresh buckets.
 */
@SculkExperimental
public class RequestLimit(public val requests: Int, public val per: Duration, public val ipv6Prefix: Int = DEFAULT_IPV6_PREFIX) {
    init {
        require(requests >= 1) { "A rate limit allows at least one request, not $requests." }
        require(per.isPositive() && per.isFinite()) { "A rate limit's period is positive and finite, not $per." }
        require(ipv6Prefix in 1..IPV6_BITS) { "ipv6Prefix is between 1 and $IPV6_BITS bits, not $ipv6Prefix." }
    }

    /** The bucket [client] counts against: its IPv6 prefix, or the address as given for anything else. */
    internal fun bucketOf(client: String): String {
        val literal = client.substringBefore('%')
        if (':' !in literal || literal.any { Character.digit(it, HEX) < 0 && it != ':' && it != '.' }) return client
        // Bracketed, the JDK parses it as an IPv6 literal or fails, never looking it up: a forwarded value causes no DNS query.
        val address = try {
            InetAddress.getByName("[$literal]")
        } catch (_: UnknownHostException) {
            return client
        }
        if (address !is Inet6Address) return address.hostAddress
        val bytes = address.address
        for (bit in ipv6Prefix until IPV6_BITS) {
            bytes[bit / Byte.SIZE_BITS] = (bytes[bit / Byte.SIZE_BITS].toInt() and (0x80 ushr (bit % Byte.SIZE_BITS)).inv()).toByte()
        }
        return "${Inet6Address.getByAddress(bytes).hostAddress}/$ipv6Prefix"
    }

    override fun toString(): String = "RequestLimit($requests per $per)"

    @SculkExperimental
    public companion object {
        public const val DEFAULT_IPV6_PREFIX: Int = 64
        private const val IPV6_BITS = 128
        private const val HEX = 16
    }
}

/** The buckets of one [RequestLimit]. Bounded: past [MAX_CLIENTS] addresses, the full buckets are dropped first. */
internal class RateLimiter(private val limit: RequestLimit, private val clock: SculkClock) {
    private class Bucket(var tokens: Double, var updatedNanos: Long)

    private val buckets = ConcurrentHashMap<String, Bucket>()
    private val nanosPerToken = limit.per.inWholeNanoseconds.toDouble() / limit.requests

    /** Null when [client] may proceed, else the whole seconds until it may try again, at least 1. */
    fun acquire(client: String): Long? {
        val now = clock.monotonicNanos()
        if (buckets.size >= MAX_CLIENTS) prune(now)
        val bucket = buckets.computeIfAbsent(limit.bucketOf(client)) { Bucket(limit.requests.toDouble(), now) }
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
