@file:OptIn(SculkExperimental::class)

package studio.sculk.itest.effects

import studio.sculk.ResourceScope
import kotlinx.coroutines.future.future
import studio.sculk.item.MapScreens
import studio.sculk.item.MapPicture
import studio.sculk.paper.Sculk
import net.kyori.adventure.key.Key
import net.kyori.adventure.sound.Sound
import org.bukkit.Bukkit
import org.bukkit.Color
import org.bukkit.Location
import org.bukkit.Material
import org.bukkit.entity.ArmorStand
import org.bukkit.entity.Entity
import org.bukkit.entity.Player
import org.bukkit.event.EventHandler
import org.bukkit.event.Listener
import org.bukkit.event.player.PlayerJoinEvent
import org.bukkit.inventory.ItemStack
import studio.sculk.SculkFailure
import studio.sculk.annotation.SculkExperimental
import studio.sculk.effect.Effects
import studio.sculk.effect.Interpolator
import studio.sculk.effect.Origin
import studio.sculk.effect.ParticleSpec
import studio.sculk.effect.PostEffect
import studio.sculk.effect.Shape
import studio.sculk.effect.SoundCue
import studio.sculk.effect.Vec3d
import studio.sculk.effect.Viewers
import studio.sculk.effect.VisualBudget
import studio.sculk.effect.WaypointSpec
import studio.sculk.effect.WaypointStyle
import studio.sculk.effect.emitter
import studio.sculk.effect.soundCue
import studio.sculk.effect.track
import studio.sculk.execution.SculkScope
import studio.sculk.getOrThrow
import studio.sculk.itest.bot.BotDriver
import studio.sculk.itest.bot.BotEvent
import studio.sculk.itest.harness.Scenarios
import studio.sculk.itest.harness.awaitValue
import studio.sculk.paper.SculkPaperPlugin
import studio.sculk.runtime.PlatformInfo
import java.io.File
import java.util.concurrent.CompletableFuture
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread
import kotlin.math.abs
import kotlin.math.sqrt
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

/**
 * Shows effects to two test clients and checks what each one receives: a shape for everyone in
 * range and for a chosen player, frames that follow their tracks and their entity, a frame thinned
 * by the budget, typed particle data, timed and placed sounds, post effects and waypoints where the
 * server has them, and closing the scope. Writes `results.properties` and stops the server.
 */
class EffectsCheckPlugin : SculkPaperPlugin(), Listener {
    private val results = Scenarios()
    private val joined = ConcurrentHashMap<String, CompletableFuture<Player>>()

    override suspend fun start() {
        val owner = Sculk.attach(this).also { sculk.scope.resources.onClose(it::close) }
        val scope = owner.scope
        val effects = Effects(owner)
        val thrifty = Effects(Sculk.attach(this).also { sculk.scope.resources.onClose(it::close) }, VisualBudget(particlesPerTick = 10, burstTicks = 1))
        server.pluginManager.registerEvents(this, this)
        server.globalRegionScheduler.runDelayed(this, { thread(name = "effects-check") { check(effects, thrifty, scope) } }, 20)
    }

    @EventHandler
    fun onJoin(event: PlayerJoinEvent) {
        future(event.player.name).complete(event.player)
    }

    private fun future(name: String): CompletableFuture<Player> = joined.computeIfAbsent(name) { CompletableFuture() }

    private fun check(effects: Effects, thrifty: Effects, scope: SculkScope) {
        try {
            BotDriver("SculkBot", server.port).use { bot ->
                bot.await("JOINED", 60)
                future("SculkBot").get(30, TimeUnit.SECONDS)
                val player = settled("SculkBot")
                BotDriver("OtherBot", server.port).use { other ->
                    other.await("JOINED", 60)
                    future("OtherBot").get(30, TimeUnit.SECONDS)
                    val otherPlayer = settled("OtherBot")
                    val home = onPlayer(player) { player.location.clone() }
                    teleport(otherPlayer, home.clone().add(2.0, 0.0, 0.0))
                    Checks(effects, thrifty, scope, bot, other, player, otherPlayer, home).run()
                }
            }
        } catch (failure: Throwable) {
            results.putIfAbsent("a-shape-reaches-every-viewer-in-range", "FAIL: ${failure::class.simpleName}: ${failure.message}")
        }
        dataFolder.mkdirs()
        results.write(File(dataFolder, "results.properties"))
        server.globalRegionScheduler.run(this) { server.shutdown() }
    }

    private inner class Checks(
        val effects: Effects,
        val thrifty: Effects,
        val scope: SculkScope,
        val bot: BotDriver,
        val other: BotDriver,
        val player: Player,
        val otherPlayer: Player,
        val home: Location,
    ) {
        fun run() {
            shapes()
            motion()
            budget()
            data()
            sounds()
            postEffects()
            waypoints()
            maps()
            closing()
        }

        private fun shapes() {
            results.verdict("a-shape-reaches-every-viewer-in-range") {
                val center = home.clone().add(0.0, 1.5, 3.0)
                val ring = Shape.circle(1.5, density = 4.0)
                effects.emit(emitter(ring, ParticleSpec.dust(Color.fromRGB(0xFF0000))) { durationTicks = 1 }, Origin.at(center))
                val mine = particles(bot, "dust:ff0000")
                val theirs = particles(other, "dust:ff0000")
                val onRing = mine.all { abs(sqrt(sq(x(it) - center.x) + sq(z(it) - center.z)) - 1.5) < 0.01 }
                (mine.size == ring.size && theirs.size == ring.size && onRing) to
                    "SculkBot got ${mine.size}, OtherBot ${theirs.size} of ${ring.size}, all on the ring: $onRing"
            }

            results.verdict("chosen-viewers-alone-receive-it") {
                val spec = emitter(Shape.circle(1.0), ParticleSpec.dust(Color.fromRGB(0x00FF00))) { durationTicks = 1 }
                effects.emit(spec, Origin.at(home.clone().add(0.0, 1.5, 3.0)), Viewers.only(player))
                val mine = particles(bot, "dust:00ff00")
                val theirs = particles(other, "dust:00ff00")
                (mine.size == spec.shape.size && theirs.isEmpty()) to "SculkBot got ${mine.size}, OtherBot ${theirs.size}"
            }
        }

        private fun motion() {
            results.verdict("frames-follow-their-tracks") {
                val start = home.clone().add(0.0, 1.5, 3.0)
                val slide = emitter(Shape.POINT, ParticleSpec.dust(Color.fromRGB(0x0000FF))) {
                    periodTicks = 2
                    durationTicks = 21
                    offset = track(Interpolator.VEC3) {
                        at(0, Vec3d.ZERO)
                        at(20, Vec3d(0.0, 0.0, 4.0))
                    }
                }
                effects.emit(slide, Origin.at(start), Viewers.only(player))
                val seen = particles(bot, "dust:0000ff", millis = 4_000).map { z(it) - start.z }
                val ordered = seen.zipWithNext().all { (a, b) -> b > a }
                (seen.size == 11 && ordered && abs(seen.first()) < 0.01 && abs(seen.last() - 4.0) < 0.01) to "offsets along z: $seen"
            }

            results.verdict("an-emitter-follows-its-entity-across-a-teleport") {
                val badge = emitter(Shape.POINT, ParticleSpec.dust(Color.fromRGB(0xFFFF00))) { periodTicks = 2 }
                val running = effects.emit(badge, Origin.following(player, Vec3d(0.0, 2.0, 0.0)), Viewers.only(player))
                val atHome = bot.await("PARTICLE") { colour(it) == "dust:ffff00" }
                val away = home.clone().add(2_000.0, 0.0, 0.0)
                teleport(player, away)
                val arrived = bot.await("PARTICLE") { colour(it) == "dust:ffff00" && abs(x(it) - away.x) < 2 }
                running.close()
                // Frames already in flight may still arrive; after that nothing more comes.
                Thread.sleep(500)
                val after = bot.sees("PARTICLE", 2_000) { colour(it) == "dust:ffff00" }
                teleport(player, home)
                (abs(x(atHome) - home.x) < 2 && abs(y(arrived) - (away.y + 2.0)) < 0.5 && !after && !running.isRunning) to
                    "first at ${atHome.fields}, then ${arrived.fields}, still drawing after close: $after"
            }
        }

        private fun budget() {
            results.verdict("the-budget-thins-a-frame-without-silencing-it") {
                val ring = Shape.circle(4.0, density = 8.0)
                val spec = emitter(ring, ParticleSpec.dust(Color.fromRGB(0xFF00FF))) { durationTicks = 20 }
                val center = home.clone().add(0.0, 1.5, 0.0)
                thrifty.emit(spec, Origin.at(center), Viewers.only(player))
                val got = particles(bot, "dust:ff00ff", millis = 4_000)
                val spread = (got.maxOfOrNull { x(it) } ?: 0.0) - (got.minOfOrNull { x(it) } ?: 0.0)
                // Ten a tick for twenty frames is two hundred at most; without a budget it would be twenty whole rings.
                (got.size in 20..200 && spread > 6.0) to "got ${got.size} of ${20 * ring.size}, spread over $spread blocks"
            }
        }

        private fun data() {
            results.verdict("particle-data-reaches-the-client") {
                val at = Origin.at(home.clone().add(0.0, 1.5, 2.0))
                val stone = server.createBlockData(Material.STONE)
                effects.emit(emitter(Shape.POINT, ParticleSpec.block(stone)) { durationTicks = 1 }, at, Viewers.only(player))
                val block = bot.await("PARTICLE") { it.fields[0] == "BLOCK" }
                val diamond = ParticleSpec.item(ItemStack(Material.DIAMOND))
                effects.emit(emitter(Shape.POINT, diamond) { durationTicks = 1 }, at, Viewers.only(player))
                val item = bot.await("PARTICLE") { it.fields[0] == "ITEM" }
                val blockData = block.fields[5]
                val itemData = item.fields[5]
                (blockData.startsWith("block:") && blockData != "block:0" && itemData.startsWith("item:") && itemData != "item:0") to
                    "block particle carried '$blockData', item particle '$itemData'"
            }

            results.verdict("typed-sculk-particles-reach-the-client") {
                val spot = home.clone().add(0.0, 1.5, 2.0)
                val at = Origin.at(spot)
                val shown = listOf(
                    ParticleSpec.trail(spot.clone().add(2.0, 0.0, 0.0), Color.fromRGB(0x12ABEF), 30) to "TRAIL",
                    ParticleSpec.vibration(spot.clone().add(0.0, 0.0, 3.0), 25) to "VIBRATION",
                    ParticleSpec.shriek(7) to "SHRIEK",
                    ParticleSpec.sculkCharge(0.5f) to "SCULK_CHARGE",
                ).map { (spec, name) ->
                    effects.emit(emitter(Shape.POINT, spec) { durationTicks = 1 }, at, Viewers.only(player))
                    bot.await("PARTICLE") { it.fields[0] == name }.fields[5]
                }
                (shown == listOf("trail:12abef,30", "vibration:25", "shriek:7", "sculkcharge:0.5")) to "the client read $shown"
            }
        }

        private fun sounds() {
            results.verdict("a-cue-plays-its-sounds-in-order-on-time") {
                val harp = Key.key("block.note_block.harp")
                val cue = soundCue {
                    at(0, harp, Sound.Source.RECORD, pitch = 0.5f)
                    at(10, harp, Sound.Source.RECORD, pitch = 1f)
                    at(20, harp, Sound.Source.RECORD, pitch = 2f)
                }
                effects.play(cue, player)
                val first = bot.await("SOUND") { it.fields[0] == "block.note_block.harp" }
                val rest = (1..2).map { bot.await("SOUND") { event -> event.fields[0] == "block.note_block.harp" } }
                val took = TimeUnit.NANOSECONDS.toMillis(rest.last().receivedNanos - first.receivedNanos)
                val pitches = (listOf(first) + rest).map { it.fields[3].toFloat() }
                // The cue's steps are ticks, not wall time: a scheduler catching up after a stall runs ticks closer than
                // 50 ms apart, so 20 ticks may take well under a second. Half of it still tells spread steps from all at once.
                (pitches == listOf(0.5f, 1f, 2f) && took >= 500) to "pitches $pitches over $took ms"
            }

            results.verdict("a-sound-at-a-place-reaches-its-listeners") {
                val place = home.clone().add(1.0, 0.0, 3.0)
                val bell = SoundCue.of(Sound.sound(Key.key("block.bell.use"), Sound.Source.BLOCK, 1f, 1f))
                effects.play(bell, Origin.at(place))
                val mine = bot.await("SOUND") { it.fields[0] == "block.bell.use" }
                val theirs = other.await("SOUND") { it.fields[0] == "block.bell.use" }
                val (x, _, z) = mine.fields[4].split(',').map(String::toDouble)
                effects.play(bell, Origin.at(place), Viewers.only(player))
                bot.await("SOUND") { it.fields[0] == "block.bell.use" }
                val otherHeard = other.sees("SOUND", 2_000) { it.fields[0] == "block.bell.use" }
                (abs(x - place.x) < 0.2 && abs(z - place.z) < 0.2 && theirs.fields[4].isNotEmpty() && !otherHeard) to
                    "heard at ${mine.fields[4]}, OtherBot heard the chosen one too: $otherHeard"
            }

            results.verdict("a-ranged-sound-carries-its-range") {
                // Paper 26.4 sends the range itself; older servers send the volume that carries as far.
                val inline = runCatching {
                    org.bukkit.Sound::class.java.getMethod("create", Key::class.java, Float::class.javaObjectType)
                }.isSuccess
                val horn = soundCue { at(0, Key.key("sculk-itest:horn"), Sound.Source.AMBIENT, volume = 0.5f, range = 40f) }
                effects.play(horn, Origin.at(home.clone().add(0.0, 0.0, 24.0)), Viewers.only(player))
                val heard = bot.await("SOUND") { it.fields[0] == "sculk-itest:horn" }
                val volume = heard.fields[2].toFloat()
                val range = heard.fields.getOrElse(5) { "" }
                val ok = if (inline) range == "40.0" && volume == 0.5f else range.isEmpty() && volume == 2.5f
                ok to "inline $inline, heard ${heard.fields}"
            }

            results.verdict("a-sound-following-an-entity-is-sent-as-the-entitys") {
                val chime = SoundCue.of(Sound.sound(Key.key("block.amethyst_block.chime"), Sound.Source.PLAYER, 1f, 1f))
                effects.play(chime, Origin.following(player), Viewers.only(player))
                val heard = bot.await("SOUND") { it.fields[0] == "block.amethyst_block.chime" }
                (heard.fields[4] == "entity:${player.entityId}") to "heard ${heard.fields}, the player is ${player.entityId}"
            }
        }

        private fun postEffects() {
            results.verdict("post-effects-or-unsupported-capability") {
                val native = classExists("io.papermc.paper.entity.PlayerPostEffects")
                val shown = effects.postEffects.show(player, PostEffect.INVERT)
                if (!native) {
                    val refused = shown is SculkFailure.UnsupportedCapability && !effects.postEffects.isAvailable
                    return@verdict refused to "this server has no post effects, and got $shown"
                }
                val handle = shown.getOrThrow()
                bot.await("POSTEFFECTS") { "minecraft:invert" in it.fields.getOrElse(0) { "" }.split(',') }
                handle.close()
                bot.await("POSTEFFECTS") { "minecraft:invert" !in it.fields.getOrElse(0) { "" }.split(',') }
                effects.postEffects.shownTo(player).isEmpty() to "still listed after closing: ${effects.postEffects.shownTo(player)}"
            }
        }

        private fun waypoints() {
            // Folia has the API but its waypoint manager tracks nothing; Canvas restores it.
            val native = methodExists("org.bukkit.entity.LivingEntity", "setWaypointColor") && sculk.platform.kind != PlatformInfo.Kind.FOLIA

            results.verdict("waypoints-or-unsupported-capability") {
                val place = home.clone().add(6.0, 0.0, 6.0)
                val stand = onRegion(place) { checkNotNull(place.world).spawn(place, ArmorStand::class.java) { it.setGravity(false) } }
                try {
                    val shown = effects.waypoints.show(stand, WaypointSpec(WaypointStyle.BOWTIE, Color.fromRGB(0xFF0000)))
                    if (!native) {
                        val refused = shown is SculkFailure.UnsupportedCapability && !effects.waypoints.isAvailable
                        return@verdict refused to "this server has no waypoints, and got $shown"
                    }
                    val handle = shown.getOrThrow()
                    val id = stand.uniqueId.toString()
                    val tracked = bot.await("WAYPOINT") { it.fields[1] == id && it.fields[0] != "UNTRACK" }
                    handle.close()
                    bot.await("WAYPOINT") { it.fields[1] == id && it.fields[0] == "UNTRACK" }
                    (tracked.fields[2] == "minecraft:bowtie" && tracked.fields[3] == "ff0000") to "tracked as ${tracked.fields}"
                } finally {
                    onEntity(stand) { stand.remove() }
                }
            }

            results.verdict("hiding-takes-a-player-off-the-locator-bar") {
                val hidden = effects.waypoints.hide(otherPlayer)
                if (!native) {
                    return@verdict (hidden is SculkFailure.UnsupportedCapability) to "this server has no waypoints, and got $hidden"
                }
                val id = otherPlayer.uniqueId.toString()
                val handle = hidden.getOrThrow()
                bot.await("WAYPOINT") { it.fields[0] == "UNTRACK" && it.fields[1] == id }
                handle.close()
                bot.await("WAYPOINT") { it.fields[0] == "TRACK" && it.fields[1] == id }
                true to ""
            }
        }

        private fun maps() {
            results.verdict("a-map-shows-each-viewer-their-own-picture") {
                val mapScope = ResourceScope.root("maps")
                val screens = MapScreens(sculk)
                val red = MapPicture.filled(0xFFFF0000.toInt())
                val blue = MapPicture.filled(0xFF0000FF.toInt())
                val screen = sculk.scope.future { screens.draw(home.world, red, mapScope) }.get(10, TimeUnit.SECONDS).getOrThrow()
                screen.show(player.uniqueId, blue)
                bot.skipPending()
                other.skipPending()
                onPlayer(player) { player.inventory.setItemInMainHand(screen.item()) }
                onPlayer(otherPlayer) { otherPlayer.inventory.setItemInMainHand(screen.item()) }
                val id = "${screen.mapId}"
                val mine = bot.await("MAP") { it.fields[0] == id }
                val theirs = other.await("MAP") { it.fields[0] == id }
                screen.clear(player.uniqueId)
                // A picture rendered before the clear may still be on its way; wait for the shared one.
                val shared = bot.await("MAP") { it.fields[0] == id && it.fields[2] == theirs.fields[2] }
                mapScope.close()
                onPlayer(player) { player.inventory.setItemInMainHand(null) }
                onPlayer(otherPlayer) { otherPlayer.inventory.setItemInMainHand(null) }
                val whole = listOf(mine, theirs, shared).all { it.fields[1] == "128x128" && it.fields[3] == "1" }
                val ok = whole && mine.fields[2] != theirs.fields[2] && shared.fields[2] == theirs.fields[2] && !screen.isOpen
                ok to "own ${mine.fields}, other's ${theirs.fields}, after clearing ${shared.fields}"
            }
        }

        private fun closing() {
            results.verdict("closing-the-scope-stops-everything") {
                val endless = effects.emit(
                    emitter(Shape.circle(1.0), ParticleSpec.dust(Color.fromRGB(0x00FFFF))) { periodTicks = 2 },
                    Origin.at(home.clone().add(0.0, 1.5, 3.0)),
                )
                bot.await("PARTICLE") { colour(it) == "dust:00ffff" }
                val blur = if (effects.postEffects.isAvailable) effects.postEffects.show(player, PostEffect.BLUR).getOrThrow() else null
                if (blur != null) bot.await("POSTEFFECTS") { "minecraft:blur" in it.fields.getOrElse(0) { "" }.split(',') }
                scope.close()
                if (blur != null) bot.await("POSTEFFECTS") { "minecraft:blur" !in it.fields.getOrElse(0) { "" }.split(',') }
                // Particles sent before the close may still be queued; only later ones would be a leak.
                Thread.sleep(500)
                bot.skipPending()
                val after = bot.sees("PARTICLE", 2_000) { colour(it) == "dust:00ffff" }
                (!after && !endless.isRunning && effects.emitters.isEmpty()) to
                    "particles after closing: $after, running: ${endless.isRunning}, emitters left: ${effects.emitters.size}"
            }
        }
    }

    // Every PARTICLE event with [data] the client receives within [millis], so a leak cannot hide behind ordering.
    private fun particles(bot: BotDriver, data: String, millis: Long = 3_000): List<BotEvent> {
        val seen = ArrayList<BotEvent>()
        bot.sees("PARTICLE", millis) { event ->
            if (colour(event) == data) seen += event
            false
        }
        return seen
    }

    private fun colour(event: BotEvent): String = event.fields.getOrElse(5) { "" }

    private fun x(event: BotEvent): Double = event.fields[1].toDouble()

    private fun y(event: BotEvent): Double = event.fields[2].toDouble()

    private fun z(event: BotEvent): Double = event.fields[3].toDouble()

    private fun sq(value: Double): Double = value * value

    private fun classExists(name: String): Boolean = runCatching { Class.forName(name, false, javaClass.classLoader) }.isSuccess

    private fun methodExists(type: String, name: String): Boolean =
        runCatching { Class.forName(type).methods.any { it.name == name } }.getOrDefault(false)

    private fun teleport(player: Player, to: Location) {
        onPlayer(player) {
            player.allowFlight = true
            player.isFlying = true
            player.teleportAsync(to)
        }.get(30, TimeUnit.SECONDS)
    }

    /**
     * The player [name] once their entity accepts tasks, made a test client that never dies or gets
     * shoved by another entity. Paper 26.1.2 replaces a player's entity just after joining,
     * retiring tasks scheduled on the first one, so the lookup is retried.
     */
    private fun settled(name: String): Player = checkNotNull(
        awaitValue(60.seconds, 250.milliseconds) {
            server.getPlayerExact(name)?.takeIf { player ->
                runCatching {
                    onPlayer(player) {
                        player.isInvulnerable = true
                        player.isCollidable = false
                    }
                }.isSuccess
            }
        },
    ) { "$name never settled in the world" }

    private fun <T> onPlayer(player: Player, action: () -> T): T {
        val result = CompletableFuture<T>()
        // An exception must reach the check; left in the scheduler it would only show as a timeout.
        val scheduled = player.scheduler.run(this, { runCatching(action).fold(result::complete, result::completeExceptionally) }, {
            result.completeExceptionally(IllegalStateException("${player.name} was removed before the task ran"))
        })
        if (scheduled == null) error("${player.name} is not in the world")
        return result.get(10, TimeUnit.SECONDS)
    }

    private fun onEntity(entity: Entity, action: () -> Unit) {
        val result = CompletableFuture<Unit>()
        entity.scheduler.run(this, { result.complete(action()) }, { result.complete(Unit) })
        result.get(10, TimeUnit.SECONDS)
    }

    private fun <T> onRegion(location: Location, action: () -> T): T {
        val result = CompletableFuture<T>()
        Bukkit.getRegionScheduler().run(this, location) { result.complete(action()) }
        return result.get(10, TimeUnit.SECONDS)
    }
}
