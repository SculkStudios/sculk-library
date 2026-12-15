package studio.sculk.tooling

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class SculkModulesTest {
    private val bundled = SculkModules.bundled()

    @Test
    fun `the embedded table lists every published library and no aggregate`() {
        assertTrue("sculk-core" in bundled.names)
        assertTrue("sculk-paper" in bundled.names)
        assertFalse("sculk-bom" in bundled.names)
        assertFalse("sculk-tooling-core" in bundled.names)
    }

    @Test
    fun `plugin integrations and packet backends must be shaded and core modules may be loaded`() {
        listOf("luckperms", "placeholderapi", "packets-packetevents", "vault", "viaversion", "votifier-paper").forEach { name ->
            assertTrue(bundled.mustShade(name), name)
        }
        listOf("core", "paper", "config", "commands-paper", "data-sqlite", "web-ktor", "discord-jda").forEach { name ->
            assertFalse(bundled.mustShade(name), name)
        }
    }

    @Test
    fun `the Velocity runtime carries the bare-proxy modules and nothing that needs Paper or another plugin`() {
        val carried = bundled.velocityRuntime()
        listOf("sculk-core", "sculk-coroutines", "sculk-velocity", "sculk-commands-velocity", "sculk-config").forEach { name ->
            assertTrue(name in carried, name)
        }
        val outside = listOf("sculk-paper", "sculk-luckperms", "sculk-valkey", "sculk-web-ktor", "sculk-testkit", "sculk-velocity-runtime")
        outside.forEach { name -> assertFalse(name in carried, name) }
    }

    @Test
    fun `the Velocity runtime is refused as a module`() {
        val problems = bundled.problems(PluginFlavour.VELOCITY, listOf("velocity-runtime"))
        assertEquals(1, problems.size)
        assertTrue("VELOCITY_RUNTIME" in problems.single(), problems.single())
    }

    @Test
    fun `the code generation modules are refused as modules in favour of codegen`() {
        val problems = bundled.problems(PluginFlavour.PAPER, listOf("codegen-annotations", "sculk-codegen-ksp"))
        assertEquals(2, problems.size, problems.toString())
        assertTrue(problems.all { "sculk { codegen() }" in it }, problems.toString())
    }

    @Test
    fun `a module inherits the platform of the Sculk modules it needs`() {
        assertEquals(ModulePlatform.ANY, bundled.platform("sculk-core"))
        assertEquals(ModulePlatform.PAPER, bundled.platform("paper"))
        assertEquals(ModulePlatform.VELOCITY, bundled.platform("commands-velocity"))
        assertEquals(ModulePlatform.CANVAS, bundled.platform("canvas"))
    }

    @Test
    fun `a module needing a shaded module is shaded too`() {
        val table = SculkModules.parse("sculk-a\tnet.luckperms\t\nsculk-b\t\tsculk-a\nsculk-c\t\t\n")
        assertTrue(table.mustShade("b"))
        assertFalse(table.mustShade("c"))
    }

    @Test
    fun `unknown names, test kits and modules for the other platform are refused with a reason`() {
        val problems = bundled.problems(PluginFlavour.VELOCITY, listOf("sculk-nope", "testkit", "paper", "velocity"))
        assertEquals(3, problems.size, problems.joinToString("\n"))
        assertTrue(bundled.problems(PluginFlavour.PAPER, listOf("velocity")).single().contains("Velocity"))
    }
}
