package studio.sculk.valkey

import studio.sculk.Secret
import studio.sculk.annotation.SculkExperimental
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds

/**
 * Where Valkey (or Redis) is and how to talk to it. [tls] encrypts the connection, which any Valkey
 * outside the machine or its private network needs. [requestQueueSize] commands at most wait while
 * the connection is down, and none is accepted then; a command Valkey has not answered within
 * [commandTimeout] fails. [toString] never shows the password.
 *
 * Throws [IllegalArgumentException] for a port outside 1 to 65535, a negative [database], a queue
 * below one or a duration that is not positive and finite.
 */
@SculkExperimental
public class ValkeySettings(
    public val host: String,
    public val port: Int = 6379,
    public val username: String? = null,
    public val password: Secret? = null,
    public val tls: Boolean = false,
    public val database: Int = 0,
    public val connectTimeout: Duration = 10.seconds,
    public val commandTimeout: Duration = 10.seconds,
    public val requestQueueSize: Int = 10_000,
) {
    init {
        require(host.isNotBlank() && host.none { it.isWhitespace() || it == '/' || it == '@' }) { "'$host' is not a host name or address." }
        require(port in 1..65_535) { "port is between 1 and 65535, not $port." }
        require(database >= 0) { "database is zero or more, not $database." }
        require(requestQueueSize >= 1) { "requestQueueSize is at least 1, not $requestQueueSize." }
        require(connectTimeout.isPositive() && connectTimeout.isFinite()) { "connectTimeout is positive and finite, not $connectTimeout." }
        require(commandTimeout.isPositive() && commandTimeout.isFinite()) { "commandTimeout is positive and finite, not $commandTimeout." }
        require(username == null || password != null) { "A username needs a password." }
    }

    override fun toString(): String =
        "ValkeySettings(${if (tls) "rediss" else "redis"}://${username?.let { "$it@" }.orEmpty()}$host:$port/$database" +
            "${if (password != null) ", password=${Secret.REDACTED}" else ""}, connectTimeout=$connectTimeout, commandTimeout=$commandTimeout)"
}
