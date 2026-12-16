@file:OptIn(SculkExperimental::class)

package studio.sculk.itest.packets

import org.bukkit.Location
import org.bukkit.entity.Player
import studio.sculk.annotation.SculkExperimental
import studio.sculk.effect.WaypointSpec
import studio.sculk.effect.packets.positionalWaypoints
import studio.sculk.event.listen
import studio.sculk.getOrThrow
import studio.sculk.itest.bot.BotDriver
import studio.sculk.itest.harness.Scenarios
import studio.sculk.itest.harness.SkipScenario
import studio.sculk.itest.harness.awaitTrue
import studio.sculk.itest.harness.awaitValue
import studio.sculk.presentation.BarViewers
import studio.sculk.presentation.BossBars
import studio.sculk.presentation.Huds
import studio.sculk.presentation.SharedBossBar
import studio.sculk.presentation.hud
import studio.sculk.presentation.hudRules
import studio.sculk.region.Cuboid
import studio.sculk.region.CrossingCause
import studio.sculk.region.Region
import studio.sculk.region.RegionCrossing
import studio.sculk.region.RegionEntered
import studio.sculk.region.Regions
import java.util.concurrent.CompletableFuture
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

/**
 * What follows a player to another world and through a death: regions, a boss bar for one world, a HUD rule for one
 * world and a packet-drawn waypoint. Folia and Canvas fire neither PlayerChangedWorldEvent nor PlayerRespawnEvent.
 */
internal class ArrivalChecks(
    private val plugin: PacketsCheckPlugin,
    private val results: Scenarios,
    private val bot: BotDriver,
    private val player: Player,
    private val home: Location,
) {
    private val regionized = plugin.sculk.platform.kind.isRegionized
    private val regions = Regions(plugin.sculk)
    private val crossings = CopyOnWriteArrayList<String>()

    // Where the next player to enter the nether region is sent from inside the entry's own handler, and how it went.
    private val bounce = AtomicReference<CompletableFuture<Boolean>?>()

    fun run() {
        val nether = requireNotNull(plugin.server.getWorld("world_nether")) { "the server has no nether" }
        val away = Location(nether, 0.5, 100.0, 0.5)
        regions.events.listen<RegionCrossing> { crossing ->
            val owned = if (plugin.server.isOwnedByCurrentRegion(player)) "" else " off the player's thread"
            crossings += "${crossing::class.simpleName} ${crossing.region.name} ${crossing.cause}$owned"
        }
        regions.events.listen<RegionEntered> { entry ->
            val sent = if (entry.region.name == "away") bounce.getAndSet(null) else null
            if (sent != null) player.teleportAsync(home).thenAccept(sent::complete)
        }
        regions.index.putAll(listOf(area("home", home, 6), area("away", away, 6)))
        plugin.onPlayer(player) { player.setRespawnLocation(home, true) }
        val bar = BossBars(plugin.sculk).show("Nether event", BarViewers.Matching { it.world == nether })
        // Rechecked far apart, so only the world change itself can show or close the HUD here.
        val rules = Huds(plugin.sculk).rules(hudRules { rule(hud { actionBar("In the nether") }) { world(nether.name) } }, RARELY).getOrThrow()

        results.verdict("a-world-change-takes-regions-a-boss-bar-and-a-hud-rule-along") {
            settle("home")
            crossings.clear()
            plugin.teleport(player, away)
            bot.awaitBar("ADD")
            bot.await("ACTIONBAR", 10) { it.fields == listOf("In the nether") }
            settle("away")
            // Folia and Canvas fire no teleport event for teleportAsync, so there the arrival is the first a region hears.
            val cause = if (regionized) CrossingCause.WORLD_CHANGE else CrossingCause.TELEPORT
            crossed(cause, "home", "away", bar, inNether = true)
        }

        results.verdict("a-respawn-in-another-world-takes-them-along-and-is-one-respawn-crossing") {
            crossings.clear()
            dieAndRespawn()
            bot.awaitBar("REMOVE")
            settle("home")
            crossed(CrossingCause.RESPAWN, "away", "home", bar, inNether = false)
        }

        results.verdict("a-respawn-in-the-same-world-is-one-respawn-crossing") {
            val grave = home.clone().add(12.0, 2.0, 0.0)
            plugin.teleport(player, grave)
            regions.index.put(area("grave", grave, 4))
            settle("grave")
            crossings.clear()
            dieAndRespawn()
            settle("home")
            regions.index.remove("grave")
            crossed(CrossingCause.RESPAWN, "grave", "home", bar, inNether = false)
        }

        results.verdict("a-waypoint-drawn-with-packets-is-sent-again-after-a-respawn") {
            val waypoints = positionalWaypoints(plugin.sculk)
            val placed = waypoints.takeIf { plugin.server.minecraftVersion != "1.21.4" }?.getOrThrow()
                ?: throw SkipScenario("Minecraft ${plugin.server.minecraftVersion} has no waypoints: $waypoints")
            val waypoint = placed.show(home.clone().add(30.0, 0.0, 0.0), WaypointSpec(range = 200.0), listOf(player.uniqueId)).getOrThrow()
            val id = "${waypoint.id}"
            bot.await("WAYPOINT", 10) { it.fields[0] == "TRACK" && it.fields[1] == id }
            // Standing still, it is not sent again.
            val repeated = bot.sees("WAYPOINT", 1_500) { it.fields[1] == id }
            dieAndRespawn()
            val again = bot.sees("WAYPOINT", 5_000) { it.fields[0] == "TRACK" && it.fields[1] == id }
            waypoint.close()
            (!repeated && again) to "sent again while standing still: $repeated, after the respawn: $again"
        }

        results.verdict("a-region-handler-can-teleport-a-player-who-just-changed-world") {
            if (!regionized) throw SkipScenario("Paper decides the entry before the teleport happens, so a handler refuses it instead")
            val sent = CompletableFuture<Boolean>().also(bounce::set)
            plugin.teleport(player, away)
            val arrived = sent.get(10, TimeUnit.SECONDS)
            settle("home")
            arrived to "the teleport out of the region's entry handler was refused"
        }

        rules.close()
        bar.close()
        regions.index.clear()
    }

    private fun crossed(cause: CrossingCause, left: String, entered: String, bar: SharedBossBar, inNether: Boolean): Pair<Boolean, String> {
        // Long enough for a second report of the same change to show.
        Thread.sleep(500)
        val expected = listOf("RegionLeft $left $cause", "RegionEntered $entered $cause")
        val shown = player.uniqueId in bar.viewers
        val ruled = Huds(plugin.sculk).hud(player) != null
        return (crossings == expected && shown == inNether && ruled == inNether) to
            "crossed $crossings, expected $expected; the nether bar shows: $shown, the nether HUD: $ruled"
    }

    private fun BotDriver.awaitBar(action: String) {
        // Only the one bar of this check opens and closes while it runs.
        await("BOSSBAR", 10) { it.fields[1] == action }
    }

    private fun settle(region: String) {
        awaitTrue(10.seconds, describe = { "the player is in ${regions.regions(player).names}, not in $region" }) {
            regions.regions(player).names == listOf(region)
        }
    }

    private fun dieAndRespawn() {
        plugin.onPlayer(player) { player.health = 0.0 }
        plugin.onPlayer(player) { player.spigot().respawn() }
        checkNotNull(
            awaitValue(30.seconds, 100.milliseconds) {
                true.takeIf { runCatching { plugin.onPlayer(player) { player.isValid && player.health > 0.0 } }.getOrDefault(false) }
            },
        ) { "the player never came back" }
    }

    private fun area(name: String, center: Location, reach: Int): Region {
        val corner = center.clone().subtract(reach.toDouble(), reach.toDouble(), reach.toDouble())
        return Region(name, Cuboid.between(corner, center.clone().add(reach.toDouble(), reach.toDouble(), reach.toDouble())))
    }

    private companion object {
        const val RARELY = 1_000_000
    }
}
