package studio.sculk.votifier

import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class VoteRejectionTest {
    @Test
    fun `every reason has a remedy sentence that names no plugin's file`() {
        VoteRejection.Reason.entries.forEach { reason ->
            val remedy = reason.remedy
            assertTrue(remedy.first().isUpperCase() && remedy.endsWith("."), "$reason: $remedy")
            assertTrue(".yml" !in remedy, "$reason: $remedy")
        }
    }
}
