package studio.sculk.leaderboard

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import org.junit.jupiter.api.io.TempDir
import studio.sculk.data.Database
import studio.sculk.data.sqlite.Sqlite
import studio.sculk.getOrThrow
import java.nio.file.Path

class MemoryLeaderboardStoreTest : LeaderboardStoreContract() {
    override suspend fun store(): LeaderboardStore = LeaderboardStore.memory()
}

class SqlLeaderboardStoreTest : LeaderboardStoreContract() {
    @TempDir
    lateinit var directory: Path

    private var database: Database? = null

    override suspend fun store(): LeaderboardStore {
        val opened = database ?: Database.open(scope, Sqlite.file(directory.resolve("boards.db"))).getOrThrow().also { database = it }
        return LeaderboardStore.sql(opened).getOrThrow()
    }

    @Test
    fun `opening the store twice finds the table and index it made`() = real {
        store()
        store()
        val indexes = database?.connection { connection ->
            connection.metaData.getIndexInfo(null, null, "sculk_leaderboards", false, false).use { rows ->
                generateSequence { if (rows.next()) rows.getString("INDEX_NAME") else null }.toList()
            }
        }?.getOrThrow()
        assertEquals(true, indexes?.contains("sculk_leaderboards_rank"), indexes.toString())
    }

    @Test
    fun `a table name that is not a plain identifier is a programming error`() = real {
        val opened = Database.open(scope, Sqlite.file(directory.resolve("other.db"))).getOrThrow()
        assertThrows<IllegalArgumentException> { LeaderboardStore.sql(opened, "boards; DROP TABLE x") }
    }
}
