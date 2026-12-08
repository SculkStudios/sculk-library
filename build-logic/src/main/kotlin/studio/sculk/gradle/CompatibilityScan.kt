package studio.sculk.gradle

import groovy.json.JsonOutput
import org.gradle.api.DefaultTask
import org.gradle.api.GradleException
import org.gradle.api.file.ConfigurableFileCollection
import org.gradle.api.file.RegularFileProperty
import org.gradle.api.provider.ListProperty
import org.gradle.api.provider.MapProperty
import org.gradle.api.provider.Property
import org.gradle.api.tasks.CacheableTask
import org.gradle.api.tasks.Input
import org.gradle.api.tasks.InputFiles
import org.gradle.api.tasks.Optional
import org.gradle.api.tasks.OutputFile
import org.gradle.api.tasks.PathSensitive
import org.gradle.api.tasks.PathSensitivity
import org.gradle.api.tasks.TaskAction
import org.objectweb.asm.AnnotationVisitor
import org.objectweb.asm.ClassReader
import org.objectweb.asm.ClassVisitor
import org.objectweb.asm.FieldVisitor
import org.objectweb.asm.MethodVisitor
import org.objectweb.asm.Opcodes
import java.io.File
import java.util.zip.ZipFile

/**
 * Scans one `paper-api` jar per anchor and writes every public class whose presence, kind or
 * experimental status is not the same on all anchors, and for the classes in [memberProbes], every
 * public method and field that differs. Anything identical everywhere is omitted: it needs no
 * capability. Each anchor also lists the version of each of [LIBRARIES] it ships.
 *
 * `ApiStatus` annotations have class retention, so bytecode is the only place they can be read.
 */
@CacheableTask
abstract class CompatibilityScan : DefaultTask() {
    @get:Input
    abstract val anchorNames: ListProperty<String>

    @get:InputFiles
    @get:PathSensitive(PathSensitivity.NONE)
    abstract val anchorJars: ConfigurableFileCollection

    /** Classes whose members are compared one by one, such as `io.papermc.paper.command.brigadier.argument.ArgumentTypes`. */
    @get:Input
    abstract val memberProbes: ListProperty<String>

    /** Per anchor, the version of each of [LIBRARIES] its `paper-api` depends on. */
    @get:Input
    abstract val libraries: MapProperty<String, Map<String, String>>

    /** The Adventure version shared modules compile against; it must be what the oldest anchor ships. */
    @get:Input
    abstract val expectedFloorAdventure: Property<String>

    @get:OutputFile
    abstract val output: RegularFileProperty

    /**
     * The index the Sculk author tooling ships (`sculk-tooling-core`): every public class, and every public
     * member of any class, whose presence differs from its class's or that is experimental on some anchor.
     */
    @get:OutputFile
    @get:Optional
    abstract val index: RegularFileProperty

    @TaskAction
    fun scan() {
        val names = anchorNames.get()
        val jars = anchorJars.files.toList()
        if (names.size != jars.size) throw GradleException("Expected ${names.size} anchor jars, resolved ${jars.size}: $jars")
        val probes = memberProbes.get().toSet()
        val shipped = libraries.get()
        val floorAdventure = shipped[names.first()]?.get(ADVENTURE)
        if (floorAdventure != expectedFloorAdventure.get()) {
            throw GradleException(
                "Paper ${names.first()} ships Adventure $floorAdventure, but the catalog's adventure-floor is ${expectedFloorAdventure.get()}.",
            )
        }

        val indexFile = index.orNull?.asFile
        val scans = names.zip(jars).associate { (name, jar) -> name to scanJar(jar, probes, allMembers = indexFile != null) }
        val allClasses = scans.values.flatMap { it.keys }.toSortedSet()
        val varying = allClasses.mapNotNull { className ->
            val perAnchor = names.map { scans.getValue(it)[className]?.withoutMembers() }
            if (perAnchor.distinct().size == 1) return@mapNotNull null
            className to mapOf(
                "present" to names.filterIndexed { i, _ -> perAnchor[i] != null },
                "kind" to names.zip(perAnchor).mapNotNull { (n, c) -> c?.let { n to it.kind } }.toMap().collapse(),
                "experimental" to names.filterIndexed { i, _ -> perAnchor[i]?.experimental == true },
                "deprecated" to names.filterIndexed { i, _ -> perAnchor[i]?.deprecated == true },
            )
        }.toMap()
        val members = probes.sorted().associateWith { probe -> varyingMembers(names) { scans.getValue(it)[probe]?.members.orEmpty() } }
        indexFile?.apply { parentFile.mkdirs() }?.writeText(indexText(names, scans, allClasses))
        val missingProbes = probes.filter { probe -> scans.values.none { probe in it } }
        if (missingProbes.isNotEmpty()) throw GradleException("Probe classes exist on no anchor: $missingProbes")

        val document = mapOf(
            "schema" to 3,
            "anchors" to names.map { name ->
                mapOf("minecraft" to name, "classes" to scans.getValue(name).size, "libraries" to shipped[name].orEmpty().toSortedMap())
            },
            "classes" to varying,
            "members" to members.filterValues { it.isNotEmpty() },
        )
        output.get().asFile.apply { parentFile.mkdirs() }.writeText(JsonOutput.prettyPrint(JsonOutput.toJson(document)) + "\n")
        logger.lifecycle(
            "Compatibility scan: ${allClasses.size} classes across ${names.size} anchors, ${varying.size} vary; " +
                "${members.values.sumOf { it.size }} members of ${probes.size} probed classes vary",
        )
        names.forEach { name ->
            logger.lifecycle("  $name ships " + LIBRARIES.joinToString(", ") { "${it.substringAfter(':')} ${shipped[name]?.get(it) ?: "none"}" })
        }
    }

    companion object {
        const val ADVENTURE: String = "net.kyori:adventure-api"

        /** The libraries whose version per anchor Sculk's compatibility depends on. */
        val LIBRARIES: List<String> = listOf(ADVENTURE, "com.mojang:brigadier", "org.jspecify:jspecify")
    }

    private fun varyingMembers(names: List<String>, membersOf: (String) -> Map<String, MemberFacts>): Map<String, Any> {
        val perAnchor = names.associateWith(membersOf)
        return perAnchor.values.flatMap { it.keys }.toSortedSet().mapNotNull { member ->
            val facts = names.map { perAnchor.getValue(it)[member] }
            if (facts.distinct().size == 1) return@mapNotNull null
            member to mapOf(
                "present" to names.filterIndexed { i, _ -> facts[i] != null },
                "experimental" to names.filterIndexed { i, _ -> facts[i]?.experimental == true },
                "deprecated" to names.filterIndexed { i, _ -> facts[i]?.deprecated == true },
            )
        }.toMap()
    }

    // Bit strings run in anchor order; a member row is written only when it differs from its class's row,
    // so a class added on one anchor costs one line, not one per member.
    private fun indexText(names: List<String>, scans: Map<String, Map<String, ClassFacts>>, classes: Set<String>): String = buildString {
        append("# Sculk Paper API index, schema 1: public classes and members not on every anchor, or experimental on one.\n")
        append("anchors\t").append(names.joinToString("\t")).append('\n')
        for (className in classes) {
            val perAnchor = names.map { scans.getValue(it)[className] }
            val present = perAnchor.joinToString("") { if (it != null) "1" else "0" }
            val experimental = perAnchor.joinToString("") { if (it?.experimental == true) "1" else "0" }
            val internal = className.replace('.', '/')
            if ('0' in present || '1' in experimental) append("C\t$internal\t$present\t$experimental\n")
            val memberKeys = perAnchor.flatMap { it?.members?.keys.orEmpty() }.toSortedSet()
            for (member in memberKeys) {
                val facts = perAnchor.map { it?.members?.get(member) }
                val memberPresent = facts.joinToString("") { if (it != null) "1" else "0" }
                val memberExperimental = facts.joinToString("") { if (it?.experimental == true) "1" else "0" }
                if (memberPresent == present && '1' !in memberExperimental) continue
                val row = if ('(' in member) "M\t$internal\t${member.substringBefore('(')}\t(${member.substringAfter('(')}" else "F\t$internal\t$member\t-"
                append("$row\t$memberPresent\t$memberExperimental\n")
            }
        }
    }

    private fun Map<String, String>.collapse(): Any = if (values.distinct().size == 1) values.first() else this

    private data class MemberFacts(val experimental: Boolean, val deprecated: Boolean)

    private data class ClassFacts(val kind: String, val experimental: Boolean, val deprecated: Boolean, val members: Map<String, MemberFacts>) {
        fun withoutMembers(): ClassFacts = copy(members = emptyMap())
    }

    private fun scanJar(jar: File, probes: Set<String>, allMembers: Boolean): Map<String, ClassFacts> = ZipFile(jar).use { zip ->
        zip.entries().asSequence()
            .filter { it.name.endsWith(".class") && !it.name.endsWith("module-info.class") && !it.name.endsWith("package-info.class") }
            .mapNotNull { entry -> zip.getInputStream(entry).use { readFacts(ClassReader(it), probes, allMembers) } }
            .toMap()
    }

    private fun readFacts(reader: ClassReader, probes: Set<String>, allMembers: Boolean): Pair<String, ClassFacts>? {
        var facts: ClassFacts? = null
        var name = ""
        reader.accept(
            object : ClassVisitor(Opcodes.ASM9) {
                var access = 0
                val status = Status()
                val members = HashMap<String, MemberFacts>()
                val probed get() = allMembers || name in probes

                override fun visit(version: Int, access: Int, className: String, signature: String?, superName: String?, interfaces: Array<out String>?) {
                    this.access = access
                    name = className.replace('/', '.')
                }

                override fun visitAnnotation(descriptor: String, visible: Boolean): AnnotationVisitor? {
                    status.read(descriptor)
                    return null
                }

                override fun visitMethod(access: Int, methodName: String, descriptor: String, signature: String?, exceptions: Array<out String>?): MethodVisitor? {
                    if (!probed || !isPublicApi(access)) return null
                    val memberStatus = Status(deprecated = access and Opcodes.ACC_DEPRECATED != 0)
                    return object : MethodVisitor(Opcodes.ASM9) {
                        override fun visitAnnotation(annotation: String, visible: Boolean): AnnotationVisitor? {
                            memberStatus.read(annotation)
                            return null
                        }

                        override fun visitEnd() {
                            members["$methodName$descriptor"] = memberStatus.facts()
                        }
                    }
                }

                override fun visitField(access: Int, fieldName: String, descriptor: String, signature: String?, value: Any?): FieldVisitor? {
                    if (!probed || !isPublicApi(access)) return null
                    val memberStatus = Status(deprecated = access and Opcodes.ACC_DEPRECATED != 0)
                    return object : FieldVisitor(Opcodes.ASM9) {
                        override fun visitAnnotation(annotation: String, visible: Boolean): AnnotationVisitor? {
                            memberStatus.read(annotation)
                            return null
                        }

                        override fun visitEnd() {
                            members[fieldName] = memberStatus.facts()
                        }
                    }
                }

                override fun visitEnd() {
                    if (!isPublicApi(access)) return
                    val kind = when {
                        access and Opcodes.ACC_ANNOTATION != 0 -> "annotation"
                        access and Opcodes.ACC_ENUM != 0 -> "enum"
                        access and Opcodes.ACC_INTERFACE != 0 -> "interface"
                        else -> "class"
                    }
                    facts = ClassFacts(kind, status.experimental, status.deprecated || access and Opcodes.ACC_DEPRECATED != 0, members.toMap())
                }
            },
            ClassReader.SKIP_CODE or ClassReader.SKIP_DEBUG or ClassReader.SKIP_FRAMES,
        )
        return facts?.let { name to it }
    }

    private fun isPublicApi(access: Int): Boolean = access and Opcodes.ACC_PUBLIC != 0 && access and Opcodes.ACC_SYNTHETIC == 0

    private class Status(var experimental: Boolean = false, var deprecated: Boolean = false) {
        fun read(descriptor: String) {
            when (descriptor) {
                "Lorg/jetbrains/annotations/ApiStatus\$Experimental;" -> experimental = true
                "Ljava/lang/Deprecated;" -> deprecated = true
            }
        }

        fun facts(): MemberFacts = MemberFacts(experimental, deprecated)
    }
}
