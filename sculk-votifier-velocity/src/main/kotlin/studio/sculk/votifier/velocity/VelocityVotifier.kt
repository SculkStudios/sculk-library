package studio.sculk.votifier.velocity

import studio.sculk.SculkResult
import studio.sculk.integration.IntegrationHost
import studio.sculk.integration.IntegrationLoader
import studio.sculk.votifier.Votes

/** Loads the adapter by name, so nothing naming NuVotifier links on a proxy without it. Names no Velocity type. */
internal object VelocityVotifier {
    // The plugin id NuVotifier and its forks register on Velocity.
    private val PLUGINS = listOf("nuvotifier")

    fun load(host: IntegrationHost?, arguments: List<Pair<Class<*>, Any?>>): SculkResult<Votes> = IntegrationLoader.load(
        integration = "NuVotifier",
        probe = "com.vexsoftware.votifier.velocity.event.VotifierEvent",
        anchor = VelocityVotifier::class.java,
        adapter = "VelocityVotifierAdapter",
        type = Votes::class.java,
        plugins = PLUGINS,
        host = host,
        arguments = arguments,
    )
}
