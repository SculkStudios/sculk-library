// The suite reads the connection's Lettuce client to check the limits it applied.
@file:OptIn(SculkInternal::class)

package studio.sculk.valkey

import io.lettuce.core.ClientOptions
import io.lettuce.core.event.command.CommandFailedEvent
import io.lettuce.core.event.command.CommandListener
import io.lettuce.core.event.command.CommandStartedEvent
import io.lettuce.core.event.command.CommandSucceededEvent
import io.lettuce.core.protocol.CommandType
import io.lettuce.core.protocol.ProtocolKeyword
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.builtins.serializer
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import studio.sculk.SculkFailureException
import studio.sculk.SculkResult
import studio.sculk.annotation.SculkInternal
import studio.sculk.cache.Cache
import studio.sculk.cache.CacheLookup
import studio.sculk.cache.CacheSettings
import studio.sculk.cache.valkey.ValkeyCaches
import studio.sculk.cache.valkey.ValkeyCodec
import studio.sculk.execution.SculkScope
import studio.sculk.getOrThrow
import studio.sculk.testkit.FakeExecutor
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds

/** Two servers, each with its own connections, sharing caches through one Valkey. */
class ValkeyCacheSharingTest {
    private val connection = Valkey.connection()
    private val valkey = connection.second
    private val prefix = "sharing-${System.nanoTime()}"
    private val scopes = CopyOnWriteArrayList<SculkScope>()
    private val failures = CopyOnWriteArrayList<Throwable>()
    private val settings = CacheSettings(maximumSize = 100, expireAfterWrite = 10.minutes)

    private val unanswered = AtomicInteger()

    init {
        valkey.client.addListener(object : CommandListener {
            override fun commandStarted(event: CommandStartedEvent) = count(event.command.type, 1)

            override fun commandSucceeded(event: CommandSucceededEvent) = count(event.command.type, -1)

            override fun commandFailed(event: CommandFailedEvent) = count(event.command.type, -1)

            private fun count(type: ProtocolKeyword, change: Int) {
                if (type in CHANGES) unanswered.addAndGet(change)
            }
        })
    }

    private fun server(): ValkeyCaches = runBlocking {
        val scope = SculkScope.root("server", FakeExecutor()) { failures += it }.also(scopes::add)
        ValkeyCaches.open(scope, valkey, Valkey.signing, prefix) { failures += SculkFailureException(it) }.getOrThrow()
    }

    private fun ValkeyCaches.profiles(): Cache<String, String> = cache("profiles", settings, String.serializer(), String.serializer())

    private fun eventually(what: String, condition: () -> Boolean) = runBlocking {
        withTimeout(5.seconds) { while (!condition()) delay(10) }
        assertTrue(condition(), what)
    }

    @AfterEach
    fun close() {
        // A change still on its way when the connection closes is reported as failed.
        eventually("Valkey answered every change") { unanswered.get() == 0 }
        scopes.forEach { it.close() }
        connection.first.close()
        assertEquals(emptyList<Throwable>(), failures.toList())
    }

    @Test
    fun `the shared connection bounds queued commands so an outage cannot queue without limit`() {
        server()

        assertEquals(10_000, valkey.client.options.requestQueueSize)
        assertEquals(ClientOptions.DisconnectedBehavior.REJECT_COMMANDS, valkey.client.options.disconnectedBehavior)
        assertTrue(valkey.client.options.timeoutOptions.isTimeoutCommands)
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
            valkey.client.connect().use { it.sync().keys("$prefix:profiles:*").size == 2 }
        }
        val late = server().profiles()
        eventually("the late server holds both values") {
            late.getIfPresent("steve") == CacheLookup.Present("level 30") && late.getIfPresent("alex") == CacheLookup.Present("level 2")
        }
    }

    @Test
    fun `an invalidation that arrives while a later server fills its copy is not undone by the value read before it`() {
        val lobby = server().profiles()
        lobby.put("steve", "level 30")
        val late = duringBootstrap(1, settings) { replica, _ ->
            lobby.invalidate("steve")
            lobby.put("alex", "level 2")
            eventually("the late server applied both events") { replica.getIfPresent("alex") == CacheLookup.Present("level 2") }
        }
        assertEquals(CacheLookup.Missing, late.getIfPresent("steve"))
    }

    @Test
    fun `a full change set stops bootstrap instead of forgetting invalidations or growing without bound`() {
        server().profiles().put("steve", "level 30")
        val late = duringBootstrap(1, CacheSettings(maximumSize = 1)) { replica, _ ->
            replica.invalidate("first")
            replica.invalidate("second")
        }
        assertEquals(CacheLookup.Missing, late.getIfPresent("steve"))
    }

    @Test
    fun `skipping a changed key leaves room for the next bootstrap candidate`() {
        val lobby = server().profiles()
        val values = mapOf("steve" to "level 30", "alex" to "level 2")
        values.forEach(lobby::put)
        var skipped = ""
        val late = duringBootstrap(2, CacheSettings(maximumSize = 1)) { replica, first ->
            skipped = first
            replica.invalidate(first)
        }
        assertEquals(CacheLookup.Missing, late.getIfPresent(skipped))
        val other = values.keys.single { it != skipped }
        assertEquals(CacheLookup.Present(values.getValue(other)), late.getIfPresent(other))
    }

    @Test
    fun `a seed cannot evict a value put while it was being decoded`() {
        server().profiles().put("steve", "level 30")
        val late = duringBootstrap(1, CacheSettings(maximumSize = 1)) { replica, _ -> replica.put("alex", "level 2") }
        assertEquals(CacheLookup.Present("level 2"), late.getIfPresent("alex"))
    }

    private fun duringBootstrap(
        count: Int,
        limits: CacheSettings,
        change: (Cache<String, String>, String) -> Unit,
    ): Cache<String, String> {
        eventually("the values reached Valkey") { valkey.client.connect().use { it.sync().keys("$prefix:profiles:*").size == count } }
        val reading = CountDownLatch(1)
        val goOn = CountDownLatch(1)
        val first = AtomicReference<String>()
        val strings = ValkeyCodec.cbor(String.serializer())
        val slow = object : ValkeyCodec<String> by strings {
            override fun decode(bytes: ByteArray): String {
                val key = strings.decode(bytes)
                if (first.compareAndSet(null, key)) {
                    reading.countDown()
                    check(goOn.await(10, TimeUnit.SECONDS))
                }
                return key
            }
        }
        val late = server().cache("profiles", limits, slow, strings)
        try {
            check(reading.await(5, TimeUnit.SECONDS))
            change(late, first.get())
        } finally {
            goOn.countDown()
        }
        // Only the cache's load supervisor remains in this dedicated scope once bootstrap has finished.
        eventually("bootstrap finished") { scopes.last().snapshot().coroutines == 1 }
        return late
    }

    @Test
    fun `a cache opened during bulk deletion drops its seeds and keeps later writes`() {
        val deleting = CountDownLatch(1)
        val goOn = CountDownLatch(1)
        val listener = object : CommandListener {
            override fun commandStarted(event: CommandStartedEvent) {
                if (event.command.type == CommandType.UNLINK) {
                    deleting.countDown()
                    check(goOn.await(10, TimeUnit.SECONDS))
                }
            }
        }
        valkey.client.addListener(listener)
        val late = try {
            val lobby = server().profiles()
            lobby.put("steve", "level 30")
            lobby.invalidateAll()
            check(deleting.await(5, TimeUnit.SECONDS))
            server().profiles().also { replica ->
                eventually("the replica read the pending deletion") { replica.getIfPresent("steve") == CacheLookup.Present("level 30") }
                replica.put("alex", "level 2")
            }
        } finally {
            goOn.countDown()
            valkey.client.removeListener(listener)
        }
        eventually("the replica dropped the seed") { late.getIfPresent("steve") == CacheLookup.Missing }
        assertEquals(CacheLookup.Present("level 2"), late.getIfPresent("alex"))
    }

    private companion object {
        val CHANGES = setOf<ProtocolKeyword>(CommandType.SET, CommandType.UNLINK, CommandType.PUBLISH)
    }
}
