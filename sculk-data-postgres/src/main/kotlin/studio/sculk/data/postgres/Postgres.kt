package studio.sculk.data.postgres

import studio.sculk.SculkResult
import studio.sculk.Secret
import studio.sculk.annotation.SculkExperimental
import studio.sculk.data.DatabaseConfig
import studio.sculk.data.DatabaseDriver
import studio.sculk.data.DatabaseEngine
import studio.sculk.data.DatabaseSettings
import studio.sculk.data.Dialect
import studio.sculk.data.DriverSupport
import studio.sculk.map
import java.nio.file.Path

/**
 * PostgreSQL 9.5 or later through the PostgreSQL JDBC driver (`org.postgresql:postgresql`). Sculk
 * never bundles it: list it in `paper-plugin.yml` libraries or install it on the server.
 *
 * Unless the config sets them, batches are sent as multi-row inserts (`reWriteBatchedInserts`), and
 * connections time out after ten seconds connecting and five minutes waiting on the socket
 * (`connectTimeout`, `socketTimeout`, in seconds).
 */
@SculkExperimental
public object Postgres : DatabaseDriver {
    override val dialect: Dialect get() = PostgresDialect

    override val driverClassName: String get() = "org.postgresql.Driver"

    override val library: String get() = "PostgreSQL JDBC (org.postgresql:postgresql)"

    override fun prepare(config: DatabaseConfig): DatabaseConfig = config.with { properties = DEFAULTS + properties }

    override val engine: DatabaseEngine get() = DatabaseEngine.POSTGRESQL

    override fun configure(settings: DatabaseSettings, dataFolder: Path): SculkResult<DatabaseConfig> =
        server(settings.host, settings.database, settings.username, settings.password, settings.port ?: engine.defaultPort ?: 0)

    /**
     * A database on the PostgreSQL server at [host]. Fails with [studio.sculk.SculkFailure.InvalidInput]
     * when [host], [port] or [database] is not a plain host name, port or database name.
     */
    public fun server(
        host: String,
        database: String,
        username: String,
        password: Secret,
        port: Int = 5432,
        name: String = "postgres",
        maximumPoolSize: Int = 10,
    ): SculkResult<DatabaseConfig> = DriverSupport.server("postgresql", "PostgreSQL", host, port, database).map { url ->
        DatabaseConfig(this, url, username, password, name, maximumPoolSize)
    }

    private val DEFAULTS = mapOf("reWriteBatchedInserts" to "true", "connectTimeout" to "10", "socketTimeout" to "300")
}
