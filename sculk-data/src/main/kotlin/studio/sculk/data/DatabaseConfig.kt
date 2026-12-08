package studio.sculk.data

import studio.sculk.Secret
import studio.sculk.annotation.SculkExperimental
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds

/**
 * How to reach a database and how many connections to keep. The defaults are HikariCP's.
 *
 * [maximumPoolSize] connections are kept open and at most that many statements run at once, each on
 * its own thread. [maxLifetime] must be shorter than any idle limit the server or the network
 * enforces, such as MySQL's `wait_timeout`. [properties] go to the driver for every connection; they
 * never carry credentials, which belong in [username] and [password].
 *
 * A repository statement that runs longer than [queryTimeout] is cancelled and fails, so a lock that
 * is never released or a database that stops answering cannot hold a connection for good. Migration
 * scripts are not bounded by it. The MySQL, MariaDB and PostgreSQL drivers also give every connection
 * a ten-second connect timeout and a five-minute socket timeout unless [properties] set
 * `connectTimeout` and `socketTimeout`; a [queryTimeout] above the socket timeout needs a longer one.
 *
 * Throws [IllegalArgumentException] for a value HikariCP would refuse. [toString] shows the URL
 * without its query and never the password. [with] changes some values of a config, such as one a
 * driver's `server` factory built.
 */
@SculkExperimental
public class DatabaseConfig(
    public val driver: DatabaseDriver,
    public val url: String,
    public val username: String? = null,
    public val password: Secret? = null,
    public val name: String = "sculk",
    public val maximumPoolSize: Int = 10,
    public val connectionTimeout: Duration = 30.seconds,
    public val idleTimeout: Duration = 10.minutes,
    public val maxLifetime: Duration = 30.minutes,
    public val properties: Map<String, String> = emptyMap(),
    public val queryTimeout: Duration = 1.minutes,
) {
    init {
        require(url.startsWith("jdbc:")) { "A database URL starts with jdbc:, but this one does not." }
        require(name.isNotBlank()) { "A database needs a name for its pool and its failures." }
        require(maximumPoolSize >= 1) { "maximumPoolSize must be at least 1, but was $maximumPoolSize." }
        require(connectionTimeout >= 250.milliseconds) { "connectionTimeout must be at least 250ms, but was $connectionTimeout." }
        require(idleTimeout >= 10.seconds) { "idleTimeout must be at least 10s, but was $idleTimeout." }
        require(maxLifetime >= 30.seconds) { "maxLifetime must be at least 30s, but was $maxLifetime." }
        require(queryTimeout >= 1.seconds) { "queryTimeout must be at least 1s, but was $queryTimeout." }
    }

    /**
     * This config with what [change] sets on a [Builder] that starts from its values. Throws
     * [IllegalArgumentException] as the constructor does.
     */
    public fun with(change: Builder.() -> Unit): DatabaseConfig = Builder(this).apply(change).build()

    /** The values of a [DatabaseConfig], for [with]. Each starts as the config's own. */
    @SculkExperimental
    public class Builder internal constructor(config: DatabaseConfig) {
        public var driver: DatabaseDriver = config.driver
        public var url: String = config.url
        public var username: String? = config.username
        public var password: Secret? = config.password
        public var name: String = config.name
        public var maximumPoolSize: Int = config.maximumPoolSize
        public var connectionTimeout: Duration = config.connectionTimeout
        public var idleTimeout: Duration = config.idleTimeout
        public var maxLifetime: Duration = config.maxLifetime
        public var properties: Map<String, String> = config.properties
        public var queryTimeout: Duration = config.queryTimeout

        internal fun build(): DatabaseConfig = DatabaseConfig(
            driver,
            url,
            username,
            password,
            name,
            maximumPoolSize,
            connectionTimeout,
            idleTimeout,
            maxLifetime,
            properties,
            queryTimeout,
        )
    }

    override fun toString(): String = "DatabaseConfig(name=$name, url=${redact(url)}, username=$username, " +
        "maximumPoolSize=$maximumPoolSize, connectionTimeout=$connectionTimeout, idleTimeout=$idleTimeout, " +
        "maxLifetime=$maxLifetime, queryTimeout=$queryTimeout, properties=${properties.keys})"

    private companion object {
        // A JDBC URL may carry credentials in its query or as user:password@ before the host.
        private val USER_INFO = Regex("//[^/@?]*@")

        fun redact(url: String): String = url.substringBefore('?').replace(USER_INFO, "//")
    }
}
