package studio.sculk.data

import studio.sculk.SculkFailure
import studio.sculk.SculkResult
import studio.sculk.annotation.SculkExperimental
import java.nio.file.Path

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
     * [settings] with what this engine requires: a pool size it can serve, per-connection properties.
     * Called once when the database opens.
     */
    public fun prepare(settings: DatabaseSettings): DatabaseSettings = settings

    /** The engine a [DatabaseConfig] file names to pick this driver, or null when a file cannot pick it. */
    public val engine: DatabaseEngine? get() = null

    /**
     * The settings for [config], whose engine is [engine], before [DatabaseConfig.pool] is applied.
     * Fails with [studio.sculk.SculkFailure.InvalidInput] for a location the engine refuses; by default
     * with [studio.sculk.SculkFailure.UnsupportedCapability], for a driver a file cannot pick.
     */
    public fun configure(config: DatabaseConfig, dataFolder: Path): SculkResult<DatabaseSettings> =
        SculkFailure.UnsupportedCapability("Configuring $library from a configuration file", "the driver does not read DatabaseConfig")
}
