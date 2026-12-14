package studio.sculk.resourcepack.ktor

import kotlinx.coroutines.future.await
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import studio.sculk.execution.SculkScope
import studio.sculk.getOrThrow
import studio.sculk.testkit.FakeExecutor
import studio.sculk.testkit.FakeWebEngine
import studio.sculk.web.WebSettings

class OpenAsyncTest {
    private val executor = FakeExecutor()
    private val scope = SculkScope.root("plugin", executor) { throw it }

    @Test
    fun `openAsync completes with a host that publishes, as open does`() {
        val host = executor.run { EmbeddedPackHost.openAsync(scope, PackHostSettings(WebSettings(port = 0)), FakeWebEngine()).await() }
        val hosted = executor.run { host.getOrThrow().publish("ui", ByteArray(16)) }.getOrThrow()
        assertTrue(hosted.url.toString().endsWith("/packs/${hosted.sha1}.zip"), hosted.url.toString())
        scope.close()
    }
}
