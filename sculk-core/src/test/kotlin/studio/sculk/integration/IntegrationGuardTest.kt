package studio.sculk.integration

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertInstanceOf
import org.junit.jupiter.api.Assertions.assertSame
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import studio.sculk.FailureReporter
import studio.sculk.SculkFailure
import studio.sculk.SculkFailureException
import studio.sculk.SculkResult
import studio.sculk.getOrThrow
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.coroutines.Continuation
import kotlin.coroutines.EmptyCoroutineContext
import kotlin.coroutines.resume
import kotlin.coroutines.startCoroutine
import kotlin.coroutines.suspendCoroutine

class IntegrationGuardTest {
    private val reported = CopyOnWriteArrayList<SculkFailure>()

    @BeforeEach
    fun resetBrokenFlag() {
        ChangingAdapter.broken = false
    }

    private fun bridge(): Bridge = IntegrationLoader.load(
        integration = "Upstream",
        probe = "java.lang.String",
        anchor = IntegrationGuardTest::class.java,
        adapter = "ChangingAdapter",
        type = Bridge::class.java,
        onBroken = FailureReporter(reported::add),
    ).getOrThrow()

    @Test
    fun `an upstream that stops linking after load is an incompatible integration, reported once, and the adapter is never called again`() {
        val bridge = bridge()
        assertEquals(SculkResult.success("v1"), bridge.version())

        ChangingAdapter.broken = true
        val failure = assertInstanceOf(SculkFailure.IncompatibleIntegration::class.java, bridge.version())
        assertInstanceOf(NoSuchMethodError::class.java, failure.cause)
        ChangingAdapter.broken = false
        val calls = ChangingAdapter.calls

        assertSame(failure, bridge.version())
        assertEquals(calls, ChangingAdapter.calls)
        assertEquals(listOf<SculkFailure>(failure), reported)
    }

    @Test
    fun `a method that cannot return a failure throws it typed instead of a LinkageError`() {
        val bridge = bridge()
        ChangingAdapter.broken = true

        val thrown = assertThrows<SculkFailureException> { bridge.online() }
        assertInstanceOf(SculkFailure.IncompatibleIntegration::class.java, thrown.failure)
    }

    @Test
    fun `an interface of the adapter's package it returns is guarded too, bare or in a success`() {
        val bridge = bridge()
        val user = bridge.user().getOrThrow()
        val bare = bridge.firstUser()
        ChangingAdapter.broken = true

        assertInstanceOf(SculkFailure.IncompatibleIntegration::class.java, user.rank())
        assertInstanceOf(SculkFailure.IncompatibleIntegration::class.java, bare.rank())
        assertEquals(1, reported.size)
    }

    @Test
    fun `a suspending method that fails to link after it resumes returns the failure to the caller`() {
        val bridge = bridge()
        var outcome: Result<SculkResult<String>>? = null
        val call: suspend () -> SculkResult<String> = { bridge.load() }
        call.startCoroutine(Continuation(EmptyCoroutineContext) { outcome = it })

        ChangingAdapter.broken = true
        ChangingAdapter.resume()

        assertInstanceOf(SculkFailure.IncompatibleIntegration::class.java, outcome?.getOrThrow())
    }

    @Test
    fun `a sealed interface of the adapter's package is returned as it is, since it cannot be proxied`() {
        val pending = bridge().pending()
        assertInstanceOf(Pending.Done::class.java, pending)
        assertEquals(emptyList<SculkFailure>(), reported)
    }

    @Test
    fun `a guarded value passed back to the adapter arrives as the adapter's own object`() {
        val bridge = bridge()
        assertTrue(bridge.owns(bridge.firstUser()))
        assertTrue(bridge.owns(bridge.user().getOrThrow()))
    }

    @Test
    fun `other exceptions pass through unchanged and do not disable the adapter`() {
        val bridge = bridge()
        assertThrows<IllegalArgumentException> { bridge.reject() }
        assertEquals(SculkResult.success("v1"), bridge.version())
        assertEquals(emptyList<SculkFailure>(), reported)
    }
}

interface Bridge {
    fun version(): SculkResult<String>

    fun online(): Boolean

    fun user(): SculkResult<RankedUser>

    fun firstUser(): RankedUser

    suspend fun load(): SculkResult<String>

    fun reject(): Unit

    fun pending(): Pending

    fun owns(user: RankedUser): Boolean
}

sealed interface Pending {
    class Done(val value: String) : Pending
}

interface RankedUser {
    fun rank(): SculkResult<String>
}

class ChangingAdapter : Bridge {
    override fun version(): SculkResult<String> = SculkResult.success(upstream("v1"))

    override fun online(): Boolean = upstream(true)

    override fun user(): SculkResult<RankedUser> = SculkResult.success(User())

    override fun firstUser(): RankedUser = User()

    override suspend fun load(): SculkResult<String> {
        suspendCoroutine { waiting = it }
        return SculkResult.success(upstream("loaded"))
    }

    override fun reject(): Unit = throw IllegalArgumentException("not a valid argument")

    override fun pending(): Pending = Pending.Done(upstream("done"))

    override fun owns(user: RankedUser): Boolean = user is User

    private class User : RankedUser {
        override fun rank(): SculkResult<String> = SculkResult.success(upstream("admin"))
    }

    companion object {
        @Volatile
        var broken: Boolean = false

        @Volatile
        var calls: Int = 0

        private var waiting: Continuation<Unit>? = null

        fun resume() {
            waiting?.resume(Unit)
        }

        // What the JVM throws once a method the adapter was compiled against is gone from the upstream.
        fun <T> upstream(value: T): T {
            calls++
            if (broken) throw NoSuchMethodError("net.upstream.Api.removed()V")
            return value
        }
    }
}
