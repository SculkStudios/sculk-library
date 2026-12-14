package studio.sculk.example.lobby

import org.bukkit.entity.Player
import studio.sculk.event.observe
import studio.sculk.presentation.Countdowns
import studio.sculk.presentation.WarmupResult
import studio.sculk.region.Region
import studio.sculk.region.RegionEntered
import studio.sculk.region.RegionLeft
import studio.sculk.region.Regions
import studio.sculk.text.send
import kotlin.time.Duration.Companion.seconds

/**
 * The spawn area as a region: players are greeted on entering and told when they leave. [update] puts
 * the area from the current settings into the index, so a reload that moves it takes effect at once.
 */
class SpawnArea(private val regions: Regions, private val settings: () -> LobbySettings) {
    fun update() {
        regions.index.put(Region(NAME, settings().spawnArea))
    }

    fun greet() {
        regions.events.observe<RegionEntered> { entry ->
            if (entry.region.name == NAME) entry.player.send(settings().enterMessage)
        }
        regions.events.observe<RegionLeft> { exit ->
            if (exit.region.name == NAME) exit.player.send(settings().leaveMessage)
        }
    }

    companion object {
        const val NAME = "spawn"
    }
}

/**
 * `/spawn` after a warmup the player must stand still through. [arrive] moves them; it runs only when
 * the warmup completed, on the player's own thread.
 */
class SpawnTeleport(
    private val countdowns: Countdowns,
    private val settings: () -> LobbySettings,
    private val arrive: suspend (Player) -> Unit,
) {
    suspend fun travel(player: Player): WarmupResult {
        val result = countdowns.warmup(player, settings().spawnWarmupSeconds.seconds)
        if (result == WarmupResult.Completed) arrive(player)
        return result
    }
}
