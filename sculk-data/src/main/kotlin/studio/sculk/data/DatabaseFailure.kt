package studio.sculk.data

import studio.sculk.SculkFailure
import studio.sculk.annotation.SculkExperimental
import java.sql.SQLException

/** A database operation that did not complete. [database] is the [DatabaseConfig.name]. */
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

    /** The database was closed, on its own or with its scope. */
    @SculkExperimental
    public class Closed(override val database: String) : DatabaseFailure() {
        override val message: String get() = "Database $database is closed."
        override val hint: String get() = "It closes with the scope it was opened in; open it again in a scope that is still running."
    }
}
