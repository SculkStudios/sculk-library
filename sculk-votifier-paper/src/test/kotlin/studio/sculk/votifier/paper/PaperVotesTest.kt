package studio.sculk.votifier.paper

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertInstanceOf
import org.junit.jupiter.api.Test
import studio.sculk.SculkFailure

class PaperVotesTest {
    @Test
    fun `without a Votifier plugin the bridge reports a missing integration rather than throwing`() {
        val failure = assertInstanceOf(SculkFailure.MissingIntegration::class.java, PaperVotifier.load(null, emptyList()))
        assertEquals("NuVotifier", failure.integration)
    }
}
