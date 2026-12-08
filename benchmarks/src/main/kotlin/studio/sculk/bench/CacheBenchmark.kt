package studio.sculk.bench

import kotlinx.benchmark.Benchmark
import kotlinx.benchmark.Scope
import kotlinx.benchmark.Setup
import kotlinx.benchmark.State
import kotlinx.benchmark.TearDown
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import studio.sculk.SculkResult
import studio.sculk.cache.Cache
import studio.sculk.cache.CacheLookup
import studio.sculk.cache.CacheSettings
import studio.sculk.cache.caffeine.caffeine
import java.util.UUID
import kotlin.time.Duration.Companion.minutes

/**
 * A warm cache read, as a placeholder or a command does for an online player's data: `getIfPresent`,
 * and `get` that finds the value and never loads, on the local and the Caffeine backend. The suspend
 * `get` is entered through runBlocking, whose fixed entry cost is part of the number.
 */
@State(Scope.Benchmark)
class CacheBenchmark {
    private val scope = CoroutineScope(SupervisorJob())
    private val settings = CacheSettings(maximumSize = 10_000, expireAfterAccess = 10.minutes)
    private val local = Cache.local<UUID, String>(scope, settings)
    private val caffeine = Cache.caffeine<UUID, String>(scope, settings)
    private val keys = List(1_000) { UUID(0, it.toLong()) }
    private var next = 0

    @Setup
    fun setUp() {
        keys.forEach {
            local.put(it, "balance:$it")
            caffeine.put(it, "balance:$it")
        }
    }

    @TearDown
    fun tearDown() = scope.cancel()

    @Benchmark
    fun localPresent(): CacheLookup<String> = local.getIfPresent(key())

    @Benchmark
    fun caffeinePresent(): CacheLookup<String> = caffeine.getIfPresent(key())

    @Benchmark
    fun localGet(): SculkResult<String?> = runBlocking { local.get(key(), LOAD) }

    @Benchmark
    fun caffeineGet(): SculkResult<String?> = runBlocking { caffeine.get(key(), LOAD) }

    private fun key(): UUID = keys[next++ % keys.size]

    private companion object {
        val LOAD: suspend (UUID) -> SculkResult<String?> = { error("a warm cache never loads") }
    }
}
