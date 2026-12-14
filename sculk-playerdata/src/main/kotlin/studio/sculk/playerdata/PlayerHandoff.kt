package studio.sculk.playerdata

import studio.sculk.SculkFailure
import studio.sculk.annotation.SculkExperimental
import studio.sculk.network.Network
import java.util.UUID
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds

/**
 * Network mode for [PlayerData], given as [PlayerDataSettings.handoff]: for servers that share a SQL
 * store and move players between them, such as the backends of a proxy.
 *
 * Each profile is owned by one server at a time, through a lease kept beside the profile table, in
 * `sculk_player_leases` of the same database. A server takes the lease before it reads the profile, and
 * reads what the last owner saved. Every save checks, in the same transaction as the write, that its
 * server still holds the lease it took; one that lost it fails with [ProfileOwnedElsewhere] and writes
 * nothing. A server renews its leases every third of [lease], so a server that crashed holds its
 * players for at most [lease] before another may take them.
 *
 * A proxy (Velocity or BungeeCord) moving a player from backend A to backend B disconnects them from A
 * only once B's login has finished, so A saves and lets go only after they joined B. B therefore lets
 * them in at once, without their profile: it arrives as soon as A has let go, usually well under a
 * second, and one that has not arrived [PlayerDataSettings.loadTimeout] after the join disconnects them
 * with [PlayerDataSettings.kickMessage]. A login on a proxy, whose player left the previous proxy
 * before, and an offline [PlayerData.load] or [PlayerData.edit] wait for the lease instead, for at most
 * [PlayerDataSettings.loadTimeout]. Nothing needs to be installed on the proxy.
 *
 * - [serverId] names this server in the leases, 1 to 64 letters, digits, `_`, `.`, `:` or `-`, unique
 *   on the network and the same across restarts, so a server that restarts frees what it held at
 *   once. Null takes [network]'s node name, or else `host:port` of the machine and the server's port.
 * - [lease] is how long a server holds a profile without renewing it; at least 3 seconds.
 * - [network], when given, tells the other servers the moment a profile is let go, so a waiting server
 *   loads it at once instead of at its next check, at most a second later. Without it, or when a message
 *   does not arrive, the waiting server checks the lease with a growing interval.
 *
 * Anything else throws [IllegalArgumentException].
 */
@SculkExperimental
public class PlayerHandoff(
    public val serverId: String? = null,
    public val lease: Duration = 30.seconds,
    public val network: Network? = null,
) {
    init {
        serverId?.let(::requireServerId)
        require(lease >= MIN_LEASE && lease.isFinite()) { "lease is finite and at least $MIN_LEASE, not $lease." }
    }

    override fun toString(): String = "PlayerHandoff(serverId=$serverId, lease=$lease, network=${network?.node})"

    @SculkExperimental
    public companion object {
        private val MIN_LEASE = 3.seconds
        private val SERVER_ID = Regex("""[A-Za-z0-9_.:-]{1,64}""")

        /** Throws [IllegalArgumentException] unless [id] is a valid [serverId]. */
        public fun requireServerId(id: String) {
            require(SERVER_ID.matches(id)) { "A server id is 1 to 64 letters, digits, '_', '.', ':' or '-', not '$id'." }
        }
    }
}

/**
 * The profile of [player] in [data] was taken over by server [owner] while this server held it: this
 * server could not renew its lease for longer than [PlayerHandoff.lease], from a stall or a lost
 * database, and another server took the player. The save wrote nothing, so the other server's copy is
 * kept and the changes made here since the last save are lost. [owner] is null when nobody holds it now.
 */
@SculkExperimental
public class ProfileOwnedElsewhere(public val data: String, public val player: UUID, public val owner: String?) : SculkFailure() {
    override val message: String
        get() = "The '$data' profile of $player is no longer held by this server" +
            (owner?.let { ", but by server '$it'" } ?: "") + ", so this server's copy was not saved."

    override val hint: String
        get() = "This server stalled or lost its database for longer than its lease; the other server's copy is kept, and the " +
            "changes made here since the last save are lost. Check the database connection and the server's tick times."
}
