package studio.sculk.valkey

import io.lettuce.core.RedisClient
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.AfterAll
import org.junit.jupiter.api.BeforeAll
import studio.sculk.cache.Cache
import studio.sculk.cache.CacheContract
import studio.sculk.cache.CacheSettings
import studio.sculk.cache.valkey.ValkeyCaches
import studio.sculk.execution.SculkScope
import studio.sculk.getOrThrow
import studio.sculk.testkit.FakeExecutor
import studio.sculk.time.SculkClock
import java.util.concurrent.atomic.AtomicInteger
import kotlin.coroutines.CoroutineContext

/** The shared cache passes the contract every backend passes, against a real Valkey. */
class ValkeyCacheContractTest : CacheContract() {
    override fun <K : Any, V : Any> create(
        scope: SculkScope,
        settings: CacheSettings,
        clock: SculkClock,
        loadContext: CoroutineContext?,
    ): Cache<K, V> = caches.cache("contract-${names.incrementAndGet()}", settings, javaCodec(), javaCodec(), scope, clock, loadContext)

    companion object {
        private val names = AtomicInteger()
        private val owner = SculkScope.root("valkey-contract", FakeExecutor()) { throw it }
        private lateinit var client: RedisClient
        private lateinit var caches: ValkeyCaches

        @JvmStatic
        @BeforeAll
        fun connect() {
            client = Valkey.client()
            caches = runBlocking { ValkeyCaches.open(owner, client, Valkey.signing, prefix = "contract-${System.nanoTime()}").getOrThrow() }
        }

        @JvmStatic
        @AfterAll
        fun disconnect() {
            owner.close()
            client.shutdown()
        }
    }
}
