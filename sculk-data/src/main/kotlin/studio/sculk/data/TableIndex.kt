package studio.sculk.data

import kotlinx.serialization.serializer
import studio.sculk.SculkFailure
import studio.sculk.SculkResult
import studio.sculk.annotation.SculkExperimental
import java.util.zip.CRC32

/**
 * An index on a repository's table over [properties], in that order, declared through
 * [Database.repository]. A [isUnique] index refuses a second row whose values equal another row's in
 * every one of [properties]: the insert, upsert or update that would make one fails with
 * [DatabaseFailure.ConstraintViolated] and changes nothing, on every engine and the fake. A row with
 * null in any of them never conflicts, as in SQL. A plain index only makes lookups, filters and sorts
 * on its leading properties fast.
 *
 * Properties are named as the entity's serial names, as in [Repository.findBy]. An index holds 1 to
 * [MAX_PROPERTIES] properties, at most [MAX_TEXT_PROPERTIES] of them text, and its entry fits
 * [MAX_KEY_BYTES] as InnoDB stores it: 1020 bytes for text, which MySQL and MariaDB keep as
 * `VARCHAR(255)` in utf8mb4, 8 for a `Long` or a `Double`, 4 for an `Int` or a `Float`, 1 for a
 * `Boolean`. A text value of an indexed property is therefore at most 255 characters on every engine,
 * as a text key is.
 */
@SculkExperimental
public class TableIndex private constructor(
    /** The properties indexed, in order. */
    public val properties: List<String>,
    /** Whether the index refuses two rows with equal values in all of [properties]. */
    public val isUnique: Boolean,
) {
    override fun equals(other: Any?): Boolean = other is TableIndex && other.properties == properties && other.isUnique == isUnique

    override fun hashCode(): Int = properties.hashCode() * 31 + isUnique.hashCode()

    override fun toString(): String = "${if (isUnique) "unique" else "index"}(${properties.joinToString(", ")})"

    @SculkExperimental
    public companion object {
        /** The most properties one index holds: MySQL's limit, the smallest of the engines. */
        public const val MAX_PROPERTIES: Int = 16

        /** The most text properties one index holds, so its entry fits InnoDB's 3072 bytes. */
        public const val MAX_TEXT_PROPERTIES: Int = 3

        /** The most bytes one index entry takes, InnoDB's limit; see [TableIndex] for what each property takes. */
        public const val MAX_KEY_BYTES: Int = 3072

        /** A unique index over [first] and [more]. Throws [IllegalArgumentException] for a property named twice. */
        @JvmStatic
        public fun unique(first: String, vararg more: String): TableIndex = TableIndex(names(first, more), isUnique = true)

        /** A plain index over [first] and [more]. Throws [IllegalArgumentException] for a property named twice. */
        @JvmStatic
        public fun of(first: String, vararg more: String): TableIndex = TableIndex(names(first, more), isUnique = false)

        private fun names(first: String, more: Array<out String>): List<String> {
            val names = listOf(first) + more
            require(names.distinct().size == names.size) { "An index names each property once, not $names." }
            require(names.size <= MAX_PROPERTIES) { "An index holds at most $MAX_PROPERTIES properties, not ${names.size}." }
            return names
        }
    }
}

/** Collects the indexes of a table; see [tableIndexes]. */
@SculkExperimental
public class TableIndexesBuilder internal constructor() {
    private val indexes = mutableListOf<TableIndex>()

    /** A unique index over [first] and [more], in that order; see [TableIndex.unique]. */
    public fun unique(first: String, vararg more: String) {
        indexes += TableIndex.unique(first, *more)
    }

    /** A plain index over [first] and [more], in that order; see [TableIndex.of]. */
    public fun index(first: String, vararg more: String) {
        indexes += TableIndex.of(first, *more)
    }

    internal fun build(): List<TableIndex> = indexes.toList()
}

/**
 * The indexes [build] declares, for [Database.repository]:
 * `tableIndexes { unique("player", "site"); index("votedAt") }`.
 */
@SculkExperimental
public fun tableIndexes(build: TableIndexesBuilder.() -> Unit): List<TableIndex> = TableIndexesBuilder().apply(build).build()

/** A declared index checked against its entity: its columns, and the name every engine and the fake know it by. */
internal class SchemaIndex(val name: String, val columns: List<Column>, val unique: Boolean) {
    /** This index once its table [from] is renamed [to]: renamed after it when named after [from], else as it is. */
    fun renamed(from: String, to: String): SchemaIndex {
        val stored = columns.map { it.stored }
        if (!TableRenames.derived(from, name, stored, unique)) return this
        return SchemaIndex(named(to, stored, unique), columns, unique)
    }

    companion object {
        private const val MAX_NAME = 63
        private const val HASHED_PREFIX = MAX_NAME - 9

        /**
         * [declared] checked against [schema]. Throws [IllegalArgumentException] for a property the
         * entity lacks, an index over the key alone, too many text properties, or one index declared twice.
         */
        fun of(schema: EntitySchema<*>, declared: List<TableIndex>): List<SchemaIndex> {
            val properties = schema.columns.map { it.name }
            val indexes = declared.map { index ->
                val columns = index.properties.map { property ->
                    requireNotNull(schema.column(property)) {
                        "${schema.serializer.descriptor.serialName} has no property '$property' to index; it has $properties."
                    }
                }
                require(columns != listOf(schema.key)) {
                    "${schema.table}.${schema.key.name} is the key, which is indexed and unique already."
                }
                require(columns.count { it.type == ColumnType.TEXT } <= TableIndex.MAX_TEXT_PROPERTIES) {
                    "$index holds more than ${TableIndex.MAX_TEXT_PROPERTIES} text properties; MySQL and MariaDB could not index it."
                }
                val bytes = columns.sumOf { keyBytes(it.type) }
                require(bytes <= TableIndex.MAX_KEY_BYTES) {
                    "$index takes $bytes bytes per entry as InnoDB stores it (text 1020, Long and Double 8, Int and Float 4, " +
                        "Boolean 1), over its ${TableIndex.MAX_KEY_BYTES}; MySQL and MariaDB could not index it. Index fewer properties."
                }
                SchemaIndex(name(schema.table, columns, index.isUnique), columns, index.isUnique)
            }
            val twice = indexes.groupBy { index -> index.columns.map { it.stored.lowercase() } }.values.firstOrNull { it.size > 1 }
            require(twice == null) { "${schema.table} declares an index over ${twice?.first()?.columns?.map { it.name }} twice." }
            return indexes
        }

        // utf8mb4 is up to four bytes a character, and InnoDB sizes a VARCHAR(255) key part for the worst case.
        private fun keyBytes(type: ColumnType): Int = when (type) {
            ColumnType.TEXT -> EntitySchema.MAX_TEXT_KEY * 4
            ColumnType.BIGINT, ColumnType.DOUBLE -> 8
            ColumnType.INTEGER, ColumnType.REAL -> 4
            ColumnType.BOOLEAN -> 1
        }

        /**
         * `table_a_b_key` for a unique index and `table_a_b_idx` for a plain one, as PostgreSQL names
         * them; index names share one namespace per schema there, so the table is part of it. A name
         * past 63 characters keeps its start and ends in a hash of the whole.
         */
        fun name(table: String, columns: List<Column>, unique: Boolean): String = named(table, columns.map { it.stored }, unique)

        /** [name] of an index over the columns stored as [columns]. */
        fun named(table: String, columns: List<String>, unique: Boolean): String {
            val full = "${table}_${columns.joinToString("_")}_${if (unique) "key" else "idx"}"
            if (full.length <= MAX_NAME) return full
            val hash = CRC32().apply { update(full.toByteArray()) }.value
            return "${full.take(HASHED_PREFIX)}_${"%08x".format(hash)}"
        }
    }
}

/** A text value of an indexed column too long for MySQL and MariaDB to index, or null when [value] is fine. */
internal fun indexedTextFailure(schema: EntitySchema<*>, column: Column, value: Any?): SculkFailure? {
    if (value !is String || column !in schema.indexedText) return null
    val length = value.codePointCount(0, value.length)
    if (length <= EntitySchema.MAX_TEXT_KEY) return null
    return SculkFailure.InvalidInput(
        "${schema.table}.${column.name}",
        "an indexed text of at most ${EntitySchema.MAX_TEXT_KEY} characters",
        "$length characters",
        "MySQL and MariaDB index text as VARCHAR(255), so every engine holds indexed text to that length.",
    )
}

/** The first text value of an indexed column in [row] too long to index, or null. */
internal fun indexedTextFailure(schema: EntitySchema<*>, row: Row): SculkFailure? =
    schema.indexedText.firstNotNullOfOrNull { column -> indexedTextFailure(schema, column, row[column.index]) }

/** The first value [assignments] set on an indexed text column that is too long to index, or null. */
internal fun indexedAssignmentFailure(schema: EntitySchema<*>, assignments: List<Assignment>): SculkFailure? =
    assignments.firstNotNullOfOrNull { assignment ->
        schema.column(assignment.property)?.let { column ->
            assignment.values.firstNotNullOfOrNull { indexedTextFailure(schema, column, it) }
        }
    }

/**
 * [Database.repository] with the serializers of [T] and [K] and the indexes [indexes] declares:
 * `database.repository<Vote, Long>("votes") { unique("player", "site"); index("votedAt") }`.
 */
@SculkExperimental
public suspend inline fun <reified T : Any, reified K : Any> Database.repository(
    table: String,
    noinline indexes: TableIndexesBuilder.() -> Unit,
): SculkResult<Repository<T, K>> = repository(serializer<T>(), serializer<K>(), table, RepositoryOptions(indexes = tableIndexes(indexes)))
