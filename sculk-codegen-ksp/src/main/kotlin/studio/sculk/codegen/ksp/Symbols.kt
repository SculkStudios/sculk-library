package studio.sculk.codegen.ksp

import com.google.devtools.ksp.getVisibility
import com.google.devtools.ksp.symbol.KSAnnotated
import com.google.devtools.ksp.symbol.KSAnnotation
import com.google.devtools.ksp.symbol.KSClassDeclaration
import com.google.devtools.ksp.symbol.KSDeclaration
import com.google.devtools.ksp.symbol.KSFunctionDeclaration
import com.google.devtools.ksp.symbol.KSNode
import com.google.devtools.ksp.symbol.KSType
import com.google.devtools.ksp.symbol.Visibility

internal object Names {
    private const val CODEGEN = "studio.sculk.codegen"
    const val COMMAND = "$CODEGEN.Command"
    const val EXECUTES = "$CODEGEN.Executes"
    const val SUBCOMMAND = "$CODEGEN.Subcommand"
    const val PERMISSION = "$CODEGEN.Permission"
    const val COOLDOWN = "$CODEGEN.Cooldown"
    const val ARG = "$CODEGEN.Arg"
    const val RANGE = "$CODEGEN.Range"
    const val WORD = "$CODEGEN.Word"
    const val QUOTABLE = "$CODEGEN.Quotable"
    const val GREEDY = "$CODEGEN.Greedy"
    const val FLAG = "$CODEGEN.Flag"
    const val LISTEN = "$CODEGEN.Listen"
    const val OBSERVE = "$CODEGEN.Observe"

    const val COMMAND_CONTEXT = "studio.sculk.command.CommandContext"
    const val PLAYER_CONTEXT = "studio.sculk.command.PlayerContext"
    const val ENTITY_CONTEXT = "studio.sculk.command.EntityContext"
}

/** Thrown while reading a declaration; reported against [node] and ends the reading of that declaration only. */
internal class DeclarationError(override val message: String, val node: KSNode) : Exception(message, null, false, false)

internal fun fail(node: KSNode, message: String): Nothing = throw DeclarationError(message, node)

internal fun KSAnnotated.annotation(name: String): KSAnnotation? =
    annotations.firstOrNull { it.annotationType.resolve().declaration.qualifiedName?.asString() == name }

internal fun KSAnnotated.has(name: String): Boolean = annotation(name) != null

/** An argument of the annotation, its default when the source leaves it out. */
internal fun KSAnnotation.value(name: String): Any? = (arguments + defaultArguments).firstOrNull { it.name?.asString() == name }?.value

internal fun KSAnnotation.string(name: String): String = value(name) as? String ?: ""

internal fun KSAnnotation.int(name: String): Int = value(name) as? Int ?: Int.MAX_VALUE

internal fun KSAnnotation.boolean(name: String): Boolean = value(name) as? Boolean ?: false

internal fun KSAnnotation.strings(name: String): List<String> = (value(name) as? List<*>).orEmpty().filterIsInstance<String>()

/** An enum argument's constant name; KSP2 gives the entry's declaration, KSP1 its type. */
internal fun KSAnnotation.enumName(name: String, default: String): String = when (val value = value(name)) {
    is KSType -> value.declaration.simpleName.asString()
    is KSDeclaration -> value.simpleName.asString()
    else -> default
}

internal fun KSDeclaration.qualified(): String = qualifiedName?.asString() ?: simpleName.asString()

/** How the generated code, in the same module, may see this declaration; null when it cannot. */
internal fun KSDeclaration.reachableVisibility(): Visibility? {
    var current: KSDeclaration? = this
    var result = Visibility.PUBLIC
    while (current != null) {
        when (current.getVisibility()) {
            Visibility.PUBLIC -> Unit
            Visibility.INTERNAL -> result = Visibility.INTERNAL
            else -> return null
        }
        current = current.parentDeclaration
    }
    return result
}

internal fun KSFunctionDeclaration.where(): String =
    "${(parentDeclaration as? KSClassDeclaration)?.simpleName?.asString()}.${simpleName.asString()}"

/** A Kotlin string literal holding [value] exactly. */
internal fun literal(value: String): String = buildString {
    append('"')
    value.forEach { char ->
        when (char) {
            '\\' -> append("\\\\")
            '"' -> append("\\\"")
            '$' -> append("\\$")
            '\n' -> append("\\n")
            '\r' -> append("\\r")
            '\t' -> append("\\t")
            else -> append(char)
        }
    }
    append('"')
}
