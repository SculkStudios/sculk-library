package studio.sculk.codegen.ksp

import com.google.devtools.ksp.processing.CodeGenerator
import com.google.devtools.ksp.processing.Dependencies
import com.google.devtools.ksp.processing.KSPLogger
import com.google.devtools.ksp.processing.Resolver
import com.google.devtools.ksp.processing.SymbolProcessor
import com.google.devtools.ksp.symbol.ClassKind
import com.google.devtools.ksp.symbol.KSAnnotated
import com.google.devtools.ksp.symbol.KSClassDeclaration
import com.google.devtools.ksp.symbol.KSDeclaration
import com.google.devtools.ksp.symbol.KSFile
import com.google.devtools.ksp.symbol.KSFunctionDeclaration

/**
 * Reads every annotated declaration in the first round and writes, per class, `sculkCommand` and
 * `sculkListeners` beside it and, once, `generatedCommands` and `generatedListeners`. The annotations
 * are source-retained and generated code carries none, so later rounds find nothing to do.
 */
internal class SculkCodegenProcessor(
    private val codeGenerator: CodeGenerator,
    private val logger: KSPLogger,
    private val options: CodegenOptions,
) : SymbolProcessor {
    private var done = false

    override fun process(resolver: Resolver): List<KSAnnotated> {
        if (done) return emptyList()
        done = true
        options.problems.forEach { logger.error(it) }
        val report: (DeclarationError) -> Unit = { logger.error(it.message, it.node) }

        val commandClasses = resolver.getSymbolsWithAnnotation(Names.COMMAND).filterIsInstance<KSClassDeclaration>().toList()
        listOf(Names.EXECUTES, Names.SUBCOMMAND).forEach { name ->
            resolver.getSymbolsWithAnnotation(name).filterIsInstance<KSFunctionDeclaration>().forEach { function ->
                val parent = function.parentDeclaration as? KSClassDeclaration
                if (parent == null || !parent.has(Names.COMMAND)) {
                    report(
                        DeclarationError(
                            "${function.simpleName.asString()}: @${name.substringAfterLast('.')} belongs in a class annotated @Command.",
                            function,
                        ),
                    )
                }
            }
        }
        val commands = commandClasses.mapNotNull { readCommand(it, options, report) }
        checkUniqueLabels(commands, report)

        val listenerFunctions = (resolver.getSymbolsWithAnnotation(Names.LISTEN) + resolver.getSymbolsWithAnnotation(Names.OBSERVE))
            .filterIsInstance<KSFunctionDeclaration>()
            .distinct()
            .toList()
        val listeners = listenerFunctions.groupBy { it.parentDeclaration }.mapNotNull { (parent, functions) ->
            readListenerClass(parent, functions, report)
        }

        commands.forEach { command ->
            // The author opted in by using the experimental annotations; some calls they compile to, such as amount, are experimental too.
            write(command.declaration, "${fileStem(command.declaration)}SculkCommand", CommandWriter(command).write(), OPT_IN)
        }
        listeners.forEach { listener ->
            write(listener.declaration, "${fileStem(listener.declaration)}SculkListeners", writeListeners(listener))
        }
        writeAggregate(commands, listeners)
        return emptyList()
    }

    private fun readListenerClass(
        parent: KSDeclaration?,
        functions: List<KSFunctionDeclaration>,
        report: (DeclarationError) -> Unit,
    ): ListenerModel? {
        if (parent !is KSClassDeclaration) {
            functions.forEach {
                report(DeclarationError("${it.simpleName.asString()}: an event handler belongs in a class or an object.", it))
            }
            return null
        }
        val owner = parent.simpleName.asString()
        var failed = false
        if (parent.reachableVisibility() == null) {
            report(DeclarationError("$owner: a class with event handlers must be public or internal, not private or local.", parent))
            failed = true
        }
        if (parent.typeParameters.isNotEmpty()) {
            report(DeclarationError("$owner: a class with event handlers cannot have type parameters.", parent))
            failed = true
        }
        val handlers = functions.mapNotNull { function ->
            try {
                readListener(function)
            } catch (error: DeclarationError) {
                report(error)
                failed = true
                null
            }
        }
        return if (failed) null else ListenerModel(parent, handlers)
    }

    private fun checkUniqueLabels(commands: List<CommandModel>, report: (DeclarationError) -> Unit) {
        val seen = mutableMapOf<String, CommandModel>()
        commands.forEach { command ->
            (listOf(command.name) + command.aliases).forEach { label ->
                val other = seen.putIfAbsent(label, command)
                if (other != null && other !== command) {
                    report(
                        DeclarationError(
                            "${command.declaration.simpleName.asString()}: '/$label' is also declared by ${other.declaration.qualified()}.",
                            command.declaration,
                        ),
                    )
                }
            }
        }
    }

    private fun fileStem(declaration: KSClassDeclaration): String = generateSequence(declaration) {
        it.parentDeclaration as? KSClassDeclaration
    }.toList().asReversed().joinToString(".") { it.simpleName.asString() }

    private fun write(source: KSClassDeclaration, fileName: String, body: String, fileAnnotation: String? = null) {
        val packageName = source.packageName.asString()
        val dependencies = Dependencies(aggregating = false, *listOfNotNull(source.containingFile).toTypedArray())
        codeGenerator.createNewFile(dependencies, packageName, fileName).bufferedWriter().use { writer ->
            // Kotlin maps dots to underscores in facade names, which would collide with a top-level Outer_Listener.
            val annotations = if ('.' in fileName) {
                val facade = literal(fileName.replace('.', '$') + "Kt")
                listOfNotNull(fileAnnotation, "@file:JvmName($facade)").joinToString("\n")
            } else {
                fileAnnotation
            }
            writer.write(header(packageName, annotations))
            writer.write(body)
        }
    }

    private fun header(packageName: String, fileAnnotation: String? = null): String = buildString {
        append("// Generated by sculk-codegen-ksp from the annotated declarations; do not edit.\n")
        fileAnnotation?.let { append(it).append("\n\n") }
        if (packageName.isNotEmpty()) {
            append("package $packageName\n\n")
        } else if (fileAnnotation == null) {
            append('\n')
        }
    }

    private fun writeAggregate(commands: List<CommandModel>, listeners: List<ListenerModel>) {
        if (commands.isEmpty() && listeners.isEmpty()) return
        val classes = (commands.map { it.declaration } + listeners.map { it.declaration }).distinct()
        val packageName = options.aggregatePackage ?: commonPackage(classes.map { it.packageName.asString() })
        val names = parameterNames(classes.filterNot { it.classKind == ClassKind.OBJECT })
        val files = classes.mapNotNull(KSClassDeclaration::containingFile).distinct().toTypedArray<KSFile>()
        val body = buildString {
            append(header(packageName))
            if (commands.isNotEmpty()) {
                val sorted = commands.sortedBy { it.declaration.qualified() }
                val parameters =
                    sorted.filterNot(CommandModel::isObject).joinToString(", ") {
                        "${names.getValue(it.declaration)}: ${it.declaration.qualified()}"
                    }
                append("/** Every command this compilation declares with `@Command`, for `register`. */\n")
                append("internal fun generatedCommands($parameters): List<studio.sculk.command.CommandSpec> =\n")
                append("    listOf(\n")
                sorted.forEach { command ->
                    val handler = if (command.isObject) command.declaration.qualified() else names.getValue(command.declaration)
                    append("        ${qualifiedCall(command.declaration, "sculkCommand")}($handler),\n")
                }
                append("    )\n")
            }
            if (listeners.isNotEmpty()) {
                if (commands.isNotEmpty()) append('\n')
                val sorted = listeners.sortedBy { it.declaration.qualified() }
                val parameters = (
                    listOf("events: studio.sculk.event.SculkEvents") +
                        sorted.filterNot(ListenerModel::isObject).map { "${names.getValue(it.declaration)}: ${it.declaration.qualified()}" }
                    ).joinToString(", ")
                append("/** Registers every event handler this compilation declares with `@Listen` and `@Observe`. */\n")
                append("internal fun generatedListeners($parameters): List<studio.sculk.SculkHandle> =\n")
                append("    listOf(\n")
                sorted.forEach { listener ->
                    val handler = if (listener.isObject) listener.declaration.qualified() else names.getValue(listener.declaration)
                    append("        ${qualifiedCall(listener.declaration, "sculkListeners")}(events, $handler),\n")
                }
                append("    ).flatten()\n")
            }
        }
        codeGenerator.createNewFile(Dependencies(aggregating = true, *files), packageName, "SculkGenerated").bufferedWriter().use {
            it.write(body)
        }
    }

    private companion object {
        const val OPT_IN = "@file:OptIn(studio.sculk.annotation.SculkExperimental::class)"
    }

    private fun qualifiedCall(declaration: KSClassDeclaration, function: String): String {
        val packageName = declaration.packageName.asString()
        return if (packageName.isEmpty()) function else "$packageName.$function"
    }

    /** A parameter name per class: its simple name, decapitalised, made unique where two share it. */
    private fun parameterNames(classes: List<KSClassDeclaration>): Map<KSClassDeclaration, String> {
        val used = mutableSetOf("events")
        return classes.sortedBy { it.qualified() }.associateWith { declaration ->
            val base = escape(declaration.simpleName.asString().replaceFirstChar(Char::lowercaseChar))
            generateSequence(1) { it + 1 }.map { if (it == 1) base else "$base$it" }.first(used::add)
        }
    }

    private fun commonPackage(packages: List<String>): String {
        val split = packages.map { it.split('.').filter(String::isNotEmpty) }
        val first = split.firstOrNull() ?: return ""
        val length = first.indices.takeWhile { index -> split.all { it.getOrNull(index) == first[index] } }.size
        return first.take(length).joinToString(".")
    }
}
