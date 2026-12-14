package studio.sculk.web

import kotlinx.coroutines.future.await
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertInstanceOf
import org.junit.jupiter.api.Test
import studio.sculk.execution.SculkScope
import studio.sculk.getOrThrow
import studio.sculk.testkit.FakeExecutor
import studio.sculk.testkit.FakeWebEngine

class OpenAsyncTest {
    private val executor = FakeExecutor()
    private val scope = SculkScope.root("plugin", executor) { throw it }

    @Test
    fun `openAsync completes with a server the scope owns, as open does`() {
        val routes = Routes.build { get("/ping") { WebResponse.text("pong") } }
        val server = executor.run { WebServer.openAsync(scope, WebSettings(port = 0), routes, FakeWebEngine()).await() }
        assertInstanceOf(WebServer::class.java, server.getOrThrow())
        assertEquals(1, scope.resources.snapshot().resources)
        scope.close()
    }
}
