package studio.sculk.network

import studio.sculk.annotation.SculkExperimental

/**
 * Frame counters since the network opened, for diagnostics. A plain class so a counter can be added
 * in a minor release.
 *
 * [rejectedAuthentication] counts frames with a wrong magic, version or signature: forged, from a
 * node with another secret, or corrupt. [rejectedReplay] counts frames too old, from the future, or
 * seen before. [malformed] counts signed frames that would not decode, [unhandled] those of a type
 * with no handler here, and [oversized] frames above the limit, in either direction.
 */
@SculkExperimental
public class NetworkStats(
    public val sent: Long,
    public val received: Long,
    public val rejectedAuthentication: Long,
    public val rejectedReplay: Long,
    public val malformed: Long,
    public val unhandled: Long,
    public val oversized: Long,
) {
    override fun equals(other: Any?): Boolean = other is NetworkStats && other.toString() == toString()

    override fun hashCode(): Int = toString().hashCode()

    override fun toString(): String =
        "NetworkStats(sent=$sent, received=$received, rejectedAuthentication=$rejectedAuthentication, rejectedReplay=$rejectedReplay, " +
            "malformed=$malformed, unhandled=$unhandled, oversized=$oversized)"
}
