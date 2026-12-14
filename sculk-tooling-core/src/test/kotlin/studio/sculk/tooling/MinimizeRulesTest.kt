package studio.sculk.tooling

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

class MinimizeRulesTest {
    private fun bytesOf(type: Class<*>): ByteArray =
        checkNotNull(type.getResourceAsStream("/" + type.name.replace('.', '/') + ".class")).use { it.readBytes() }

    private fun jar(directory: File, vararg entries: Pair<String, ByteArray>): File = directory.resolve("library.jar").also { file ->
        ZipOutputStream(file.outputStream()).use { zip ->
            entries.forEach { (name, bytes) ->
                zip.putNextEntry(ZipEntry(name))
                zip.write(bytes)
                zip.closeEntry()
            }
        }
    }

    @Test
    fun `a class that calls Class forName or a class loader is seen to load classes by name`() {
        assertTrue(MinimizeRules.loadsByName(bytesOf(ForName::class.java)))
        assertTrue(MinimizeRules.loadsByName(bytesOf(LoadClass::class.java)))
        assertFalse(MinimizeRules.loadsByName(bytesOf(Plain::class.java)))
    }

    @Test
    fun `Kotlin and kotlinx are always kept whole`(@TempDir directory: File) {
        val plain = jar(directory, "Plain.class" to bytesOf(Plain::class.java))
        assertNotNull(MinimizeRules.keepWhole("org.jetbrains.kotlinx", plain))
        assertNotNull(MinimizeRules.keepWhole("org.jetbrains.kotlin", plain))
        assertNull(MinimizeRules.keepWhole("com.example", plain))
    }

    @Test
    fun `a library with service files, generated serializers or loading by name is kept whole`(@TempDir directory: File) {
        val services = directory.resolve("services").apply { mkdirs() }
        val serializers = directory.resolve("serializers").apply { mkdirs() }
        val reflective = directory.resolve("reflective").apply { mkdirs() }
        val service = jar(services, "META-INF/services/com.example.Spi" to "com.example.Impl\n".toByteArray())
        val serializer = jar(serializers, "com/example/Settings\$\$serializer.class" to bytesOf(Plain::class.java))
        val loader = jar(reflective, "ForName.class" to bytesOf(ForName::class.java))
        assertEquals("it provides services through META-INF/services", MinimizeRules.keepWhole("com.example", service))
        assertTrue(MinimizeRules.keepWhole("com.example", serializer).orEmpty().contains("serializers"))
        assertEquals("it loads classes by name", MinimizeRules.keepWhole("com.example", loader))
    }

    private class ForName {
        fun find(name: String): Class<*> = Class.forName(name)
    }

    private class LoadClass {
        fun find(loader: ClassLoader, name: String): Class<*> = loader.loadClass(name)
    }

    private class Plain {
        fun sum(left: Int, right: Int): Int = left + right
    }
}
