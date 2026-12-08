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
     * [config] with what this engine requires: a pool size it can serve, per-connection settings.
     * Called once when the database opens.
     */
    public fun prepare(config: DatabaseConfig): DatabaseConfig = config

    /** The engine a [DatabaseSettings] file names to pick this driver, or null when settings cannot pick it. */
    public val engine: DatabaseEngine? get() = null

    /**
     * A config for [settings], whose engine is [engine], before [DatabaseSettings.pool] is applied.
     * Fails with [studio.sculk.SculkFailure.InvalidInput] for a location the engine refuses; by default
     * with [studio.sculk.SculkFailure.UnsupportedCapability], for a driver settings cannot pick.
     */
    public fun configure(settings: DatabaseSettings, dataFolder: Path): SculkResult<DatabaseConfig> =
        SculkFailure.UnsupportedCapability("Configuring $library from a settings file", "the driver does not read DatabaseSettings")
}
