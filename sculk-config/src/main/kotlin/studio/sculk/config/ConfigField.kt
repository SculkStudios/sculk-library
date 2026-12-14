package studio.sculk.config

import kotlinx.serialization.KSerializer
import kotlinx.serialization.descriptors.PrimitiveKind
import kotlinx.serialization.descriptors.SerialDescriptor
import kotlinx.serialization.descriptors.SerialKind
import kotlinx.serialization.descriptors.StructureKind
import kotlinx.serialization.descriptors.getContextualDescriptor
import kotlinx.serialization.modules.SerializersModule
import org.snakeyaml.engine.v2.nodes.Node
import org.snakeyaml.engine.v2.nodes.ScalarNode
import studio.sculk.annotation.SculkExperimental
import studio.sculk.annotation.SculkStable

/**
 * One setting of a configuration that an editor can change: a scalar at [path] (`shop.max-items`),
 * with what the file's comments say about it, its bounds, and its [current] value as the file
 * writes it. A secret's value is never shown: [current] is empty for it. A setting the file reads
 * from the environment shows its placeholder, such as `${DB_HOST}`, never the variable's value.
 */
@SculkStable
public class ConfigField internal constructor(
    public val path: String,
    public val kind: Kind,
    comment: List<String>,
    /** The bounds from `@Range` or `@DecimalRange`, if any. */
    public val range: ClosedFloatingPointRange<Double>?,
    choices: List<String>,
    public val notBlank: Boolean,
    public val secret: Boolean,
    public val current: String,
    /** Whether the file sets this through an environment placeholder, which [current] then holds; edit it in the file. */
    @property:SculkExperimental
    public val fromEnvironment: Boolean,
    // Whether the property takes null, so an editor's `null` or empty text clears it rather than setting that text.
    internal val nullable: Boolean,
) {
    public val comment: List<String> = comment.toList()

    /** For [Kind.CHOICE], the values the file accepts. */
    public val choices: List<String> = choices.toList()

    /**
     * What a setting holds, and so how an editor offers it: [TEXT] for text and secrets, [TOGGLE] for
     * true or false, [WHOLE] for an integer, [DECIMAL] for a floating-point number, and [CHOICE] for
     * one of [choices].
     */
    @SculkStable
    public enum class Kind { TEXT, TOGGLE, WHOLE, DECIMAL, CHOICE }

    override fun toString(): String = "ConfigField($path, $kind, ${if (secret) "secret" else current})"
}

/**
 * Lists the scalar settings of a configuration class, depth first, and reads their values from an
 * encoded tree, or as `raw`, the file's own tree, writes them where it reads the environment.
 * Lists, maps and sealed choices are not scalars and are left to the file.
 */
internal object ConfigFields {
    fun <T : Any> of(serializer: KSerializer<T>, module: SerializersModule, encoded: Node, raw: Node?): List<ConfigField> =
        buildList { walk(serializer.descriptor, "", module, encoded, raw, this) }

    private fun walk(
        descriptor: SerialDescriptor,
        prefix: String,
        module: SerializersModule,
        encoded: Node,
        raw: Node?,
        into: MutableList<ConfigField>,
    ) {
        for (index in 0 until descriptor.elementsCount) {
            val declared = descriptor.getElementDescriptor(index)
            // A @Contextual property is edited as the serializer the module gives it, such as a duration as text.
            val element = if (declared.kind == SerialKind.CONTEXTUAL) module.getContextualDescriptor(declared) ?: declared else declared
            val path = child(prefix, kebab(descriptor.getElementName(index)))
            val annotations = descriptor.getElementAnnotations(index)
            if (element.kind == StructureKind.CLASS && element.serialName != SecretSerializer.descriptor.serialName) {
                walk(element, path, module, encoded, raw, into)
                continue
            }
            val secret = element.serialName == SecretSerializer.descriptor.serialName
            val kind = when (element.kind) {
                PrimitiveKind.BOOLEAN -> ConfigField.Kind.TOGGLE
                PrimitiveKind.BYTE, PrimitiveKind.SHORT, PrimitiveKind.INT, PrimitiveKind.LONG -> ConfigField.Kind.WHOLE
                PrimitiveKind.FLOAT, PrimitiveKind.DOUBLE -> ConfigField.Kind.DECIMAL
                PrimitiveKind.STRING, PrimitiveKind.CHAR -> ConfigField.Kind.TEXT
                SerialKind.ENUM -> ConfigField.Kind.CHOICE
                else -> if (secret) ConfigField.Kind.TEXT else continue
            }
            val range = annotations.firstNotNullOfOrNull { annotation ->
                when (annotation) {
                    is Range -> annotation.min.toDouble()..annotation.max.toDouble()
                    is DecimalRange -> annotation.min..annotation.max
                    else -> null
                }
            }
            val choices = if (kind == ConfigField.Kind.CHOICE) {
                (0 until element.elementsCount).map { enumName(element.getElementName(it)) }
            } else {
                emptyList()
            }
            val written = (raw?.let { YamlTree.find(it, path) } as? ScalarNode)?.value
            val fromEnvironment = written != null && Placeholders.readsEnvironment(written)
            // The decoded value would hold what the environment supplied; an editor only ever sees the placeholder.
            val current = when {
                secret -> ""
                fromEnvironment -> written
                else -> Placeholders.resolveLeniently((YamlTree.find(encoded, path) as? ScalarNode)?.value ?: "") { null }
            }
            into += ConfigField(
                path,
                kind,
                annotations.filterIsInstance<Comment>().flatMap { it.lines.toList() },
                range,
                choices,
                annotations.any { it is NotBlank },
                secret,
                current,
                fromEnvironment,
                declared.isNullable,
            )
        }
    }
}
