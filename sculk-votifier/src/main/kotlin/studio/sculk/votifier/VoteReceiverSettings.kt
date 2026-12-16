package studio.sculk.votifier

import studio.sculk.Secret
import studio.sculk.annotation.SculkExperimental
import java.math.BigInteger
import java.security.SecureRandom
import kotlin.time.Duration
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds

/**
 * Where an embedded [VoteReceiver] listens and what it accepts.
 *
 * [host] defaults to every interface, because server lists connect from the internet; [port] 8192 is
 * the port lists expect from Votifier, and 0 picks a free one that [VoteReceiver.address] reports.
 * Protocol v1 needs [keys]; protocol v2 needs at least one token in [tokens], keyed by the service
 * name a list sends and matched without regard to case, with [DEFAULT_SERVICE] used for any list
 * without its own; two names that differ only by case fail to open. [acceptV1] and [acceptV2] switch
 * either protocol off. [toString] shows no key or token.
 *
 * [proxies] are the addresses, or ranges such as `203.0.113.0/24`, of a proxy in front of the receiver that sends the
 * PROXY protocol, such as HAProxy or nginx. A connection from one must begin with its header, version 1 or 2, and
 * then counts and is reported under the address the header names. A connection from anywhere else is served as without
 * a proxy, and a header in it is never believed. Name a proxy only once it sends the header, and only addresses nobody
 * else can connect from: otherwise whoever connects chooses the address the limits count. A host name, or a range of
 * every address, fails to open.
 */
@SculkExperimental
public class VoteReceiverSettings(
    public val port: Int = DEFAULT_PORT,
    public val host: String = "0.0.0.0",
    public val keys: VotifierKeys? = null,
    public val tokens: Map<String, Secret> = emptyMap(),
    public val acceptV1: Boolean = true,
    public val acceptV2: Boolean = true,
    public val limits: VoteReceiverLimits = VoteReceiverLimits(),
    public val proxies: Set<String> = emptySet(),
) {
    init {
        require(port in 0..MAX_PORT) { "port is between 0 and $MAX_PORT, not $port." }
        require(host.isNotBlank()) { "host is an address such as 0.0.0.0, not blank." }
        require(acceptV1 || acceptV2) { "At least one of acceptV1 and acceptV2 is true." }
        require(tokens.values.none { it.isEmpty }) { "Every token in tokens is non-empty." }
    }

    override fun toString(): String = "VoteReceiverSettings($host:$port, v1=${acceptV1 && keys != null}, " +
        "v2=${acceptV2 && tokens.isNotEmpty()}, services=${tokens.keys.sorted()}, $limits" +
        "${if (proxies.isEmpty()) "" else ", proxies=${proxies.sorted()}"})"

    @SculkExperimental
    public companion object {
        /** The port server lists use for Votifier unless told otherwise. */
        public const val DEFAULT_PORT: Int = 8192

        /** The token key used for a service name that has no token of its own, as in NuVotifier's `tokens:` section. */
        public const val DEFAULT_SERVICE: String = "default"

        private const val MAX_PORT = 65_535
        private const val TOKEN_BITS = 130
        private const val TOKEN_RADIX = 32
        private val RANDOM = SecureRandom()

        /** A new random token in NuVotifier's form: 130 random bits written in base 32, about 26 characters. */
        public fun generateToken(): Secret = Secret(BigInteger(TOKEN_BITS, RANDOM).toString(TOKEN_RADIX))
    }
}

/**
 * Bounds every connection to a [VoteReceiver] is held to; exceeding one is a [VoteRejection], never
 * a truncation.
 *
 * [readTimeout] is the whole time a connection may take to send its vote, not the wait for each
 * byte, so a client trickling bytes is cut off too; the [VoteReceiver.acknowledge] handler answers
 * within what is left of it. [maxMessageBytes] bounds a v2 message; a v1
 * vote is always one 256-byte block. [connectionsPerAddress] connections are accepted from one
 * address in each [rateWindow], and [maxConnections] at once from everyone; a connection waiting for
 * the [VoteReceiver.acknowledge] handler still counts. [backlog] is how many connections the system
 * queues for the receiver to accept, the listen backlog of the server socket.
 */
@SculkExperimental
public class VoteReceiverLimits(
    public val readTimeout: Duration = 5.seconds,
    public val maxMessageBytes: Int = 2048,
    public val connectionsPerAddress: Int = 120,
    public val rateWindow: Duration = 1.minutes,
    public val maxConnections: Int = 64,
    public val backlog: Int = 50,
) {
    init {
        require(readTimeout.isPositive() && readTimeout.isFinite()) { "readTimeout is positive and finite, not $readTimeout." }
        require(maxMessageBytes in MIN_MESSAGE..MAX_MESSAGE) {
            "maxMessageBytes is between $MIN_MESSAGE and $MAX_MESSAGE, not $maxMessageBytes."
        }
        require(connectionsPerAddress >= 1) { "connectionsPerAddress is at least 1, not $connectionsPerAddress." }
        require(rateWindow.isPositive() && rateWindow.isFinite()) { "rateWindow is positive and finite, not $rateWindow." }
        require(maxConnections >= 1) { "maxConnections is at least 1, not $maxConnections." }
        require(backlog >= 1) { "backlog is at least 1, not $backlog." }
    }

    override fun toString(): String = "VoteReceiverLimits(read=$readTimeout, message=$maxMessageBytes, " +
        "perAddress=$connectionsPerAddress/$rateWindow, connections=$maxConnections, backlog=$backlog)"

    private companion object {
        // A v2 message is framed by an unsigned 16-bit length.
        private const val MIN_MESSAGE = 256
        private const val MAX_MESSAGE = 65_535
    }
}
