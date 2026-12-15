package studio.sculk.tooling.obfuscate

import org.objectweb.asm.AnnotationVisitor
import org.objectweb.asm.ClassReader
import org.objectweb.asm.ClassVisitor
import org.objectweb.asm.ClassWriter
import org.objectweb.asm.Opcodes
import studio.sculk.annotation.SculkInternal
import studio.sculk.tooling.IntegrationUpstreams
import studio.sculk.tooling.doctor.MetadataFile
import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import java.util.zip.ZipOutputStream

/**
 * Obfuscation of a plugin's own classes with ProGuard, which the build runs as a separate program. The finished jar
 * is split into the plugin's own classes, which ProGuard renames, and everything else, which it only reads; the two
 * are merged back into one jar, so the same steps serve every packaging.
 */
@SculkInternal
public object Obfuscation {
    /** The ProGuard artifact the build resolves, GPL-2.0, run as a tool and never shipped. */
    public const val PROGUARD_MODULE: String = "com.guardsquare:proguard-base"

    /** The ProGuard release the build runs unless the author pins another. */
    public const val PROGUARD_VERSION: String = "7.10.0"

    /** ProGuard's command-line entry point. */
    public const val PROGUARD_MAIN: String = "proguard.ProGuard"

    /** The keys of plugin metadata that name classes the server loads by name. */
    private val METADATA_CLASS_KEYS = listOf("main", "bootstrapper", "loader")
    private val METADATA_FILES = listOf("paper-plugin.yml", "plugin.yml", "velocity-plugin.json")

    // Kotlin debug information that names the original classes, members and locals; stripped from every renamed
    // class so no copy of the old names is left behind, whatever package Kotlin was relocated to.
    private val STRIPPED_ANNOTATIONS =
        listOf("kotlin/Metadata", "kotlin/jvm/internal/SourceDebugExtension", "kotlin/coroutines/jvm/internal/DebugMetadata")

    // Fixed so the merged jar is the same for the same input (Gradle's reproducible-archive time, 1980-02-01).
    private const val FIXED_TIME = 318_211_200_000L

    /** The result of [split]: how many classes ProGuard renames, and those it must keep by name. */
    @SculkInternal
    public class Split(public val programClasses: Int, public val entryPoints: List<String>)

    /**
     * Writes the classes of [jar] that are among [ownEntries], the entries of the plugin's own unshaded jar, into
     * [program] with Kotlin's debug metadata removed, and every other entry into [rest], leaving out the plugin's own
     * `.kotlin_module`, which would name the classes before renaming. Classes the plugin metadata or its
     * `META-INF/services` name are returned as entry points.
     */
    public fun split(jar: File, ownEntries: Set<String>, program: File, rest: File): Split {
        val ownClasses = ownEntries.filter { it.endsWith(".class") && !it.startsWith("META-INF/") }.toSet()
        val named = sortedSetOf<String>()
        var count = 0
        ZipFile(jar).use { zip ->
            ZipOutputStream(program.outputStream().buffered()).use { programOut ->
                ZipOutputStream(rest.outputStream().buffered()).use { restOut ->
                    zip.entries().asSequence().forEach { entry ->
                        val bytes = if (entry.isDirectory) ByteArray(0) else zip.getInputStream(entry).use { it.readBytes() }
                        when {
                            entry.name in ownClasses -> {
                                programOut.write(ZipEntry(entry.name), stripKotlinDebugInfo(bytes))
                                count++
                            }

                            entry.name in ownEntries && entry.name.startsWith("META-INF/") && entry.name.endsWith(".kotlin_module") -> Unit

                            else -> restOut.write(ZipEntry(entry.name).also { it.time = entry.time }, bytes)
                        }
                        if (entry.name in METADATA_FILES) {
                            val metadata = MetadataFile.parse(entry.name, bytes.toString(Charsets.UTF_8))
                            named += METADATA_CLASS_KEYS.mapNotNull(metadata.values::get)
                        }
                        if (entry.name.startsWith(SERVICES) && entry.name.count { it == '/' } == 2) {
                            named += entry.name.removePrefix(SERVICES)
                            named +=
                                bytes.toString(Charsets.UTF_8).lineSequence().map { it.substringBefore('#').trim() }.filter {
                                    it.isNotEmpty()
                                }
                        }
                    }
                }
            }
        }
        return Split(count, named.filter { it.replace('.', '/') + ".class" in ownClasses })
    }

    /** Writes every entry of [rest], then the renamed classes of [obfuscated], into [output]. */
    public fun merge(rest: File, obfuscated: File, output: File) {
        ZipOutputStream(output.outputStream().buffered()).use { out ->
            ZipFile(rest).use { zip ->
                zip.entries().asSequence().forEach { entry ->
                    val bytes = if (entry.isDirectory) ByteArray(0) else zip.getInputStream(entry).use { it.readBytes() }
                    out.write(ZipEntry(entry.name).also { it.time = entry.time }, bytes)
                }
            }
            ZipFile(obfuscated).use { zip ->
                zip.entries().asSequence().filter { !it.isDirectory && it.name.endsWith(".class") }.sortedBy { it.name }.forEach { entry ->
                    out.write(ZipEntry(entry.name).also { it.time = FIXED_TIME }, zip.getInputStream(entry).use { it.readBytes() })
                }
            }
        }
    }

    /**
     * The ProGuard configuration that renames the classes in [program] into [output] and writes [mapping]: no
     * shrinking and no optimisation, so string constants and unused members stay exactly as compiled. [libraries] are
     * read, never changed. [entryPoints] and [probe] keep their names; [upstreams], the packages shaded integration
     * modules link against but the server provides, are not warned about; [keeps] are class specifications kept whole
     * (`com.example.api.**`), [rules] raw ProGuard rules and [ruleFiles] files of them, all applied after Sculk's own.
     */
    public fun configuration(
        program: File,
        output: File,
        libraries: List<File>,
        mapping: File,
        entryPoints: List<String>,
        probe: String?,
        keeps: List<String>,
        rules: List<String>,
        ruleFiles: List<File>,
        upstreams: Collection<String> = emptyList(),
    ): String = buildString {
        appendLine("-injars ${quote(program)}")
        appendLine("-outjars ${quote(output)}")
        libraries.distinct().forEach { appendLine("-libraryjars ${quote(it)}(!META-INF/**,**.class)") }
        appendLine("-printmapping ${quote(mapping)}")
        appendLine("-dontshrink")
        appendLine("-dontoptimize")
        appendLine("-dontnote")
        appendLine("-keepattributes Signature,InnerClasses,EnclosingMethod,Exceptions,*Annotation*,SourceFile,LineNumberTable")
        appendLine("-renamesourcefileattribute SourceFile")
        entryPoints.forEach { appendLine("-keep class $it { <init>(...); }") }
        probe?.let { appendLine("-keep class $it { *** run(...); public static ** INSTANCE; }") }
        append(BUILT_IN_RULES)
        append(serializationRules("kotlinx"))
        IntegrationUpstreams.dontWarn(upstreams).forEach(::appendLine)
        keeps.forEach { appendLine("-keep class $it { *; }") }
        rules.forEach(::appendLine)
        ruleFiles.forEach { appendLine("-include ${quote(it)}") }
    }

    private fun quote(file: File) = "'" + file.absolutePath + "'"

    /** [bytes] without Kotlin's metadata, inline-function source map and coroutine debug metadata. */
    internal fun stripKotlinDebugInfo(bytes: ByteArray): ByteArray {
        val reader = ClassReader(bytes)
        // A writer of its own, not one sharing the reader's constant pool, so the stripped strings leave the pool too.
        val writer = ClassWriter(0)
        reader.accept(
            object : ClassVisitor(Opcodes.ASM9, writer) {
                override fun visitSource(source: String?, debug: String?) = super.visitSource(source, null)

                override fun visitAnnotation(descriptor: String, visible: Boolean): AnnotationVisitor? =
                    if (STRIPPED_ANNOTATIONS.any { descriptor == "L$it;" || descriptor.endsWith("/$it;") }) {
                        null
                    } else {
                        super.visitAnnotation(descriptor, visible)
                    }
            },
            0,
        )
        return writer.toByteArray()
    }

    private fun ZipOutputStream.write(entry: ZipEntry, bytes: ByteArray) {
        putNextEntry(entry)
        write(bytes)
        closeEntry()
    }

    private const val SERVICES = "META-INF/services/"

    // Classes found by reflection or by name: Bukkit's and Velocity's event handlers, enum constants read by name from
    // configuration, Java serialisation, and kotlinx.serialization's companion, named-companion and object lookups.
    // kotlinx's own rules reach companions through -if, which ProGuard does not apply without shrinking; these keep
    // the same members unconditionally.
    private val BUILT_IN_RULES = """
        -keepclassmembers class * implements org.bukkit.event.Listener {
            @org.bukkit.event.EventHandler <methods>;
        }
        -keepclassmembers class * {
            @com.velocitypowered.api.event.Subscribe <methods>;
        }
        -keepclassmembers enum * {
            <fields>;
            public static **[] values();
            public static ** valueOf(java.lang.String);
        }
        -keepclassmembers class * implements java.io.Serializable {
            static final long serialVersionUID;
            private void writeObject(java.io.ObjectOutputStream);
            private void readObject(java.io.ObjectInputStream);
            java.lang.Object writeReplace();
            java.lang.Object readResolve();
        }
        -keepclassmembers public class **${'$'}${'$'}serializer {
            private ** descriptor;
        }

    """.trimIndent()

    /** Rules for the serialization descriptors after relocating kotlinx to [kotlinx]. */
    public fun serializationRules(kotlinx: String): String = """
        -keepclassmembers @$kotlinx.serialization.Serializable class ** {
            public static ** INSTANCE;
        }
        -keepclassmembernames @$kotlinx.serialization.Serializable class ** {
            static ** *;
        }
        -keepnames @$kotlinx.serialization.internal.NamedCompanion class **
        -keepclassmembers class ** {
            $kotlinx.serialization.KSerializer serializer(...);
        }

    """.trimIndent()
}
