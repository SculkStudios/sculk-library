package studio.sculk.tooling

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import studio.sculk.tooling.doctor.Relocation

class PluginLayoutTest {
    private val modules = SculkModules.bundled()

    @Test
    fun `generated classes and relocations sit beside the main class`() {
        assertEquals("com.example.hud.SculkLibraryLoader", PluginLayout.defaultLoaderClass("com.example.hud.HudPlugin"))
        assertEquals("com.example.hud.libs", PluginLayout.defaultRelocationPrefix("com.example.hud.HudPlugin"))
        assertEquals("SculkLibraryLoader", PluginLayout.defaultLoaderClass("HudPlugin"))
        assertEquals("", PluginLayout.mainPackage("HudPlugin"))
    }

    @Test
    fun `Velocity always shades and the other flavours load libraries unless told to shade`() {
        assertEquals(Packaging.SHADE, PluginLayout.defaultPackaging(PluginFlavour.VELOCITY))
        assertEquals(Packaging.LIBRARY_LOADER, PluginLayout.defaultPackaging(PluginFlavour.PAPER))
        assertTrue(PluginLayout.shadesEverything(PluginFlavour.VELOCITY, Packaging.LIBRARY_LOADER))
        assertTrue(PluginLayout.shadesEverything(PluginFlavour.BUKKIT, Packaging.SHADE))
        assertFalse(PluginLayout.shadesEverything(PluginFlavour.BUKKIT, Packaging.LIBRARY_LOADER))
    }

    @Test
    fun `the shared Velocity runtime shades nothing it carries and fits only Velocity`() {
        assertFalse(PluginLayout.shadesEverything(PluginFlavour.VELOCITY, Packaging.VELOCITY_RUNTIME))
        assertTrue(PluginLayout.usesVelocityRuntime(PluginFlavour.VELOCITY, Packaging.VELOCITY_RUNTIME))
        assertFalse(PluginLayout.usesVelocityRuntime(PluginFlavour.PAPER, Packaging.VELOCITY_RUNTIME))
        assertEquals(null, PluginLayout.packagingProblem(PluginFlavour.VELOCITY, Packaging.VELOCITY_RUNTIME))
        assertTrue(PluginLayout.packagingProblem(PluginFlavour.PAPER, Packaging.VELOCITY_RUNTIME) != null)
        assertEquals(null, PluginLayout.packagingProblem(PluginFlavour.PAPER, Packaging.SHADE))
    }

    @Test
    fun `Sculk and Kotlin are relocated under the prefix, and an empty prefix is refused`() {
        assertEquals(
            listOf(
                Relocation("studio.sculk", "com.example.libs.sculk"),
                Relocation("kotlin", "com.example.libs.kotlin"),
                Relocation("kotlinx", "com.example.libs.kotlinx"),
            ),
            PluginLayout.relocations("com.example.libs"),
        )
        assertThrows<IllegalArgumentException> { PluginLayout.relocations("") }
    }

    @Test
    fun `the server loads neither what it provides nor a Sculk module that links against another plugin`() {
        assertTrue(PluginLayout.isLoadable("studio.sculk", "sculk-paper", modules))
        assertTrue(PluginLayout.isLoadable("org.jetbrains.kotlin", "kotlin-stdlib", modules))
        assertFalse(PluginLayout.isLoadable("studio.sculk", "sculk-luckperms", modules))
        assertFalse(PluginLayout.isLoadable("io.papermc.paper", "paper-api", modules))
        assertFalse(PluginLayout.isLoadable("net.kyori", "adventure-api", modules))
    }
}
