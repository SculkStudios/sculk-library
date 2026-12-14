package studio.sculk.votifier.paper

import studio.sculk.SculkResult
import studio.sculk.annotation.SculkExperimental
import studio.sculk.integration.IntegrationHost
import studio.sculk.integration.IntegrationLoader
import studio.sculk.paper.PaperIntegrationHost
import studio.sculk.paper.PaperRuntime
import studio.sculk.votifier.Votes

/**
 * The votes the Votifier plugin on this server receives, for [runtime]'s plugin: NuVotifier, or a
 * fork that keeps its `com.vexsoftware.votifier` API. Otherwise `SculkFailure.MissingIntegration`.
 * List `Votifier` under `softdepend` and shade this module, as the guide explains.
 *
 * Threading: [Votes.listen] handlers run on the thread the Votifier plugin fires its event on, the
 * main thread under NuVotifier. [Votes.observe] handlers start in `ExecutionContext.Global`, or in
 * `ExecutionContext.Async` under a fork that fires its event asynchronously. Touch the voter with
 * `withEntity`. NuVotifier 2.7 schedules through the Bukkit scheduler, so on Folia it needs a fork
 * that supports Folia.
 *
 * A vote's `uniqueId` is the online player with that exact name, or the one the server's user cache
 * holds for it; Mojang is never asked.
 *
 * NuVotifier answers the list before its event fires, so a vote can be lost between that answer and
 * the plugin storing it, and there is no acknowledging handler here. To store a vote before the list
 * is told, use [voteReceiver] and `VoteReceiver.acknowledge`.
 */
@SculkExperimental
public fun votes(runtime: PaperRuntime): SculkResult<Votes> =
    PaperVotifier.load(PaperIntegrationHost, listOf(PaperRuntime::class.java to runtime))

/** Loads the adapter by name, so nothing naming NuVotifier links on a server without it. */
internal object PaperVotifier {
    // NuVotifier and its forks register as Votifier; VotifierPlus keeps the API under its own name.
    private val PLUGINS = listOf("Votifier", "VotifierPlus")

    fun load(host: IntegrationHost?, arguments: List<Pair<Class<*>, Any?>>): SculkResult<Votes> = IntegrationLoader.load(
        integration = "NuVotifier",
        probe = "com.vexsoftware.votifier.model.VotifierEvent",
        anchor = PaperVotifier::class.java,
        adapter = "PaperVotifierAdapter",
        type = Votes::class.java,
        plugins = PLUGINS,
        host = host,
        arguments = arguments,
    )
}
