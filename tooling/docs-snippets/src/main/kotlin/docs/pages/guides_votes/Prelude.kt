package docs.pages.guides_votes

import docs.given.unreachable
import org.bukkit.Bukkit
import org.bukkit.Material
import org.bukkit.inventory.ItemStack
import studio.sculk.Secret
import studio.sculk.execution.withAsync
import studio.sculk.flatMap
import studio.sculk.getOrElse
import studio.sculk.getOrThrow
import studio.sculk.map
import studio.sculk.paper.withEntity
import studio.sculk.text.send
import studio.sculk.votifier.VoteReceiver
import studio.sculk.votifier.VoteReceiverSettings
import studio.sculk.votifier.VoteRejection
import studio.sculk.votifier.Votes
import studio.sculk.votifier.VotifierKeys
import studio.sculk.votifier.paper.voteReceiver
import studio.sculk.votifier.testing.FakeVoteReceiver
import studio.sculk.votifier.testing.VotifierTester
import java.io.IOException
import java.net.ServerSocket
import java.net.Socket
import java.nio.file.Path

/** The votes the page's examples handle, from either mode. */
internal val votes: Votes get() = unreachable()

/** A receiver opened as the page shows. */
internal val receiver: VoteReceiver get() = unreachable()

/** The v2 token the plugin's config holds. */
internal val token: String get() = unreachable()

internal val secret: Secret get() = unreachable()

internal val keys: VotifierKeys get() = unreachable()

/** Serves one connection of the plugin's own protocol. */
internal fun handle(socket: Socket) {
    socket.getOutputStream().write(0)
}
