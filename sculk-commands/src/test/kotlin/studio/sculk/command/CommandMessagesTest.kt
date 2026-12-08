package studio.sculk.command

import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertSame
import org.junit.jupiter.api.Test
import studio.sculk.testkit.FakeClock
import studio.sculk.testkit.FakeCommandSource
import studio.sculk.text.Translations
import java.util.Locale
import kotlin.time.Duration.Companion.minutes

class CommandMessagesTest {
    private val translations = Translations.of(
        Locale.ENGLISH,
        mapOf(
            Locale.ENGLISH to mapOf("sculk.command.players-only" to "<danger>Players only, please."),
            Locale.GERMAN to mapOf(
                "sculk.command.players-only" to "<danger>Nur für Spieler.",
                "sculk.command.cooldown" to "<warning>Noch <remaining> warten.",
            ),
        ),
    )
    private val messages = CommandMessages.translated(translations)

    @Test
    fun `each sender is answered in the language their client reports, falling back to the default bundle and then Sculk's own words`() =
        runTest {
            val dispatcher = CommandDispatcher(messages = messages, clock = FakeClock()).apply {
                register(command("fly") { player {} })
                register(
                    command("daily") {
                        cooldown(5.minutes)
                        executes {}
                    },
                )
            }
            val console = FakeCommandSource.console()
            val german = FakeCommandSource("Jonas", SenderKind.CONSOLE, locale = Locale.GERMANY)
            val french = FakeCommandSource("Chloé", SenderKind.CONSOLE, locale = Locale.FRENCH)
            dispatcher.execute(console, "fly")
            dispatcher.execute(german, "fly")
            dispatcher.execute(french, "fly")
            assertEquals(listOf("Players only, please."), console.plainMessages)
            assertEquals(listOf("Nur für Spieler."), german.plainMessages)
            assertEquals(listOf("Players only, please."), french.plainMessages)

            val player = FakeCommandSource("Lena", locale = Locale.GERMAN)
            dispatcher.execute(player, "daily")
            dispatcher.execute(player, "daily")
            assertEquals(listOf("Noch 5m warten."), player.plainMessages)
            dispatcher.execute(player, "nothing")
            assertEquals(CommandMessages.DEFAULT.unknownCommand, messages.of(Locale.GERMAN).unknownCommand)
        }

    @Test
    fun `messages made without translations answer every locale with themselves`() {
        val plain = CommandMessages(playersOnly = "Players only.")
        assertSame(plain, plain.of(Locale.GERMAN))
        assertSame(messages.of(Locale.GERMAN), messages.of(Locale.GERMAN))
    }
}
