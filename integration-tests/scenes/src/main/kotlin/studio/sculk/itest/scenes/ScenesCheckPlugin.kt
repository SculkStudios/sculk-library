@file:OptIn(SculkExperimental::class)

package studio.sculk.itest.scenes

import studio.sculk.paper.Sculk
import org.bukkit.Bukkit
import org.bukkit.Color
import org.bukkit.Location
import org.bukkit.Material
import org.bukkit.World
import org.bukkit.WorldCreator
import org.bukkit.entity.Display
import org.bukkit.entity.Interaction
import org.bukkit.entity.Player
import org.bukkit.event.EventHandler
import org.bukkit.event.Listener
import org.bukkit.event.player.PlayerJoinEvent
import studio.sculk.annotation.SculkExperimental
import studio.sculk.config.SculkConfig
import studio.sculk.effect.track
import studio.sculk.execution.SculkScope
import studio.sculk.getOrThrow
import studio.sculk.item.item
import studio.sculk.itest.bot.BotDriver
import studio.sculk.itest.bot.BotEvent
import studio.sculk.itest.harness.Scenarios
import studio.sculk.itest.harness.SkipScenario
import studio.sculk.itest.harness.awaitValue
import studio.sculk.paper.SculkPaperPlugin
import studio.sculk.placeholder.PlaceholderRegistry
import studio.sculk.placeholder.Refresh
import studio.sculk.scene.Anchor
import studio.sculk.scene.PlacedScenesFile
import studio.sculk.scene.ScenePlace
import studio.sculk.scene.Scenes
import studio.sculk.scene.Transform
import studio.sculk.scene.Vec3
import studio.sculk.scene.Visibility
import studio.sculk.scene.placed
import studio.sculk.scene.scene
import java.io.File
import java.util.concurrent.CompletableFuture
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread
import kotlin.math.abs
import kotlin.time.Duration.Companion.milliseconds

/**
 * Shows scenes to two test clients and checks the display entities each one receives: every kind
 * spawned, an update that sends only what changed, chosen viewers, per-viewer text, an animation
 * left to the client's interpolation, clicks on an interaction entity, a scene waiting
 * for its chunk and coming back after an unload, following a player across a far teleport, and
 * closing the scope. Writes `results.properties` and stops the server.
 */
class ScenesCheckPlugin : SculkPaperPlugin(), Listener {
    private val results = Scenarios()
    private val joined = ConcurrentHashMap<String, CompletableFuture<Player>>()

    @Volatile private var coins = 10

    override suspend fun start() {
        val placeholders = PlaceholderRegistry(sculk.scope)
        val coinsTag = placeholders.global("itest:coins", Refresh.UntilInvalidated) { coins }
        placeholders.audience("itest:name", Refresh.Live) { (audience as? Player)?.name }
        val owner = Sculk.attach(this).also { sculk.scope.resources.onClose(it::close) }
        val scope = owner.scope
        val scenes = Scenes(owner, placeholders)
        server.pluginManager.registerEvents(this, this)
        // The build starts this server peaceful on a fresh world: a dead test client can neither be teleported nor click.
        server.globalRegionScheduler.runDelayed(this, { thread(name = "scenes-check") { check(scenes, scope, coinsTag::invalidate) } }, 20)
    }

    @EventHandler
    fun onJoin(event: PlayerJoinEvent) {
        future(event.player.name).complete(event.player)
    }

    private fun future(name: String): CompletableFuture<Player> = joined.computeIfAbsent(name) { CompletableFuture() }

    private fun check(scenes: Scenes, scope: SculkScope, changed: () -> Unit) {
        try {
            BotDriver("SculkBot", server.port).use { bot ->
                bot.await("JOINED", 60)
                val player = future("SculkBot").get(30, TimeUnit.SECONDS)
                BotDriver("OtherBot", server.port).use { other ->
                    other.await("JOINED", 60)
                    val otherPlayer = future("OtherBot").get(30, TimeUnit.SECONDS)
                    val home = onPlayer(player) { player.location.clone() }
                    teleport(otherPlayer, home)
                    checks(scenes, scope, changed, bot, other, player, otherPlayer, home)
                }
            }
        } catch (failure: Throwable) {
            results.putIfAbsent("a-scene-spawns-every-kind-of-display", "FAIL: ${failure::class.simpleName}: ${failure.message}")
        }
        dataFolder.mkdirs()
        results.write(File(dataFolder, "results.properties"))
        server.globalRegionScheduler.run(this) { server.shutdown() }
    }

    private fun checks(
        scenes: Scenes,
        scope: SculkScope,
        changed: () -> Unit,
        bot: BotDriver,
        other: BotDriver,
        player: Player,
        otherPlayer: Player,
        home: Location,
    ) {
        val at = home.clone().add(0.0, 2.0, 3.0)
        val spec = scene {
            text("coins", "Coins <itest_coins>")
            item("icon", item(Material.DIAMOND)) { transform = Transform(translation = Vec3(1f, 0f, 0f)) }
            block("base", server.createBlockData("minecraft:stone")) { transform = Transform(translation = Vec3(-1f, 0f, 0f)) }
        }
        val board = scenes.spawn(spec, Anchor.at(at)).getOrThrow()
        val ids = HashMap<String, String>()

        results.verdict("a-scene-spawns-every-kind-of-display") {
            repeat(3) {
                val added = bot.await("DISPLAY")
                ids[added.fields[1]] = added.fields[0]
            }
            val coinsId = ids.getValue("TEXT_DISPLAY")
            bot.awaitState("DISPLAYDATA", coinsId) { text(it) == "Coins 10" }
            bot.awaitState("DISPLAYDATA", ids.getValue("ITEM_DISPLAY")) { event -> values(event).any { it.startsWith("item:") } }
            bot.awaitState("DISPLAYDATA", ids.getValue("BLOCK_DISPLAY")) { event -> values(event).any { it.startsWith("block:") } }
            board.isSpawned to "spawned ${ids.keys}, isSpawned ${board.isSpawned}"
        }

        results.verdict("an-update-sends-only-what-changed") {
            val coinsId = ids.getValue("TEXT_DISPLAY")
            val icon = ids.getValue("ITEM_DISPLAY")
            board.update(
                spec.with {
                    item("icon", item(Material.DIAMOND)) {
                        transform = Transform(translation = Vec3(1f, 1.5f, 0f))
                        interpolationTicks = 10
                    }
                },
            ).getOrThrow()
            val moved = bot.await("DISPLAYDATA") { it.fields[0] == icon && "vec:1.0,1.5,0.0" in values(it) }
            val textTouched = bot.sees("DISPLAYDATA", 2_000) { it.fields[0] == coinsId }
            coins = 11
            changed()
            bot.await("DISPLAYDATA") { it.fields[0] == coinsId && text(it) == "Coins 11" }
            val iconTouched = bot.sees("DISPLAYDATA", 2_000) { it.fields[0] == icon }
            ("int:10" in values(moved) && !textTouched && !iconTouched) to
                "interpolation in ${values(moved)}, text resent on a move: $textTouched, icon resent on a text change: $iconTouched"
        }

        results.verdict("stacked-lines-shrink-and-send-only-the-lines-that-changed") {
            val stack = scene { lines("stack", listOf("One", "Two", "Three"), top = Vec3(0f, 1f, 0f)) }
            val shown = scenes.spawn(stack, Anchor.at(at.clone().add(3.0, 0.0, 0.0))).getOrThrow()
            try {
                val lines = HashMap<String, String>()
                repeat(3) {
                    val added = bot.await("DISPLAY") { it.fields[1] == "TEXT_DISPLAY" }
                    val data = bot.awaitState("DISPLAYDATA", added.fields[0]) { text(it) != null }
                    lines[text(data).orEmpty()] = added.fields[0]
                }
                shown.update(stack.with { lines("stack", listOf("One", "Deux")) }).getOrThrow()
                bot.await("DISPLAYGONE") { it.fields[0] == lines["Three"] }
                bot.await("DISPLAYDATA") { it.fields[0] == lines["Two"] && text(it) == "Deux" }
                val firstTouched = bot.sees("DISPLAYDATA", 1_500) { it.fields[0] == lines["One"] }
                (lines.keys == setOf("One", "Two", "Three") && !firstTouched) to "lines ${lines.keys}, unchanged line resent: $firstTouched"
            } finally {
                shown.close()
            }
        }

        results.verdict("shadow-and-glow-reach-the-client") {
            val glowing = scenes.spawn(
                scene {
                    block("lamp", server.createBlockData("minecraft:glowstone")) {
                        shadowRadius = 1.5f
                        shadowStrength = 0.5f
                        glowColor = Color.AQUA
                    }
                },
                Anchor.at(at.clone().add(0.0, 0.0, -2.0)),
            ).getOrThrow()
            val lamp = bot.await("DISPLAY") { it.fields[1] == "BLOCK_DISPLAY" }.fields[0]
            val aqua = setOf("int:${Color.AQUA.asRGB()}", "int:${Color.AQUA.asARGB()}", "int:${Color.AQUA.asRGB() or (0xFF shl 24)}")
            val seen = bot.awaitState("DISPLAYDATA", lamp) { event ->
                val shown = values(event)
                "float:1.5" in shown && "float:0.5" in shown && shown.any { it in aqua } &&
                    shown.any { it.startsWith("byte:") && (it.removePrefix("byte:").toInt() and GLOWING) != 0 }
            }
            glowing.close()
            true to "the client saw ${values(seen)}"
        }

        results.verdict("only-chosen-players-see-it") {
            val secretSpec = scene { text("secret", "Only for you") }
            val secret = scenes.spawn(secretSpec, Anchor.at(at.clone().add(0.0, 0.0, 2.0)), Visibility.only(player)).getOrThrow()
            val mine = bot.await("DISPLAYDATA") { text(it) == "Only for you" }.fields[0]
            val otherSaw = other.sees("DISPLAYDATA", 3_000) { text(it) == "Only for you" }
            secret.show(otherPlayer)
            other.await("DISPLAYDATA") { text(it) == "Only for you" }
            secret.hide(player)
            bot.await("DISPLAYGONE") { it.fields[0] == mine }
            secret.close()
            (!otherSaw) to "the other client saw it before it was shown to them"
        }

        results.verdict("per-viewer-text-reaches-each-viewer-alone") {
            val hello = scenes.spawn(
                scene { text("hello", "Hello <itest_name>", perViewer = true) },
                Anchor.at(at.clone().add(0.0, 0.0, 4.0)),
                Visibility.only(player, otherPlayer),
            ).getOrThrow()
            val botSaw = greetings(bot)
            val otherSaw = greetings(other)
            hello.close()
            (botSaw == setOf("Hello SculkBot") && otherSaw == setOf("Hello OtherBot")) to "SculkBot saw $botSaw, OtherBot saw $otherSaw"
        }

        results.verdict("a-texts-own-values-are-text-and-a-changed-one-rewrites-that-text-alone") {
            fun generator(level: Int) = scene {
                text("owner", "<owner> and <itest_coins>") {
                    value("owner", "<red>Alex")
                    value("itest_coins", "own")
                }
                text("level", "<itest_name> sees level <level>", perViewer = true) { value("level", level) }
            }
            val place = Anchor.at(at.clone().add(0.0, 0.0, 4.0))
            val shown = scenes.spawn(generator(1), place, Visibility.only(player, otherPlayer)).getOrThrow()
            try {
                val owner = bot.await("DISPLAYDATA") { text(it) == "<red>Alex and own" }.fields[0]
                other.await("DISPLAYDATA") { text(it) == "OtherBot sees level 1" }
                bot.skipPending()
                shown.update(generator(2)).getOrThrow()
                other.await("DISPLAYDATA") { text(it) == "OtherBot sees level 2" }
                var changed = false
                val ownerTouched = bot.sees("DISPLAYDATA", 2_000) { event ->
                    if (text(event) == "SculkBot sees level 2") changed = true
                    event.fields[0] == owner
                }
                (changed && !ownerTouched) to "the new level arrived: $changed, the unchanged text was sent again: $ownerTouched"
            } finally {
                shown.close()
            }
        }

        results.verdict("an-animation-hands-each-linear-segment-to-the-client") {
            val bob = track(Transform.INTERPOLATOR) {
                at(0, Transform.IDENTITY)
                at(20, Transform(translation = Vec3(0f, 2f, 0f)))
            }
            val lift = scenes.spawn(scene { text("lift", "Going up") }, Anchor.at(at.clone().add(2.0, 0.0, 0.0)), Visibility.only(player))
                .getOrThrow()
            val id = bot.await("DISPLAYDATA") { text(it) == "Going up" }.fields[0]
            bot.skipPending()
            val animation = lift.animate("lift", bob)
            val move = bot.await("DISPLAYDATA") { it.fields[0] == id && "vec:0.0,2.0,0.0" in values(it) }
            // One write per segment: nothing else is sent while the client glides.
            val more = bot.sees("DISPLAYDATA", 1_500) { it.fields[0] == id }
            animation.close()
            val back = bot.await("DISPLAYDATA") { it.fields[0] == id && "vec:0.0,0.0,0.0" in values(it) }
            lift.close()
            ("int:20" in values(move) && "int:0" in values(move) && !more && !animation.isRunning) to
                "the move was ${values(move)}, more writes: $more, back with ${values(back)}"
        }

        results.verdict("clicks-on-an-interaction-run-on-the-players-thread-once-each") {
            val clicks = LinkedBlockingQueue<String>()
            val kiosk = scenes.spawn(
                scene { interaction("button", width = 1.5f, height = 2f) },
                Anchor.at(home.clone().add(0.0, 0.0, 1.5)),
                Visibility.only(player),
            ).getOrThrow()
            kiosk.onClick("button") { click ->
                clicks += "${click.action} ${click.node} ${click.player.name} owned=${server.isOwnedByCurrentRegion(click.player)}"
            }
            val box = bot.await("ENTITY") { it.fields[1] == "INTERACTION" }.fields[0].toInt()
            bot.attack(box)
            val hit = clicks.poll(10, TimeUnit.SECONDS)
            bot.interact(box)
            val use = clicks.poll(10, TimeUnit.SECONDS)
            val twice = clicks.poll(1_500, TimeUnit.MILLISECONDS)
            kiosk.close()
            (hit == "ATTACK button SculkBot owned=true" && use == "INTERACT button SculkBot owned=true" && twice == null) to
                "hit: $hit, use: $use, then: $twice"
        }

        results.verdict("a-click-flood-from-both-hands-runs-a-handler-once-per-cooldown") {
            val clicks = LinkedBlockingQueue<String>()
            val kiosk = scenes.spawn(
                scene { interaction("button", width = 1.5f, height = 2f) },
                Anchor.at(home.clone().add(0.0, 0.0, 1.5)),
                Visibility.only(player),
            ).getOrThrow()
            kiosk.onClick("button") { click -> clicks += "${click.action} ${click.hand}" }
            val box = bot.await("ENTITY") { it.fields[1] == "INTERACTION" }.fields[0]
            bot.burst(10, "INTERACT", box, "MAIN_HAND")
            bot.burst(10, "INTERACT", box, "OFF_HAND")
            bot.burst(10, "ATTACK", box)
            bot.await("BURST")
            bot.await("BURST")
            bot.await("BURST")
            Thread.sleep(1_500)
            val flooded = clicks.toList()
            clicks.clear()
            // A macro at three clicks a second stays outside the cooldown, so each of its clicks is heard.
            bot.burstAt(3, 3, "INTERACT", box, "MAIN_HAND")
            bot.await("BURST")
            Thread.sleep(1_000)
            val paced = clicks.toList()
            kiosk.close()
            (flooded.count { it.startsWith("INTERACT") } == 1 && flooded.count { it.startsWith("ATTACK") } == 1 && paced.size == 3) to
                "the flood ran $flooded, the paced clicks ran $paced"
        }

        results.verdict("a-player-the-scene-is-hidden-from-cannot-click-it") {
            val clicks = LinkedBlockingQueue<String>()
            val at = home.clone().add(0.0, 0.0, -1.5)
            val kiosk = scenes.spawn(scene { interaction("button", width = 1.5f, height = 2f) }, Anchor.at(at), Visibility.only(otherPlayer)).getOrThrow()
            kiosk.onClick("button") { click -> clicks += "${click.action} ${click.player.name}" }
            check(waitFor(10_000) { onRegion(at) { at.getNearbyEntities(2.0, 3.0, 2.0).any { it is Interaction } } }) { "the interaction never spawned" }
            val box = onRegion(at) { at.getNearbyEntities(2.0, 3.0, 2.0).first { it is Interaction }.entityId }
            bot.attack(box)
            bot.interact(box)
            bot.interact(box, "OFF_HAND")
            val seen = clicks.poll(2, TimeUnit.SECONDS)
            kiosk.close()
            (seen == null) to "the hidden player's click ran: $seen"
        }

        val distant = home.clone().add(0.0, 0.0, 3000.0).apply { y = 300.0 }
        val far = scenes.spawn(scene { text("far", "Far away") }, Anchor.at(distant)).getOrThrow()

        results.verdict("it-waits-for-its-chunk-to-load") {
            Thread.sleep(2_000)
            val early = far.isSpawned
            teleport(player, distant.clone().add(0.0, 0.0, -3.0))
            bot.await("DISPLAYDATA") { text(it) == "Far away" }
            (!early) to "it spawned before its chunk was loaded"
        }

        results.verdict("it-comes-back-after-its-chunk-unloads") {
            teleport(player, home)
            // Paper decides when an unwatched chunk unloads; a server that keeps it says nothing about scenes.
            if (!waitFor(60_000) { !far.isSpawned }) throw SkipScenario("the server kept the chunk loaded for 60 seconds")
            teleport(player, distant.clone().add(0.0, 0.0, -3.0))
            bot.await("DISPLAYDATA") { text(it) == "Far away" }
            waitFor(5_000) { far.isSpawned } to "it did not report itself spawned again"
        }
        far.close()

        var badgeId: String? = null
        val away = home.clone().add(2_000.0, 0.0, 0.0)

        results.verdict("it-follows-across-a-far-teleport") {
            teleport(player, home)
            val badge = scenes.spawn(
                scene {
                    teleportTicks = 2
                    text("badge", "Following")
                },
                Anchor.following(player, Vec3(0f, 2.5f, 0f)),
                Visibility.only(player),
            ).getOrThrow()
            val first = bot.await("DISPLAYDATA") { text(it) == "Following" }.fields[0]
            val start = bot.awaitState("DISPLAY", first) { true }
            teleport(player, away)
            val second = bot.await("DISPLAYDATA") { text(it) == "Following" && it.fields[0] != first }.fields[0]
            badgeId = second
            val arrived = bot.awaitState("DISPLAY", second) { true }
            (near(start, home) && near(arrived, away) && badge.isOpen) to "started at ${start.fields}, arrived at ${arrived.fields}"
        }

        results.verdict("placed-scenes-follow-a-world-that-loads-late-unloads-and-loads-again") {
            if (sculk.platform.kind.isRegionized) throw SkipScenario("Folia and Canvas cannot create or unload a world while they run")
            dataFolder.mkdirs()
            val file = SculkConfig.load(File(dataFolder, "placed.yml").toPath(), PlacedScenesFile.serializer()).getOrThrow()
            file.save(PlacedScenesFile(listOf(ScenePlace("board", EVENT_WORLD, 8.5, 100.0, 8.5)))).getOrThrow()
            val placed = scenes.placed(file, scope) { scene { text("board", "Placed") } }
            val asked = CompletableFuture<Unit>()
            scope.launch {
                placed.showAll()
                asked.complete(Unit)
            }
            asked.get(10, TimeUnit.SECONDS)
            val before = placed.shown.size
            val late = displaysIn(onGlobal(::eventWorld))
            onGlobal { check(Bukkit.unloadWorld(EVENT_WORLD, false)) { "the server refused to unload $EVENT_WORLD" } }
            val gone = waitFor(5_000) { placed.shown.isEmpty() }
            val again = displaysIn(onGlobal(::eventWorld))
            placed.close()
            (before == 0 && late == 1 && gone && again == 1) to
                "shown before the world $before, displays once it loaded $late, taken down on unload $gone, displays once it loaded again $again"
        }

        results.verdict("closing-the-scope-removes-everything") {
            scope.close()
            badgeId?.let { id -> bot.awaitState("DISPLAYGONE", id) { true } }
            val homeClear = waitFor(5_000) { displaysNear(home) == 0 }
            val awayClear = waitFor(5_000) { displaysNear(away) == 0 }
            (homeClear && awayClear && scenes.open.isEmpty()) to
                "displays left at home: ${displaysNear(home)}, where the badge was: ${displaysNear(away)}, open scenes: ${scenes.open.size}"
        }
    }

    // Collects every greeting a client receives for four seconds, so a leak cannot hide behind ordering.
    private fun greetings(bot: BotDriver): Set<String> {
        val seen = HashSet<String>()
        bot.sees("DISPLAYDATA", 4_000) { event ->
            text(event)?.takeIf { it.startsWith("Hello") }?.let(seen::add)
            false
        }
        return seen
    }

    // A DISPLAY event's x and z within two blocks of [to]'s.
    private fun near(added: BotEvent, to: Location): Boolean =
        abs(added.fields[2].toDouble() - to.x) < 2 && abs(added.fields[4].toDouble() - to.z) < 2

    private fun displaysNear(location: Location): Int =
        onRegion(location) { location.world.getNearbyEntitiesByType(Display::class.java, location, 32.0).size }

    private fun eventWorld(): World = checkNotNull(WorldCreator(EVENT_WORLD).createWorld()).also { it.setChunkForceLoaded(0, 0, true) }

    // Waits for the first display, then a second more, so one placed twice is counted twice.
    private fun displaysIn(world: World): Int {
        val count = { onGlobal { world.getEntitiesByClass(Display::class.java).size } }
        waitFor(10_000) { count() > 0 }
        Thread.sleep(1_000)
        return count()
    }

    private fun text(event: BotEvent): String? = values(event).firstOrNull { it.startsWith("text:") }?.removePrefix("text:")

    private fun values(event: BotEvent): List<String> = event.fields.drop(1).map { it.substringAfter('=') }

    // Fails at once when the server refuses, as it does for a dead player, rather than leaving a later wait to time out.
    private fun teleport(player: Player, to: Location) {
        val moved = onPlayer(player) {
            check(!player.isDead) { "${player.name} is dead and cannot be teleported" }
            player.allowFlight = true
            player.teleportAsync(to)
        }.get(30, TimeUnit.SECONDS)
        check(moved) { "the server refused to teleport ${player.name} to ${to.blockX} ${to.blockY} ${to.blockZ}" }
    }

    private fun waitFor(millis: Long, condition: () -> Boolean): Boolean =
        awaitValue(millis.milliseconds, 250.milliseconds) { true.takeIf { condition() } } ?: false

    private fun <T> onPlayer(player: Player, action: () -> T): T {
        val result = CompletableFuture<T>()
        player.scheduler.run(this, { runCatching(action).fold(result::complete, result::completeExceptionally) }, null)
        return result.get(10, TimeUnit.SECONDS)
    }

    private fun <T> onGlobal(action: () -> T): T {
        val result = CompletableFuture<T>()
        server.globalRegionScheduler.run(this) { runCatching(action).fold(result::complete, result::completeExceptionally) }
        return result.get(60, TimeUnit.SECONDS)
    }

    private fun <T> onRegion(location: Location, action: () -> T): T {
        val result = CompletableFuture<T>()
        Bukkit.getRegionScheduler().run(this, location) { result.complete(action()) }
        return result.get(10, TimeUnit.SECONDS)
    }
}

private const val EVENT_WORLD = "itest_event"

/** The glowing bit of an entity's shared flags. */
private const val GLOWING = 0x40
