package studio.sculk.packet.packetevents

import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class PacketEventsProviderTest {
    @Test
    fun `PacketEvents older than 2_15_0 is refused at startup, and newer builds and snapshots are accepted`() {
        listOf("2.14.0", "2.14", "2.13.1", "2.9.0", "1.20.0").forEach {
            assertFalse(PacketEventsProvider.supported(it), it)
        }
        listOf("2.15", "2.15.0", "2.15.1+3f2a1c-SNAPSHOT", "2.16.0", "3.0.0").forEach {
            assertTrue(PacketEventsProvider.supported(it), it)
        }
    }
}
