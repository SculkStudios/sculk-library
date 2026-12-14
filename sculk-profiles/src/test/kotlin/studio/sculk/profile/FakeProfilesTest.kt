package studio.sculk.profile

import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertInstanceOf
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test
import studio.sculk.SculkFailure
import studio.sculk.failureOrNull
import studio.sculk.getOrThrow
import studio.sculk.profile.testing.FakeProfiles
import java.util.UUID

class FakeProfilesTest {
    private val steve = MojangProfile(UUID.randomUUID(), "Steve", SkinTextures("value", "signature"))

    @Test
    fun `the fake finds added accounts by name ignoring case and by UUID, and counts lookups`() = runTest {
        val profiles = FakeProfiles(steve)
        assertEquals(steve.id, profiles.findId("steve").getOrThrow())
        assertEquals(mapOf("STEVE" to steve.id), profiles.findIds(listOf("STEVE", "alex", "not a name")).getOrThrow())
        assertEquals("Steve", profiles.findName(steve.id).getOrThrow())
        assertEquals(steve, profiles.findProfile("Steve").getOrThrow())
        assertNull(profiles.findProfile(UUID.randomUUID()).getOrThrow())
        assertEquals(5, profiles.lookups)
    }

    @Test
    fun `the fake returns its failure while set, and Closed once closed`() = runTest {
        val profiles = FakeProfiles(steve)
        profiles.failure = ProfileLookupFailed("the name Steve", "HTTP 503")
        assertInstanceOf(ProfileLookupFailed::class.java, profiles.findId("Steve").failureOrNull())
        profiles.failure = null
        profiles.close()
        assertInstanceOf(SculkFailure.Closed::class.java, profiles.findProfile(steve.id).failureOrNull())
    }
}
