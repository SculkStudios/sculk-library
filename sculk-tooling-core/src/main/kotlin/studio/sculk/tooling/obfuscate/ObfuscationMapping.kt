package studio.sculk.tooling.obfuscate

import studio.sculk.annotation.SculkInternal

/**
 * A ProGuard mapping file read back, to turn a stack trace from an obfuscated jar into one with the original class
 * names, method names and line numbers. A frame whose renamed method maps to several originals names them all,
 * separated by `|`.
 */
@SculkInternal
public class ObfuscationMapping private constructor(private val classes: Map<String, MappedClass>) {
    private class MappedClass(val original: String, val fileName: String?, val methods: List<MappedMethod>)

    private class MappedMethod(
        val obfuscated: String,
        val original: String,
        val obfuscatedLines: IntRange?,
        val originalStart: Int?,
        val originalEnd: Int?,
    ) {
        fun originalLine(line: Int): Int = when {
            originalStart == null -> line
            obfuscatedLines == null || originalEnd == null || originalEnd == originalStart -> originalStart
            else -> originalStart + (line - obfuscatedLines.first)
        }
    }

    /** [trace] with every frame and class name of a renamed class restored. */
    public fun deobfuscate(trace: String): String = trace.lineSequence().joinToString("\n") { line ->
        val frame = FRAME.find(line)
        if (frame == null) {
            NAME.replace(line) { classes[it.value]?.original ?: it.value }
        } else {
            val (lead, prefix, owner, method, location) = frame.destructured
            val mapped = classes[owner]
            if (mapped == null) {
                line
            } else {
                val lineNumber = location.substringAfterLast(':', "").toIntOrNull()
                val candidates = mapped.methods.filter { it.obfuscated == method }
                val inRange = candidates.filter { lineNumber != null && it.obfuscatedLines != null && lineNumber in it.obfuscatedLines }
                val chosen = inRange.ifEmpty { candidates }
                val name = chosen.map { it.original }.distinct().joinToString("|").ifEmpty { method }
                val file = mapped.fileName ?: location.substringBefore(':')
                val where = when {
                    lineNumber == null -> location
                    else -> "$file:${chosen.firstOrNull()?.originalLine(lineNumber) ?: lineNumber}"
                }
                "$lead$prefix${mapped.original}.$name($where)" + line.substring(frame.range.last + 1)
            }
        }
    }

    @SculkInternal
    public companion object {
        private val CLASS_LINE = Regex("^(\\S.*?) -> (\\S+):$")
        private val METHOD_LINE = Regex("^\\s+(?:(\\d+):(\\d+):)?\\S+ ([^\\s(]+)\\([^)]*\\)(?::(\\d+)(?::(\\d+))?)? -> (\\S+)$")
        private val FILE_NAME = Regex("\"fileName\"\\s*:\\s*\"([^\"]+)\"")
        private val FRAME = Regex("^(\\s*at\\s+)(\\S*/)?([^\\s/(]+)\\.([^\\s.(]+)\\(([^)]*)\\)")
        private val NAME = Regex("[A-Za-z_$][\\w$]*(?:\\.[A-Za-z_$][\\w$]*)+")

        /** Reads ProGuard's mapping [text]; lines it does not recognise are skipped. */
        public fun parse(text: String): ObfuscationMapping {
            val classes = mutableMapOf<String, MappedClass>()
            var original: String? = null
            var obfuscated: String? = null
            var fileName: String? = null
            val methods = mutableListOf<MappedMethod>()
            fun flush() {
                val from = original ?: return
                val to = obfuscated ?: return
                classes[to] = MappedClass(from, fileName, methods.toList())
            }
            text.lineSequence().forEach { line ->
                val classLine = CLASS_LINE.find(line)
                when {
                    classLine != null -> {
                        flush()
                        original = classLine.groupValues[1]
                        obfuscated = classLine.groupValues[2]
                        fileName = null
                        methods.clear()
                    }

                    line.trimStart().startsWith("#") -> FILE_NAME.find(line)?.let { fileName = it.groupValues[1] }

                    else -> METHOD_LINE.find(line)?.let { match ->
                        val (start, end, name, originalStart, originalEnd, renamed) = match.destructured
                        methods += MappedMethod(
                            obfuscated = renamed,
                            original = name,
                            obfuscatedLines = start.toIntOrNull()?.let { first -> first..(end.toIntOrNull() ?: first) },
                            originalStart = originalStart.toIntOrNull(),
                            originalEnd = originalEnd.toIntOrNull(),
                        )
                    }
                }
            }
            flush()
            return ObfuscationMapping(classes)
        }
    }
}
