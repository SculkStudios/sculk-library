package studio.sculk.tooling.init

/**
 * The generator's template language, kept small enough that another renderer (the docs site) can read the same
 * files: `{{key}}` inserts a value, and a line holding only `{{#if key}}` or `{{#unless key}}` keeps or drops the
 * lines up to its `{{/if}}` or `{{/unless}}`. Values are validated before rendering, so nothing is escaped.
 */
internal object Templates {
    private val PLACEHOLDER = Regex("""\{\{([a-zA-Z]+)}}""")
    private val OPEN = Regex("""^\s*\{\{#(if|unless) ([a-zA-Z]+)}}\s*$""")
    private val CLOSE = Regex("""^\s*\{\{/(if|unless)}}\s*$""")

    fun load(name: String): String {
        val path = "/studio/sculk/tooling/init/templates/$name"
        val stream = Templates::class.java.getResourceAsStream(path) ?: error("The template $path is missing from sculk-tooling-core.")
        return stream.use { it.readBytes().toString(Charsets.UTF_8) }.replace("\r\n", "\n")
    }

    /** Renders [template]; a placeholder or condition without a value is a template bug and throws. */
    fun render(template: String, values: Map<String, String>, flags: Map<String, Boolean>): String {
        val kept = mutableListOf<String>()
        val stack = ArrayDeque<Boolean>()
        template.lines().forEach { line ->
            val open = OPEN.matchEntire(line)
            when {
                open != null -> {
                    val (kind, key) = open.destructured
                    val flag = flags[key] ?: error("The template condition '$key' has no value.")
                    stack.addLast(if (kind == "if") flag else !flag)
                }

                CLOSE.matches(line) -> {
                    check(stack.isNotEmpty()) { "A template closes a condition it never opened." }
                    stack.removeLast()
                }

                stack.all { it } -> kept += PLACEHOLDER.replace(line) { match ->
                    values[match.groupValues[1]] ?: error("The template placeholder '${match.groupValues[1]}' has no value.")
                }
            }
        }
        check(stack.isEmpty()) { "A template leaves a condition open." }
        return kept.joinToString("\n")
    }
}
