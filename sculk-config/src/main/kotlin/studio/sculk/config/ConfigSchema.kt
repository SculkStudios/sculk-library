@file:OptIn(SculkExperimental::class)

package studio.sculk.config

import kotlinx.serialization.descriptors.PolymorphicKind
import kotlinx.serialization.descriptors.PrimitiveKind
import kotlinx.serialization.descriptors.SerialDescriptor
import kotlinx.serialization.descriptors.SerialKind
import kotlinx.serialization.descriptors.StructureKind
import kotlinx.serialization.descriptors.getContextualDescriptor
import kotlinx.serialization.descriptors.getPolymorphicDescriptors
import kotlinx.serialization.modules.SerializersModule
import studio.sculk.annotation.SculkExperimental
import studio.sculk.config.ConfigCollection.Shape
import java.util.Collections
import java.util.IdentityHashMap

/**
 * What the type declares at one place of a configuration: the [declared] descriptor, which says whether it may be
 * null, the [descriptor] it is read as, and the property's annotations, empty for a list's or a map's entries.
 * [inherited] says it lies inside a property marked [SecretValue].
 */
internal class Slot(
    val declared: SerialDescriptor,
    val descriptor: SerialDescriptor,
    val annotations: List<Annotation>,
    inherited: Boolean = false,
) {
    val nullable: Boolean get() = declared.isNullable

    /** Whether every value at or beneath this place is a secret, as a property marked [SecretValue] makes it. */
    val concealed: Boolean = inherited || annotations.any { it is SecretValue }

    private val secretType: Boolean get() = descriptor.serialName == SecretSerializer.descriptor.serialName

    /** Whether this is a single value that is a secret: a [ConfigSecret], or a value inside a [SecretValue] property. */
    val secret: Boolean get() = secretType || (concealed && shape == Shape.VALUE)

    /** What it is to an editor; null for what only the file edits: sealed choices and free-form sections. */
    val shape: Shape? = when {
        secretType -> Shape.VALUE
        descriptor.serialName == ConfigSection.descriptor.serialName || descriptor.isInline -> null
        descriptor.kind == StructureKind.CLASS || descriptor.kind == StructureKind.OBJECT -> Shape.SECTION
        descriptor.kind == StructureKind.LIST -> Shape.LIST
        descriptor.kind == StructureKind.MAP -> Shape.MAP
        descriptor.kind is PrimitiveKind || descriptor.kind == SerialKind.ENUM -> Shape.VALUE
        else -> null
    }

    /** For a single value, what it holds. */
    val kind: ConfigField.Kind? = if (shape != Shape.VALUE) {
        null
    } else {
        when (descriptor.kind) {
            PrimitiveKind.BOOLEAN -> ConfigField.Kind.TOGGLE
            PrimitiveKind.BYTE, PrimitiveKind.SHORT, PrimitiveKind.INT, PrimitiveKind.LONG -> ConfigField.Kind.WHOLE
            PrimitiveKind.FLOAT, PrimitiveKind.DOUBLE -> ConfigField.Kind.DECIMAL
            SerialKind.ENUM -> ConfigField.Kind.CHOICE
            else -> ConfigField.Kind.TEXT
        }
    }

    val choices: List<String>
        get() = if (kind ==
            ConfigField.Kind.CHOICE
        ) {
            (0 until descriptor.elementsCount).map { enumName(descriptor.getElementName(it)) }
        } else {
            emptyList()
        }

    val range: ClosedFloatingPointRange<Double>?
        get() = annotations.firstNotNullOfOrNull { annotation ->
            when (annotation) {
                is Range -> annotation.min.toDouble()..annotation.max.toDouble()
                is DecimalRange -> annotation.min..annotation.max
                else -> null
            }
        }

    val comment: List<String> get() = annotations.filterIsInstance<Comment>().flatMap { it.lines.toList() }

    /** Only the outer value can change nullability when copied. Nested values must have the declared types. */
    fun sameType(other: Slot, module: SerializersModule): Boolean {
        val seen = IdentityHashMap<SerialDescriptor, MutableSet<SerialDescriptor>>()
        fun matches(left: SerialDescriptor, right: SerialDescriptor, outer: Boolean): Boolean {
            if (left === right) return true
            if (!outer && left.isNullable != right.isNullable) return false
            val a = ConfigSchema.resolve(left, module)
            val b = ConfigSchema.resolve(right, module)
            if (a.kind != b.kind || a.elementsCount != b.elementsCount) return false
            if (a.serialName.removeSuffix("?") != b.serialName.removeSuffix("?")) return false
            // A recursive section can reach the same pair again through a nullable child.
            if (!seen.getOrPut(a) { Collections.newSetFromMap(IdentityHashMap()) }.add(b)) return true
            return (0 until a.elementsCount).all { index ->
                matches(a.getElementDescriptor(index), b.getElementDescriptor(index), false)
            }
        }
        return matches(declared, other.declared, true)
    }
}

/** Walks a configuration type along a path, without any value. */
internal object ConfigSchema {
    fun root(descriptor: SerialDescriptor, module: SerializersModule): Slot = slot(descriptor, emptyList(), module)

    // A @Contextual property is edited as the serializer the module gives it, such as a duration as text.
    fun resolve(declared: SerialDescriptor, module: SerializersModule): SerialDescriptor =
        if (declared.kind == SerialKind.CONTEXTUAL) module.getContextualDescriptor(declared) ?: declared else declared

    fun slot(declared: SerialDescriptor, annotations: List<Annotation>, module: SerializersModule, concealed: Boolean = false): Slot =
        Slot(declared, resolve(declared, module), annotations, concealed)

    /** What [step] reaches from [slot], or null when the type has nothing there. */
    fun child(slot: Slot, step: Step, module: SerializersModule): Slot? {
        val descriptor = slot.descriptor
        return when {
            slot.shape == Shape.SECTION && step is Step.Key -> {
                val index = (0 until descriptor.elementsCount).firstOrNull { kebab(descriptor.getElementName(it)) == step.name }
                index?.let { slot(descriptor.getElementDescriptor(it), descriptor.getElementAnnotations(it), module, slot.concealed) }
            }

            slot.shape == Shape.LIST && step is Step.Index -> slot(descriptor.getElementDescriptor(0), emptyList(), module, slot.concealed)

            slot.shape == Shape.MAP && step is Step.Key -> slot(descriptor.getElementDescriptor(1), emptyList(), module, slot.concealed)

            else -> null
        }
    }

    /** What [steps] reach from [root], or null when the type has nothing there. */
    fun at(root: Slot, steps: List<Step>, module: SerializersModule): Slot? =
        steps.fold(root as Slot?) { slot, step -> slot?.let { child(it, step, module) } }

    /** For a map, what its keys are. */
    fun key(slot: Slot, module: SerializersModule): Slot = slot(slot.descriptor.getElementDescriptor(0), emptyList(), module)

    /** Each element of a section, by key, in declaration order. */
    fun elements(slot: Slot, module: SerializersModule): List<Pair<String, Slot>> = with(slot.descriptor) {
        (0 until elementsCount).map { index ->
            kebab(getElementName(index)) to slot(getElementDescriptor(index), getElementAnnotations(index), module, slot.concealed)
        }
    }

    /**
     * Whether [descriptor] holds a [ConfigSecret], or a property marked [SecretValue], anywhere: in a section, a list,
     * a map, a subtype the module registers or a contextual serializer.
     */
    fun holdsSecret(descriptor: SerialDescriptor, module: SerializersModule): Boolean {
        // By identity: List<String> and List<ConfigSecret> share a serial name, and a recursive type reuses its descriptor.
        val seen = Collections.newSetFromMap(IdentityHashMap<SerialDescriptor, Boolean>())
        fun walk(declared: SerialDescriptor): Boolean {
            val read = if (declared.kind == SerialKind.CONTEXTUAL) module.getContextualDescriptor(declared) ?: declared else declared
            if (read.serialName.removeSuffix("?") == NodeDecoder.SECRET) return true
            if (!seen.add(read)) return false
            val subtypes = if (read.kind == PolymorphicKind.OPEN) module.getPolymorphicDescriptors(read) else emptyList()
            val marked = (0 until read.elementsCount).any { index -> read.getElementAnnotations(index).any { it is SecretValue } }
            return marked || (0 until read.elementsCount).any { walk(read.getElementDescriptor(it)) } || subtypes.any(::walk)
        }
        return walk(descriptor)
    }

    /** Whether the section's element [key] has no default, so a new entry must be given one. */
    fun required(slot: Slot, key: String): Boolean = with(slot.descriptor) {
        (0 until elementsCount).any { kebab(getElementName(it)) == key && !isElementOptional(it) }
    }
}
