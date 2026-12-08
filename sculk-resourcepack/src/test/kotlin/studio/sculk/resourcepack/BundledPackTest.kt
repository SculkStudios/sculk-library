package studio.sculk.resourcepack

import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Assertions.assertArrayEquals
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertInstanceOf
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import studio.sculk.SculkFailure
import studio.sculk.annotation.SculkInternal
import studio.sculk.getOrThrow
import studio.sculk.resourcepack.testing.FakePackHost
import studio.sculk.tooling.pack.PackBuild
import java.io.File
import java.net.URLClassLoader

// PackBuild is the Gradle plugin's writer; this proves the runtime reads exactly what it writes.
@OptIn(SculkInternal::class)
class BundledPackTest {
    @TempDir
    lateinit var root: File

    private val files = mapOf(
        "pack.mcmeta" to "{\"pack\": {\"pack_format\": 46}}".toByteArray(),
        "assets/a/sounds.json" to "{}".toByteArray(),
    )

    private fun jar(vararg entries: Pair<String, ByteArray>): ClassLoader {
        entries.forEach { (path, bytes) -> root.resolve(path).apply { parentFile.mkdirs() }.writeBytes(bytes) }
        return URLClassLoader(arrayOf(root.toURI().toURL()), null)
    }

    @Test
    fun `the build's zip and the runtime's zip of the same files are the same bytes`() {
        assertArrayEquals(PackFiles.of(files).toZip(), PackBuild.zip(files))
    }

    @Test
    fun `an embedded pack loads, checks its SHA-1 and publishes through a host`() = runTest {
        val zip = PackBuild.zip(files)
        val sha1 = PackBuild.sha1(zip)
        val loader = jar(
            "${BundledPack.DIRECTORY}demo.properties" to
                PackBuild.descriptor("demo", sha1, zip.size.toLong(), "demo.zip", null).toByteArray(),
            "${BundledPack.DIRECTORY}demo.zip" to zip,
        )
        val pack = BundledPack.load("demo", loader).getOrThrow()
        assertTrue(pack.embedded)
        assertEquals(sha1, pack.sha1.hex)
        assertArrayEquals(zip, pack.bytes().getOrThrow())
        val hosted = pack.publish(FakePackHost()).getOrThrow()
        assertEquals(Sha1.parse(sha1), hosted.sha1)
    }

    @Test
    fun `a pack whose zip does not match its SHA-1 is refused`() {
        val loader = jar(
            "${BundledPack.DIRECTORY}demo.properties" to PackBuild.descriptor("demo", "0".repeat(40), 3, "demo.zip", null).toByteArray(),
            "${BundledPack.DIRECTORY}demo.zip" to byteArrayOf(1, 2, 3),
        )
        assertInstanceOf(SculkFailure.InvalidInput::class.java, BundledPack.load("demo", loader).getOrThrow().bytes())
    }

    @Test
    fun `a hash-and-URL pack becomes a hosted pack without bytes, and a missing pack is a failure`() {
        val loader = jar(
            "${BundledPack.DIRECTORY}cdn.properties" to
                PackBuild.descriptor("cdn", "a".repeat(40), 10, null, "https://cdn.example.com/cdn.zip").toByteArray(),
        )
        val pack = BundledPack.load("cdn", loader).getOrThrow()
        assertFalse(pack.embedded)
        assertEquals("https://cdn.example.com/cdn.zip", pack.hosted().getOrThrow().url.toString())
        assertInstanceOf(SculkFailure.InvalidInput::class.java, pack.bytes())
        assertInstanceOf(SculkFailure.InvalidInput::class.java, BundledPack.load("nope", loader))
    }
}
