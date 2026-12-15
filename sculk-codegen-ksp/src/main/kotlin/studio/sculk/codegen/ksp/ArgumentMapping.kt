package studio.sculk.codegen.ksp

import com.google.devtools.ksp.symbol.ClassKind
import com.google.devtools.ksp.symbol.KSClassDeclaration
import com.google.devtools.ksp.symbol.KSType
import com.google.devtools.ksp.symbol.KSValueParameter
import java.math.BigDecimal
import kotlin.time.Duration

/**
 * One parameter read as a command argument: the DSL call that declares it, and how it compares with
 * the same position in another function of the same subcommand.
 */
internal class ArgumentModel(
    val parameter: KSValueParameter,
    val name: String,
    /** The `CommandBuilder` call, such as `integer("amount", min = 1)`, without `.optional()` or `.describe()`. */
    val declaration: String,
    val optional: Boolean,
    val greedy: Boolean,
    val description: String?,
    val flag: Boolean,
    /** The extension function the call needs imported, for platform arguments. */
    val import: String?,
    val short: Char? = null,
) {
    /** What must match for two functions to share this argument as one node of the tree; one may describe it for both. */
    val signature: String get() = "$name|$declaration|$optional|$flag"
}

/** The platform arguments, by the parameter's type, and the extension that declares each. */
private val PLATFORM_ARGUMENTS: Map<String, String> = mapOf(
    "org.bukkit.entity.Player" to "studio.sculk.command.paper.onlinePlayer",
    "kotlin.collections.List<org.bukkit.entity.Player>" to "studio.sculk.command.paper.onlinePlayers",
    "org.bukkit.entity.Entity" to "studio.sculk.command.paper.entity",
    "kotlin.collections.List<org.bukkit.entity.Entity>" to "studio.sculk.command.paper.entities",
    "org.bukkit.World" to "studio.sculk.command.paper.world",
    "org.bukkit.GameMode" to "studio.sculk.command.paper.gameMode",
    "org.bukkit.inventory.ItemStack" to "studio.sculk.command.paper.itemStack",
    "org.bukkit.NamespacedKey" to "studio.sculk.command.paper.namespacedKey",
    "io.papermc.paper.math.BlockPosition" to "studio.sculk.command.paper.blockPosition",
    "io.papermc.paper.math.FinePosition" to "studio.sculk.command.paper.position",
    "net.kyori.adventure.text.format.NamedTextColor" to "studio.sculk.command.paper.namedColor",
    "net.kyori.adventure.text.Component" to "studio.sculk.command.paper.textComponent",
    "com.velocitypowered.api.proxy.Player" to "studio.sculk.command.velocity.proxyPlayer",
    "com.velocitypowered.api.proxy.server.RegisteredServer" to "studio.sculk.command.velocity.server",
)

private const val SUPPORTED = "String, Int, Long, Double, Boolean, BigDecimal, Duration, UUID, Key, an enum, " +
    "or a Paper or Velocity type the platform command module reads (Player, World, ItemStack, RegisteredServer, ...)"

private val ARGUMENT_NAME = Regex("[a-z][a-z0-9_-]*")

internal fun kebab(name: String): String = name.replace(Regex("([a-z0-9])([A-Z])"), "$1-$2").lowercase()

/** The type as it is written in Kotlin, fully qualified, without its nullability. */
private fun KSType.render(): String {
    val base = declaration.qualified()
    if (arguments.isEmpty()) return base
    return base + arguments.joinToString(", ", "<", ">") { argument -> argument.type?.resolve()?.render() ?: "*" }
}

internal fun readArgument(parameter: KSValueParameter, function: String): ArgumentModel {
    val parameterName = parameter.name?.asString() ?: fail(parameter, "A parameter of $function has no name.")
    if (parameter.isVararg) fail(parameter, "$function: the vararg parameter '$parameterName' cannot be read as an argument.")
    if (parameter.hasDefault) {
        fail(
            parameter,
            "$function: '$parameterName' has a default value, which generated code cannot read; make it nullable to make " +
                "the argument optional.",
        )
    }
    val arg = parameter.annotation(Names.ARG)
    val name = arg?.string("name")?.takeIf(String::isNotEmpty) ?: kebab(parameterName)
    if (!ARGUMENT_NAME.matches(name)) {
        fail(parameter, "$function: argument name '$name' must be lower-case letters, digits, '-' or '_', starting with a letter.")
    }
    val description = arg?.string("description")?.takeIf(String::isNotEmpty)
    val type = parameter.type.resolve()
    if (type.isError) fail(parameter, "$function: the type of '$parameterName' cannot be resolved.")
    val optional = type.isMarkedNullable
    val flag = parameter.annotation(Names.FLAG)
    return if (flag == null) {
        readPositional(parameter, function, name, type, optional, description)
    } else {
        readFlag(
            parameter,
            function,
            name,
            type,
            flag.string("short"),
            flag.string("description").takeIf(String::isNotEmpty) ?: description,
        )
    }
}

private fun textAnnotations(parameter: KSValueParameter) = listOfNotNull(
    parameter.annotation(Names.WORD)?.let { "@Word" to it },
    parameter.annotation(Names.QUOTABLE)?.let { "@Quotable" to it },
    parameter.annotation(Names.GREEDY)?.let { "@Greedy" to it },
)

private fun readPositional(
    parameter: KSValueParameter,
    function: String,
    name: String,
    type: KSType,
    optional: Boolean,
    description: String?,
): ArgumentModel {
    val rendered = type.makeNotNullable().render()
    val text = textAnnotations(parameter)
    if (text.size > 1) fail(parameter, "$function: <$name> has ${text.joinToString(" and ") { it.first }}; a string is read one way.")
    if (text.isNotEmpty() &&
        rendered != "kotlin.String"
    ) {
        fail(parameter, "$function: ${text.single().first} applies to a String, but <$name> is $rendered.")
    }
    val range = parameter.annotation(Names.RANGE)?.let { it.string("min") to it.string("max") }
    var greedy = false
    val call = when (rendered) {
        "kotlin.String" -> {
            val (kind, annotation) = text.singleOrNull() ?: ("@Word" to null)
            val maxLength = annotation?.int("maxLength") ?: Int.MAX_VALUE
            if (maxLength < 1) fail(parameter, "$function: <$name> has maxLength $maxLength; it must be at least 1.")
            val pattern = annotation?.string("pattern")?.takeIf(String::isNotEmpty)?.also { checkPattern(parameter, function, name, it) }
            greedy = kind == "@Greedy"
            val fn = when (kind) {
                "@Greedy" -> "greedy"
                "@Quotable" -> "string"
                else -> "word"
            }
            call(
                fn,
                name,
                listOfNotNull(
                    maxLength.takeIf { it != Int.MAX_VALUE }?.let { "maxLength = $it" },
                    pattern?.let { "pattern = Regex(${literal(it)})" },
                ),
            )
        }

        else -> {
            val neutral = neutralType(parameter, function, name, type.makeNotNullable(), rendered, range)
            if (neutral != null) {
                return ArgumentModel(parameter, name, neutral.first, optional, greedy = false, description, flag = false, import = null)
            }
            val platform = PLATFORM_ARGUMENTS[rendered]
                ?: fail(parameter, "$function: <$name> has type $rendered, which no argument reads. Use $SUPPORTED.")
            if (range != null) fail(parameter, "$function: @Range applies to numbers and durations, but <$name> is $rendered.")
            return ArgumentModel(
                parameter,
                name,
                call(platform.substringAfterLast('.'), name, emptyList()),
                optional,
                greedy = false,
                description,
                flag = false,
                import = platform,
            )
        }
    }
    if (range != null) fail(parameter, "$function: @Range applies to numbers and durations, but <$name> is a String.")
    return ArgumentModel(parameter, name, call, optional, greedy, description, flag = false, import = null)
}

/** The DSL call for a neutral type and the `Arguments` factory a value flag of it uses; null for other types. */
private fun neutralType(
    parameter: KSValueParameter,
    function: String,
    name: String,
    type: KSType,
    rendered: String,
    range: Pair<String, String>?,
): Pair<String, String>? {
    fun bounds(parse: (String) -> Comparable<*>?, show: (Any) -> String): List<String> {
        val (min, max) = range ?: return emptyList()
        val parsed = listOf(min, max).map { bound ->
            if (bound.isEmpty()) {
                null
            } else {
                parse(bound.trim())
                    ?: fail(parameter, "$function: @Range bound '$bound' of <$name> is not a valid ${rendered.substringAfterLast('.')}.")
            }
        }
        val (low, high) = parsed
        @Suppress("UNCHECKED_CAST")
        if (low != null && high != null && (low as Comparable<Any>) > high) {
            fail(parameter, "$function: <$name> has @Range min $min above max $max; swap them.")
        }
        return listOfNotNull(low?.let { "min = ${show(it)}" }, high?.let { "max = ${show(it)}" })
    }

    fun ranged(fn: String, args: List<String>) = call(fn, name, args) to factory(fn, args)

    return when (rendered) {
        "kotlin.Int" -> ranged("integer", bounds(String::toIntOrNull) { "$it" })

        "kotlin.Long" -> ranged("long", bounds(String::toLongOrNull) { "${it}L" })

        "kotlin.Double" -> ranged("double", bounds({ it.toDoubleOrNull()?.takeIf(Double::isFinite) }) { "$it" })

        "java.math.BigDecimal" -> ranged(
            "amount",
            bounds(String::toBigDecimalOrNull) { "java.math.BigDecimal(${literal((it as BigDecimal).toPlainString())})" },
        )

        "kotlin.time.Duration" -> ranged(
            "duration",
            bounds(Duration::parseOrNull) { "kotlin.time.Duration.parse(${literal(it.toString())})" },
        )

        else -> {
            val plain = when {
                rendered == "kotlin.Boolean" -> call("boolean", name, emptyList()) to "studio.sculk.command.Arguments.boolean()"

                rendered == "java.util.UUID" -> call("uuid", name, emptyList()) to "studio.sculk.command.Arguments.uuid()"

                rendered == "net.kyori.adventure.key.Key" -> call("key", name, emptyList()) to "studio.sculk.command.Arguments.key()"

                rendered in PLATFORM_ARGUMENTS -> null

                (type.declaration as? KSClassDeclaration)?.classKind == ClassKind.ENUM_CLASS ->
                    "enum<$rendered>(${literal(name)})" to "studio.sculk.command.Arguments.enum(enumValues<$rendered>().asList())"

                else -> null
            }
            if (plain != null &&
                range != null
            ) {
                fail(parameter, "$function: @Range applies to numbers and durations, but <$name> is $rendered.")
            }
            plain
        }
    }
}

private fun call(fn: String, name: String, args: List<String>): String = "$fn(${(listOf(literal(name)) + args).joinToString(", ")})"

private fun factory(fn: String, args: List<String>): String = "studio.sculk.command.Arguments.$fn(${args.joinToString(", ")})"

private fun checkPattern(parameter: KSValueParameter, function: String, name: String, pattern: String) {
    runCatching {
        Regex(pattern)
    }.onFailure { fail(parameter, "$function: the pattern of <$name> is not a valid regular expression: ${it.message}") }
}

private fun readFlag(
    parameter: KSValueParameter,
    function: String,
    name: String,
    type: KSType,
    short: String,
    description: String?,
): ArgumentModel {
    if (short.isNotEmpty() && (short.length != 1 || !short.single().isLetter())) {
        fail(parameter, "$function: the short form of --$name is '$short'; it must be one letter.")
    }
    val rendered = type.makeNotNullable().render()
    val extras =
        listOfNotNull(short.takeIf(String::isNotEmpty)?.let { "short = '$it'" }, description?.let { "description = ${literal(it)}" })
    if (rendered == "kotlin.Boolean" && !type.isMarkedNullable) {
        if (parameter.has(Names.RANGE) ||
            textAnnotations(parameter).isNotEmpty()
        ) {
            fail(parameter, "$function: --$name is a presence flag and reads no value to bound.")
        }
        return ArgumentModel(
            parameter,
            name,
            "flag(${(listOf(literal(name)) + extras).joinToString(", ")})",
            false,
            false,
            null,
            flag = true,
            import = null,
            short = short.singleOrNull(),
        )
    }
    if (!type.isMarkedNullable) {
        fail(
            parameter,
            "$function: the value flag --$name may be left out, so its parameter must be nullable ($rendered?), or Boolean for a presence flag.",
        )
    }
    val factory = if (rendered == "kotlin.String") {
        val text = textAnnotations(parameter)
        if (text.any { it.first != "@Word" }) fail(parameter, "$function: the value flag --$name reads one word; only @Word applies.")
        val word = text.singleOrNull()?.second
        val args = listOfNotNull(
            word?.int("maxLength")?.takeIf { it != Int.MAX_VALUE }?.let { "maxLength = $it" },
            word?.string("pattern")?.takeIf(String::isNotEmpty)?.also {
                checkPattern(parameter, function, name, it)
            }?.let { "pattern = Regex(${literal(it)})" },
        )
        if (parameter.has(Names.RANGE)) fail(parameter, "$function: @Range applies to numbers and durations, but --$name is a String.")
        factory("word", args)
    } else {
        neutralType(
            parameter,
            function,
            name,
            type.makeNotNullable(),
            rendered,
            parameter.annotation(Names.RANGE)?.let { it.string("min") to it.string("max") },
        )
            ?.second
            ?: fail(
                parameter,
                "$function: the value flag --$name has type $rendered; a value flag reads a String, number, Boolean, UUID, Key, Duration or enum.",
            )
    }
    return ArgumentModel(
        parameter,
        name,
        "flag(${(listOf(literal(name), factory) + extras).joinToString(", ")})",
        optional = false,
        greedy = false,
        description = null,
        flag = true,
        import = null,
        short = short.singleOrNull(),
    )
}
