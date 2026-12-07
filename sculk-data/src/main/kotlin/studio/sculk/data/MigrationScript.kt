package studio.sculk.data

import studio.sculk.annotation.SculkExperimental
import java.security.MessageDigest

/**
 * One versioned change to a database: [statements] run in order, once, and [Database.migrate]
 * records [version] and [checksum] in the history table. Scripts are trusted SQL written with the
 * plugin, like templates; never build one from a value.
 *
 * Throws [IllegalArgumentException] for a [version] below 1, a blank [description] or one longer
 * than 200 characters, or no statements, or a blank one.
 */
@SculkExperimental
public class MigrationScript(public val version: Int, public val description: String, public val statements: List<String>) {
    init {
        require(version >= 1) { "A migration version is at least 1, but was $version." }
        require(description.isNotBlank() && description.length <= MAX_DESCRIPTION) {
            "Migration $version needs a description of 1 to $MAX_DESCRIPTION characters."
        }
        require(statements.isNotEmpty() && statements.none { it.isBlank() }) { "Migration $version needs statements, none of them blank." }
    }

    /**
     * SHA-256 of the statements, in hex, with line endings normalised and each statement trimmed, so a
     * checkout that turns `\n` into `\r\n` does not count as an edit.
     */
    public val checksum: String = MessageDigest.getInstance("SHA-256")
        .digest(statements.joinToString("\n;\n") { it.replace("\r\n", "\n").trim() }.toByteArray(Charsets.UTF_8))
        .joinToString("") { "%02x".format(it) }

    override fun toString(): String = "MigrationScript($version, $description)"

    @SculkExperimental
    public companion object {
        private const val MAX_DESCRIPTION = 200

        /**
         * A script from [sql] split into statements at each `;` outside quotes and comments. It does
         * not understand dollar quoting, backslash-escaped quotes or bodies with their own `;`, such as
         * triggers and procedures; pass those as separate [statements].
         */
        public fun parse(version: Int, description: String, sql: String): MigrationScript =
            MigrationScript(version, description, SqlSplitter.split(sql))
    }
}

/** What [Database.migrate] did: the versions it applied in this call, in order, and the version the database is now at. */
@SculkExperimental
public class MigrationReport internal constructor(public val applied: List<Int>, public val version: Int) {
    override fun toString(): String = "MigrationReport(applied=$applied, version=$version)"
}

/** Splits SQL text at top-level semicolons, keeping quoted text and comments whole and dropping chunks that are only comments. */
internal object SqlSplitter {
    fun split(sql: String): List<String> {
        val statements = mutableListOf<String>()
        val current = StringBuilder()
        var substantive = false
        var index = 0
        while (index < sql.length) {
            val char = sql[index]
            val next = sql.getOrNull(index + 1)
            val end = when {
                char == '\'' || char == '"' || char == '`' -> sql.indexOf(char, index + 1).let { if (it < 0) sql.length else it + 1 }
                char == '-' && next == '-' -> sql.indexOf('\n', index).let { if (it < 0) sql.length else it + 1 }
                char == '/' && next == '*' -> sql.indexOf("*/", index + 2).let { if (it < 0) sql.length else it + 2 }
                else -> index + 1
            }
            val comment = (char == '-' && next == '-') || (char == '/' && next == '*')
            if (char == ';') {
                if (substantive) statements += current.toString().trim()
                current.clear()
                substantive = false
            } else {
                current.append(sql, index, end)
                if (!comment && !char.isWhitespace()) substantive = true
            }
            index = end
        }
        if (substantive) statements += current.toString().trim()
        return statements
    }
}
