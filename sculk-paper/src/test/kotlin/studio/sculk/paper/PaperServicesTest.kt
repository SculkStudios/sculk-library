package studio.sculk.paper

import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows

class PaperServicesTest {
    private val current = Any()

    @Test
    fun `an option left out takes whatever the service was made with`() {
        requireSameOption("Huds", "text", null, current)
    }

    @Test
    fun `the option the service was made with is accepted again`() {
        requireSameOption("Huds", "text", current, current)
    }

    @Test
    fun `a different option is refused rather than silently ignored`() {
        val refused = assertThrows<IllegalStateException> { requireSameOption("Huds", "text", Any(), current) }
        assertTrue(refused.message.orEmpty().contains("Huds for this plugin already exists with another text"))
    }
}
