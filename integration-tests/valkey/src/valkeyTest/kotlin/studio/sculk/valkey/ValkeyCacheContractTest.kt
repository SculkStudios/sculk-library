package studio.sculk.valkey

import io.lettuce.core.RedisClient
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.AfterAll
import org.junit.jupiter.api.BeforeAll
import studio.sculk.cache.Cache
import studio.sculk.cache.CacheContract
import studio.sculk.cache.CacheSettings
import studio.sculk.cache.valkey.ValkeyCaches
import studio.sculk.getOrThrow
import studio.sculk.time.SculkClock
import java.util.concurrent.atomic.AtomicInteger
import kotlin.coroutines.CoroutineContext

/** The shared cache passes the contract every backend passes, against a real Valkey. */
class ValkeyCacheContractTest : CacheContract() {
    override fun <K : Any, V : Any> create(
        scope: CoroutineScope,
        settings: CacheSettings,
        clock: SculkClock,
        loadContext: CoroutineContext?,
    ): Cache<K, V> = caches.cache("contract-${names.incrementAndGet()}", settings, javaCodec(), javaCodec(), scope, clock, loadContext)

    companion object {
        private val names = AtomicInteger()
        private val owner = CoroutineScope(SupervisorJob())
        private lateinit var client: RedisClient
        private lateinit var caches: ValkeyCaches

        @JvmStatic
        @BeforeAll
        fun connect() {
            client = Valkey.client()
            caches = runBlocking { ValkeyCaches.connect(owner, client, Valkey.signing, prefix = "contract-${System.nanoTime()}").getOrThrow() }
        }

        @JvmStatic
        @AfterAll
        fun disconnect() {
            owner.cancel()
            client.shutdown()
        }
    }
}
