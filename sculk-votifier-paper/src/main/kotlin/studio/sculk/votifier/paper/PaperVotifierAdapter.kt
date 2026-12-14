package studio.sculk.votifier.paper

import com.vexsoftware.votifier.model.VotifierEvent
import org.bukkit.Bukkit
import studio.sculk.SculkHandle
import studio.sculk.event.node
import studio.sculk.execution.SculkScope
import studio.sculk.paper.PaperRuntime
import studio.sculk.votifier.Vote
import studio.sculk.votifier.Votes
import java.util.UUID

/** [Votes] over NuVotifier's Bukkit event; loaded by name only once its classes are present. */
internal class PaperVotifierAdapter(private val runtime: PaperRuntime) : Votes {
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
            uniqueId = uniqueIdOf(name),
            address = sent.address.orEmpty(),
            timestamp = sent.timeStamp.orEmpty(),
            receivedAt = runtime.clock.now(),
        )
    }

    // getOfflinePlayerIfCached reads the user cache only and never asks Mojang, so it cannot block the firing thread.
    private fun uniqueIdOf(name: String): UUID? =
        if (name.isEmpty()) null else (Bukkit.getPlayerExact(name) ?: Bukkit.getOfflinePlayerIfCached(name))?.uniqueId
}
