package studio.sculk.votifier.velocity

import com.vexsoftware.votifier.velocity.event.VotifierEvent
import studio.sculk.SculkHandle
import studio.sculk.event.node
import studio.sculk.execution.SculkScope
import studio.sculk.velocity.VelocityRuntime
import studio.sculk.votifier.Vote
import studio.sculk.votifier.Votes

/** [Votes] over NuVotifier's Velocity event; loaded by name only once its classes are present. */
internal class VelocityVotifierAdapter(private val runtime: VelocityRuntime) : Votes {
    override val scope: SculkScope get() = runtime.scope

    override fun listen(scope: SculkScope, handler: (Vote) -> Unit): SculkHandle =
        runtime.events.node(scope).listen(VotifierEvent::class) { event -> handler(event.toVote()) }

    override fun observe(scope: SculkScope, handler: suspend (Vote) -> Unit): SculkHandle =
        runtime.events.node(scope).observe(VotifierEvent::class) { event -> handler(event.toVote()) }

    private fun VotifierEvent.toVote(): Vote {
        val sent = vote
        val name = sent.username.orEmpty()
        return Vote(
            service = sent.serviceName.orEmpty(),
            username = name,
            uniqueId = if (name.isEmpty()) null else runtime.proxy.getPlayer(name).map { it.uniqueId }.orElse(null),
            address = sent.address.orEmpty(),
            timestamp = sent.timeStamp.orEmpty(),
            receivedAt = runtime.clock.now(),
        )
    }
}
