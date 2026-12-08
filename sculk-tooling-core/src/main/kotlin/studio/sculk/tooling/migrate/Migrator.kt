package studio.sculk.tooling.migrate

import studio.sculk.annotation.SculkInternal

/** Something Migrate could not rewrite safely, at a 1-based [line] of [path]. */
@SculkInternal
public data class MigrationNote(val path: String, val line: Int, val message: String)

/** What Migrate did, or would do, to one file. */
@SculkInternal
public class FileMigration(
    public val path: String,
    public val original: String,
    public val rewritten: String,
    /** One line per rewrite, such as `import studio.sculk.platform.SculkPlugin -> studio.sculk.paper.SculkPaperPlugin`. */
    public val edits: List<String>,
    public val notes: List<MigrationNote>,
) {
    public val changed: Boolean get() = original != rewritten

    override fun toString(): String = "FileMigration($path, ${edits.size} edits, ${notes.size} notes)"
}

/** Every file Migrate looked at that it changed or has notes for. */
@SculkInternal
public class MigrationReport(public val files: List<FileMigration>, public val applied: Boolean) {
    public val edits: Int get() = files.sumOf { it.edits.size }

    public val notes: Int get() = files.sumOf { it.notes.size }

    /** The report: rewrites per file, then what needs a person, file and line. */
    public fun toText(): String = buildString {
        val verb = if (applied) "rewrote" else "would rewrite"
        append("Sculk Migrate: $verb ${files.count { it.changed }} files ($edits edits); $notes places need a person\n")
        if (!applied && edits > 0) append("  dry run: run sculkMigrate --apply to write these changes\n")
        files.filter { it.changed }.forEach { file ->
            append("  ${file.path}\n")
            file.edits.forEach { append("    $it\n") }
        }
        if (notes > 0) append("Needs a person:\n")
        files.flatMap { it.notes }.forEach { append("  ${it.path}:${it.line}: ${it.message}\n") }
        if (files.isEmpty()) append("  no Sculk 5 usage found\n")
    }
}

/**
 * Rewrites Sculk 5 usages to Sculk 6, only where the rewrite is mechanical: artifact coordinates and catalog
 * versions in build files, and imports of classes whose 6 name is known ([MigrationTable]). Everything else
 * that mentions a 5.x symbol becomes a [MigrationNote]. Running it twice changes nothing the second time.
 */
@SculkInternal
public object Migrator {
    private val COORDINATE =
        Regex("""com\.github\.SculkStudios(?:\.sculk-library|:sculk-library)?:(sculk-[a-z-]+)(?::([A-Za-z0-9._+-]+))?""")
    private val IMPORT = Regex("""^(\s*import\s+(?:static\s+)?)(studio\.sculk(?:\.[A-Za-z_]\w*)*)(\.\*)?(\s+as\s+\w+)?(\s*;?\s*)$""")
    private val CATALOG_VERSION = Regex("""^(\s*sculk[\w-]*\s*=\s*")(5\.\d[^"]*)(".*)$""")

    /** Whether [path] is a source file Migrate rewrites imports in. */
    public fun isSource(path: String): Boolean = path.endsWith(".kt") || path.endsWith(".java")

    /** Whether [path] is a build file Migrate rewrites coordinates in. */
    public fun isBuildFile(path: String): Boolean =
        path.endsWith(".gradle.kts") || path.endsWith(".gradle") || path.endsWith(".versions.toml") || path.endsWith("pom.xml")

    /** [text], a Kotlin or Java source at [path], with 5.x imports rewritten. */
    public fun migrateSource(path: String, text: String): FileMigration {
        val edits = ArrayList<String>()
        val notes = ArrayList<MigrationNote>()
        val lines = text.split('\n').toMutableList()
        val renames = HashMap<String, String>()
        val seenImports = HashSet<String>()
        val drop = HashSet<Int>()
        lines.forEachIndexed { index, line ->
            val match = IMPORT.matchEntire(line.removeSuffix("\r")) ?: return@forEachIndexed
            val (prefix, name, star, alias, suffix) = match.destructured
            val wildcard = star.isNotEmpty()
            val move = if (wildcard) MigrationTable.PACKAGES[name] else MigrationTable.TYPES[name]
            val packageName = if (wildcard) name else name.substringBeforeLast('.')
            val target = move?.to ?: name
            if (move == null && packageName in MigrationTable.REMOVED_PACKAGES) {
                notes += MigrationNote(path, index + 1, "$name$star is Sculk 5 API with no 6 class of that name; $GUIDE_HINT")
            }
            move?.note?.let { notes += MigrationNote(path, index + 1, "$name: $it") }
            if (target != name) {
                val simpleOld = name.substringAfterLast('.')
                val simpleNew = target.substringAfterLast('.')
                if (!wildcard && alias.isEmpty() && simpleOld != simpleNew) renames[simpleOld] = simpleNew
                edits += "import $name$star -> $target$star"
            }
            val rewritten = "$prefix$target$star$alias$suffix" + if (line.endsWith("\r")) "\r" else ""
            // Two 5.x packages can fold into one 6 package; keep the first import of it.
            if (!seenImports.add("$target$star$alias")) drop += index else lines[index] = rewritten
        }
        if (renames.isNotEmpty()) {
            lines.indices.filter { it !in drop && !IMPORT.matches(lines[it].removeSuffix("\r")) }.forEach { index ->
                var line = lines[index]
                renames.forEach { (old, new) -> line = line.replace(Regex("""\b$old\b"""), new) }
                if (line != lines[index]) {
                    lines[index] = line
                }
            }
            renames.forEach { (old, new) -> edits += "$old -> $new" }
        }
        val usesSculk = seenImports.any { it.startsWith("studio.sculk") } || text.contains("studio.sculk.")
        if (usesSculk) notes += usageNotes(path, lines)
        val rewritten = lines.filterIndexed { index, _ -> index !in drop }.joinToString("\n")
        return FileMigration(path, text, rewritten, edits, notes.sortedBy { it.line })
    }

    /** [text], a build file at [path], with Sculk 5 coordinates and catalog versions moved to [sculkVersion]. */
    public fun migrateBuildFile(path: String, text: String, sculkVersion: String): FileMigration {
        val edits = ArrayList<String>()
        val notes = ArrayList<MigrationNote>()
        val lines = text.split('\n').mapIndexed { index, line ->
            val number = index + 1
            var result = COORDINATE.replace(line) { match ->
                val module = match.groupValues[1]
                val version = match.groupValues[2]
                val move = MigrationTable.MODULES[module]
                when {
                    move == null -> {
                        notes += MigrationNote(path, number, "$module is not a Sculk 5.2 artifact Migrate knows")
                        match.value
                    }

                    move.to == null -> {
                        notes += MigrationNote(path, number, "$module: ${move.note}")
                        match.value
                    }

                    else -> {
                        move.note?.let { notes += MigrationNote(path, number, "${move.to}: $it") }
                        val replacement = "${MigrationTable.GROUP_6}:${move.to}" + if (version.isNotEmpty()) ":$sculkVersion" else ""
                        edits += "${match.value} -> $replacement"
                        replacement
                    }
                }
            }
            if (path.endsWith(".versions.toml")) {
                CATALOG_VERSION.matchEntire(result.removeSuffix("\r"))?.let { match ->
                    val (head, old, tail) = match.destructured
                    edits += "${head.trim().substringBefore('=').trim()} $old -> $sculkVersion"
                    result = head + sculkVersion + tail + if (result.endsWith("\r")) "\r" else ""
                }
            }
            if (result.contains(MigrationTable.GROUP_5) && notes.none { it.line == number }) {
                notes += MigrationNote(path, number, "a Sculk 5 reference Migrate cannot rewrite: ${line.trim()}")
            }
            if (MigrationTable.JITPACK.pattern.containsMatchIn(line)) notes += MigrationNote(path, number, MigrationTable.JITPACK.note)
            result
        }
        return FileMigration(path, text, lines.joinToString("\n"), edits, notes.sortedBy { it.line })
    }

    private fun usageNotes(path: String, lines: List<String>): List<MigrationNote> = lines.flatMapIndexed { index, line ->
        if (IMPORT.matches(line.removeSuffix("\r"))) return@flatMapIndexed emptyList()
        MigrationTable.USAGES.filter { it.pattern.containsMatchIn(line) }.map { MigrationNote(path, index + 1, it.note) }
    }

    private const val GUIDE_HINT = "find its replacement in MIGRATION_5_TO_6.md"
}
