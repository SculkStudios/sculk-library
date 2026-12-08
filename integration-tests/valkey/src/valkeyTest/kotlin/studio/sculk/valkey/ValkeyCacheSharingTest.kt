package studio.sculk.valkey

import io.lettuce.core.ClientOptions
import io.lettuce.core.RedisClient
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.builtins.serializer
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import studio.sculk.SculkResult
import studio.sculk.cache.Cache
import studio.sculk.cache.CacheLookup
import studio.sculk.cache.CacheSettings
import studio.sculk.cache.valkey.ValkeyCaches
import studio.sculk.getOrThrow
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds

/** Two servers, each with its own connections, sharing caches through one Valkey. */
class ValkeyCacheSharingTest {
    private val client: RedisClient = Valkey.client()
    private val prefix = "sharing-${System.nanoTime()}"
    private val scopes = CopyOnWriteArrayList<CoroutineScope>()
    private val failures = CopyOnWriteArrayList<Throwable>()
    private val settings = CacheSettings(maximumSize = 100, expireAfterWrite = 10.minutes)

    private fun server(): ValkeyCaches = runBlocking {
        val scope = CoroutineScope(SupervisorJob()).also(scopes::add)
        ValkeyCaches.connect(scope, client, Valkey.signing, prefix) { failures += it }.getOrThrow()
    }

    private fun ValkeyCaches.profiles(): Cache<String, String> = cache("profiles", settings, String.serializer(), String.serializer())

    private fun eventually(what: String, condition: () -> Boolean) = runBlocking {
        withTimeout(5.seconds) { while (!condition()) delay(10) }
        assertTrue(condition(), what)
    }

    @AfterEach
    fun close() {
        scopes.forEach { it.cancel() }
        client.shutdown()
        assertEquals(emptyList<Throwable>(), failures.toList())
    }

    @Test
    fun `connecting bounds a client left at Lettuce's defaults so an outage cannot queue without limit`() {
        server()

        assertEquals(10_000, client.options.requestQueueSize)
        assertEquals(ClientOptions.DisconnectedBehavior.REJECT_COMMANDS, client.options.disconnectedBehavior)
        assertTrue(client.options.timeoutOptions.isTimeoutCommands)
    }

    @Test
    fun `a value one server loads is served on another without loading it there`() {
        val lobby = server().profiles()
        val survival = server().profiles()
        val loads = CopyOnWriteArrayList<String>()
        runBlocking { lobby.get("steve") { loads += "lobby"; SculkResult.success("Steve, level 30") } }
        eventually("survival received the value") { survival.getIfPresent("steve") == CacheLookup.Present("Steve, level 30") }
        val answer = runBlocking { survival.get("steve") { loads += "survival"; SculkResult.success("stale") } }
        assertEquals(SculkResult.success("Steve, level 30"), answer)
        assertEquals(listOf("lobby"), loads.toList())
    }

    @Test
    fun `a put replaces and an invalidation drops the entry on every server`() {
        val lobby = server().profiles()
        val survival = server().profiles()
        lobby.put("steve", "level 30")
        eventually("survival received the put") { survival.getIfPresent("steve") == CacheLookup.Present("level 30") }
        survival.put("steve", "level 31")
        eventually("lobby received the newer put") { lobby.getIfPresent("steve") == CacheLookup.Present("level 31") }
        lobby.invalidate("steve")
        eventually("survival dropped the entry") { survival.getIfPresent("steve") == CacheLookup.Missing }
        lobby.put("alex", "level 2")
        eventually("survival received alex") { survival.getIfPresent("alex") is CacheLookup.Present }
        survival.invalidateAll()
        eventually("lobby was emptied") { lobby.estimatedSize() == 0L }
    }

    @Test
    fun `a server that starts later fills its copy from what Valkey holds`() {
        val lobby = server().profiles()
        lobby.put("steve", "level 30")
        lobby.put("alex", "level 2")
        // The writes are queued on the lobby's connection; a later reader on another connection waits for them.
        eventually("both values reached Valkey") {
            client.connect().use { it.sync().keys("$prefix:profiles:*").size == 2 }
        }
        val late = server().profiles()
        eventually("the late server holds both values") {
            late.getIfPresent("steve") == CacheLookup.Present("level 30") && late.getIfPresent("alex") == CacheLookup.Present("level 2")
        }
    }
}
