package studio.sculk.data.mysql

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
 * MySQL 8.0.19 or later through Connector/J (`com.mysql:mysql-connector-j`), which Paper provides;
 * Sculk never bundles it (GPL-2.0 with the Universal FOSS Exception). For MariaDB servers use
 * `sculk-data-mariadb`: the two have drifted apart in upsert syntax and collations.
 *
 * Unless the settings set them, connections cache prepared statements on the client, and time out
 * after ten seconds connecting and five minutes waiting on the socket (`connectTimeout`,
 * `socketTimeout`, in milliseconds).
 */
@SculkExperimental
public object MySql : DatabaseDriver {
    override val dialect: Dialect get() = MySqlDialect

    override val driverClassName: String get() = "com.mysql.cj.jdbc.Driver"

    override val library: String get() = "MySQL Connector/J (com.mysql:mysql-connector-j)"

    override fun prepare(settings: DatabaseSettings): DatabaseSettings = settings.with { properties = DEFAULTS + properties }

    override val engine: DatabaseEngine get() = DatabaseEngine.MYSQL

    override fun configure(config: DatabaseConfig, dataFolder: Path): SculkResult<DatabaseSettings> =
        server(config.host, config.database, config.username, config.password, config.port ?: engine.defaultPort ?: 0)
            .map { settings ->
                tlsMode(config.tls)?.let { mode -> settings.with { properties = properties + ("sslMode" to mode) } } ?: settings
            }

    /**
     * A database on the MySQL server at [host]. Fails with [studio.sculk.SculkFailure.InvalidInput]
     * when [host], [port] or [database] is not a plain host name, port or database name.
     */
    public fun server(
        host: String,
        database: String,
        username: String,
        password: Secret,
        port: Int = 3306,
        name: String = "mysql",
        maximumPoolSize: Int = 10,
    ): SculkResult<DatabaseSettings> = DriverSupport.server("mysql", "MySQL", host, port, database).map { url ->
        DatabaseSettings(this, url, username, password, name, maximumPoolSize)
    }

    // Connector/J's sslMode values, as DatabaseTls documents them.
    private fun tlsMode(tls: DatabaseTls): String? = when (tls) {
        DatabaseTls.DEFAULT -> null
        DatabaseTls.DISABLED -> "DISABLED"
        DatabaseTls.PREFERRED -> "PREFERRED"
        DatabaseTls.REQUIRED -> "REQUIRED"
        DatabaseTls.VERIFY_CA -> "VERIFY_CA"
        DatabaseTls.VERIFY_FULL -> "VERIFY_IDENTITY"
    }

    private val DEFAULTS = mapOf(
        "cachePrepStmts" to "true",
        "prepStmtCacheSize" to "250",
        "prepStmtCacheSqlLimit" to "2048",
        "connectTimeout" to "10000",
        "socketTimeout" to "300000",
    )
}
