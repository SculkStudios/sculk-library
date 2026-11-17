package studio.sculk.data.sqlite

import studio.sculk.data.ColumnType
import studio.sculk.data.Dialect
import studio.sculk.data.DriverSupport
import java.sql.SQLException

/** SQLite 3.24 or later, for `ON CONFLICT ... DO UPDATE`. */
internal object SqliteDialect : Dialect {
    // SQLITE_CONSTRAINT; extended codes such as SQLITE_CONSTRAINT_PRIMARYKEY keep it in the low byte.
    private const val SQLITE_CONSTRAINT = 19

    override val name: String get() = "SQLite"

    override fun quote(identifier: String): String = DriverSupport.quote(identifier, '"')

    // SQLite stores by affinity: INTEGER holds every integer width and booleans as 0 and 1, REAL is eight bytes.
    override fun columnType(type: ColumnType, key: Boolean): String = when (type) {
        ColumnType.BOOLEAN, ColumnType.INTEGER, ColumnType.BIGINT -> "INTEGER"
        ColumnType.REAL, ColumnType.DOUBLE -> "REAL"
        ColumnType.TEXT -> "TEXT"
    }

    override fun upsert(table: String, columns: List<String>, key: String): String =
        DriverSupport.onConflictUpsert(this, table, columns, key)

    override fun isConstraintViolation(error: SQLException): Boolean =
        (error.errorCode and 0xFF) == SQLITE_CONSTRAINT || super.isConstraintViolation(error)
}
