package studio.sculk.testkit

import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertInstanceOf
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import studio.sculk.annotation.SculkExperimental
import studio.sculk.execution.SculkScope
import studio.sculk.getOrThrow
import studio.sculk.web.Routes
import studio.sculk.web.WebFailure
import studio.sculk.web.WebResponse
import studio.sculk.web.WebServer
import studio.sculk.web.WebSettings

@OptIn(SculkExperimental::class)
class FakeWebEngineTest {
    private val scope = SculkScope.root("plugin", FakeExecutor()) { throw it }
    private val routes = Routes.build { get("/ping") { WebResponse.text("pong") } }

    @Test
    fun `a request reaches the routes in memory with the headers an engine writes`() = runTest {
        val engine = FakeWebEngine()
        val server = WebServer.open(scope, WebSettings(port = 0), routes, engine).getOrThrow()
        assertEquals(49_152, server.port)
        val response = engine.get("/ping")
        assertEquals("pong", response.text())
        assertEquals(WebResponse.TEXT, response.header("content-type"))
        assertEquals(0, engine.call("HEAD", "/ping").body().size)
    }

    @Test
    fun `an occupied port fails as the real engine does`() = runTest {
        val failure = WebServer.open(scope, WebSettings(port = 25_565), routes, FakeWebEngine(occupiedPorts = setOf(25_565)))
        assertInstanceOf(WebFailure.PortInUse::class.java, failure)
    }

    @Test
    fun `the fake refuses requests no real client could send and calls with no server running`() = runTest {
        val engine = FakeWebEngine()
        refuses<IllegalStateException> { engine.get("/ping") }
        val server = WebServer.open(scope, WebSettings(port = 0), routes, engine).getOrThrow()
        refuses<IllegalArgumentException> { engine.get("/a b") }
        refuses<IllegalArgumentException> { engine.get("ping") }
        refuses<IllegalArgumentException> { engine.call("get", "/ping") }
        refuses<IllegalArgumentException> { engine.get("/ping", listOf("X-A" to "b\r\nc")) }
        refuses<IllegalStateException> { WebServer.open(scope, WebSettings(port = 0), routes, engine) }
        server.close()
        refuses<IllegalStateException> { engine.get("/ping") }
    }

    private suspend inline fun <reified T : Throwable> refuses(block: suspend () -> Unit) {
        val error = runCatching { block() }.exceptionOrNull()
        assertInstanceOf(T::class.java, error)
    }

    @Test
    fun `an injected start failure is returned by open, and the engine refuses faults it cannot model`() = runTest {
        val engine = FakeWebEngine()
        val refused = WebFailure.CannotBind("127.0.0.1", 0, java.io.IOException("Permission denied"))
        engine.faults.failNext(refused)

        assertEquals(refused, WebServer.open(scope, WebSettings(port = 0), routes, engine))
        WebServer.open(scope, WebSettings(port = 0), routes, engine).getOrThrow()
        assertThrows<IllegalArgumentException> { engine.faults.dropNext() }
        assertThrows<IllegalArgumentException> { engine.faults.timeOutNext() }
    }
}
