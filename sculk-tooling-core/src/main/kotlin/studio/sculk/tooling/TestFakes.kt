package studio.sculk.tooling

import studio.sculk.annotation.SculkInternal
import java.io.File
import java.util.zip.ZipFile

/**
 * The fakes Sculk publishes for plugin tests, in the `testing` packages of its library jars. A plugin jar leaves them
 * out: no server runs them. [usedIn] finds the exception, a plugin that does run one.
 */
@SculkInternal
public object TestFakes {
    /** Every fake's path in a library jar, for a build tool that takes patterns. */
    public const val PATTERN: String = "studio/sculk/**/testing/**"

    private val FAKE = Regex("studio/sculk/(?:[a-z0-9_]+/)*testing(?:/.*)?")
    private val REFERENCE = Regex("studio/sculk/(?:[a-z0-9_]+/)*testing/")

    /** Whether [path], as a library jar names it before relocation, belongs to a fake. */
    public fun isFake(path: String): Boolean = FAKE.matches(path)

    /** Whether a class of [library], a jar or a directory of classes, that is no fake itself names one in its bytecode. */
    public fun usedIn(library: File): Boolean = when {
        library.isDirectory -> library.walkTopDown().filter { it.isFile && it.name.endsWith(".class") }.any { file ->
            names(file.relativeTo(library).invariantSeparatorsPath) { file.readBytes() }
        }

        library.isFile -> ZipFile(library).use { zip ->
            zip.entries().asSequence().filter { it.name.endsWith(".class") }.any { entry ->
                names(entry.name) { zip.getInputStream(entry).use { it.readBytes() } }
            }
        }

        else -> false
    }

    // A class names every type it uses in its constant pool, whose ASCII names read back as they are.
    private fun names(path: String, bytes: () -> ByteArray): Boolean = !isFake(path) &&
        bytes().toString(Charsets.ISO_8859_1).let { "/testing/" in it && REFERENCE.containsMatchIn(it) }
}
