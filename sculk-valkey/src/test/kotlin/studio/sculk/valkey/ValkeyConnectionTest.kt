package studio.sculk.valkey

import kotlinx.coroutines.future.await
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertInstanceOf
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import studio.sculk.SculkFailure
import studio.sculk.Secret
import studio.sculk.execution.SculkScope
import studio.sculk.testkit.FakeExecutor
import java.net.ServerSocket
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds

class ValkeyConnectionTest {
    @Test
    fun `printed settings name the server but never the password`() {
        val printed = ValkeySettings("cache.internal", username = "sculk", password = Secret("hunter2-hunter2"), tls = true).toString()
        assertTrue("rediss://sculk@cache.internal:6379/0" in printed, printed)
        assertFalse("hunter2" in printed, printed)
    }

    @Test
    fun `settings refuse values Valkey or Lettuce could not use`() {
        assertThrows<IllegalArgumentException> { ValkeySettings("cache internal") }
        assertThrows<IllegalArgumentException> { ValkeySettings("user@cache") }
        assertThrows<IllegalArgumentException> { ValkeySettings("cache", port = 0) }
        assertThrows<IllegalArgumentException> { ValkeySettings("cache", database = -1) }
        assertThrows<IllegalArgumentException> { ValkeySettings("cache", commandTimeout = Duration.ZERO) }
        assertThrows<IllegalArgumentException> { ValkeySettings("cache", username = "sculk") }
    }

    @Test
    fun `a server that refuses the connection fails the open and leaves nothing in the scope`() = runBlocking {
        val scope = SculkScope.root("plugin", FakeExecutor()) { throw it }
        // A port that was free a moment ago: nothing listens there.
        val port = ServerSocket(0).use { it.localPort }
        val failure = ValkeyConnection.open(scope, ValkeySettings("127.0.0.1", port, connectTimeout = 2.seconds))
        assertInstanceOf(SculkFailure.OperationFailed::class.java, failure)
        scope.close()
    }

    @Test
    fun `openAsync completes with the failure open would return`() {
        val executor = FakeExecutor()
        val scope = SculkScope.root("plugin", executor) { throw it }
        val port = ServerSocket(0).use { it.localPort }
        val opened = ValkeyConnection.openAsync(scope, ValkeySettings("127.0.0.1", port, connectTimeout = 2.seconds))
        val failure = executor.run(maxWait = 10.seconds) { opened.await() }
        assertInstanceOf(SculkFailure.OperationFailed::class.java, failure)
        scope.close()
    }

    @Test
    fun `opening in a closed scope is a bug`() {
        val scope = SculkScope.root("plugin", FakeExecutor()) { throw it }.also { it.close() }
        assertThrows<IllegalStateException> { runBlocking { ValkeyConnection.open(scope, ValkeySettings("127.0.0.1")) } }
    }
}
