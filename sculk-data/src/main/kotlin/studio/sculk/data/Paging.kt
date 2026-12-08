package studio.sculk.data

import studio.sculk.SculkFailure
import studio.sculk.SculkResult

/** Keyset paging shared by every repository, so the fake pages exactly as an engine does. */
internal object Paging {
    const val MAX_PAGE = 10_000

    suspend fun <T> pages(
        schema: EntitySchema<T>,
        where: Condition?,
        pageSize: Int,
        select: suspend (Query) -> SculkResult<List<T>>,
        action: suspend (List<T>) -> Unit,
    ): SculkResult<Long> {
        require(pageSize in 1..MAX_PAGE) { "A page is 1 to $MAX_PAGE rows, not $pageSize." }
        val key = schema.key
        val byKey = Order(key.name, key.type, descending = false)
        var after: Any? = null
        var handed = 0L
        while (true) {
            // The key is unique and text sorts by code point everywhere, so "after the last key" never skips or repeats a row.
            val position = after?.let { Condition.Compare(key.name, key.type, Comparison.GT, it) }
            val condition = listOfNotNull(where, position).reduceOrNull { left, right -> left and right }
            val query = (condition?.let(Query::where) ?: Query.all()).orderBy(byKey).limit(pageSize)
            val page = when (val read = select(query)) {
                is SculkResult.Success -> read.value
                is SculkFailure -> return read
            }
            if (page.isEmpty()) return SculkResult.success(handed)
            action(page)
            handed += page.size
            if (page.size < pageSize) return SculkResult.success(handed)
            after = schema.encode(page.last())[key.index]
        }
    }
}
