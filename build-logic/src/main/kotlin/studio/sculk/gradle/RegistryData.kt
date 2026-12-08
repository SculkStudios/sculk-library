package studio.sculk.gradle

import org.gradle.api.DefaultTask
import org.gradle.api.GradleException
import org.gradle.api.file.ConfigurableFileCollection
import org.gradle.api.file.DirectoryProperty
import org.gradle.api.file.RegularFileProperty
import org.gradle.api.provider.ListProperty
import org.gradle.api.provider.Property
import org.gradle.api.tasks.Input
import org.gradle.api.tasks.InputFile
import org.gradle.api.tasks.InputFiles
import org.gradle.api.tasks.Internal
import org.gradle.api.tasks.PathSensitive
import org.gradle.api.tasks.PathSensitivity
import org.gradle.api.tasks.TaskAction
import org.objectweb.asm.ClassReader
import org.objectweb.asm.ClassVisitor
import org.objectweb.asm.MethodVisitor
import org.objectweb.asm.Opcodes
import java.io.File
import java.util.Locale

/**
 * Generates `sculk-registry`'s `legacy-names.txt` and `availability.txt` from what each Paper anchor
 * reported in the boot suite, and either writes them ([write]) or fails when the committed copies
 * differ, so the tables are data and never edited by hand.
 *
 * - Legacy names come from `FieldRename`, the table each Paper server uses to run plugins built
 *   against old Bukkit constants (`INCREASE_DAMAGE` is `STRENGTH`). Its static initialiser is a list
 *   of `change(old, new)` calls per data set; the new constant is matched to a key of the anchor's
 *   registry by its constant form. An old name that is still a key on every anchor is left out.
 * - Availability lists every key some anchor lacks, with the first and last anchor that has it.
 */
abstract class RegistryData : DefaultTask() {
    /** One label per anchor, oldest first, in the order of [dumps] and [fieldRenames]. */
    @get:Input
    abstract val labels: ListProperty<String>

    /** Each anchor's `registry key` lines. */
    @get:InputFiles
    @get:PathSensitive(PathSensitivity.NONE)
    abstract val dumps: ConfigurableFileCollection

    /** Each anchor's `FieldRename.class`, as the boot plugin copied it out of the server. */
    @get:InputFiles
    @get:PathSensitive(PathSensitivity.NONE)
    abstract val fieldRenames: ConfigurableFileCollection

    /** `sculk-registry`'s `aliases.txt`: a legacy target an anchor lacks must be covered by a rename or removal there. */
    @get:InputFile
    @get:PathSensitive(PathSensitivity.NONE)
    abstract val aliases: RegularFileProperty

    /** `sculk-registry`'s resource directory holding the committed tables. */
    @get:Internal
    abstract val tables: DirectoryProperty

    /** Write the tables instead of comparing them. */
    @get:Input
    abstract val write: Property<Boolean>

    init {
        outputs.upToDateWhen { false }
    }

    @TaskAction
    fun run() {
        val names = labels.get()
        val dumpFiles = dumps.files.toList()
        val classFiles = fieldRenames.files.toList()
        if (dumpFiles.size != names.size || classFiles.size != names.size) {
            throw GradleException("${names.size} anchors, ${dumpFiles.size} registry dumps and ${classFiles.size} FieldRename copies.")
        }
        val anchors = names.indices.map { index ->
            val dump = dumpFiles[index]
            val renames = classFiles[index]
            if (!dump.isFile || !renames.isFile) throw GradleException("${names[index]} wrote no registry data; run verifyBoot first.")
            Anchor(names[index], readDump(dump), readFieldRename(renames.readBytes()))
        }
        val generated = mapOf(LEGACY to legacyNames(anchors), AVAILABILITY to availability(anchors))
        val directory = tables.get().asFile
        if (write.get()) {
            generated.forEach { (file, text) -> File(directory, file).writeText(text) }
            return
        }
        val stale = generated.filter { (file, text) -> File(directory, file).takeIf(File::isFile)?.readText()?.replace("\r\n", "\n") != text }.keys
        if (stale.isNotEmpty()) {
            throw GradleException(
                "${stale.joinToString()} in ${directory.path} differ from what the anchors report. " +
                    "Run ./gradlew :integration-tests:boot:updateRegistryData after verifyBoot and commit the result.",
            )
        }
    }

    private class Anchor(val label: String, val keys: Map<String, Set<String>>, val renames: Map<String, List<Pair<String, String>>>)

    private fun readDump(file: File): Map<String, Set<String>> = file.readLines()
        .filter { it.isNotBlank() }
        .map { line -> line.split(' ', limit = 2).let { it[0] to it[1] } }
        .groupBy({ it.first }, { it.second })
        .mapValues { it.value.toSet() }

    private fun legacyNames(anchors: List<Anchor>): String {
        val unknown = anchors.flatMap { it.renames.keys }.toSet() - DATA_SETS.keys - IGNORED
        if (unknown.isNotEmpty()) {
            throw GradleException("FieldRename has data sets this build does not map to a registry: $unknown. Add each to RegistryData.DATA_SETS or IGNORED.")
        }
        val lines = sortedMapOf<String, String>()
        val conflicts = mutableListOf<String>()
        DATA_SETS.forEach { (set, registry) ->
            val everywhere = anchors.map { anchor -> anchor.keys[registry].orEmpty().map { constant(it.substringAfter(':')) }.toSet() }.reduce { a, b -> a intersect b }
            anchors.forEach { anchor ->
                val keys = anchor.keys[registry].orEmpty()
                anchor.renames[set].orEmpty().forEach rename@{ (old, new) ->
                    val from = constant(old)
                    if (from in everywhere || from == constant(new)) return@rename
                    val target = keys.filter { constant(it.substringAfter(':')) == constant(new) }.singleOrNull()
                        ?: anchors.asReversed().firstNotNullOfOrNull { other ->
                            other.keys[registry].orEmpty().filter { constant(it.substringAfter(':')) == constant(new) }.singleOrNull()
                        }
                        ?: throw GradleException("${anchor.label} renames $set $old to $new, which no anchor's $registry has.")
                    val line = "${short(registry)} $from -> ${short(target)}"
                    val id = "${short(registry)} $from"
                    val earlier = lines[id]
                    if (earlier != null && earlier != line) conflicts += "$earlier / $line" else lines[id] = line
                }
            }
        }
        if (conflicts.isNotEmpty()) throw GradleException("FieldRename maps one old name to two keys across anchors:\n${conflicts.joinToString("\n")}")
        val aliased = aliases.get().asFile.readLines()
            .map { it.substringBefore('#').trim() }
            .filter { it.isNotEmpty() }
            .flatMap { line -> line.split(WHITESPACE).let { parts -> (listOf(parts[1]) + parts.drop(3)).map { full(parts[0]) to full(it) } } }
            .toSet()
        val uncovered = lines.values.flatMap { line ->
            val parts = line.split(' ')
            val registry = full(parts[0])
            val target = full(parts[3])
            anchors.filter { target !in it.keys[registry].orEmpty() && (registry to target) !in aliased }.map { "${it.label}: $line" }
        }
        if (uncovered.isNotEmpty()) {
            throw GradleException("Legacy names lead to keys an anchor lacks, with no line in aliases.txt:\n${uncovered.joinToString("\n")}")
        }
        return HEADER_LEGACY + lines.values.joinToString("\n", postfix = "\n")
    }

    private fun availability(anchors: List<Anchor>): String {
        val registries = anchors.flatMap { it.keys.keys }.toSortedSet()
        val lines = registries.flatMap { registry ->
            anchors.flatMap { it.keys[registry].orEmpty() }.toSortedSet().mapNotNull { key ->
                val present = anchors.map { key in it.keys[registry].orEmpty() }
                if (present.all { it }) return@mapNotNull null
                val since = anchors[present.indexOf(true)].label
                val until = present.lastIndexOf(true).let { if (it == anchors.lastIndex) "-" else anchors[it].label }
                "${short(registry)} ${short(key)} $since $until"
            }
        }
        return HEADER_AVAILABILITY + "# Anchors: ${anchors.joinToString { it.label }}\n" + lines.joinToString("\n", postfix = "\n")
    }

    // The data sets of FieldRename's static initialiser: each run of change(old, new) calls ends in a putstatic.
    private fun readFieldRename(bytes: ByteArray): Map<String, List<Pair<String, String>>> {
        val sets = linkedMapOf<String, List<Pair<String, String>>>()
        ClassReader(bytes).accept(
            object : ClassVisitor(Opcodes.ASM9) {
                override fun visitMethod(access: Int, name: String, descriptor: String, signature: String?, exceptions: Array<out String>?): MethodVisitor? {
                    if (name != "<clinit>") return null
                    return object : MethodVisitor(Opcodes.ASM9) {
                        private val strings = ArrayList<String>()
                        private var pairs = ArrayList<Pair<String, String>>()

                        override fun visitLdcInsn(value: Any?) {
                            if (value is String) strings += value
                        }

                        override fun visitMethodInsn(opcode: Int, owner: String, name: String, descriptor: String, isInterface: Boolean) {
                            if (name == "change" && owner.endsWith("FieldRenameData\$Builder") && strings.size >= 2) {
                                pairs += strings[strings.size - 2] to strings[strings.size - 1]
                                strings.clear()
                            }
                        }

                        override fun visitFieldInsn(opcode: Int, owner: String, name: String, descriptor: String) {
                            if (opcode == Opcodes.PUTSTATIC && name.endsWith("_DATA")) sets[name] = pairs
                            if (opcode == Opcodes.PUTSTATIC) {
                                pairs = ArrayList()
                                strings.clear()
                            }
                        }
                    }
                }
            },
            ClassReader.SKIP_DEBUG,
        )
        return sets
    }

    private fun constant(name: String): String = name.uppercase(Locale.ROOT).replace(NOT_CONSTANT, "_").trim('_')

    private fun short(key: String): String = key.removePrefix("minecraft:")

    private fun full(key: String): String = if (':' in key) key else "minecraft:$key"

    private companion object {
        const val LEGACY = "legacy-names.txt"
        const val AVAILABILITY = "availability.txt"
        val NOT_CONSTANT = Regex("[^A-Z0-9]+")
        val WHITESPACE = Regex("\\s+")

        /** FieldRename's data sets and the registry each renames entries of. */
        val DATA_SETS = mapOf(
            "PATTERN_TYPE_DATA" to "minecraft:banner_pattern",
            "ENCHANTMENT_DATA" to "minecraft:enchantment",
            "BIOME_DATA" to "minecraft:worldgen/biome",
            "ENTITY_TYPE_DATA" to "minecraft:entity_type",
            "POTION_EFFECT_TYPE_DATA" to "minecraft:mob_effect",
            "POTION_TYPE_DATA" to "minecraft:potion",
            "MUSIC_INSTRUMENT_DATA" to "minecraft:instrument",
            "PARTICLE_DATA" to "minecraft:particle_type",
            "ATTRIBUTE_DATA" to "minecraft:attribute",
            "MAP_CURSOR_TYPE_DATA" to "minecraft:map_decoration_type",
            "SOUND_DATA" to "minecraft:sound_event",
            "ITEM_TYPE_DATA" to "minecraft:item",
            "BLOCK_TYPE_DATA" to "minecraft:block",
        )

        /** Data sets of Bukkit types that are not registries: loot tables and item flags. */
        val IGNORED = setOf("LOOT_TABLES_DATA", "ITEM_FLAG_DATA")

        const val HEADER_LEGACY = "# Generated by ./gradlew :integration-tests:boot:updateRegistryData from the FieldRename table of every\n" +
            "# supported Paper server; do not edit. Old Bukkit constant names to the keys they stand for:\n" +
            "#   <registry> <OLD_NAME> -> <key>\n"

        const val HEADER_AVAILABILITY = "# Generated by ./gradlew :integration-tests:boot:updateRegistryData from the registries of every\n" +
            "# supported Paper server; do not edit. Each key some anchor lacks, with the first and last anchor\n" +
            "# that has it ('-' when the newest does):\n" +
            "#   <registry> <key> <since> <until>\n"
    }
}
