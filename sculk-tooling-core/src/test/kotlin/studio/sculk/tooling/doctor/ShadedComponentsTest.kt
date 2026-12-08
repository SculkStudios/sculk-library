package studio.sculk.tooling.doctor

import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class ShadedComponentsTest {
    private val luckperms = listOf("META-INF/MANIFEST.MF", "studio/sculk/luckperms/LuckPermsBridge.class", "module-info.class")
    private val relocations = listOf(Relocation("studio.sculk", "com.example.libs.sculk"))

    @Test
    fun `a component whose classes are in the jar at their own path is shaded`() {
        assertTrue(ShadedComponents.isShaded(setOf("studio/sculk/luckperms/LuckPermsBridge.class"), luckperms, emptyList()))
    }

    @Test
    fun `a component whose classes were relocated is shaded`() {
        val plugin = setOf("com/example/libs/sculk/luckperms/LuckPermsBridge.class")
        assertTrue(ShadedComponents.isShaded(plugin, luckperms, relocations))
        assertFalse(ShadedComponents.isShaded(plugin, luckperms, emptyList()))
    }

    @Test
    fun `manifests and module descriptors every jar has do not count as shading`() {
        assertFalse(ShadedComponents.isShaded(setOf("META-INF/MANIFEST.MF", "module-info.class"), luckperms, relocations))
    }
}
