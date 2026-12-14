package studio.sculk.data.postgres

import studio.sculk.SculkResult
import studio.sculk.Secret
import studio.sculk.annotation.SculkExperimental
import studio.sculk.data.DatabaseConfig
import studio.sculk.data.DatabaseDriver
import studio.sculk.data.DatabaseEngine
import studio.sculk.data.DatabaseSettings
import studio.sculk.data.DatabaseTls
import studio.sculk.data.Dialect
import studio.sculk.data.DriverSupport
import studio.sculk.map
import java.nio.file.Path

/**
 * PostgreSQL 9.5 or later through the PostgreSQL JDBC driver (`org.postgresql:postgresql`). Sculk
 * never bundles it: list it in `paper-plugin.yml` libraries or install it on the server.
 *
 * Unless the settings set them, batches are sent as multi-row inserts (`reWriteBatchedInserts`), and
 * connections time out after ten seconds connecting and five minutes waiting on the socket
 * (`connectTimeout`, `socketTimeout`, in seconds).
 */
@SculkExperimental
public object Postgres : DatabaseDriver {
    override val dialect: Dialect get() = PostgresDialect

    override val driverClassName: String get() = "org.postgresql.Driver"

    override val library: String get() = "PostgreSQL JDBC (org.postgresql:postgresql)"

    override fun prepare(settings: DatabaseSettings): DatabaseSettings = settings.with { properties = DEFAULTS + properties }

    override val engine: DatabaseEngine get() = DatabaseEngine.POSTGRESQL

    override fun configure(config: DatabaseConfig, dataFolder: Path): SculkResult<DatabaseSettings> =
        server(config.host, config.database, config.username, config.password, config.port ?: engine.defaultPort ?: 0)
            .map { settings ->
                tlsMode(config.tls)?.let { mode -> settings.with { properties = properties + ("sslmode" to mode) } } ?: settings
            }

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
    ): SculkResult<DatabaseSettings> = DriverSupport.server("postgresql", "PostgreSQL", host, port, database).map { url ->
        DatabaseSettings(this, url, username, password, name, maximumPoolSize)
    }

    // the PostgreSQL driver's sslmode values, as DatabaseTls documents them.
    private fun tlsMode(tls: DatabaseTls): String? = when (tls) {
        DatabaseTls.DEFAULT -> null
        DatabaseTls.DISABLED -> "disable"
        DatabaseTls.PREFERRED -> "prefer"
        DatabaseTls.REQUIRED -> "require"
        DatabaseTls.VERIFY_CA -> "verify-ca"
        DatabaseTls.VERIFY_FULL -> "verify-full"
    }

    private val DEFAULTS = mapOf("reWriteBatchedInserts" to "true", "connectTimeout" to "10", "socketTimeout" to "300")
}
