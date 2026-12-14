package studio.sculk.tooling

import org.objectweb.asm.ClassReader
import org.objectweb.asm.ClassVisitor
import org.objectweb.asm.MethodVisitor
import org.objectweb.asm.Opcodes
import studio.sculk.annotation.SculkInternal
import java.io.File
import java.util.zip.ZipFile

/**
 * Which shaded libraries a minimised plugin jar must still carry whole. Minimising keeps a class only when the
 * plugin's own classes reach it in bytecode, so a library that finds classes by name at run time, through
 * `Class.forName`, a class loader, `ServiceLoader` or `MethodHandles.Lookup.findClass`, would lose them.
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

    private const val SERVICES = "META-INF/services/"
    private const val SERIALIZER = "\$\$serializer.class"
    private val BY_NAME = listOf(
        "java/lang/Class" to "forName",
        "java/util/ServiceLoader" to "load",
        "java/util/ServiceLoader" to "loadInstalled",
        "java/lang/invoke/MethodHandles\$Lookup" to "findClass",
    )
}
