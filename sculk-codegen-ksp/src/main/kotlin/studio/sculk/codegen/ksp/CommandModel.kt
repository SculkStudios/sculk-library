package studio.sculk.codegen.ksp

import com.google.devtools.ksp.symbol.ClassKind
import com.google.devtools.ksp.symbol.KSClassDeclaration
import com.google.devtools.ksp.symbol.KSFunctionDeclaration
import com.google.devtools.ksp.symbol.KSNode
import kotlin.time.Duration

/** Which senders a function runs for, and the DSL block that registers it. */
internal enum class Sender(val block: String, val context: String?) {
    ANY("executes", Names.COMMAND_CONTEXT),
    PLAYER("player", Names.PLAYER_CONTEXT),
    ENTITY("entity", Names.ENTITY_CONTEXT),
}

internal class HandlerModel(
    val function: KSFunctionDeclaration,
    val sender: Sender,
    val takesContext: Boolean,
    val arguments: List<ArgumentModel>,
) {
    val name: String get() = function.simpleName.asString()
    val positional: List<ArgumentModel> = arguments.filterNot(ArgumentModel::flag)
    val flags: List<ArgumentModel> = arguments.filter(ArgumentModel::flag)
}

/** A setting a block holds once, with the declaration that set it, so a conflict names both. */
internal class Setting<T>(val value: T, val node: KSNode, val owner: String)

/** One word of the command and what is declared after it: the `command` or `literal` block it compiles to. */
internal class LiteralModel(val word: String) {
    var aliases: Setting<List<String>>? = null
    var description: Setting<String>? = null
    var permission: Setting<String>? = null
    var cooldown: Setting<Pair<String, String>>? = null
    val handlers = mutableListOf<HandlerModel>()
    val children = linkedMapOf<String, LiteralModel>()

    /** The arguments after this word, merged from every function that ends here. */
    val chain = mutableListOf<ArgumentModel>()
}

internal class CommandModel(val declaration: KSClassDeclaration, val root: LiteralModel, val aliases: List<String>, val help: Boolean) {
    val name: String get() = root.word
    val isObject: Boolean get() = declaration.classKind == ClassKind.OBJECT
}

private val PERMISSION_NODE = Regex("[a-z0-9_-]+(\\.[a-z0-9_*-]+)*")

private fun checkWord(node: KSNode, owner: String, word: String) {
    if (word.isEmpty() || word.any(Char::isWhitespace) || word != word.lowercase()) {
        fail(node, "$owner: command word '$word' must be lower case with no spaces.")
    }
}

private fun checkPermission(node: KSNode, owner: String, permission: String) {
    if (!PERMISSION_NODE.matches(permission)) {
        fail(node, "$owner: permission '$permission' must be lower-case words separated by dots, such as economy.pay.")
    }
}

private fun checkCooldown(node: KSNode, owner: String, duration: String) {
    val parsed = Duration.parseOrNull(duration)
    if (parsed == null || !parsed.isPositive() || parsed.isInfinite()) {
        fail(node, "$owner: @Cooldown duration '$duration' must be a positive finite duration such as 5s or 1h 30m.")
    }
}

/**
 * Reads a `@Command` class into its tree, checking everything the DSL would otherwise throw for when
 * the plugin starts. Every problem found is reported; null when there was one.
 */
internal fun readCommand(declaration: KSClassDeclaration, options: CodegenOptions, report: (DeclarationError) -> Unit): CommandModel? {
    val owner = declaration.simpleName.asString()
    var failed = false
    fun <T> attempt(block: () -> T): T? = try {
        block()
    } catch (error: DeclarationError) {
        failed = true
        report(error)
        null
    }

    val header = attempt {
        if (declaration.classKind == ClassKind.ENUM_CLASS || declaration.classKind == ClassKind.ANNOTATION_CLASS) {
            fail(declaration, "$owner: @Command belongs on a class or an object.")
        }
        if (declaration.reachableVisibility() ==
            null
        ) {
            fail(declaration, "$owner: a @Command class must be public or internal, not private or local.")
        }
        if (declaration.typeParameters.isNotEmpty()) fail(declaration, "$owner: a @Command class cannot have type parameters.")
        val annotation = checkNotNull(declaration.annotation(Names.COMMAND))
        val name = annotation.string("name")
        val aliases = annotation.strings("aliases")
        (listOf(name) + aliases).forEach { checkWord(declaration, owner, it) }
        val repeated = (listOf(name) + aliases).groupBy { it }.filterValues { it.size > 1 }.keys
        if (repeated.isNotEmpty()) fail(declaration, "$owner: '${repeated.first()}' is given twice among '$name' and its aliases.")
        val root = LiteralModel(name)
        annotation.string("description").takeIf(String::isNotEmpty)?.let { root.description = Setting(it, declaration, owner) }
        declaration.annotation(Names.PERMISSION)?.string("node")?.let {
            checkPermission(declaration, owner, it)
            root.permission = Setting(it, declaration, owner)
        }
        if (root.permission == null && options.requirePermission) {
            fail(declaration, "$owner: every command needs @Permission, since ${CodegenOptions.REQUIRE_PERMISSION} is true.")
        }
        declaration.annotation(Names.COOLDOWN)?.let {
            checkCooldown(declaration, owner, it.string("duration"))
            root.cooldown = Setting(it.string("duration") to it.string("bypass"), declaration, owner)
        }
        CommandModel(declaration, root, aliases, annotation.boolean("help"))
    }

    val functions = declaration.declarations.filterIsInstance<KSFunctionDeclaration>()
        .filter { it.has(Names.EXECUTES) || it.has(Names.SUBCOMMAND) }
        .toList()
    if (header != null && functions.isEmpty()) {
        attempt { fail(declaration, "$owner: a @Command class needs at least one @Executes or @Subcommand function.") }
    }
    functions.forEach { function -> attempt { readHandler(function, header?.root ?: LiteralModel("")) } }
    if (header == null || failed) return null
    attempt { checkTree(header.root, "/${header.name}") }
    if (header.help) {
        attempt {
            if ("help" in
                header.root.children
            ) {
                fail(declaration, "$owner: help = true adds the subcommand 'help', which a function declares too.")
            }
        }
    }
    return header.takeUnless { failed }
}

private fun readHandler(function: KSFunctionDeclaration, root: LiteralModel) {
    val where = function.where()
    val executes = function.has(Names.EXECUTES)
    val subcommand = function.annotation(Names.SUBCOMMAND)
    if (executes && subcommand != null) fail(function, "$where: use @Executes or @Subcommand, not both.")
    if (function.reachableVisibility() ==
        null
    ) {
        fail(function, "$where: the function must be public or internal so generated code can call it.")
    }
    if (function.typeParameters.isNotEmpty()) fail(function, "$where: a command function cannot have type parameters.")
    if (function.extensionReceiver !=
        null
    ) {
        fail(function, "$where: a command function cannot be an extension; take the context as its first parameter.")
    }

    val parameters = function.parameters
    val first = parameters.firstOrNull()?.type?.resolve()
    val sender = Sender.entries.firstOrNull { first != null && !first.isError && first.declaration.qualified() == it.context }
    if (sender != null && first?.isMarkedNullable == true) fail(function, "$where: the context parameter cannot be nullable.")
    val arguments = parameters.drop(if (sender == null) 0 else 1).map { parameter ->
        val type = parameter.type.resolve()
        if (!type.isError && Sender.entries.any { it.context == type.declaration.qualified() }) {
            fail(parameter, "$where: the context must be the first parameter.")
        }
        readArgument(parameter, where)
    }
    arguments.groupBy(ArgumentModel::name).filterValues { it.size > 1 }.keys.firstOrNull()?.let { name ->
        fail(function, "$where: two parameters are both named <$name>; rename one, since help and errors name each argument.")
    }
    val shorts = mutableSetOf<Char>()
    arguments.forEach { argument ->
        val short = argument.short
        if (short != null && !shorts.add(short)) fail(argument.parameter, "$where: -$short is declared twice.")
    }
    val positional = arguments.filterNot(ArgumentModel::flag)
    positional.dropLast(1).firstOrNull(ArgumentModel::greedy)?.let {
        fail(it.parameter, "$where: nothing can follow the greedy argument <${it.name}>.")
    }
    if (positional.lastOrNull()?.greedy == true && arguments.any(ArgumentModel::flag)) {
        fail(function, "$where: flags cannot follow the greedy argument <${positional.last().name}>.")
    }
    positional.zipWithNext().firstOrNull { (before, after) -> before.optional && !after.optional }?.let { (before, after) ->
        fail(
            after.parameter,
            "$where: the required <${after.name}> follows the optional <${before.name}>; make it nullable or move it first.",
        )
    }

    val path = subcommand?.string("path")?.split(' ')?.filter(String::isNotEmpty).orEmpty()
    if (subcommand != null && path.isEmpty()) fail(function, "$where: @Subcommand needs a path; use @Executes for the command itself.")
    if (subcommand == null) {
        if (function.has(Names.PERMISSION)) {
            fail(
                function,
                "$where: put @Permission for the command on its class; a function has one only with @Subcommand.",
            )
        }
        if (function.has(Names.COOLDOWN)) {
            fail(
                function,
                "$where: put @Cooldown for the command on its class; a function has one only with @Subcommand.",
            )
        }
    }
    path.forEach { checkWord(function, where, it) }
    var literal = root
    path.forEach { word -> literal = literal.children.getOrPut(word) { LiteralModel(word) } }
    if (subcommand != null) {
        val aliases = subcommand.strings("aliases")
        aliases.forEach { checkWord(function, where, it) }
        literal.aliases = merged(literal.aliases, aliases.takeIf(List<String>::isNotEmpty), function, where, "aliases")
        literal.description =
            merged(literal.description, subcommand.string("description").takeIf(String::isNotEmpty), function, where, "description")
        val permission = function.annotation(Names.PERMISSION)?.string("node")?.also { checkPermission(function, where, it) }
        literal.permission = merged(literal.permission, permission, function, where, "@Permission")
        val cooldown = function.annotation(Names.COOLDOWN)?.let { it.string("duration") to it.string("bypass") }
        cooldown?.let { checkCooldown(function, where, it.first) }
        literal.cooldown = merged(literal.cooldown, cooldown, function, where, "@Cooldown")
    }
    literal.handlers += HandlerModel(function, sender ?: Sender.ANY, sender != null, arguments)
}

private fun <T> merged(existing: Setting<T>?, value: T?, node: KSNode, owner: String, what: String): Setting<T>? {
    if (value == null) return existing
    if (existing == null) return Setting(value, node, owner)
    if (existing.value != value) {
        fail(node, "$owner and ${existing.owner} give the same subcommand different $what; declare it once or make them agree.")
    }
    return existing
}

/** The checks `CommandBuilder` makes while the tree is built, made here so they fail the build instead. */
private fun checkTree(literal: LiteralModel, path: String) {
    val words = mutableMapOf<String, String>()
    literal.children.values.forEach { child ->
        (listOf(child.word) + child.aliases?.value.orEmpty()).forEach { word ->
            val clash = words.put(word, child.word)
            if (clash != null) {
                val node = child.aliases?.node ?: child.handlers.first().function
                fail(node, "'$word' after $path leads to both '$clash' and '${child.word}'.")
            }
        }
    }

    val sorted = literal.handlers.sortedBy { it.positional.size }
    sorted.forEach { handler ->
        handler.positional.forEachIndexed { index, argument ->
            val existing = literal.chain.getOrNull(index)
            if (existing == null) {
                literal.chain += argument
            } else if (existing.signature != argument.signature) {
                val other = literal.handlers.first { it.positional.getOrNull(index) === existing }
                val clash = if (existing.name == argument.name) {
                    "<${argument.name}> is declared differently here than in ${other.function.where()}"
                } else {
                    "<${argument.name}> and <${existing.name}> of ${other.function.where()} would both read position ${index + 1}"
                }
                fail(
                    argument.parameter,
                    "${handler.function.where()}: $clash after $path; functions of one subcommand share their leading arguments, " +
                        "so declare them alike.",
                )
            } else if (argument.description != null && existing.description != argument.description) {
                if (existing.description != null) {
                    fail(argument.parameter, "${handler.function.where()}: <${argument.name}> after $path is described twice, differently.")
                }
                literal.chain[index] = argument
            }
        }
    }
    literal.chain.zipWithNext().firstOrNull { (before, after) -> before.optional && !after.optional }?.let { (before, after) ->
        val handler = literal.handlers.first { after in it.positional }
        fail(
            handler.function,
            "${handler.function.where()}: the required <${after.name}> follows the optional <${before.name}> after $path.",
        )
    }
    literal.handlers.filter { it.flags.isNotEmpty() }.forEach { handler ->
        if (handler.positional.size != literal.chain.size) {
            fail(
                handler.function,
                "${handler.function.where()}: flags come after every argument of $path, but another function reads more arguments.",
            )
        }
    }
    sorted.groupBy { it.positional.size }.forEach { (_, handlers) ->
        handlers.groupBy(HandlerModel::sender).values.firstOrNull { it.size > 1 }?.let { (first, second) ->
            fail(
                second.function,
                "${second.function.where()} and ${first.function.where()} both run for the same senders at the same input of $path.",
            )
        }
        val flagSets = handlers.map { handler -> handler.flags.map { it.name to it.signature }.toSet() }.distinct()
        if (flagSets.size > 1 && handlers.any { it.flags.isNotEmpty() }) {
            fail(
                handlers.last().function,
                "Functions ending at the same input of $path must declare the same flags: ${handlers.joinToString { it.function.where() }}.",
            )
        }
    }
    literal.children.values.forEach { checkTree(it, "$path ${it.word}") }
}
