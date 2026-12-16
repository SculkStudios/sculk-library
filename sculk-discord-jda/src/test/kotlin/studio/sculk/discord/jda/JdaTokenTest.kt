@file:OptIn(SculkExperimental::class)

package studio.sculk.discord.jda

import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import studio.sculk.Secret
import studio.sculk.annotation.SculkExperimental
import studio.sculk.discord.DiscordFailure
import studio.sculk.discord.InteractionSink
import java.lang.reflect.Proxy

/** What a bot that cannot start says about its token. */
class JdaTokenTest {
    // No interaction arrives before the bot has logged in.
    private val sink = Proxy.newProxyInstance(InteractionSink::class.java.classLoader, arrayOf(InteractionSink::class.java)) { _, _, _ ->
        error("nothing connected")
    } as InteractionSink

    @Test
    fun `a token with a blank in it is refused without being repeated`() = runTest {
        for (token in listOf("abcdef ghijkl.mnopqr", "abcdef\nghijkl.mnopqr")) {
            val refused = JdaBackend(Secret(token)).connect(sink) as DiscordFailure.Rejected
            assertFalse("abcdef" in refused.describe() || "ghijkl" in refused.describe(), refused.describe())
            assertTrue("space or line break" in refused.describe(), refused.describe())
        }
    }
}
