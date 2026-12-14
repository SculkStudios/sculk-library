package studio.sculk.votifier.velocity

import studio.sculk.SculkResult
import studio.sculk.annotation.SculkExperimental
import studio.sculk.velocity.VelocityRuntime
import studio.sculk.votifier.VoteReceiver
import studio.sculk.votifier.VoteReceiverSettings

/**
 * A Votifier server inside [runtime]'s proxy plugin, owned by its scope: votes from every server list
 * with no NuVotifier on the proxy. See [VoteReceiver.open] for what fails and how it closes.
 *
 * Threading: [VoteReceiver.listen] handlers run on the receiver's own thread and must not block;
 * [VoteReceiver.observe] handlers start in `ExecutionContext.Proxy` and the [VoteReceiver.acknowledge]
 * handler in `ExecutionContext.Async`. A vote's `uniqueId` is the
 * connected player with that name, or null, as with the NuVotifier bridge.
 */
@SculkExperimental
public fun voteReceiver(runtime: VelocityRuntime, settings: VoteReceiverSettings): SculkResult<VoteReceiver> = VoteReceiver.open(
    runtime.scope,
    settings,
    uniqueIds = { name -> runtime.proxy.getPlayer(name).map { it.uniqueId }.orElse(null) },
    clock = runtime.clock,
)
