package studio.sculk.votifier

import studio.sculk.annotation.SculkExperimental
import java.time.Instant
import java.util.UUID

/**
 * One vote a server list sent through Votifier. Immutable.
 *
 * Every text field is what the list sent and is untrusted: show [username] and [service] to players
 * only as unparsed placeholder values, never by writing them into a template.
 */
@SculkExperimental
public class Vote(
    /** The list's service name, such as `PlanetMinecraft.com`; each list chooses its own. */
    public val service: String,
    /** The name the voter typed on the list's page, checked against no account. */
    public val username: String,
    /**
     * The UUID of the player called [username] when this server knew the name as the vote arrived:
     * a connected player, or on Paper one in the server's user cache. Null otherwise.
     */
    public val uniqueId: UUID?,
    /** The address the list says the vote came from; empty when it sent none. */
    public val address: String,
    /** The list's own timestamp as it sent it: milliseconds, seconds or text, depending on the list, so it is not parsed. */
    public val timestamp: String,
    /** When this server received the vote. */
    public val receivedAt: Instant,
) {
    override fun equals(other: Any?): Boolean = other is Vote &&
        other.service == service &&
        other.username == username &&
        other.uniqueId == uniqueId &&
        other.address == address &&
        other.timestamp == timestamp &&
        other.receivedAt == receivedAt

    override fun hashCode(): Int = listOf(service, username, uniqueId, address, timestamp, receivedAt).hashCode()

    override fun toString(): String = "Vote($username on $service at $receivedAt)"
}
