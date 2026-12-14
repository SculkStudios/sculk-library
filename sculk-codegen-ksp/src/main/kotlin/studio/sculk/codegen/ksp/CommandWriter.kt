package studio.sculk.codegen.ksp

/** Writes the `command { }` call a [CommandModel] stands for, as an author would write it with the DSL. */
internal class CommandWriter(private val model: CommandModel) {
    private val out = StringBuilder()
    private val imports = sortedSetOf<String>()

    /** The body of the generated file after its package line, imports first. */
    fun write(): String {
        val handlerType = model.declaration.qualified()
        val labels = (listOf(model.name) + model.aliases).joinToString(", ", transform = ::literal)
        line(0, "/** The command `/${model.name}` [$handlerType] declares, as `command(${literal(model.name)}) { }` would build it. */")
        line(0, "internal fun sculkCommand(handler: $handlerType): studio.sculk.command.CommandSpec =")
        line(1, "studio.sculk.command.command($labels) {")
        block(model.root, 2, top = true)
        line(1, "}")
        collectImports(model.root)
        val header = imports.joinToString("") { "import $it\n" }
        return (if (header.isEmpty()) "" else "$header\n") + out
    }

    private fun collectImports(literal: LiteralModel) {
        literal.handlers.flatMap(HandlerModel::arguments).mapNotNullTo(imports, ArgumentModel::import)
        literal.children.values.forEach(::collectImports)
    }

    private fun block(literal: LiteralModel, indent: Int, top: Boolean) {
        literal.description?.let { line(indent, "description = ${literal(it.value)}") }
        literal.permission?.let { line(indent, "permission = ${literal(it.value)}") }
        literal.cooldown?.value?.let { value ->
            val bypass = value.second.takeIf(String::isNotEmpty)?.let { ", bypass = ${literal(it)}" }.orEmpty()
            line(indent, "cooldown(kotlin.time.Duration.parse(${literal(value.first)})$bypass)")
        }
        if (top && model.help) line(indent, "help()")
        executors(literal, 0, indent)
        literal.chain.forEachIndexed { index, argument ->
            val optional = if (argument.optional) ".optional()" else ""
            val described = argument.description?.let { ".describe(${literal(it)})" }.orEmpty()
            line(indent, "val argument$index = ${argument.declaration}$optional$described")
            executors(literal, index + 1, indent)
        }
        literal.children.values.forEach { child ->
            val words = (listOf(child.word) + child.aliases?.value.orEmpty()).joinToString(", ", transform = ::literal)
            line(indent, "literal($words) {")
            block(child, indent + 1, top = false)
            line(indent, "}")
        }
    }

    /** The bodies of the functions that end after [count] arguments, after the flags they share. */
    private fun executors(literal: LiteralModel, count: Int, indent: Int) {
        val handlers = literal.handlers.filter { it.positional.size == count }
        handlers.firstOrNull()?.flags?.forEach { flag -> line(indent, "val ${flagVariable(flag)} = ${flag.declaration}") }
        handlers.forEach { handler ->
            val values = handler.arguments.map { argument ->
                if (argument.flag) "this[${flagVariable(argument)}]" else "this[argument${handler.positional.indexOf(argument)}]"
            }
            val parameters = (if (handler.takesContext) listOf("this") else emptyList()) + values
            line(indent, "${handler.sender.block} { handler.${escape(handler.name)}(${parameters.joinToString(", ")}) }")
        }
    }

    private fun flagVariable(flag: ArgumentModel): String = "flag" + flag.name.split('-', '_').joinToString("") { part ->
        part.replaceFirstChar(Char::uppercaseChar)
    }

    private fun line(indent: Int, text: String) {
        repeat(indent) { out.append("    ") }
        out.append(text).append('\n')
    }
}

private val KEYWORDS = setOf(
    "as", "break", "class", "continue", "do", "else", "false", "for", "fun", "if", "in", "interface", "is", "null",
    "object", "package", "return", "super", "this", "throw", "true", "try", "typealias", "typeof", "val", "var", "when", "while",
)

/** A function name as Kotlin source may call it. */
internal fun escape(name: String): String = if (name in KEYWORDS || !name.all { it.isLetterOrDigit() || it == '_' }) "`$name`" else name
