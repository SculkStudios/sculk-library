package studio.sculk.tooling

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class MinecraftVersionsTest {
    @Test
    fun `api-version accepts 1_13 to 1_21 patches and year-drop versions and nothing else`() {
        listOf("1.13", "1.20", "1.21.4", "1.21.11", "26.1", "26.3", "26.3.1").forEach { assertTrue(MinecraftVersions.isApiVersion(it), it) }
        listOf("1.12", "1.8", "latest", "26", "1.21.x", "").forEach { assertFalse(MinecraftVersions.isApiVersion(it), it) }
    }

    @Test
    fun `Paper API artifact versions map to the Minecraft version they target`() {
        assertEquals("1.21.4", MinecraftVersions.minecraftOfPaperApi("1.21.4-R0.1-20250925.065901-231"))
        assertEquals("26.3", MinecraftVersions.minecraftOfPaperApi("26.3.build.273-stable"))
        assertEquals("26.4", MinecraftVersions.minecraftOfPaperApi("26.4-rc-2.build.48-alpha"))
        assertNull(MinecraftVersions.minecraftOfPaperApi("nightly"))
    }

    @Test
    fun `versions compare numerically and Paper 26 and Velocity need Java 25`() {
        assertTrue(MinecraftVersions.compare("1.21.11", "1.21.4") > 0)
        assertTrue(MinecraftVersions.compare("26.1", "1.21.11") > 0)
        assertEquals(0, MinecraftVersions.compare("26.3", "26.3.0"))
        assertEquals(0, MinecraftVersions.compare("26.4-rc-2", "26.4"))
        assertTrue(MinecraftVersions.compare("26.4-rc-2", "26.3") > 0)
        assertEquals(21, MinecraftVersions.minimumJava(PluginFlavour.PAPER, "1.21.4"))
        assertEquals(25, MinecraftVersions.minimumJava(PluginFlavour.BUKKIT, "26.1"))
        assertEquals(25, MinecraftVersions.minimumJava(PluginFlavour.VELOCITY, null))
    }
}
