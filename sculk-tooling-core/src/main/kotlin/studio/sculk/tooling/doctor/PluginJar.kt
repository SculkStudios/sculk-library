package studio.sculk.tooling.doctor

import studio.sculk.annotation.SculkExperimental
import java.io.ByteArrayInputStream
import java.io.DataInputStream
import java.io.EOFException
import java.io.File
import java.util.zip.ZipFile

/**
 * A read-only view of a finished plugin jar, after shading and obfuscation, for the checks a plugin adds to the
 * build-time Doctor: its entries, its classes, the strings in each class's constant pool, each class's class-file
 * version and the plugin metadata it carries. Not thread-safe to share between checks that run concurrently.
 */
@SculkExperimental
public class PluginJar private constructor(
    /** The jar's file name. */
    public val name: String,
    private val contents: Map<String, ByteArray>,
) {
    /** Every file entry, in path order; directories are left out. */
    public val entries: Set<String> = contents.keys.toSortedSet()

    /**
     * The binary names, such as `com.example.Shop$Entry`, of every class in the jar; `module-info` and the
     * versioned classes of a multi-release jar are left out.
     */
    public val classNames: Set<String> = entries.asSequence()
        .filter { it.endsWith(CLASS) && !it.startsWith(VERSIONED) && !it.endsWith("module-info$CLASS") }
        .map { it.removeSuffix(CLASS).replace('/', '.') }
        .toSortedSet()

    /** The plugin metadata the jar carries: `paper-plugin.yml`, else `plugin.yml`, else `velocity-plugin.json`; null without one. */
    public val metadata: MetadataFile? = METADATA_FILES.firstNotNullOfOrNull { file ->
        contents[file]?.let { MetadataFile.parse(file, it.toString(Charsets.UTF_8)) }
    }

    /** A copy of the bytes of [entry], or null when the jar has no such entry. */
    public fun bytes(entry: String): ByteArray? = contents[entry]?.copyOf()

    /** The text of [entry] read as UTF-8, or null when the jar has no such entry. */
    public fun text(entry: String): String? = contents[entry]?.toString(Charsets.UTF_8)

    /** Whether any entry lies under [prefix], given as a package (`com.example`) or a path (`com/example/`). */
    public fun hasPackage(prefix: String): Boolean = asPath(prefix).let { path -> entries.any { it.startsWith(path) } }

    /**
     * Every string in the constant pool of the class [className] (string literals, class, member and descriptor names,
     * annotation values), or an empty set when the jar has no such class.
     */
    public fun strings(className: String): Set<String> = classBytes(className)?.let(::constantPoolStrings).orEmpty()

    /** The class-file major version of [className] (65 is Java 21), or null when the jar has no such class. */
    public fun classVersion(className: String): Int? = classBytes(className)?.let(::majorVersion)

    private fun classBytes(className: String): ByteArray? = contents[className.replace('.', '/') + CLASS]

    @SculkExperimental
    public companion object {
        private const val CLASS = ".class"
        private const val VERSIONED = "META-INF/versions/"
        private const val MAGIC = 0xCAFEBABE.toInt()
        private val METADATA_FILES = listOf("paper-plugin.yml", "plugin.yml", "velocity-plugin.json")

        /** Reads the jar [file] into memory; it must exist. */
        public fun read(file: File): PluginJar = ZipFile(file).use { zip ->
            val contents = zip.entries().asSequence().filterNot { it.isDirectory }
                .associate { entry -> entry.name to zip.getInputStream(entry).use { it.readBytes() } }
            PluginJar(file.name, contents)
        }

        /** A jar named [name] holding [entries], path to bytes, as tests build one without writing a file. */
        public fun of(name: String, entries: Map<String, ByteArray>): PluginJar = PluginJar(name, entries.mapValues { it.value.copyOf() })

        /** [prefix] as an entry path prefix: dots become slashes and it ends with one. */
        internal fun asPath(prefix: String): String = prefix.replace('.', '/').trimEnd('/') + "/"

        /** The class-file major version in [bytes], or null when they are not a class file. */
        internal fun majorVersion(bytes: ByteArray): Int? {
            if (bytes.size < 8) return null
            val input = DataInputStream(ByteArrayInputStream(bytes))
            if (input.readInt() != MAGIC) return null
            input.skipNBytes(2)
            return input.readUnsignedShort()
        }

        /** Every `CONSTANT_Utf8` in the class file [bytes]; parsing stops at the first tag it does not know. */
        internal fun constantPoolStrings(bytes: ByteArray): Set<String> {
            val strings = linkedSetOf<String>()
            val input = DataInputStream(ByteArrayInputStream(bytes))
            try {
                if (input.readInt() != MAGIC) return strings
                input.skipNBytes(4)
                val count = input.readUnsignedShort()
                var index = 1
                while (index < count) {
                    when (input.readUnsignedByte()) {
                        // readUTF reads the class file's own modified UTF-8, length prefix included.
                        1 -> strings += input.readUTF()

                        3, 4, 9, 10, 11, 12, 17, 18 -> input.skipNBytes(4)

                        // Long and double constants take two pool slots (JVMS 4.4.5).
                        5, 6 -> {
                            input.skipNBytes(8)
                            index++
                        }

                        7, 8, 16, 19, 20 -> input.skipNBytes(2)

                        15 -> input.skipNBytes(3)

                        else -> return strings
                    }
                    index++
                }
            } catch (truncated: EOFException) {
                return strings
            }
            return strings
        }
    }
}

/**
 * A plugin metadata file as the server reads it: [file] is `plugin.yml`, `paper-plugin.yml` or
 * `velocity-plugin.json`, and [values] holds its top-level keys whose values are plain strings, numbers or booleans,
 * as text. Nested sections and lists are left out.
 */
@SculkExperimental
public class MetadataFile(public val file: String, public val values: Map<String, String>) {
    /** The plugin's name, or null when the file declares none. */
    public val name: String? get() = values["name"]

    /** The plugin's version, or null when the file declares none. */
    public val version: String? get() = values["version"]

    /** The plugin's main class, or null when the file declares none. */
    public val main: String? get() = values["main"]

    override fun toString(): String = "$file $values"

    @SculkExperimental
    public companion object {
        /** Reads the top-level scalar values of [text], a YAML file unless [file] ends in `.json`. */
        public fun parse(file: String, text: String): MetadataFile =
            MetadataFile(file, if (file.endsWith(".json")) jsonScalars(text) else yamlScalars(text))

        private val YAML_ENTRY = Regex("^([A-Za-z0-9_.-]+):[ \\t]*(.*?)[ \\t]*$")

        private fun yamlScalars(text: String): Map<String, String> = buildMap {
            text.lineSequence().filter { it.isNotEmpty() && !it[0].isWhitespace() && it[0] != '#' && it[0] != '-' }.forEach { line ->
                val match = YAML_ENTRY.find(line) ?: return@forEach
                val raw = match.groupValues[2]
                val value = when {
                    raw.isEmpty() || raw.startsWith('[') || raw.startsWith('{') || raw.startsWith('|') || raw.startsWith('>') -> null
                    raw.startsWith('"') && raw.endsWith('"') && raw.length >= 2 -> unescape(raw.substring(1, raw.length - 1))
                    raw.startsWith('\'') && raw.endsWith('\'') && raw.length >= 2 -> raw.substring(1, raw.length - 1).replace("''", "'")
                    else -> raw.substringBefore(" #")
                }
                if (value != null) put(match.groupValues[1], value)
            }
        }

        // Only keys at the outermost object count; strings are skipped whole so braces inside them do not.
        private fun jsonScalars(text: String): Map<String, String> = buildMap {
            var depth = 0
            var index = 0
            var key: String? = null
            while (index < text.length) {
                val char = text[index]
                when {
                    char == '"' -> {
                        val end = stringEnd(text, index)
                        val value = unescape(text.substring(index + 1, end))
                        val next = text.indexOfFirst(end + 1) { !it.isWhitespace() }
                        if (depth == 1 && next >= 0 && text[next] == ':') {
                            key = value
                        } else if (depth == 1 && key != null) {
                            put(key, value)
                            key = null
                        }
                        index = end
                    }

                    char == '{' || char == '[' -> {
                        depth++
                        if (depth > 1) key = null
                    }

                    char == '}' || char == ']' -> depth--

                    depth == 1 && key != null && (char.isLetterOrDigit() || char == '-') -> {
                        val stop = text.indexOfFirst(index) { it == ',' || it == '}' || it.isWhitespace() }
                        val end = if (stop < 0) text.length else stop
                        put(key, text.substring(index, end))
                        key = null
                        index = end - 1
                    }
                }
                index++
            }
        }

        private fun String.indexOfFirst(from: Int, predicate: (Char) -> Boolean): Int {
            for (i in from until length) if (predicate(this[i])) return i
            return -1
        }

        private fun stringEnd(text: String, start: Int): Int {
            var index = start + 1
            while (index < text.length && text[index] != '"') index += if (text[index] == '\\') 2 else 1
            return index.coerceAtMost(text.length)
        }

        private fun unescape(text: String): String = buildString {
            var index = 0
            while (index < text.length) {
                val char = text[index]
                if (char != '\\' || index + 1 >= text.length) {
                    append(char)
                    index++
                    continue
                }
                when (val escaped = text[index + 1]) {
                    'n' -> append('\n')

                    't' -> append('\t')

                    'r' -> append('\r')

                    'u' -> if (index + 6 <= text.length) {
                        append(text.substring(index + 2, index + 6).toInt(16).toChar())
                        index += 4
                    }

                    else -> append(escaped)
                }
                index += 2
            }
        }
    }
}
