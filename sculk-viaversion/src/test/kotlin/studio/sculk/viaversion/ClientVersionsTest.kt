package studio.sculk.viaversion

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertInstanceOf
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import studio.sculk.SculkFailure
import studio.sculk.getOrThrow
import studio.sculk.viaversion.testing.FakeClientVersions
import java.util.UUID

class ClientVersionsTest {
    private val v1214 = ClientProtocol(769, "1.21.4")
    private val v263 = ClientProtocol(775, "26.3")

    @Test
    fun `without ViaVersion the integration is reported missing`() {
        assertInstanceOf(SculkFailure.MissingIntegration::class.java, clientVersions())
    }

    @Test
    fun `protocols order by number and compare equal by number alone`() {
        assertTrue(v1214.isOlderThan(v263))
        assertTrue(v263 > v1214)
        assertEquals(ClientProtocol(769, "1.21.4"), v1214)
    }

    @Test
    fun `the fake answers connected players and refuses the rest`() {
        val versions = FakeClientVersions(server = v263)
        val player = UUID.randomUUID()
        versions.connect(player, v1214)

        assertEquals(v1214, versions.protocol(player).getOrThrow())
        versions.disconnect(player)
        assertInstanceOf(SculkFailure.InvalidInput::class.java, versions.protocol(player))
    }
}
