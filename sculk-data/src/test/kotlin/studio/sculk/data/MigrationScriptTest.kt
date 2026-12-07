package studio.sculk.data

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotEquals
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows

class MigrationScriptTest {
    @Test
    fun `parse splits at semicolons outside quotes and comments and drops comment-only chunks`() {
        val script = MigrationScript.parse(
            1,
            "create",
            """
            -- players; their coins
            CREATE TABLE p (id INT, note TEXT DEFAULT 'a;b'); /* a ; comment */
            INSERT INTO p VALUES (1, 'it''s; fine');
            UPDATE "p;q" SET x = 1
            ;
            -- trailing comment
            """.trimIndent(),
        )

        assertEquals(
            listOf(
                "-- players; their coins\nCREATE TABLE p (id INT, note TEXT DEFAULT 'a;b')",
                "/* a ; comment */\nINSERT INTO p VALUES (1, 'it''s; fine')",
                "UPDATE \"p;q\" SET x = 1",
            ),
            script.statements,
        )
    }

    @Test
    fun `the checksum ignores line endings and surrounding whitespace but not content`() {
        val unix = MigrationScript(1, "a", listOf("CREATE TABLE t (\n  id INT\n)"))
        val windows = MigrationScript(1, "a", listOf("  CREATE TABLE t (\r\n  id INT\r\n)\n"))
        val edited = MigrationScript(1, "a", listOf("CREATE TABLE t (\n  id BIGINT\n)"))

        assertEquals(unix.checksum, windows.checksum)
        assertNotEquals(unix.checksum, edited.checksum)
        assertEquals(64, unix.checksum.length)
    }

    @Test
    fun `a script needs a positive version, a description and statements`() {
        assertThrows<IllegalArgumentException> { MigrationScript(0, "a", listOf("SELECT 1")) }
        assertThrows<IllegalArgumentException> { MigrationScript(1, " ", listOf("SELECT 1")) }
        assertThrows<IllegalArgumentException> { MigrationScript(1, "a", emptyList()) }
        assertThrows<IllegalArgumentException> { MigrationScript.parse(1, "a", "-- nothing") }
    }
}
