package studio.sculk.floodgate

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertInstanceOf
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import studio.sculk.SculkFailure
import studio.sculk.floodgate.testing.FakeBedrockPlayers
import java.util.UUID

class BedrockPlayersTest {
    @Test
    fun `without Floodgate the integration is reported missing`() {
        assertInstanceOf(SculkFailure.MissingIntegration::class.java, bedrockPlayers())
    }

    @Test
    fun `every device Floodgate names maps to a device of its own`() {
        val floodgate = listOf(
            "UNKNOWN", "GOOGLE", "IOS", "OSX", "AMAZON", "GEARVR", "HOLOLENS", "UWP",
            "WIN32", "DEDICATED", "TVOS", "PS4", "NX", "XBOX", "WINDOWS_PHONE",
        )
        assertEquals(BedrockDevice.entries.toSet(), floodgate.map(::bedrockDevice).toSet())
    }

    @Test
    fun `a device name Floodgate adds later reads as unknown`() {
        assertEquals(BedrockDevice.UNKNOWN, bedrockDevice("QUEST"))
        assertEquals(BedrockInput.UNKNOWN, bedrockInput("GAZE"))
        assertEquals(BedrockUi.CLASSIC, bedrockUi("FUTURE"))
    }

    @Test
    fun `phones and consoles are told apart for layout choices`() {
        assertTrue(BedrockDevice.IOS.isMobile)
        assertTrue(BedrockDevice.SWITCH.isConsole)
        assertFalse(BedrockDevice.WINDOWS.isMobile || BedrockDevice.WINDOWS.isConsole)
    }

    @Test
    fun `the fake knows a Bedrock player until they leave`() {
        val players = FakeBedrockPlayers()
        val player = players.join(gamertag = "Steve", device = BedrockDevice.XBOX, input = BedrockInput.CONTROLLER)
        assertTrue(players.isBedrock(player.uniqueId))
        assertEquals(BedrockInput.CONTROLLER, players.bedrock(player.uniqueId)?.input)
        assertFalse(players.isBedrock(UUID.randomUUID()))

        players.leave(player.uniqueId)
        assertNull(players.bedrock(player.uniqueId))
        assertTrue(players.online.isEmpty())
    }
}
