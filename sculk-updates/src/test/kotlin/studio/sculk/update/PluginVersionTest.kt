package studio.sculk.update

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class PluginVersionTest {
    private fun v(text: String) = PluginVersion.parse(text)

    @Test
    fun `numeric segments compare as numbers, not text`() {
        assertTrue(v("1.10.0") > v("1.9.2"))
        assertTrue(v("v2.0") > v("1.99.99"))
    }

    @Test
    fun `a missing segment counts as zero and a leading v and build metadata are ignored`() {
        assertEquals(v("1.2"), v("1.2.0"))
        assertEquals(v("v1.2.0+build.7"), v("1.2.0"))
    }

    @Test
    fun `a pre-release is older than its release and pre-releases order by their identifiers`() {
        assertTrue(v("2.0.0-beta.1") < v("2.0.0"))
        assertTrue(v("2.0.0-beta.2") > v("2.0.0-beta.1"))
        assertTrue(v("2.0.0-beta.10") > v("2.0.0-beta.2"))
        assertTrue(v("2.0.0-alpha") < v("2.0.0-beta"))
        assertTrue(v("2.0.0-beta") < v("2.0.0-beta.1"))
    }

    @Test
    fun `text that is not a number reads as zero instead of failing`() {
        assertEquals(v("0.0.0"), v("latest"))
        assertTrue(v("1.0") > v("nightly"))
    }
}
