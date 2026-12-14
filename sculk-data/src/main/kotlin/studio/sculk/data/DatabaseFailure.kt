package studio.sculk.data

import studio.sculk.SculkFailure
import studio.sculk.annotation.SculkExperimental
import java.sql.SQLException

/** A database operation that did not complete. [database] is the [DatabaseSettings.name]. */
@SculkExperimental
public sealed class DatabaseFailure : SculkFailure() {
    public abstract val database: String

    /** The pool could not open its first connection: the server is unreachable, or refused the credentials. */
    @SculkExperimental
    public class ConnectionFailed(override val database: String, override val cause: Throwable) : DatabaseFailure() {
        override val message: String get() = "Could not connect to database $database: ${cause.message ?: cause::class.simpleName}."
        override val hint: String get() = "Check the URL, the credentials and that the server is running."
    }

    /** A statement broke a constraint, most often a primary key that is already taken. */
    @SculkExperimental
    public class ConstraintViolated(override val database: String, public val operation: String, override val cause: SQLException) :
        DatabaseFailure() {
        override val message: String get() = "Could not $operation on database $database: ${cause.message ?: "a constraint was broken"}."
    }

    /**
     * The engine rolled the transaction back so another could finish: a deadlock or a serialization
     * failure ([Dialect.isConflict]). Running the whole transaction again usually succeeds;
     * [TransactionOptions.retry] does that for a block that is safe to run twice.
     */
    @SculkExperimental
    public class Conflict(override val database: String, public val operation: String, override val cause: SQLException) :
        DatabaseFailure() {
        override val message: String
            get() = "Could not $operation on database $database: ${cause.message ?: "it conflicted with another transaction"}."
        override val hint: String get() = "Another transaction held what this one needed; run it again, or retry it with TransactionRetry."
    }

    /** A statement, a commit or a schema change failed. */
    @SculkExperimental
    public class QueryFailed(override val database: String, public val operation: String, override val cause: Throwable) :
        DatabaseFailure() {
        override val message: String get() = "Could not $operation on database $database: ${cause.message ?: cause::class.simpleName}."
    }

    /**
     * [Database.migrate] ran nothing because the history table disagrees with the scripts at
     * [version]: an applied script was edited or is missing, a new script is older than one applied,
     * or a script failed part-way on an engine whose schema changes cannot roll back.
     */
    @SculkExperimental
    public class MigrationRefused(
        override val database: String,
        public val version: Int,
        public val reason: String,
        override val hint: String,
    ) : DatabaseFailure() {
        override val message: String get() = "Database $database was not migrated: $reason."
    }

    /**
     * A repository did not open because its table differs from its entity in a way its [SchemaMode]
     * refuses, each described in [reasons]. Nothing was changed: every part of the plan is checked
     * before any of it runs.
     */
    @SculkExperimental
    public class SchemaRefused(override val database: String, public val table: String, public val reasons: List<String>) :
        DatabaseFailure() {
        override val message: String
            get() = "Database $database: the repository of $table was refused and the table left unchanged: " +
                reasons.joinToString(" ")
        override val hint: String
            get() = "Read the table with Database.inspect and the planned change with Database.plan; map existing column " +
                "names with RepositoryOptions.columnNames, give new properties defaults, or change the table with Database.migrate."
    }

    /**
     * A repository's table differs from its entity in a way the additive migrator does not change on
     * its own, described by [detail], and [kind] says how sure that is. Reported to the database's
     * `onFailure`; the repository opens anyway.
     */
    @SculkExperimental
    public class SchemaDrift(override val database: String, public val detail: String, public val kind: Kind = Kind.DIFFERENCE) :
        DatabaseFailure() {
        override val message: String get() = "Database $database: $detail"

        /** What a [SchemaDrift] reports, so a plugin can refuse real drift and still accept planned additions. */
        @SculkExperimental
        public enum class Kind {
            /**
             * A difference the table certainly has: a column of another type, a nullable property on a
             * `NOT NULL` column, a `NOT NULL` column no property writes, or another primary key.
             */
            DIFFERENCE,

            /**
             * A guess: columns were added beside columns the entity no longer has, so a property may have
             * been renamed, its data left in the old column. A planned addition to a table that also
             * keeps old columns reads the same way; [SchemaPlan.possibleRenames] lists these.
             */
            POSSIBLE_RENAME,
        }
    }
}
