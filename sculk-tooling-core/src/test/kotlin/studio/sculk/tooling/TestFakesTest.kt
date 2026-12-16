package studio.sculk.tooling

import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import org.objectweb.asm.ClassWriter
import org.objectweb.asm.Opcodes
import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

class TestFakesTest {
    @TempDir
    lateinit var folder: File

    /** The bytes of an empty class [name] extending [parent]. */
    private fun type(name: String, parent: String = "java/lang/Object"): Pair<String, ByteArray> {
        val writer = ClassWriter(0)
        writer.visit(Opcodes.V21, Opcodes.ACC_PUBLIC, name, null, parent, null)
        writer.visitEnd()
        return "$name.class" to writer.toByteArray()
    }

    private fun jar(vararg classes: Pair<String, ByteArray>): File = folder.resolve("library.jar").also { file ->
        ZipOutputStream(file.outputStream()).use { zip ->
            classes.forEach { (path, bytes) ->
                zip.putNextEntry(ZipEntry(path))
                zip.write(bytes)
            }
        }
    }

    @Test
    fun `a fake is whatever lies in a testing package of Sculk and nothing beside it`() {
        listOf("studio/sculk/testing/Faults.class", "studio/sculk/data/testing/FakeDatabase.class", "studio/sculk/data/testing")
            .forEach { assertTrue(TestFakes.isFake(it), it) }
        listOf("studio/sculk/testkit/FakeRuntime.class", "studio/sculk/data/Database.class", "com/example/testing/Fake.class")
            .forEach { assertFalse(TestFakes.isFake(it), it) }
    }

    @Test
    fun `fakes naming each other are not in use, and any other class naming one is`() {
        val faults = type("studio/sculk/testing/Faults")
        val fake = type("studio/sculk/data/testing/FakeDatabase", parent = "studio/sculk/testing/Faults")
        assertFalse(TestFakes.usedIn(jar(faults, fake, type("studio/sculk/data/Database"))))
        assertTrue(TestFakes.usedIn(jar(faults, fake, type("com/example/Demo", parent = "studio/sculk/data/testing/FakeDatabase"))))
    }

    @Test
    fun `a plugin's own directory of classes is read like a jar`() {
        val (path, bytes) = type("com/example/Demo", parent = "studio/sculk/testing/Faults")
        folder.resolve(path).apply { parentFile.mkdirs() }.writeBytes(bytes)
        assertTrue(TestFakes.usedIn(folder))
        assertFalse(TestFakes.usedIn(folder.resolve("missing")))
    }
}
