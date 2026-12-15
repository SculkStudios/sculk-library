package studio.sculk.profile

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.util.UUID

class OfflineIdTest {
    @Test
    fun `an offline id is the one the vanilla server gives that name in offline mode`() {
        assertEquals(UUID.fromString("b50ad385-829d-3141-a216-7e7d7539ba7f"), Profiles.offlineId("Notch"))
    }

    @Test
    fun `case counts, so two spellings of one name are two players`() {
        assertNotEquals(Profiles.offlineId("Notch"), Profiles.offlineId("notch"))
    }

    @Test
    fun `an offline id is name based and a premium account's random id is not`() {
        assertTrue(Profiles.isOfflineId(Profiles.offlineId("jeb_")))
        assertFalse(Profiles.isOfflineId(UUID.fromString("069a79f4-44e9-4726-a5be-fca90e38aaf5")))
    }
}
