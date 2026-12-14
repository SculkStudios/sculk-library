package studio.sculk.tooling.obfuscate

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import studio.sculk.tooling.doctor.PluginJar
import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import java.util.zip.ZipOutputStream

class ObfuscationTest {
    private fun bytesOf(type: Class<*>): ByteArray =
        checkNotNull(type.getResourceAsStream("/" + type.name.replace('.', '/') + ".class")).use { it.readBytes() }

    private fun jar(file: File, vararg entries: Pair<String, ByteArray>): File = file.also {
        ZipOutputStream(file.outputStream()).use { zip ->
            entries.forEach { (name, bytes) ->
                zip.putNextEntry(ZipEntry(name))
                zip.write(bytes)
                zip.closeEntry()
            }
        }
    }

    private fun names(file: File): List<String> = ZipFile(file).use { zip -> zip.entries().asSequence().map { it.name }.toList() }

    private val own = "studio/sculk/tooling/obfuscate/Sample.class"
    private val provider = "studio/sculk/tooling/obfuscate/SampleProvider.class"

    @Test
    fun `split sends the plugin's own classes to ProGuard and keeps everything else aside`(@TempDir directory: File) {
        val finished = jar(
            directory.resolve("finished.jar"),
            "META-INF/MANIFEST.MF" to "Manifest-Version: 1.0\n".toByteArray(),
            "plugin.yml" to "name: \"Shop\"\nmain: \"studio.sculk.tooling.obfuscate.Sample\"\n".toByteArray(),
            "META-INF/services/com.example.Spi" to "studio.sculk.tooling.obfuscate.SampleProvider # own\ncom.example.Other\n".toByteArray(),
            "META-INF/shop.kotlin_module" to ByteArray(4),
            own to bytesOf(Sample::class.java),
            provider to bytesOf(SampleProvider::class.java),
            "studio/sculk/luckperms/Bridge.class" to bytesOf(Sample::class.java),
        )
        val ownEntries = setOf("plugin.yml", "META-INF/shop.kotlin_module", own, provider)
        val program = directory.resolve("program.jar")
        val rest = directory.resolve("rest.jar")
        val split = Obfuscation.split(finished, ownEntries, program, rest)

        assertEquals(2, split.programClasses)
        assertEquals(listOf("studio.sculk.tooling.obfuscate.Sample", "studio.sculk.tooling.obfuscate.SampleProvider"), split.entryPoints)
        assertEquals(listOf(own, provider), names(program))
        assertEquals(
            listOf("META-INF/MANIFEST.MF", "plugin.yml", "META-INF/services/com.example.Spi", "studio/sculk/luckperms/Bridge.class"),
            names(rest),
        )
        val strings = PluginJar.read(program).strings("studio.sculk.tooling.obfuscate.Sample")
        assertFalse(strings.any { it.contains("kotlin/Metadata") }, strings.toString())
        assertTrue("studio/sculk/tooling/obfuscate/Sample" in strings)
    }

    @Test
    fun `merge puts the renamed classes after everything kept aside`(@TempDir directory: File) {
        val rest = jar(directory.resolve("rest.jar"), "META-INF/MANIFEST.MF" to ByteArray(1), "plugin.yml" to ByteArray(1))
        val renamed = jar(directory.resolve("renamed.jar"), "com/example/b.class" to ByteArray(1), "com/example/a.class" to ByteArray(1))
        val output = directory.resolve("out.jar")
        Obfuscation.merge(rest, renamed, output)
        assertEquals(listOf("META-INF/MANIFEST.MF", "plugin.yml", "com/example/a.class", "com/example/b.class"), names(output))
    }

    @Test
    fun `the configuration never shrinks or optimises and keeps entry points, the probe and the author's rules`(@TempDir directory: File) {
        val text = Obfuscation.configuration(
            program = directory.resolve("program.jar"),
            output = directory.resolve("renamed.jar"),
            libraries = listOf(directory.resolve("paper-api.jar"), directory.resolve("paper-api.jar")),
            mapping = directory.resolve("mapping.txt"),
            entryPoints = listOf("com.example.Shop"),
            probe = "com.example.ConfigProbe",
            keeps = listOf("com.example.api.**"),
            rules = listOf("-keepnames class com.example.Named"),
            ruleFiles = listOf(directory.resolve("extra.pro")),
        )
        val lines = text.lines()
        assertTrue("-dontshrink" in lines && "-dontoptimize" in lines, text)
        assertEquals(1, lines.count { it.startsWith("-libraryjars") }, text)
        assertTrue("-keep class com.example.Shop { <init>(...); }" in lines, text)
        assertTrue("-keep class com.example.ConfigProbe { *** run(...); public static ** INSTANCE; }" in lines, text)
        assertTrue("-keep class com.example.api.** { *; }" in lines, text)
        assertTrue("-keepnames class com.example.Named" in lines, text)
        assertTrue(lines.any { it.startsWith("-include '") && it.endsWith("extra.pro'") }, text)
        assertTrue(text.contains("@kotlinx.serialization.Serializable class **"), text)
        assertTrue(text.contains("@org.bukkit.event.EventHandler <methods>;"), text)
        assertFalse(text.contains("-adaptclassstrings"), text)
    }
}

class Sample {
    fun greet(name: String): String = "Hello $name"
}

class SampleProvider
