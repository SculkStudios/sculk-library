package studio.sculk.tooling.compat

import org.objectweb.asm.ClassReader
import org.objectweb.asm.ClassVisitor
import org.objectweb.asm.FieldVisitor
import org.objectweb.asm.Handle
import org.objectweb.asm.MethodVisitor
import org.objectweb.asm.Opcodes
import org.objectweb.asm.Type
import studio.sculk.annotation.SculkInternal
import java.io.File
import java.util.zip.ZipFile

/** What a reference reaches: a class, a method or a field. */
@SculkInternal
public enum class ReferenceKind { CLASS, METHOD, FIELD }

/**
 * One symbol compiled code reaches, as the JVM resolves it: [owner] is an internal class name; [name] and
 * [descriptor] are empty for a class, and [descriptor] is empty for a field.
 */
@SculkInternal
public data class ApiReference(val kind: ReferenceKind, val owner: String, val name: String = "", val descriptor: String = "") {
    /** `org.bukkit.Bukkit#forcesDefaultGameMode()Z`, as reports print it. */
    public fun display(): String = when (kind) {
        ReferenceKind.CLASS -> owner.replace('/', '.')
        ReferenceKind.METHOD -> "${owner.replace('/', '.')}#$name$descriptor"
        ReferenceKind.FIELD -> "${owner.replace('/', '.')}#$name"
    }
}

/** A class's supertypes and the public members it declares, read from an API jar. */
@SculkInternal
public data class ApiClass(val name: String, val supertypes: List<String>, val methods: Set<String>, val fields: Set<String>)

/**
 * Reads the references compiled classes make. The JVM links a class lazily, so each reference is a place the
 * plugin can fail with `NoClassDefFoundError`, `NoSuchMethodError` or `NoSuchFieldError` on a server that
 * lacks the symbol.
 */
@SculkInternal
public object ReferenceScanner {
    /** Every reference made by the classes in [jar], each with the dotted names of the classes making it. */
    public fun scanJar(jar: File): Map<ApiReference, Set<String>> {
        val found = HashMap<ApiReference, MutableSet<String>>()
        if (!jar.isFile) return found
        ZipFile(jar).use { zip ->
            zip.entries().asSequence()
                .filter { !it.isDirectory && it.name.endsWith(".class") && !it.name.startsWith("META-INF/") }
                .sortedBy { it.name }
                .forEach { entry -> zip.getInputStream(entry).use { scanClass(it.readBytes(), found) } }
        }
        return found
    }

    /** Adds the references the class file [bytes] makes to [into]. */
    public fun scanClass(bytes: ByteArray, into: MutableMap<ApiReference, MutableSet<String>>) {
        var self = ""
        fun add(reference: ApiReference) {
            if (reference.owner != self) into.getOrPut(reference) { sortedSetOf() }.add(self.replace('/', '.'))
        }

        fun type(type: Type) {
            when (type.sort) {
                Type.OBJECT -> add(ApiReference(ReferenceKind.CLASS, type.internalName))

                Type.ARRAY -> type(type.elementType)

                Type.METHOD -> {
                    type.argumentTypes.forEach(::type)
                    type(type.returnType)
                }
            }
        }

        fun owner(name: String): String? = if (name.startsWith("[")) null else name

        fun handle(handle: Handle) {
            val owner = owner(handle.owner) ?: return
            val field = handle.tag <= Opcodes.H_PUTSTATIC
            add(
                if (field) {
                    ApiReference(ReferenceKind.FIELD, owner, handle.name)
                } else {
                    ApiReference(ReferenceKind.METHOD, owner, handle.name, handle.desc)
                },
            )
            type(if (field) Type.getType(handle.desc) else Type.getMethodType(handle.desc))
        }

        fun constant(value: Any?) {
            when (value) {
                is Type -> type(value)
                is Handle -> handle(value)
            }
        }

        val methods = object : MethodVisitor(Opcodes.ASM9) {
            override fun visitMethodInsn(opcode: Int, owner: String, name: String, descriptor: String, isInterface: Boolean) {
                owner(owner)?.let { add(ApiReference(ReferenceKind.METHOD, it, name, descriptor)) }
                type(Type.getMethodType(descriptor))
            }

            override fun visitFieldInsn(opcode: Int, owner: String, name: String, descriptor: String) {
                owner(owner)?.let { add(ApiReference(ReferenceKind.FIELD, it, name)) }
                type(Type.getType(descriptor))
            }

            override fun visitTypeInsn(opcode: Int, type: String) = type(Type.getObjectType(type))

            override fun visitLdcInsn(value: Any?) = constant(value)

            override fun visitMultiANewArrayInsn(descriptor: String, numDimensions: Int) = type(Type.getType(descriptor))

            override fun visitTryCatchBlock(
                start: org.objectweb.asm.Label,
                end: org.objectweb.asm.Label,
                handler: org.objectweb.asm.Label,
                type: String?,
            ) {
                type?.let { type(Type.getObjectType(it)) }
            }

            override fun visitInvokeDynamicInsn(name: String, descriptor: String, bootstrap: Handle, vararg arguments: Any?) {
                type(Type.getMethodType(descriptor))
                handle(bootstrap)
                arguments.forEach(::constant)
            }
        }
        ClassReader(bytes).accept(
            object : ClassVisitor(Opcodes.ASM9) {
                override fun visit(
                    version: Int,
                    access: Int,
                    name: String,
                    signature: String?,
                    superName: String?,
                    interfaces: Array<out String>?,
                ) {
                    self = name
                    superName?.let { add(ApiReference(ReferenceKind.CLASS, it)) }
                    interfaces?.forEach { add(ApiReference(ReferenceKind.CLASS, it)) }
                }

                override fun visitField(access: Int, name: String, descriptor: String, signature: String?, value: Any?): FieldVisitor? {
                    type(Type.getType(descriptor))
                    return null
                }

                override fun visitMethod(
                    access: Int,
                    name: String,
                    descriptor: String,
                    signature: String?,
                    exceptions: Array<out String>?,
                ): MethodVisitor {
                    type(Type.getMethodType(descriptor))
                    return methods
                }
            },
            ClassReader.SKIP_DEBUG or ClassReader.SKIP_FRAMES,
        )
    }
}

/** The classes of the API jars a plugin compiles against, read on demand. Close it to release the jars. */
@SculkInternal
public class ApiClasspath(jars: List<File>) : AutoCloseable {
    private val zips = jars.filter { it.isFile }.map(::ZipFile)
    private val cache = HashMap<String, ApiClass?>()

    /** The class [internalName], or null when no jar has it. */
    public fun find(internalName: String): ApiClass? = cache.getOrPut(internalName) {
        zips.firstNotNullOfOrNull { zip ->
            zip.getEntry("$internalName.class")?.let { entry -> zip.getInputStream(entry).use { read(it.readBytes()) } }
        }
    }

    override fun close() {
        zips.forEach(ZipFile::close)
    }

    private fun read(bytes: ByteArray): ApiClass {
        var name = ""
        val supertypes = ArrayList<String>()
        val methods = HashSet<String>()
        val fields = HashSet<String>()
        ClassReader(bytes).accept(
            object : ClassVisitor(Opcodes.ASM9) {
                override fun visit(
                    version: Int,
                    access: Int,
                    className: String,
                    signature: String?,
                    superName: String?,
                    interfaces: Array<out String>?,
                ) {
                    name = className
                    superName?.let(supertypes::add)
                    interfaces?.let { supertypes.addAll(it) }
                }

                // Protected members count: a plugin subclass reaches them.
                override fun visitField(access: Int, field: String, descriptor: String, signature: String?, value: Any?): FieldVisitor? {
                    if (access and (Opcodes.ACC_PUBLIC or Opcodes.ACC_PROTECTED) != 0) fields.add(field)
                    return null
                }

                override fun visitMethod(
                    access: Int,
                    method: String,
                    descriptor: String,
                    signature: String?,
                    exceptions: Array<out String>?,
                ): MethodVisitor? {
                    if (access and (Opcodes.ACC_PUBLIC or Opcodes.ACC_PROTECTED) != 0) methods.add(method + descriptor)
                    return null
                }
            },
            ClassReader.SKIP_CODE or ClassReader.SKIP_DEBUG or ClassReader.SKIP_FRAMES,
        )
        return ApiClass(name, supertypes, methods, fields)
    }
}
