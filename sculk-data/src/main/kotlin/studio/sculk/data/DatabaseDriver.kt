package studio.sculk.data

import studio.sculk.annotation.SculkExperimental

/**
 * One engine: its JDBC driver, found by class name at runtime, and its [Dialect]. The
 * `sculk-data-sqlite`, `-mysql`, `-mariadb` and `-postgres` modules each provide one; none of
 * them bundles its driver (ADR-0014).
 */
@SculkExperimental
public interface DatabaseDriver {
    public val dialect: Dialect

    /** The `java.sql.Driver` implementation, loaded by name so a missing driver is a failure rather than a crash. */
    public val driverClassName: String

    /** The library that provides the driver, named in the failure when it is missing, such as `PostgreSQL JDBC`. */
    public val library: String

    /**
     * [config] with what this engine requires: a pool size it can serve, per-connection settings.
     * Called once when the database opens.
     */
    public fun prepare(config: DatabaseConfig): DatabaseConfig = config
}
