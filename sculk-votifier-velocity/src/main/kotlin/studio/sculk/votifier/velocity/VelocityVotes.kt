package studio.sculk.votifier.velocity

import com.velocitypowered.api.proxy.ProxyServer
import studio.sculk.SculkResult
import studio.sculk.annotation.SculkExperimental
import studio.sculk.integration.IntegrationHost
import studio.sculk.velocity.VelocityRuntime
import studio.sculk.votifier.Votes

/**
 * The votes NuVotifier receives on this proxy, for [runtime]'s plugin; otherwise
 * `SculkFailure.MissingIntegration`. Declare `nuvotifier` as an optional dependency in the plugin's
 * `@Plugin` annotation and shade this module, as the guide explains.
 *
 * Threading: [Votes.listen] handlers run on the Velocity event thread that fires the vote and must
 * not block; [Votes.observe] handlers start in `ExecutionContext.Proxy`. A vote's `uniqueId` is the
 * connected player with that name, or null: a proxy keeps no record of players who are not connected.
 *
 * NuVotifier answers the list before its event fires, so a vote can be lost between that answer and
 * the plugin storing it, and there is no acknowledging handler here. To store a vote before the list
 * is told, use [voteReceiver] and `VoteReceiver.acknowledge`.
 */
@SculkExperimental
public fun votes(runtime: VelocityRuntime): SculkResult<Votes> =
    VelocityVotifier.load(VelocityPlugins(runtime.proxy), listOf(VelocityRuntime::class.java to runtime))

/** Velocity's plugin manager as the integration loader asks it. Velocity has no disabled plugins: a loaded one is enabled. */
private class VelocityPlugins(private val proxy: ProxyServer) : IntegrationHost {
    override fun enabled(name: String): Boolean? = if (proxy.pluginManager.isLoaded(name)) true else null

    override fun version(name: String): String? = proxy.pluginManager.getPlugin(name).flatMap { it.description.version }.orElse(null)
}
