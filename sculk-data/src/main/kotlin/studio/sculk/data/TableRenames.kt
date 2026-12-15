package studio.sculk.data

import studio.sculk.SculkFailure

/** The checks and the plan of [Database.renameTables], shared by the engines and the fake. */
internal object TableRenames {
    /** A rename that cannot run as the tables stand; nothing was renamed. */
    class Refused(val failure: SculkFailure) : Exception(failure.message)

    /** Throws [IllegalArgumentException] for no renames, a name that is not a plain identifier, or a table renamed to its own name. */
    fun check(renames: List<Pair<String, String>>) {
        require(renames.isNotEmpty()) { "renameTables renames at least one table." }
        renames.forEach { (from, to) ->
            EntitySchema.identifier(from, "table name")
            EntitySchema.identifier(to, "table name")
            require(!from.equals(to, ignoreCase = true)) { "The table $from is renamed to its own name." }
        }
    }

    /**
     * Each table [renames] moves, as it stands when its turn comes: from [find] for a name no earlier
     * rename touched, else as [move] left it under its new name. Throws [Refused] for a table that is
     * not there or a name that is taken then.
     */
    fun <S : Any> walk(renames: List<Pair<String, String>>, find: (String) -> S?, move: (S, String) -> S): List<S> {
        val touched = HashMap<String, S?>()
        fun lookup(name: String): S? = if (name.lowercase() in touched) touched[name.lowercase()] else find(name)
        return renames.map { (from, to) ->
            val table = lookup(from) ?: throw refused(renames, "there is no table $from")
            if (lookup(to) != null) throw refused(renames, "the name $to is already a table's")
            touched[from.lowercase()] = null
            touched[to.lowercase()] = move(table, to)
            table
        }
    }

    /** Whether [index] of [table] carries the name Sculk derives from the table and its columns. */
    fun derived(table: String, index: String, columns: List<String>, unique: Boolean): Boolean =
        index.equals(SchemaIndex.named(table, columns, unique), ignoreCase = true)

    /** The statements renaming [shape]'s derived indexes after [to], the table's new name. */
    fun indexes(dialect: Dialect, shape: TableShape, to: String): List<String> = shape.indexes
        .filter { derived(shape.name, it.name, it.columns, it.isUnique) }
        .flatMap { index ->
            val renamed = SchemaIndex.named(to, index.columns, index.isUnique)
            dialect.renameIndex(to, index.name, renamed, index.columns, index.isUnique)
        }

    /** [shape] once renamed to [to], its derived indexes renamed with it. */
    fun moved(shape: TableShape, to: String): TableShape = TableShape(
        to,
        shape.columns,
        shape.primaryKey,
        shape.indexes.map { index ->
            if (!derived(shape.name, index.name, index.columns, index.isUnique)) return@map index
            IndexShape(SchemaIndex.named(to, index.columns, index.isUnique), index.columns, index.isUnique)
        },
    )

    private fun refused(renames: List<Pair<String, String>>, reason: String) = Refused(
        SculkFailure.InvalidInput(
            "table renames ${renames.joinToString { "${it.first} to ${it.second}" }}",
            "existing tables, each renamed to a free name",
            reason,
            "Nothing was renamed; check the names with Database.tableExists.",
        ),
    )
}
