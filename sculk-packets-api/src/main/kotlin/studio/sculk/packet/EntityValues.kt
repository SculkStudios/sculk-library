package studio.sculk.packet

import net.kyori.adventure.text.Component
import studio.sculk.annotation.SculkExperimental

/**
 * A modelled entity metadata field. The base fields belong to every entity and keep their index on
 * every supported version; [BILLBOARD] belongs to display entities and [TEXT] to text displays, at
 * indices Sculk maps per Minecraft version (`EntityLayout`).
 *
 * The seven flag fields share one byte on the wire: a packet that sets any of them sets all seven,
 * the ones left out as false.
 */
@SculkExperimental
public class EntityField<T> private constructor(public val name: String, internal val kind: Kind, internal val flagBit: Int = 0) {
    internal enum class Kind { FLAG, OPTIONAL_COMPONENT, BOOLEAN, BILLBOARD, COMPONENT }

    /** True for fields only display entities carry, which a metadata packet of unknown entity type never decodes. */
    public val displayOnly: Boolean get() = kind == Kind.BILLBOARD || kind == Kind.COMPONENT

    override fun toString(): String = name

    @SculkExperimental
    public companion object {
        public val ON_FIRE: EntityField<Boolean> = EntityField("on_fire", Kind.FLAG, 0x01)
        public val SNEAKING: EntityField<Boolean> = EntityField("sneaking", Kind.FLAG, 0x02)
        public val SPRINTING: EntityField<Boolean> = EntityField("sprinting", Kind.FLAG, 0x08)
        public val SWIMMING: EntityField<Boolean> = EntityField("swimming", Kind.FLAG, 0x10)
        public val INVISIBLE: EntityField<Boolean> = EntityField("invisible", Kind.FLAG, 0x20)
        public val GLOWING: EntityField<Boolean> = EntityField("glowing", Kind.FLAG, 0x40)
        public val FALL_FLYING: EntityField<Boolean> = EntityField("fall_flying", Kind.FLAG, 0x80)

        /** The name above the entity; null removes it. */
        public val CUSTOM_NAME: EntityField<Component?> = EntityField("custom_name", Kind.OPTIONAL_COMPONENT)
        public val CUSTOM_NAME_VISIBLE: EntityField<Boolean> = EntityField("custom_name_visible", Kind.BOOLEAN)
        public val SILENT: EntityField<Boolean> = EntityField("silent", Kind.BOOLEAN)
        public val NO_GRAVITY: EntityField<Boolean> = EntityField("no_gravity", Kind.BOOLEAN)

        /** How a display entity turns towards its viewer. */
        public val BILLBOARD: EntityField<Billboard> = EntityField("billboard", Kind.BILLBOARD)

        /** A text display's text. */
        public val TEXT: EntityField<Component> = EntityField("text", Kind.COMPONENT)

        public val FLAGS: List<EntityField<Boolean>> = listOf(ON_FIRE, SNEAKING, SPRINTING, SWIMMING, INVISIBLE, GLOWING, FALL_FLYING)

        public val ALL: List<EntityField<*>> = FLAGS + listOf(CUSTOM_NAME, CUSTOM_NAME_VISIBLE, SILENT, NO_GRAVITY, BILLBOARD, TEXT)
    }
}

/** How a display entity turns towards its viewer, in Minecraft's order. */
@SculkExperimental
public enum class Billboard { FIXED, VERTICAL, HORIZONTAL, CENTER }

/**
 * Values for some [EntityField]s. A field left out is not sent, and in an observed packet means the
 * server did not send it. Immutable.
 */
@SculkExperimental
public class EntityValues private constructor(private val values: Map<EntityField<*>, Any?>) {
    /** The fields present, in [EntityField.ALL] order. */
    public val fields: List<EntityField<*>> get() = EntityField.ALL.filter { it in values }

    public fun has(field: EntityField<*>): Boolean = field in values

    /** The value of [field]; throws [NoSuchElementException] when it is not present. */
    public fun <T> value(field: EntityField<T>): T {
        if (field !in values) throw NoSuchElementException("$field is not among these values: $fields")
        @Suppress("UNCHECKED_CAST")
        return values[field] as T
    }

    /** These values with [field] set to [value]. */
    public fun <T> with(field: EntityField<T>, value: T): EntityValues = EntityValues(values + (field to value))

    /** These values without [field]. */
    public fun without(field: EntityField<*>): EntityValues = EntityValues(values - field)

    /** These values with every field [other] has set to its value there. */
    public fun merge(other: EntityValues): EntityValues = EntityValues(values + other.values)

    override fun equals(other: Any?): Boolean = other is EntityValues && other.values == values

    override fun hashCode(): Int = values.hashCode()

    override fun toString(): String = fields.joinToString(prefix = "EntityValues(", postfix = ")") { "$it=${values[it]}" }

    /** Collects values for [entityValues]. */
    @SculkExperimental
    public class Builder internal constructor() {
        private val values = LinkedHashMap<EntityField<*>, Any?>()

        public fun <T> set(field: EntityField<T>, value: T) {
            values[field] = value
        }

        internal fun build(): EntityValues = EntityValues(LinkedHashMap(values))
    }

    @SculkExperimental
    public companion object {
        public val EMPTY: EntityValues = EntityValues(emptyMap())

        /** The values [block] sets. */
        public fun of(block: Builder.() -> Unit): EntityValues = Builder().apply(block).build()
    }
}
