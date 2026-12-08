package studio.sculk.tooling.maven

import javax.annotation.processing.AbstractProcessor
import javax.annotation.processing.RoundEnvironment
import javax.lang.model.SourceVersion
import javax.lang.model.element.AnnotationMirror
import javax.lang.model.element.Element
import javax.lang.model.element.ExecutableElement
import javax.lang.model.element.Modifier
import javax.lang.model.element.TypeElement
import javax.lang.model.element.VariableElement
import javax.lang.model.type.ArrayType
import javax.lang.model.type.DeclaredType
import javax.lang.model.type.TypeKind
import javax.lang.model.type.TypeMirror
import javax.lang.model.util.ElementFilter
import javax.tools.Diagnostic
import javax.tools.StandardLocation

/**
 * Writes `META-INF/maven/plugin.xml` from the `maven-plugin-annotations` on a Maven plugin's Java Mojos,
 * with each goal's and parameter's Javadoc as its description (ADR-0050). It models the annotations the
 * Sculk Maven plugin uses and refuses the ones it cannot (`@Component`, `@Execute`), rather than writing a
 * descriptor that would silently drop them. The plugin's own coordinates come from processor options.
 */
class MojoDescriptorProcessor : AbstractProcessor() {
    private val mojos = mutableListOf<MojoDescriptor>()

    override fun getSupportedAnnotationTypes(): Set<String> = setOf(MOJO, PARAMETER, COMPONENT, EXECUTE)

    override fun getSupportedOptions(): Set<String> = PluginOption.entries.map { it.key }.toSet()

    override fun getSupportedSourceVersion(): SourceVersion = SourceVersion.latestSupported()

    override fun process(annotations: Set<TypeElement>, round: RoundEnvironment): Boolean {
        annotations.filter { it.qualifiedName.contentEquals(COMPONENT) || it.qualifiedName.contentEquals(EXECUTE) }.forEach { annotation ->
            round.getElementsAnnotatedWith(annotation).forEach { element ->
                error(element, "@${annotation.simpleName} is not supported by the Sculk descriptor generator; inject through @Parameter.")
            }
        }
        annotations.firstOrNull { it.qualifiedName.contentEquals(MOJO) }?.let { annotation ->
            ElementFilter.typesIn(round.getElementsAnnotatedWith(annotation)).forEach { type -> describe(type)?.let(mojos::add) }
        }
        if (round.processingOver() && mojos.isNotEmpty()) write()
        return false
    }

    private fun describe(type: TypeElement): MojoDescriptor? {
        val modifiers = type.modifiers
        val constructor = ElementFilter.constructorsIn(type.enclosedElements)
            .any { it.parameters.isEmpty() && Modifier.PUBLIC in it.modifiers }
        if (Modifier.PUBLIC !in modifiers || Modifier.ABSTRACT in modifiers || type.nestingKind.isNested || !constructor) {
            error(type, "A Mojo must be a public, top-level, concrete class with a public no-argument constructor.")
            return null
        }
        val values = values(annotation(type, MOJO) ?: return null)
        return MojoDescriptor(
            goal = values.getValue("name") as String,
            description = description(type),
            implementation = processingEnv.elementUtils.getBinaryName(type).toString(),
            phase = enumId(values["defaultPhase"]),
            dependencyResolution = enumId(values["requiresDependencyResolution"]),
            dependencyCollection = enumId(values["requiresDependencyCollection"]),
            instantiationStrategy = enumId(values["instantiationStrategy"]) ?: "per-lookup",
            executionStrategy = values["executionStrategy"] as String,
            requiresProject = values["requiresProject"] as Boolean,
            requiresReports = values["requiresReports"] as Boolean,
            aggregator = values["aggregator"] as Boolean,
            requiresDirectInvocation = values["requiresDirectInvocation"] as Boolean,
            requiresOnline = values["requiresOnline"] as Boolean,
            inheritByDefault = values["inheritByDefault"] as Boolean,
            configurator = (values["configurator"] as String).ifEmpty { null },
            threadSafe = values["threadSafe"] as Boolean,
            parameters = parameters(type).sortedBy { it.name },
        )
    }

    /** The `@Parameter` fields of [type] and its superclasses, a subclass's field hiding an inherited one. */
    private fun parameters(type: TypeElement): List<ParameterDescriptor> {
        val found = linkedMapOf<String, ParameterDescriptor>()
        var current: TypeElement? = type
        while (current != null) {
            ElementFilter.fieldsIn(current.enclosedElements).forEach { field ->
                val mirror = annotation(field, PARAMETER) ?: return@forEach
                val values = values(mirror)
                val name = (values["name"] as String).ifEmpty { field.simpleName.toString() }
                found.putIfAbsent(
                    name,
                    ParameterDescriptor(
                        name = name,
                        alias = (values["alias"] as String).ifEmpty { null },
                        type = typeName(field.asType()),
                        required = values["required"] as Boolean,
                        editable = !(values["readonly"] as Boolean),
                        description = description(field),
                        property = (values["property"] as String).ifEmpty { null },
                        defaultValue = (values["defaultValue"] as String).ifEmpty { null },
                    ),
                )
            }
            current = (current.superclass as? DeclaredType)?.asElement() as? TypeElement
        }
        return found.values.toList()
    }

    private fun write() {
        val options = PluginOption.entries.associateWith { processingEnv.options[it.key] }
        val missing = options.filterValues { it.isNullOrBlank() }.keys
        if (missing.isNotEmpty()) {
            processingEnv.messager.printMessage(
                Diagnostic.Kind.ERROR,
                "Set the processor options ${missing.joinToString {
                    "-A${it.key}"
                }}.",
            )
            return
        }
        val plugin = PluginDescriptor(options.mapValues { (_, value) -> value.orEmpty() }, mojos.sortedBy { it.goal })
        processingEnv.filer.createResource(StandardLocation.CLASS_OUTPUT, "", "META-INF/maven/plugin.xml")
            .openWriter().use { it.write(plugin.toXml()) }
    }

    private fun annotation(element: Element, name: String): AnnotationMirror? =
        element.annotationMirrors.firstOrNull { (it.annotationType.asElement() as TypeElement).qualifiedName.contentEquals(name) }

    private fun values(mirror: AnnotationMirror): Map<String, Any?> = processingEnv.elementUtils.getElementValuesWithDefaults(mirror)
        .entries.associate { (key: ExecutableElement, value) -> key.simpleName.toString() to value.value }

    // LifecyclePhase, ResolutionScope and InstantiationStrategy ids are their constant names in lower case:
    // GENERATE_RESOURCES is generate-resources, COMPILE_PLUS_RUNTIME is compile+runtime; NONE means unset.
    private fun enumId(value: Any?): String? {
        val name = (value as? VariableElement)?.simpleName?.toString() ?: return null
        if (name == "NONE") return null
        return name.lowercase().replace("_plus_", "+").replace('_', '-')
    }

    private fun typeName(type: TypeMirror): String = when (type.kind) {
        TypeKind.ARRAY -> typeName((type as ArrayType).componentType) + "[]"
        TypeKind.DECLARED -> processingEnv.elementUtils.getBinaryName((type as DeclaredType).asElement() as TypeElement).toString()
        else -> processingEnv.typeUtils.erasure(type).toString()
    }

    private fun description(element: Element): String? {
        val comment = processingEnv.elementUtils.getDocComment(element) ?: return null
        val body = comment.lineSequence().takeWhile { !it.trim().startsWith("@") }.joinToString(" ")
        return body.replace(INLINE_TAG, "$1").replace(Regex("\\s+"), " ").trim().ifEmpty { null }
    }

    private fun error(element: Element, message: String) = processingEnv.messager.printMessage(Diagnostic.Kind.ERROR, message, element)

    private companion object {
        const val MOJO = "org.apache.maven.plugins.annotations.Mojo"
        const val PARAMETER = "org.apache.maven.plugins.annotations.Parameter"
        const val COMPONENT = "org.apache.maven.plugins.annotations.Component"
        const val EXECUTE = "org.apache.maven.plugins.annotations.Execute"
        val INLINE_TAG = Regex("""\{@(?:code|link|linkplain|literal)\s+([^}]*)}""")
    }
}

/** The plugin-level values, passed as `-A` options because the annotations do not carry them. */
internal enum class PluginOption(val key: String, val element: String) {
    NAME("sculk.maven.name", "name"),
    DESCRIPTION("sculk.maven.description", "description"),
    GROUP_ID("sculk.maven.groupId", "groupId"),
    ARTIFACT_ID("sculk.maven.artifactId", "artifactId"),
    VERSION("sculk.maven.version", "version"),
    GOAL_PREFIX("sculk.maven.goalPrefix", "goalPrefix"),
    REQUIRED_JAVA("sculk.maven.requiredJavaVersion", "requiredJavaVersion"),
    REQUIRED_MAVEN("sculk.maven.requiredMavenVersion", "requiredMavenVersion"),
}

internal class ParameterDescriptor(
    val name: String,
    val alias: String?,
    val type: String,
    val required: Boolean,
    val editable: Boolean,
    val description: String?,
    val property: String?,
    val defaultValue: String?,
)

internal class MojoDescriptor(
    val goal: String,
    val description: String?,
    val implementation: String,
    val phase: String?,
    val dependencyResolution: String?,
    val dependencyCollection: String?,
    val instantiationStrategy: String,
    val executionStrategy: String,
    val requiresProject: Boolean,
    val requiresReports: Boolean,
    val aggregator: Boolean,
    val requiresDirectInvocation: Boolean,
    val requiresOnline: Boolean,
    val inheritByDefault: Boolean,
    val configurator: String?,
    val threadSafe: Boolean,
    val parameters: List<ParameterDescriptor>,
)

/** The descriptor in the shape `maven-plugin-plugin` writes, which Maven 3 and 4 read. */
internal class PluginDescriptor(private val options: Map<PluginOption, String>, private val mojos: List<MojoDescriptor>) {
    fun toXml(): String = buildString {
        append("<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n")
        append("<!-- Generated by the Sculk Mojo descriptor processor from the plugin's annotations. -->\n")
        append("<plugin>\n")
        listOf(
            PluginOption.NAME,
            PluginOption.DESCRIPTION,
            PluginOption.GROUP_ID,
            PluginOption.ARTIFACT_ID,
            PluginOption.VERSION,
            PluginOption.GOAL_PREFIX,
        ).forEach { element(1, it.element, options.getValue(it)) }
        element(1, "isolatedRealm", "false")
        element(1, "inheritedByDefault", "true")
        element(1, PluginOption.REQUIRED_JAVA.element, options.getValue(PluginOption.REQUIRED_JAVA))
        element(1, PluginOption.REQUIRED_MAVEN.element, options.getValue(PluginOption.REQUIRED_MAVEN))
        line(1, "<mojos>")
        mojos.forEach { mojo(it) }
        line(1, "</mojos>")
        append("</plugin>\n")
    }

    private fun StringBuilder.mojo(mojo: MojoDescriptor) {
        line(2, "<mojo>")
        element(3, "goal", mojo.goal)
        element(3, "description", mojo.description)
        element(3, "requiresDependencyResolution", mojo.dependencyResolution)
        element(3, "requiresDependencyCollection", mojo.dependencyCollection)
        element(3, "requiresDirectInvocation", mojo.requiresDirectInvocation.toString())
        element(3, "requiresProject", mojo.requiresProject.toString())
        element(3, "requiresReports", mojo.requiresReports.toString())
        element(3, "aggregator", mojo.aggregator.toString())
        element(3, "requiresOnline", mojo.requiresOnline.toString())
        element(3, "inheritedByDefault", mojo.inheritByDefault.toString())
        element(3, "phase", mojo.phase)
        element(3, "implementation", mojo.implementation)
        element(3, "language", "java")
        element(3, "configurator", mojo.configurator)
        element(3, "instantiationStrategy", mojo.instantiationStrategy)
        element(3, "executionStrategy", mojo.executionStrategy)
        element(3, "threadSafe", mojo.threadSafe.toString())
        line(3, "<parameters>")
        mojo.parameters.forEach { parameter ->
            line(4, "<parameter>")
            element(5, "name", parameter.name)
            element(5, "alias", parameter.alias)
            element(5, "type", parameter.type)
            element(5, "required", parameter.required.toString())
            element(5, "editable", parameter.editable.toString())
            element(5, "description", parameter.description)
            line(4, "</parameter>")
        }
        line(3, "</parameters>")
        line(3, "<configuration>")
        mojo.parameters.filter { it.property != null || it.defaultValue != null }.forEach { parameter ->
            val defaultValue = parameter.defaultValue?.let { " default-value=\"${escape(it)}\"" }.orEmpty()
            val head = "<${parameter.name} implementation=\"${escape(parameter.type)}\"$defaultValue"
            line(4, parameter.property?.let { "$head>${escape("\${$it}")}</${parameter.name}>" } ?: "$head/>")
        }
        line(3, "</configuration>")
        line(2, "</mojo>")
    }

    private fun StringBuilder.line(depth: Int, text: String) {
        append("  ".repeat(depth)).append(text).append('\n')
    }

    private fun StringBuilder.element(depth: Int, name: String, value: String?) {
        if (value != null) line(depth, "<$name>${escape(value)}</$name>")
    }

    private fun escape(text: String): String = text.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;").replace("\"", "&quot;")
}
