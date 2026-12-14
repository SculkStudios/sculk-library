package studio.sculk.data.mariadb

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
 * MariaDB 10.5 or later through MariaDB Connector/J (`org.mariadb.jdbc:mariadb-java-client`).
 * Sculk never bundles it (LGPL-2.1): list it in `paper-plugin.yml` libraries or install it on the
 * server. For MySQL servers use `sculk-data-mysql`.
 *
 * Unless the settings set them, connections time out after ten seconds connecting and five minutes
 * waiting on the socket (`connectTimeout`, `socketTimeout`, in milliseconds). Connector/J 4 requires a
 * verified TLS connection by default (`sslMode=verify-full`); a server without TLS needs `tls: disabled` in
 * its [DatabaseConfig], or an `sslMode` property in the settings.
 */
@SculkExperimental
public object MariaDb : DatabaseDriver {
    override val dialect: Dialect get() = MariaDbDialect

    override val driverClassName: String get() = "org.mariadb.jdbc.Driver"

    override val library: String get() = "MariaDB Connector/J (org.mariadb.jdbc:mariadb-java-client)"

    override fun prepare(settings: DatabaseSettings): DatabaseSettings = settings.with { properties = DEFAULTS + properties }

    override val engine: DatabaseEngine get() = DatabaseEngine.MARIADB

    override fun configure(config: DatabaseConfig, dataFolder: Path): SculkResult<DatabaseSettings> =
        server(config.host, config.database, config.username, config.password, config.port ?: engine.defaultPort ?: 0)
            .map { settings ->
                tlsMode(config.tls)?.let { mode -> settings.with { properties = properties + ("sslMode" to mode) } } ?: settings
            }

    /**
     * A database on the MariaDB server at [host]. Fails with [studio.sculk.SculkFailure.InvalidInput]
     * when [host], [port] or [database] is not a plain host name, port or database name.
     */
    public fun server(
        host: String,
        database: String,
        username: String,
        password: Secret,
        port: Int = 3306,
        name: String = "mariadb",
        maximumPoolSize: Int = 10,
    ): SculkResult<DatabaseSettings> = DriverSupport.server("mariadb", "MariaDB", host, port, database).map { url ->
        DatabaseSettings(this, url, username, password, name, maximumPoolSize)
    }

    // MariaDB Connector/J's sslMode values, as DatabaseTls documents them.
    private fun tlsMode(tls: DatabaseTls): String? = when (tls) {
        DatabaseTls.DEFAULT -> null
        DatabaseTls.DISABLED -> "disable"
        DatabaseTls.PREFERRED -> "allow"
        DatabaseTls.REQUIRED -> "trust"
        DatabaseTls.VERIFY_CA -> "verify-ca"
        DatabaseTls.VERIFY_FULL -> "verify-full"
    }

    private val DEFAULTS = mapOf("connectTimeout" to "10000", "socketTimeout" to "300000")
}
