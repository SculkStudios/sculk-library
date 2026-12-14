package studio.sculk.valkey

import io.lettuce.core.SetArgs
import io.lettuce.core.codec.StringCodec
import io.lettuce.core.protocol.CommandArgs
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertInstanceOf
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import studio.sculk.SculkFailure
import studio.sculk.getOrThrow
import studio.sculk.testkit.FakeClock
import studio.sculk.valkey.testing.FakeValkey
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

class ValkeyKeysTest {
    private val clock = FakeClock()
    private val valkey = FakeValkey(clock)
    private val lobby = valkey.keys("votes")
    private val survival = valkey.keys("votes")

    @Test
    fun `of many servers racing to claim one key exactly one wins`() = runTest {
        val servers = (1..8).map { valkey.keys("votes") }
        val wins = servers.mapIndexed { index, keys -> async { keys.setIfAbsent("vote:42", "server-$index", 7.seconds).getOrThrow() } }
            .awaitAll()

        assertEquals(1, wins.count { it })
        assertTrue(valkey.entries().getValue("votes:vote:42").startsWith("server-"))
    }

    @Test
    fun `a claim expires after its time to live and can then be claimed again`() = runTest {
        assertTrue(lobby.setIfAbsent("vote:1", "lobby", 2.seconds).getOrThrow())
        clock.advance(1.seconds)
        assertFalse(survival.setIfAbsent("vote:1", "survival", 2.seconds).getOrThrow())

        clock.advance(1.seconds)

        assertNull(lobby.find("vote:1").getOrThrow())
        assertTrue(survival.setIfAbsent("vote:1", "survival", 2.seconds).getOrThrow())
    }

    @Test
    fun `keys live under their prefix so two plugins never share one`() = runTest {
        val other = valkey.keys("homes")
        lobby.set("player", "steve").getOrThrow()

        assertNull(other.find("player").getOrThrow())
        assertEquals(mapOf("votes:player" to "steve"), valkey.entries())
    }

    @Test
    fun `set without a time to live removes the expiry the key had`() = runTest {
        lobby.set("motd", "hello", 5.seconds).getOrThrow()
        lobby.set("motd", "welcome").getOrThrow()
        clock.advance(10.seconds)

        assertEquals("welcome", lobby.find("motd").getOrThrow())
        assertNull(valkey.timeToLive("votes:motd"))
    }

    @Test
    fun `compare and delete leaves a value that changed alone`() = runTest {
        lobby.set("claim", "mine").getOrThrow()
        survival.set("claim", "theirs").getOrThrow()

        assertFalse(lobby.compareAndDelete("claim", "mine").getOrThrow())
        assertTrue(survival.compareAndDelete("claim", "theirs").getOrThrow())
        assertFalse(lobby.delete("claim").getOrThrow())
    }

    @Test
    fun `expire is false for a key that is not set and compare and expire needs the value`() = runTest {
        assertFalse(lobby.expire("missing", 1.seconds).getOrThrow())
        lobby.set("held", "token", 1.seconds).getOrThrow()

        assertFalse(lobby.compareAndExpire("held", "other", 10.seconds).getOrThrow())
        assertTrue(lobby.compareAndExpire("held", "token", 10.seconds).getOrThrow())
        assertEquals(10.seconds, valkey.timeToLive("votes:held"))
    }

    @Test
    fun `increment counts from zero and a time to live starts the window once`() = runTest {
        assertEquals(1, lobby.increment("daily:steve", ttl = 10.seconds).getOrThrow())
        clock.advance(4.seconds)
        assertEquals(6, lobby.increment("daily:steve", by = 5, ttl = 10.seconds).getOrThrow())
        assertEquals(6.seconds, valkey.timeToLive("votes:daily:steve"))

        clock.advance(6.seconds)

        assertEquals(1, lobby.increment("daily:steve", ttl = 10.seconds).getOrThrow())
    }

    @Test
    fun `increment fails on a value that is not an integer or would overflow`() = runTest {
        lobby.set("name", "steve").getOrThrow()
        lobby.set("big", Long.MAX_VALUE.toString()).getOrThrow()

        assertInstanceOf(SculkFailure.OperationFailed::class.java, lobby.increment("name"))
        assertInstanceOf(SculkFailure.OperationFailed::class.java, lobby.increment("big"))
        assertEquals(Long.MAX_VALUE.toString(), lobby.find("big").getOrThrow())
    }

    @Test
    fun `closed keys fail every command`() = runTest {
        lobby.close()

        assertInstanceOf(SculkFailure.Closed::class.java, lobby.find("a"))
        assertInstanceOf(SculkFailure.Closed::class.java, lobby.setIfAbsent("a", "b", null))
    }

    @Test
    fun `injected faults fail one command having changed nothing and a dropped command is refused`() = runTest {
        valkey.faults.timeOutNext(matching = "claim votes:vote:9")

        assertInstanceOf(SculkFailure.Timeout::class.java, lobby.setIfAbsent("vote:9", "lobby", null))
        assertTrue(valkey.entries().isEmpty())
        assertTrue(lobby.setIfAbsent("vote:9", "lobby", null).getOrThrow())
        assertThrows<IllegalArgumentException> { valkey.faults.dropNext() }
    }

    @Test
    fun `a key Valkey should not hold fails as input while a bad time to live is a mistake in the code`() = runTest {
        assertInstanceOf(SculkFailure.InvalidInput::class.java, lobby.find(""))
        assertInstanceOf(SculkFailure.InvalidInput::class.java, lobby.setIfAbsent("x".repeat(ValkeyKeys.MAX_KEY + 1), "a", null))
        assertTrue(lobby.setIfAbsent("vote:Planet:st\u00e9ve 1", "a", null).getOrThrow())
        assertThrows<IllegalArgumentException> { lobby.set("a", "b", 500.milliseconds / 1000) }
        assertThrows<IllegalArgumentException> { lobby.expire("a", Duration.INFINITE) }
        assertThrows<IllegalArgumentException> { valkey.keys("my plugin") }
    }

    @Test
    fun `a claim is sent as SET with NX and PX in milliseconds`() {
        assertEquals(setOf("NX", "PX", "1500"), words(KeyCommands.setArgs(1500.milliseconds, onlyIfAbsent = true)))
        assertEquals(setOf("NX"), words(KeyCommands.setArgs(null, onlyIfAbsent = true)))
        assertEquals(setOf("PX", "2000"), words(KeyCommands.setArgs(2.seconds, onlyIfAbsent = false)))
        assertNull(KeyCommands.setArgs(null, onlyIfAbsent = false))
    }

    @Test
    fun `scripts take the key and every value as arguments and never in their text`() {
        listOf(KeyCommands.COMPARE_AND_DELETE, KeyCommands.COMPARE_AND_EXPIRE, KeyCommands.INCREMENT_WITHIN).forEach { script ->
            assertTrue("KEYS[1]" in script && "ARGV[1]" in script, script)
            assertFalse("KEYS[2]" in script, script)
        }
        assertTrue("redis.call('get', KEYS[1]) == ARGV[1]" in KeyCommands.COMPARE_AND_DELETE)
        assertTrue("pttl" in KeyCommands.INCREMENT_WITHIN)
    }

    private fun words(args: SetArgs?): Set<String> =
        CommandArgs(StringCodec.UTF8).also { checkNotNull(args).build(it) }.toCommandString().split(' ').toSet()
}
