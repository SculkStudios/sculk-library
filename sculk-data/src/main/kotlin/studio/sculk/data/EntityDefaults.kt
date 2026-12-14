package studio.sculk.data

import kotlinx.serialization.descriptors.SerialDescriptor
import kotlinx.serialization.encoding.AbstractDecoder
import kotlinx.serialization.encoding.CompositeDecoder
import kotlinx.serialization.modules.EmptySerializersModule
import kotlinx.serialization.modules.SerializersModule

/**
 * The Kotlin defaults of an entity's properties, in storage form. kotlinx.serialization keeps a
 * default in the generated constructor, not the descriptor, so the entity is decoded with only its
 * required properties given, each optional one left to its default, and the result encoded.
 *
 * It is decoded once per placeholder set, and a default counts only when every decode gives the same
 * value: one computed from another property or drawn at random is not a constant a column could hold.
 */
internal object EntityDefaults {
    private const val VARIANTS = 3

    fun of(schema: EntitySchema<*>): Map<Column, Any?> {
        // A key's default, such as a generated key's 0, is a placeholder, never a value for every row.
        val optional = schema.columns.filter { it.optional && it !== schema.key }
        if (optional.isEmpty()) return emptyMap()
        // An init block may refuse every placeholder; such an entity then has no defaults a column could take.
        val rows = runCatching { (0 until VARIANTS).map { variant -> defaultRow(schema, variant) } }.getOrNull() ?: return emptyMap()
        return optional.filter { column -> rows.all { it[column.index] == rows.first()[column.index] } }
            .associateWith { rows.first()[it.index] }
    }

    private fun <T> defaultRow(schema: EntitySchema<T>, variant: Int): Row =
        schema.encode(schema.serializer.deserialize(PlaceholderDecoder(schema, variant)))

    /** Gives each required property the placeholder of [variant] and skips every optional one. */
    private class PlaceholderDecoder(private val schema: EntitySchema<*>, private val variant: Int) : AbstractDecoder() {
        override val serializersModule: SerializersModule = EmptySerializersModule()
        private var next = 0

        override fun beginStructure(descriptor: SerialDescriptor): CompositeDecoder = this

        override fun decodeSequentially(): Boolean = false

        override fun decodeElementIndex(descriptor: SerialDescriptor): Int {
            while (next < schema.columns.size) {
                val column = schema.columns[next++]
                if (!column.optional) return column.index
            }
            return CompositeDecoder.DECODE_DONE
        }

        override fun decodeNotNullMark(): Boolean = variant != 0

        override fun decodeNull(): Nothing? = null

        override fun decodeBoolean(): Boolean = variant != 0

        override fun decodeByte(): Byte = number().toByte()

        override fun decodeShort(): Short = number().toShort()

        override fun decodeInt(): Int = number()

        override fun decodeLong(): Long = number().toLong()

        override fun decodeFloat(): Float = number().toFloat()

        override fun decodeDouble(): Double = number().toDouble()

        override fun decodeChar(): Char = "abz"[variant]

        override fun decodeString(): String = listOf("", "a", "Zz9")[variant]

        override fun decodeEnum(enumDescriptor: SerialDescriptor): Int = when (variant) {
            0 -> 0
            1 -> enumDescriptor.elementsCount - 1
            else -> enumDescriptor.elementsCount / 2
        }

        private fun number(): Int = listOf(0, 1, -7)[variant]
    }
}
