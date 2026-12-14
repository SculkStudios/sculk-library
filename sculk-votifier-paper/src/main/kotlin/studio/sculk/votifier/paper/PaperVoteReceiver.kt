package studio.sculk.votifier.paper

import org.bukkit.Bukkit
import studio.sculk.SculkResult
import studio.sculk.annotation.SculkExperimental
import studio.sculk.paper.PaperRuntime
import studio.sculk.votifier.VoteReceiver
import studio.sculk.votifier.VoteReceiverSettings
import java.util.UUID

/**
 * A Votifier server inside [runtime]'s plugin, owned by its scope: votes from every server list
 * with no Votifier plugin installed. See [VoteReceiver.open] for what fails and how it closes.
 *
 * Threading: [VoteReceiver.listen] handlers run on the receiver's own thread, never the main thread
 * or a region thread; [VoteReceiver.observe] handlers start in `ExecutionContext.Global` and the
 * [VoteReceiver.acknowledge] handler in `ExecutionContext.Async`. Touch the voter with `withEntity`.
 * The same on Paper, Folia and Canvas.
 *
 * A vote's `uniqueId` is found as the NuVotifier bridge finds it: the online player with that name,
 * or the one the server's user cache holds for it; Mojang is never asked.
 */
@SculkExperimental
public fun voteReceiver(runtime: PaperRuntime, settings: VoteReceiverSettings): SculkResult<VoteReceiver> =
    VoteReceiver.open(runtime.scope, settings, uniqueIds = ::uniqueIdOf, clock = runtime.clock)

// Called on the receiver's thread: the online players are a concurrent list on Paper and Folia, and
// getOfflinePlayerIfCached reads only the user cache, so neither blocks nor needs the main thread.
private fun uniqueIdOf(name: String): UUID? =
    (Bukkit.getOnlinePlayers().firstOrNull { it.name.equals(name, ignoreCase = true) } ?: Bukkit.getOfflinePlayerIfCached(name))?.uniqueId
