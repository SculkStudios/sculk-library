package studio.sculk.discord

import kotlinx.coroutines.future.await
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import studio.sculk.execution.SculkScope
import studio.sculk.getOrThrow
import studio.sculk.testkit.FakeDiscord
import studio.sculk.testkit.FakeExecutor

class OpenAsyncTest {
    private val executor = FakeExecutor()
    private val scope = SculkScope.root("plugin", executor) { throw it }

    @Test
    fun `openAsync completes with a bot the scope owns, as open does`() {
        val bot = executor.run { DiscordBot.openAsync(scope, FakeDiscord()).await() }.getOrThrow()
        assertFalse(bot.isClosed)
        scope.close()
        assertTrue(bot.isClosed)
    }
}
