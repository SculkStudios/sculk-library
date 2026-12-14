package studio.sculk.votifier.velocity

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertInstanceOf
import org.junit.jupiter.api.Test
import studio.sculk.SculkFailure

class VelocityVotesTest {
    @Test
    fun `without NuVotifier on the proxy the bridge reports a missing integration rather than throwing`() {
        val failure = assertInstanceOf(SculkFailure.MissingIntegration::class.java, VelocityVotifier.load(null, emptyList()))
        assertEquals("NuVotifier", failure.integration)
    }
}
