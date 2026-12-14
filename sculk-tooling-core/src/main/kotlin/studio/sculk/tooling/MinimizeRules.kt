package studio.sculk.tooling

import org.objectweb.asm.ClassReader
import org.objectweb.asm.ClassVisitor
import org.objectweb.asm.ClassWriter
import org.objectweb.asm.MethodVisitor
import org.objectweb.asm.Opcodes
import org.objectweb.asm.Type
import studio.sculk.annotation.SculkInternal
import java.io.File
import java.util.jar.JarOutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipFile

/**
 * Which shaded libraries a minimised plugin jar must still carry whole. Minimising keeps a class only when the
 * plugin's own classes reach it in bytecode, so a library that finds classes by name at run time, through
 * `Class.forName`, a class loader, `ServiceLoader` or `MethodHandles.Lookup.findClass`, would lose them. Sculk's
 * integration adapters are named only in a string given to `IntegrationLoader.load`, so [integrationAdapters] finds
 * them and [writeRoots] makes them roots of their own.
 */
@SculkInternal
public object MinimizeRules {
    /** Groups never minimised: the standard library loads its platform classes by name, coroutines and serialization theirs. */
    public val WHOLE_GROUPS: Set<String> = setOf("org.jetbrains.kotlin", "org.jetbrains.kotlinx")

    /** Files no server reads: Android shrinker rules and the coroutines debug agent's class image. */
    public val DEAD_FILES: List<String> = listOf("DebugProbesKt.bin", "META-INF/proguard/**", "META-INF/com.android.tools/**")

    /** Why the library [jar] from [group] must ship whole, or null when its unreached classes may be left out. */
    public fun keepWhole(group: String, jar: File): String? {
        if (group in WHOLE_GROUPS) return "Kotlin and kotlinx load classes by name"
        if (!jar.isFile) return null
        return ZipFile(jar).use { zip ->
            val entries = zip.entries().asSequence().filterNot { it.isDirectory }.toList()
            val classes = entries.filter { it.name.endsWith(".class") }
            when {
                entries.any { it.name.startsWith(SERVICES) } -> "it provides services through META-INF/services"
                entries.any { it.name.endsWith(SERIALIZER) } -> "kotlinx.serialization finds its generated serializers by reflection"
                classes.any { entry -> zip.getInputStream(entry).use { loadsByName(it.readBytes()) } } -> "it loads classes by name"
                else -> null
            }
        }
    }

    /** Whether the class file [bytes] calls a method that finds a class from a name computed at run time. */
    public fun loadsByName(bytes: ByteArray): Boolean {
        var found = false
        val methods = object : MethodVisitor(Opcodes.ASM9) {
            override fun visitMethodInsn(opcode: Int, owner: String, name: String, descriptor: String, isInterface: Boolean) {
                if (BY_NAME.any { (calledOwner, calledName) -> owner == calledOwner && name == calledName } ||
                    (name == "loadClass" && descriptor.startsWith("(Ljava/lang/String;"))
                ) {
                    found = true
                }
            }
        }
        ClassReader(bytes).accept(
            object : ClassVisitor(Opcodes.ASM9) {
                override fun visitMethod(
                    access: Int,
                    name: String,
                    descriptor: String,
                    signature: String?,
                    exceptions: Array<out String>?,
                ): MethodVisitor? = if (found) null else methods
            },
            ClassReader.SKIP_DEBUG or ClassReader.SKIP_FRAMES,
        )
        return found
    }

    /**
     * The classes in [jar], as internal names, that a call to Sculk's `IntegrationLoader.load` in [jar] names as its
     * adapter. The adapter name is the anchor class's package joined to a string, so every class constant and simple
     * name in the calling method is paired, and only the pairs that are classes in [jar] are returned.
     */
    public fun integrationAdapters(jar: File): Set<String> {
        if (!jar.isFile) return emptySet()
        return ZipFile(jar).use { zip ->
            val classes = zip.entries().asSequence().filter { !it.isDirectory && it.name.endsWith(".class") }.toList()
            val present = classes.mapTo(HashSet()) { it.name.removeSuffix(".class") }
            classes.flatMap { entry -> zip.getInputStream(entry).use { adaptersNamed(it.readBytes()) } }
                .filterTo(sortedSetOf()) { it in present }
        }
    }

    /** The adapter classes, as internal names, that calls to `IntegrationLoader.load` in the class file [bytes] may name. */
    public fun adaptersNamed(bytes: ByteArray): Set<String> {
        val named = mutableSetOf<String>()
        ClassReader(bytes).accept(
            object : ClassVisitor(Opcodes.ASM9) {
                override fun visitMethod(
                    access: Int,
                    name: String,
                    descriptor: String,
                    signature: String?,
                    exceptions: Array<out String>?,
                ): MethodVisitor = AdapterNames(named)
            },
            ClassReader.SKIP_DEBUG or ClassReader.SKIP_FRAMES,
        )
        return named
    }

    /**
     * Writes to [out] a jar whose one class refers to every class in [roots], as internal names. Given to a
     * dependency analyser as a root, it keeps those classes and whatever they reach; it never ships in the plugin.
     */
    public fun writeRoots(roots: Collection<String>, out: File) {
        val writer = ClassWriter(0)
        val access = Opcodes.ACC_PUBLIC or Opcodes.ACC_FINAL or Opcodes.ACC_SUPER
        writer.visit(Opcodes.V21, access, ROOTS_CLASS, null, "java/lang/Object", null)
        roots.sorted().forEachIndexed { index, root ->
            writer.visitField(Opcodes.ACC_PRIVATE or Opcodes.ACC_STATIC, "root$index", "L$root;", null, null).visitEnd()
        }
        writer.visitEnd()
        out.parentFile?.mkdirs()
        JarOutputStream(out.outputStream()).use { jar ->
            jar.putNextEntry(ZipEntry("$ROOTS_CLASS.class").apply { time = 0 })
            jar.write(writer.toByteArray())
            jar.closeEntry()
        }
    }

    private class AdapterNames(private val named: MutableSet<String>) : MethodVisitor(Opcodes.ASM9) {
        private val anchors = mutableSetOf<String>()
        private val names = mutableSetOf<String>()
        private var loads = false

        override fun visitLdcInsn(value: Any?) {
            when {
                value is Type && value.sort == Type.OBJECT -> anchors += value.internalName
                value is String && SIMPLE_NAME.matches(value) -> names += value
            }
        }

        override fun visitMethodInsn(opcode: Int, owner: String, name: String, descriptor: String, isInterface: Boolean) {
            if (owner == INTEGRATION_LOADER && (name == "load" || name == LOAD_WITH_DEFAULTS)) loads = true
        }

        override fun visitEnd() {
            if (!loads) return
            anchors.forEach { anchor ->
                val prefix = anchor.substringBeforeLast('/', "").let { if (it.isEmpty()) "" else "$it/" }
                names.forEach { named += prefix + it }
            }
        }
    }

    private const val SERVICES = "META-INF/services/"
    private const val INTEGRATION_LOADER = "studio/sculk/integration/IntegrationLoader"
    private const val LOAD_WITH_DEFAULTS = "load\$default"
    private const val ROOTS_CLASS = "studio/sculk/tooling/minimize/Roots"
    private val SIMPLE_NAME = Regex("[A-Za-z_$][A-Za-z0-9_$]*")
    private const val SERIALIZER = "\$\$serializer.class"
    private val BY_NAME = listOf(
        "java/lang/Class" to "forName",
        "java/util/ServiceLoader" to "load",
        "java/util/ServiceLoader" to "loadInstalled",
        "java/lang/invoke/MethodHandles\$Lookup" to "findClass",
    )
}
