package studio.sculk.votifier

import studio.sculk.time.SculkClock
import java.net.Inet6Address
import java.net.InetAddress
import java.nio.ByteBuffer
import kotlin.time.Duration

/**
 * At most [limit] connections from one address in each window of [window], counted from that
 * address's first connection in it. IPv6 addresses count by their /64, since one line or host usually
 * holds a whole one. Idle addresses are dropped once a window has passed, and the
 * table never holds more than [MAX_TRACKED] addresses, so a scan from many addresses cannot grow it
 * without bound. Thread-safe.
 */
internal class AddressRateLimit(private val limit: Int, window: Duration, private val clock: SculkClock) {
    private class Window(val start: Long) {
        var count = 0
    }

    private val windowNanos = window.inWholeNanoseconds
    private val windows = HashMap<Any, Window>()
    private var prunedAt = clock.monotonicNanos()

    /** The number of addresses tracked now. */
    val tracked: Int @Synchronized get() = windows.size

    /** Counts one connection from [address]; false when it is over the limit. */
    @Synchronized
    fun tryAcquire(address: InetAddress): Boolean {
        val now = clock.monotonicNanos()
        if (now - prunedAt >= windowNanos || windows.size >= MAX_TRACKED) prune(now)
        val source = sourceOf(address)
        val current = windows[source]?.takeIf { now - it.start < windowNanos } ?: Window(now).also { windows[source] = it }
        if (current.count >= limit) return false
        current.count++
        return true
    }

    private fun prune(now: Long) {
        windows.values.removeIf { now - it.start >= windowNanos }
        // Every tracked address is inside its window: forgetting them all lets each through early once, which beats unbounded memory.
        if (windows.size >= MAX_TRACKED) windows.clear()
        prunedAt = now
    }

    companion object {
        const val MAX_TRACKED: Int = 16_384

        private fun sourceOf(address: InetAddress): Any = if (address is Inet6Address) ByteBuffer.wrap(address.address).long else address
    }
}
