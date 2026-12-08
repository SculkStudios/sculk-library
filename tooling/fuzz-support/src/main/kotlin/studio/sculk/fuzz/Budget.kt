package studio.sculk.fuzz

import java.lang.management.ManagementFactory
import com.sun.management.ThreadMXBean as AllocatingThreadMXBean

/** Generous for one input of a few kilobytes; a parser that passes it on a fuzzed input is quadratic or worse, or unbounded. */
public const val DEFAULT_MILLIS: Long = 5_000
public const val DEFAULT_BYTES: Long = 64L * 1024 * 1024

private val threads = ManagementFactory.getThreadMXBean() as AllocatingThreadMXBean
private val classes = ManagementFactory.getClassLoadingMXBean()

/**
 * Runs [block] and fails with an [AssertionError] when it took more than [millis] of wall time or allocated more than
 * [bytes] on this thread, so input that makes a parser crawl or balloon is a finding even when it ends in a result.
 * An input that loads a class is not measured: loading, and Jazzer instrumenting, the class is charged to it.
 */
public fun <T> withinBudget(millis: Long = DEFAULT_MILLIS, bytes: Long = DEFAULT_BYTES, block: () -> T): T {
    val loadedBefore = classes.totalLoadedClassCount
    val allocatedBefore = threads.currentThreadAllocatedBytes
    val started = System.nanoTime()
    val result = block()
    val tookMillis = (System.nanoTime() - started) / 1_000_000
    val allocated = threads.currentThreadAllocatedBytes - allocatedBefore
    if (classes.totalLoadedClassCount != loadedBefore) return result
    if (tookMillis > millis) throw AssertionError("One input took $tookMillis ms, over the budget of $millis ms.")
    if (allocated > bytes) throw AssertionError("One input allocated $allocated bytes, over the budget of $bytes.")
    return result
}

/** [bytes] as UTF-8 text, malformed sequences replaced: how a server reads text a client sent. */
public fun text(bytes: ByteArray): String = String(bytes, Charsets.UTF_8)
