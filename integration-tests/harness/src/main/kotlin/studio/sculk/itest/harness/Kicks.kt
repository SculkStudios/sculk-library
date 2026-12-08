package studio.sculk.itest.harness

/** What a test client reports when the socket closed before a disconnect packet arrived. */
const val END_OF_STREAM: String = "disconnect.endOfStream"

/**
 * Whether a player was turned away with [expected]. With [serverReason], the reason the server's kick
 * event carried, it must match, and the client may then have seen only the closed socket: through
 * ViaVersion the connection can close before the translated disconnect reaches it. Without one, as when
 * a connection is refused before the player joins, the client's [clientReason] alone must match.
 */
fun kickedWith(expected: String, clientReason: String, serverReason: String?): Pair<Boolean, String> {
    val ok = if (serverReason == null) {
        clientReason == expected
    } else {
        serverReason == expected && (clientReason == expected || clientReason == END_OF_STREAM)
    }
    return ok to "client saw '$clientReason', server kicked with ${serverReason?.let { "'$it'" } ?: "no kick event"}"
}
