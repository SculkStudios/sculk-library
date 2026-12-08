package studio.sculk.viaversion

import studio.sculk.SculkResult
import studio.sculk.annotation.SculkExperimental
import studio.sculk.integration.IntegrationLoader
import java.util.UUID

/**
 * The protocol each connected client speaks, as ViaVersion reports it: for hiding a
 * feature from a client too old to render it, or telling a player to update. Get one with
 * [clientVersions].
 *
 * Thread-safe and non-blocking: ViaVersion keeps its connections in memory.
 */
@SculkExperimental
public interface ClientVersions {
    /** The newest protocol this server speaks natively. */
    public val server: ClientProtocol

    /**
     * The protocol [player]'s client speaks. A player ViaVersion does not track, because they are
     * not connected, fails with `SculkFailure.InvalidInput`.
     */
    public fun protocol(player: UUID): SculkResult<ClientProtocol>
}

/**
 * A Minecraft protocol: its [number] and the release [name] ViaVersion gives it, such as `1.21.4`
 * or `26.3`. Ordered by number, which grows with every release; equal when the numbers are.
 */
@SculkExperimental
public class ClientProtocol(public val number: Int, public val name: String) : Comparable<ClientProtocol> {
    override fun compareTo(other: ClientProtocol): Int = number.compareTo(other.number)

    /** Whether this protocol came before [other]. */
    public fun isOlderThan(other: ClientProtocol): Boolean = number < other.number

    override fun equals(other: Any?): Boolean = other is ClientProtocol && other.number == number

    override fun hashCode(): Int = number

    override fun toString(): String = "$name ($number)"
}

/**
 * ViaVersion's view of clients, when ViaVersion is installed on this server or proxy; otherwise a
 * `SculkFailure.MissingIntegration`. Declare ViaVersion as a soft dependency and shade this module,
 * as the guide explains.
 */
@SculkExperimental
public fun clientVersions(): SculkResult<ClientVersions> = IntegrationLoader.load(
    integration = "ViaVersion",
    probe = "com.viaversion.viaversion.api.Via",
    anchor = ClientVersions::class.java,
    adapter = "ViaVersionAdapter",
    type = ClientVersions::class.java,
)
