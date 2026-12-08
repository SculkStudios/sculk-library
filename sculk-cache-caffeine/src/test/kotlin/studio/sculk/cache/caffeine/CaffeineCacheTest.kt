package studio.sculk.cache.caffeine

import studio.sculk.cache.Cache
import studio.sculk.cache.CacheContract
import studio.sculk.cache.CacheSettings
import studio.sculk.execution.SculkScope
import studio.sculk.time.SculkClock
import kotlin.coroutines.CoroutineContext

class CaffeineCacheTest : CacheContract() {
    override fun <K : Any, V : Any> create(
        scope: SculkScope,
        settings: CacheSettings,
        clock: SculkClock,
        loadContext: CoroutineContext?,
    ): Cache<K, V> = Cache.openCaffeine(scope, settings, clock, loadContext)
}
