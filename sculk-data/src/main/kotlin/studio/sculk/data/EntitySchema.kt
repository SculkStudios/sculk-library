package studio.sculk.data

import kotlinx.serialization.KSerializer
import kotlinx.serialization.descriptors.PrimitiveKind
import kotlinx.serialization.descriptors.SerialDescriptor
import kotlinx.serialization.descriptors.SerialKind
import kotlinx.serialization.descriptors.StructureKind

/**
 * One property of an entity and the column that stores it; [index] is both the element index and the
 * column position. [name] is the property's serial name, which queries use, and [stored] the column's.
 */
internal class Column(
    val name: String,
    val index: Int,
    val type: ColumnType,
    val nullable: Boolean,
    val optional: Boolean,
    val stored: String = name,
)

/** The table an entity maps to, derived from its descriptor, and the indexes its repository declares. */
internal class EntitySchema<T>(
    val serializer: KSerializer<T>,
    val table: String,
    val columns: List<Column>,
    val key: Column,
    val generatedKey: Boolean,
    val indexes: List<SchemaIndex> = emptyList(),
) {
    /** Text columns in any index, which MySQL and MariaDB keep as `VARCHAR(255)` so they can be indexed. */
    val indexedText: Set<Column> = indexes.flatMap { it.columns }.filter { it.type == ColumnType.TEXT }.toSet()

    /**
     * The storage value of each property's Kotlin default, for the properties whose default is a
     * constant; see [EntityDefaults]. A property missing here has no default or one that varies.
     */
    val defaults: Map<Column, Any?> by lazy { EntityDefaults.of(this) }

    fun column(property: String): Column? = columns.firstOrNull { it.name == property }

    /** This schema with [declared] indexes. Throws [IllegalArgumentException] as [SchemaIndex.of] does. */
    fun withIndexes(declared: List<TableIndex>): EntitySchema<T> =
        if (declared.isEmpty()) this else EntitySchema(serializer, table, columns, key, generatedKey, SchemaIndex.of(this, declared))

    /** This schema in the table [to], its indexes named after [table] renamed after [to], as [Database.renameTables] leaves them. */
    fun renamed(to: String): EntitySchema<T> =
        EntitySchema(serializer, to, columns, key, generatedKey, indexes.map { it.renamed(table, to) })

    /** The column of [property], checked to store values of [type]. Throws [IllegalArgumentException] otherwise. */
    fun column(property: String, type: ColumnType): Column {
        val column = requireNotNull(column(property)) {
            "${serializer.descriptor.serialName} has no property '$property'; it has ${columns.map { it.name }}."
        }
        require(column.type == type) { "$table.$property is stored as ${column.type}, but the value given is $type." }
        return column
    }

    companion object {
        /** Characters a text key may hold on every engine: MySQL and MariaDB index it as `VARCHAR(255)`. */
        const val MAX_TEXT_KEY = 255

        // PostgreSQL's limit; the smallest of the supported engines, so a name valid here is valid on all of them.
        private const val MAX_IDENTIFIER = 63
        private val IDENTIFIER = Regex("[A-Za-z_][A-Za-z0-9_]*")

        /**
         * The schema of [serializer] in [table], keyed by a property of [id]'s type, each property in
         * the column [naming] gives it. Throws [IllegalArgumentException] for an entity that cannot be stored.
         */
        fun <T> of(
            serializer: KSerializer<T>,
            id: KSerializer<*>,
            table: String,
            naming: ColumnNaming = ColumnNaming.PROPERTY,
        ): EntitySchema<T> {
            val descriptor = serializer.descriptor
            require(descriptor.kind == StructureKind.CLASS) {
                "${descriptor.serialName} is not a class with properties, so it cannot be stored as rows."
            }
            identifier(table, "table name")
            val columns = (0 until descriptor.elementsCount).map { index -> column(descriptor, index, naming) }
            val duplicate = columns.groupBy { it.stored.lowercase() }.values.firstOrNull { it.size > 1 }
            require(duplicate == null) {
                "${descriptor.serialName} has properties ${duplicate?.map { it.name }} stored in columns " +
                    "${duplicate?.map { it.stored }} that differ only in case; MySQL would see one column."
            }
            val keys = columns.filter { column -> descriptor.getElementAnnotations(column.index).any { it is Id } }
            require(keys.size == 1) { "${descriptor.serialName} must mark exactly one property with @Id, but marks ${keys.size}." }
            val key = keys.single()
            require(!key.nullable) { "${descriptor.serialName}.${key.name} is the key, so it cannot be nullable." }
            require(typeOf(id.descriptor) == key.type && !id.descriptor.isNullable) {
                "${descriptor.serialName}.${key.name} is stored as ${key.type}, but the id serializer ${id.descriptor.serialName} " +
                    "stores as ${typeOf(id.descriptor) ?: "a structure"}."
            }
            val generated = descriptor.getElementAnnotations(key.index).any { it is GeneratedKey }
            require(columns.none { it !== key && descriptor.getElementAnnotations(it.index).any { mark -> mark is GeneratedKey } }) {
                "${descriptor.serialName} marks @GeneratedKey on a property that is not its @Id."
            }
            if (generated) {
                require(key.type == ColumnType.INTEGER || key.type == ColumnType.BIGINT) {
                    "${descriptor.serialName}.${key.name} is a generated key, so it is an Int or a Long, not ${key.type}."
                }
                require(columns.size > 1) { "${descriptor.serialName} has only its generated key; give it at least one other property." }
            }
            return EntitySchema(serializer, table, columns, key, generated)
        }

        /** The column type of a value with [descriptor], looking through value classes; null for a structure. */
        fun typeOf(descriptor: SerialDescriptor): ColumnType? {
            var current = descriptor
            while (current.isInline) current = current.getElementDescriptor(0)
            return when (current.kind) {
                PrimitiveKind.BOOLEAN -> ColumnType.BOOLEAN
                PrimitiveKind.BYTE, PrimitiveKind.SHORT, PrimitiveKind.INT -> ColumnType.INTEGER
                PrimitiveKind.LONG -> ColumnType.BIGINT
                PrimitiveKind.FLOAT -> ColumnType.REAL
                PrimitiveKind.DOUBLE -> ColumnType.DOUBLE
                PrimitiveKind.CHAR, PrimitiveKind.STRING, SerialKind.ENUM -> ColumnType.TEXT
                else -> null
            }
        }

        private fun column(descriptor: SerialDescriptor, index: Int, naming: ColumnNaming): Column {
            val name = descriptor.getElementName(index)
            val element = descriptor.getElementDescriptor(index)
            identifier(name, "property name of ${descriptor.serialName}")
            val stored = naming.column(name)
            identifier(stored, "column name of ${descriptor.serialName}.$name")
            val type = requireNotNull(typeOf(element)) {
                "${descriptor.serialName}.$name is a ${element.kind}; a column holds a boolean, number, character, string or enum, " +
                    "or a value class over one. Store nested data in its own table."
            }
            val optional = descriptor.isElementOptional(index)
            return Column(name, index, type, nullable = element.isNullable, optional = optional, stored = stored)
        }

        fun identifier(name: String, what: String) {
            require(name.length <= MAX_IDENTIFIER && IDENTIFIER.matches(name)) {
                "The $what '$name' is not a plain identifier: use letters, digits and underscores, start with a letter, " +
                    "and keep it to $MAX_IDENTIFIER characters (set one with @SerialName)."
            }
        }
    }
}
