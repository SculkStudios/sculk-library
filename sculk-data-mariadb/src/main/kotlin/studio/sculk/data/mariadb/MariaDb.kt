package studio.sculk.data.mariadb

import studio.sculk.SculkResult
import studio.sculk.Secret
import studio.sculk.annotation.SculkExperimental
import studio.sculk.data.DatabaseConfig
import studio.sculk.data.DatabaseDriver
import studio.sculk.data.Dialect
import studio.sculk.data.DriverSupport
import studio.sculk.map

/**
 * MariaDB 10.5 or later through MariaDB Connector/J (`org.mariadb.jdbc:mariadb-java-client`).
 * Sculk never bundles it (LGPL-2.1): list it in `paper-plugin.yml` libraries or install it on the
 * server. For MySQL servers use `sculk-data-mysql`.
 *
 * Unless the config sets them, connections time out after ten seconds connecting and five minutes
 * waiting on the socket (`connectTimeout`, `socketTimeout`, in milliseconds).
 */
@SculkExperimental
public object MariaDb : DatabaseDriver {
    override val dialect: Dialect get() = MariaDbDialect

    override val driverClassName: String get() = "org.mariadb.jdbc.Driver"

    override val library: String get() = "MariaDB Connector/J (org.mariadb.jdbc:mariadb-java-client)"

    override fun prepare(config: DatabaseConfig): DatabaseConfig = config.copy(properties = DEFAULTS + config.properties)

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
    ): SculkResult<DatabaseConfig> = DriverSupport.server("mariadb", "MariaDB", host, port, database).map { url ->
        DatabaseConfig(this, url, username, password, name, maximumPoolSize)
    }

    private val DEFAULTS = mapOf("connectTimeout" to "10000", "socketTimeout" to "300000")
}
