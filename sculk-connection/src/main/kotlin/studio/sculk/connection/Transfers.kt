package studio.sculk.connection

import studio.sculk.SculkFailure
import studio.sculk.SculkResult
import studio.sculk.annotation.SculkExperimental
import java.util.UUID

/**
 * Where a transfer sends a client: a host name or IP literal and a port, checked before anything is
 * sent. Built only through [of], so a target always holds a host a client can resolve and a port in
 * range.
 *
 * Minecraft 26.4 adds properties a transfer carries to the target server. They are not part of this
 * type yet, because no supported server or proxy can send them; they will arrive as an addition here,
 * so code that builds targets today keeps compiling.
 */
@SculkExperimental
public class TransferTarget private constructor(public val host: String, public val port: Int) {
    override fun equals(other: Any?): Boolean = other is TransferTarget && other.host == host && other.port == port

    override fun hashCode(): Int = host.hashCode() * 31 + port

    override fun toString(): String = if (':' in host) "[$host]:$port" else "$host:$port"

    @SculkExperimental
    public companion object {
        /** The port vanilla servers listen on. */
        public const val DEFAULT_PORT: Int = 25565

        // DNS limits a name to 253 characters; the handshake's host field is a string of at most 255.
        private const val MAX_HOST = 253
        private val LABEL = Regex("[A-Za-z0-9]([A-Za-z0-9-]{0,61}[A-Za-z0-9])?")
        private val IPV6 = Regex("[0-9A-Fa-f:.]+")

        /**
         * [host] and [port] as a target, or [SculkFailure.InvalidInput] for an empty or malformed host or
         * a port outside 1 to 65535. A host is a DNS name of letters, digits and inner hyphens, an IPv4
         * literal, or an IPv6 literal with or without brackets. Values from players or files are input.
         */
        public fun of(host: String, port: Int = DEFAULT_PORT): SculkResult<TransferTarget> {
            if (port !in 1..65_535) return SculkFailure.InvalidInput("transfer port", "a port from 1 to 65535", port.toString())
            val bare = host.removeSurrounding("[", "]")
            val valid = when {
                bare.isEmpty() || bare.length > MAX_HOST -> false
                ':' in bare -> IPV6.matches(bare) && bare.count { it == ':' } in 2..7
                else -> bare.removeSuffix(".").split('.').all(LABEL::matches)
            }
            if (!valid) {
                return SculkFailure.InvalidInput("transfer host", "a host name or IP address", "'${host.take(MAX_HOST)}'")
            }
            return SculkResult.success(TransferTarget(bare, port))
        }
    }
}

/**
 * Moves connected players to another server or proxy with the transfer packet (Minecraft 1.20.5+). The
 * target must accept transfers (`accepts-transfers=true` on a server, `accepts-transfers = true` on
 * Velocity) or the client is refused there. Cookies stored before the transfer go with the client.
 *
 * Context: any; the platform sends on the right thread.
 */
@SculkExperimental
public fun interface Transfers {
    /** Sends [playerId] to [target]; [SculkFailure.InvalidInput] when the player is not connected. */
    public fun transfer(playerId: UUID, target: TransferTarget): SculkResult<Unit>
}
