package studio.sculk.data

import kotlinx.serialization.DeserializationStrategy
import kotlinx.serialization.SerializationStrategy
import kotlinx.serialization.descriptors.SerialDescriptor
import kotlinx.serialization.encoding.AbstractDecoder
import kotlinx.serialization.encoding.AbstractEncoder
import kotlinx.serialization.encoding.CompositeDecoder
import kotlinx.serialization.encoding.CompositeEncoder
import kotlinx.serialization.modules.EmptySerializersModule
import kotlinx.serialization.modules.SerializersModule
import java.sql.PreparedStatement
import java.sql.ResultSet
import java.sql.Types

/**
 * Column values in their storage form: `Boolean`, `Int` (bytes and shorts widened), `Long`,
 * `Float`, `Double`, or `String` (characters, and enums by serial name), or null.
 */
internal typealias Row = List<Any?>

/** A stored row the entity cannot be read from. */
internal class RowException(val column: String, val expected: String, val received: String, val hint: String? = null) :
    RuntimeException("$column: expected $expected, found $received")

/** Turns kotlinx encode calls for scalars into storage values; a structure inside a value is refused. */
internal abstract class ScalarEncoder : AbstractEncoder() {
    override val serializersModule: SerializersModule = EmptySerializersModule()

    protected abstract fun put(value: Any?)

    override fun encodeNull() = put(null)

    override fun encodeBoolean(value: Boolean) = put(value)

    override fun encodeByte(value: Byte) = put(value.toInt())

    override fun encodeShort(value: Short) = put(value.toInt())

    override fun encodeInt(value: Int) = put(value)

    override fun encodeLong(value: Long) = put(value)

    override fun encodeFloat(value: Float) = put(value)

    override fun encodeDouble(value: Double) = put(value)

    override fun encodeChar(value: Char) = put(value.toString())

    override fun encodeString(value: String) = put(value)

    override fun encodeEnum(enumDescriptor: SerialDescriptor, index: Int) = put(enumDescriptor.getElementName(index))
}

/** Encodes one entity into a [Row] ordered as its [EntitySchema] columns. */
internal class RowEncoder(size: Int) : ScalarEncoder() {
    private val values = arrayOfNulls<Any?>(size)
    private var current = -1
    private var depth = 0

    val row: Row get() = values.toList()

    override fun put(value: Any?) {
        values[current] = value
    }

    override fun beginStructure(descriptor: SerialDescriptor): CompositeEncoder {
        require(depth++ == 0) { "${descriptor.serialName} is nested inside an entity; a column holds one value." }
        return this
    }

    override fun endStructure(descriptor: SerialDescriptor) {
        depth--
    }

    override fun encodeElement(descriptor: SerialDescriptor, index: Int): Boolean {
        current = index
        return true
    }
}

/** Encodes a single key or comparison value. */
internal class ValueEncoder : ScalarEncoder() {
    var value: Any? = null
        private set

    override fun put(value: Any?) {
        this.value = value
    }

    override fun beginStructure(descriptor: SerialDescriptor): CompositeEncoder =
        throw IllegalArgumentException("${descriptor.serialName} is a structure; a column holds one value.")
}

internal fun <T> EntitySchema<T>.encode(entity: T): Row = RowEncoder(columns.size).also { serializer.serialize(it, entity) }.row

internal fun <V> encodeValue(serializer: SerializationStrategy<V>, value: V): Any? = ValueEncoder().also {
    serializer.serialize(it, value)
}.value

/**
 * Decodes an entity from a [Row]. A null in a column whose property has a default and is not
 * nullable leaves the default in place: that is how a column added by migration reads for rows that
 * were already there.
 */
internal class RowDecoder(private val schema: EntitySchema<*>, private val row: Row) : AbstractDecoder() {
    override val serializersModule: SerializersModule = EmptySerializersModule()
    private var next = 0
    private var current = -1

    override fun beginStructure(descriptor: SerialDescriptor): CompositeDecoder = this

    override fun decodeSequentially(): Boolean = false

    override fun decodeElementIndex(descriptor: SerialDescriptor): Int {
        while (next < schema.columns.size) {
            val column = schema.columns[next++]
            if (row[column.index] == null && column.optional && !column.nullable) continue
            current = column.index
            return current
        }
        return CompositeDecoder.DECODE_DONE
    }

    override fun decodeNotNullMark(): Boolean = row[current] != null

    override fun decodeNull(): Nothing? = null

    private fun value(): Any {
        val column = schema.columns[current]
        return row[current] ?: throw RowException(
            "${schema.table}.${column.name}",
            "a value",
            "NULL",
            "The column was probably added after these rows were written: give the property a default, or fill the column.",
        )
    }

    override fun decodeBoolean(): Boolean = value() as Boolean

    override fun decodeByte(): Byte = (value() as Int).toByte()

    override fun decodeShort(): Short = (value() as Int).toShort()

    override fun decodeInt(): Int = value() as Int

    override fun decodeLong(): Long = value() as Long

    override fun decodeFloat(): Float = value() as Float

    override fun decodeDouble(): Double = value() as Double

    override fun decodeString(): String = value() as String

    override fun decodeChar(): Char {
        val text = value() as String
        return text.singleOrNull() ?: throw RowException("${schema.table}.${schema.columns[current].name}", "one character", "'$text'")
    }

    override fun decodeEnum(enumDescriptor: SerialDescriptor): Int {
        val name = value() as String
        val index = enumDescriptor.getElementIndex(name)
        if (index != CompositeDecoder.UNKNOWN_NAME) return index
        val known = (0 until enumDescriptor.elementsCount).map(enumDescriptor::getElementName)
        throw RowException("${schema.table}.${schema.columns[current].name}", "one of $known", "'$name'")
    }
}

internal fun <T> EntitySchema<T>.decode(row: Row): T = serializer.deserialize(RowDecoder(this, row))

/** Decodes a single value in storage form, such as a generated key. */
internal class ValueDecoder(private val value: Any) : AbstractDecoder() {
    override val serializersModule: SerializersModule = EmptySerializersModule()

    override fun decodeElementIndex(descriptor: SerialDescriptor): Int =
        throw IllegalArgumentException("${descriptor.serialName} is a structure; a column holds one value.")

    override fun decodeInt(): Int = (value as Number).toInt()

    override fun decodeLong(): Long = (value as Number).toLong()

    override fun decodeByte(): Byte = (value as Number).toByte()

    override fun decodeShort(): Short = (value as Number).toShort()

    override fun decodeBoolean(): Boolean = value as Boolean

    override fun decodeFloat(): Float = value as Float

    override fun decodeDouble(): Double = value as Double

    override fun decodeString(): String = value as String
}

internal fun <V> decodeValue(serializer: DeserializationStrategy<V>, value: Any): V = serializer.deserialize(ValueDecoder(value))

internal fun sqlType(type: ColumnType): Int = when (type) {
    ColumnType.BOOLEAN -> Types.BOOLEAN
    ColumnType.INTEGER -> Types.INTEGER
    ColumnType.BIGINT -> Types.BIGINT
    ColumnType.REAL -> Types.REAL
    ColumnType.DOUBLE -> Types.DOUBLE
    ColumnType.TEXT -> Types.VARCHAR
}

/** Binds [value], in storage form, as parameter [position] of a column of [type]. */
internal fun PreparedStatement.bind(position: Int, type: ColumnType, value: Any?) {
    if (value == null) return setNull(position, sqlType(type))
    when (type) {
        ColumnType.BOOLEAN -> setBoolean(position, value as Boolean)

        ColumnType.INTEGER -> setInt(position, value as Int)

        ColumnType.BIGINT -> setLong(position, value as Long)

        // Widened exactly: MySQL drivers send a float as its shortest decimal, which the server reads as a
        // double, so a stored 0.1f would not equal a bound 0.1f or compare as the fake does.
        ColumnType.REAL -> setDouble(position, (value as Float).toDouble())

        ColumnType.DOUBLE -> setDouble(position, value as Double)

        ColumnType.TEXT -> setString(position, value as String)
    }
}

/** The current row of a result selected as [EntitySchema.columns], in storage form. */
internal fun ResultSet.row(schema: EntitySchema<*>): Row = schema.columns.map { column -> value(column.index + 1, column.type) }

/** Column [position] of the current row, read as a column of [type], in storage form. */
internal fun ResultSet.value(position: Int, type: ColumnType): Any? {
    val value: Any? = when (type) {
        ColumnType.BOOLEAN -> getBoolean(position)
        ColumnType.INTEGER -> getInt(position)
        ColumnType.BIGINT -> getLong(position)
        ColumnType.REAL -> getFloat(position)
        ColumnType.DOUBLE -> getDouble(position)
        ColumnType.TEXT -> getString(position)
    }
    return if (wasNull()) null else value
}
