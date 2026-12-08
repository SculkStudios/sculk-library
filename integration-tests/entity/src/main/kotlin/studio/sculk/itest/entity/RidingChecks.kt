@file:OptIn(SculkExperimental::class)

package studio.sculk.itest.entity

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.withTimeout
import net.kyori.adventure.key.Key
import net.kyori.adventure.text.Component
import net.kyori.adventure.text.TranslatableComponent
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer
import org.bukkit.Location
import org.bukkit.attribute.Attribute
import org.bukkit.attribute.AttributeModifier
import org.bukkit.entity.Cat
import org.bukkit.entity.Entity
import org.bukkit.entity.ItemDisplay
import org.bukkit.entity.Pig
import org.bukkit.entity.Player
import org.bukkit.entity.Pose
import org.bukkit.entity.Zombie
import org.bukkit.event.entity.EntityDamageEvent
import org.bukkit.event.entity.EntityDeathEvent
import org.bukkit.event.entity.PlayerDeathEvent
import org.bukkit.event.player.PlayerJoinEvent
import studio.sculk.SculkFailure
import studio.sculk.SculkResult
import studio.sculk.annotation.SculkExperimental
import studio.sculk.entity.AttributeKey
import studio.sculk.entity.Damage
import studio.sculk.entity.DamageOutcome
import studio.sculk.entity.Entities
import studio.sculk.entity.EntityHandle
import studio.sculk.entity.Passengers
import studio.sculk.entity.ScopedModifier
import studio.sculk.entity.SeatEnd
import studio.sculk.entity.Steering
import studio.sculk.entity.TeleportResult
import studio.sculk.entity.ai
import studio.sculk.entity.damageInfo
import studio.sculk.entity.dismount
import studio.sculk.entity.entity
import studio.sculk.entity.fixPose
import studio.sculk.entity.hurt
import studio.sculk.entity.leashTo
import studio.sculk.entity.mount
import studio.sculk.entity.setVariant
import studio.sculk.entity.teleportThen
import studio.sculk.event.listen
import studio.sculk.execution.EntityResult
import studio.sculk.execution.delayTicks
import studio.sculk.execution.withAsync
import studio.sculk.getOrThrow
import studio.sculk.itest.bot.BotDriver
import studio.sculk.paper.PaperRuntime
import studio.sculk.paper.withEntity
import studio.sculk.paper.withRegion
import kotlin.time.Duration.Companion.seconds

/**
 * Seats, riders across regions and worlds, damage sources, scoped modifiers, variants, poses and
 * leashes, with a real client watching (W6). Each check reports through [verdict].
 */
internal class RidingChecks(
    private val sculk: PaperRuntime,
    private val entities: Entities,
    private val legacy: Boolean,
    private val verdict: suspend (String, suspend () -> Pair<Boolean, String>) -> Unit,
) {
    private val server = sculk.plugin.server
    private val plain = PlainTextComponentSerializer.plainText()
    private val joins = Channel<Player>(Channel.UNLIMITED)
    private val deaths = Channel<String>(Channel.UNLIMITED)
    private val damageSeen = Channel<String>(Channel.UNLIMITED)
    private val kills = Channel<String>(Channel.UNLIMITED)

    suspend fun run() {
        sculk.events.listen<PlayerJoinEvent> { joins.trySend(it.player) }
        sculk.events.listen<PlayerDeathEvent> { event -> deaths.trySend(describe(event.deathMessage())) }
        sculk.events.listen<EntityDamageEvent> { event ->
            if (event.entity is Player) {
                val info = event.damageInfo
                damageSeen.trySend("${info.type.asString()} by ${info.causing?.type} via ${info.direct?.type}")
            }
        }
        sculk.events.listen<EntityDeathEvent> { event -> if (event.entity is Zombie) kills.trySend("killer ${event.entity.killer?.name}") }
        var bot = withAsync { BotDriver("SculkRider", server.port) }
        try {
            withAsync { bot.await("JOINED", 60) }
            var player = withTimeout(60.seconds) { joins.receive() }
            delayTicks(60)
            seats(bot, player)
            steering(bot, player)
            carried(bot, player)
            damage(bot, player)
            looks(bot, player)
            bot = modifiers(bot, player) { player = it }
        } finally {
            withAsync { bot.close() }
        }
    }

    private suspend fun seats(bot: BotDriver, player: Player) = verdict("a-seat-sits-stands-up-and-leaves-no-entity") {
        val scope = sculk.scope.child("seats")
        val chair = on(player) { player.location.clone().add(1.5, 0.0, 0.5) }
        val stood = on(player) { player.location }
        val me = on(player) { player.entityId }
        withAsync { bot.skipPending() }
        val first = entities.sit(player, chair, scope.resources).getOrThrow()
        val sitting = on(player) { player.vehicle?.uniqueId == first.seat }
        val shown = withAsync { bot.await("PASSENGERS", 20) { it.fields.getOrNull(1)?.split(',')?.contains("$me") == true } }
        withAsync { bot.sneak() }
        val ended = withTimeout(10.seconds) { first.awaitEnd() }
        delayTicks(10)
        val back = on(player) { !player.isInsideVehicle && player.location.distance(stood) < 1.0 }
        val second = entities.sit(player, chair, scope.resources).getOrThrow()
        scope.close()
        val closed = withTimeout(10.seconds) { second.awaitEnd() }
        delayTicks(10)
        val left = withRegion(chair) { chair.world.getNearbyEntitiesByType(ItemDisplay::class.java, chair, 4.0).size }
        val free = on(player) { !player.isInsideVehicle }
        val ok = sitting && ended == SeatEnd.DISMOUNTED && back && closed == SeatEnd.CLOSED && left == 0 && free
        ok to "sat $sitting (client saw ${shown.fields}), sneaking ended it $ended, back where they stood $back, " +
            "closing gave $closed, seats left $left, riding nothing $free"
    }

    private suspend fun steering(bot: BotDriver, player: Player) = verdict("a-seated-player-steers-with-their-keys") {
        val scope = sculk.scope.child("steering")
        val chair = on(player) { player.location.clone().add(1.5, 0.0, 0.5) }
        val seat = entities.sit(player, chair, scope.resources).getOrThrow()
        val seen = Channel<Steering>(Channel.UNLIMITED)
        val controls = entities.controls(player, scope.resources) { seen.trySend(it) }.getOrThrow()
        val first = withTimeout(5.seconds) { seen.receive() }
        withAsync { bot.hold("forward", "left") }
        val pressed = withTimeout(10.seconds) { seen.receive() }
        val held = controls.steering
        withAsync { bot.hold() }
        val released = withTimeout(10.seconds) { seen.receive() }
        scope.close()
        val ended = withTimeout(10.seconds) { seat.awaitEnd() }
        val ok = first.isIdle && pressed == Steering(forward = true, left = true) && pressed.ahead == 1 && pressed.sideways == 1 &&
            held == pressed && released.isIdle && !controls.isActive && ended == SeatEnd.CLOSED
        ok to "first $first, pressed $pressed, held $held, released $released, active ${controls.isActive}, seat $ended"
    }

    private suspend fun carried(bot: BotDriver, player: Player) = verdict("a-teleport-carries-a-riding-player-across-regions-and-worlds") {
        val home = on(player) { player.location }
        val pigHandle = entities.spawn(entity<Pig> { invulnerable = true; ai = false; gravity = false }, home).getOrThrow()
        val pig = live(pigHandle)
        player.mount(pig).getOrThrow()
        val far = home.clone().add(2000.0, 0.0, 0.0)
        val ids = on(pig) { pig.entityId to player.entityId }
        withAsync { bot.skipPending() }
        val across = pig.teleportThen(far, Passengers.CARRY) { moved -> moved.passengers.map(Entity::getUniqueId) }
        // Folia gives an entity that changes region a new entity id, so the client is told about the vehicle's new id.
        val vehicleId = on(player) { player.vehicle?.entityId }
        val clientSaw = withAsync {
            val packets = ArrayList<List<String>>()
            val riding = bot.sees("PASSENGERS", 15_000) {
                packets += it.fields
                it.fields[0] == "$vehicleId" && it.fields.getOrNull(1)?.split(',')?.contains("${ids.second}") == true
            }
            "riding $riding, passengers seen $packets"
        }
        val playerThere = on(player) { player.location.distance(far) < 3.0 && player.vehicle?.uniqueId == pigHandle.id }
        val nether = server.getWorld("world_nether")
        val worlds = if (nether == null) {
            "no nether"
        } else {
            val result = pig.teleportThen(Location(nether, 0.5, 100.0, 0.5), Passengers.CARRY) { moved -> moved.passengers.map(Entity::getUniqueId) }
            val riding = on(player) { player.world == nether && player.vehicle?.uniqueId == pigHandle.id }
            if (result == TeleportResult.Arrived(listOf(player.uniqueId)) && riding) "carried" else "gave $result, riding $riding"
        }
        val back = pig.teleportThen(home, Passengers.CARRY) { moved -> moved.passengers.size }
        player.dismount()
        pigHandle.remove()
        delayTicks(10)
        val ok = across == TeleportResult.Arrived(listOf(player.uniqueId)) && playerThere && clientSaw.startsWith("riding true") && (worlds == "carried" || worlds == "no nether") &&
            back == TeleportResult.Arrived(1)
        ok to "across regions $across (client $clientSaw, pig ${ids.first} then $vehicleId), player there $playerThere, to the nether $worlds, home $back"
    }

    private suspend fun damage(bot: BotDriver, player: Player) = verdict("damage-sources-credit-the-killer-and-word-the-death-message") {
        val home = on(player) { player.location }
        val victim = entities.spawn(entity<Zombie> { ai = false }, home.clone().add(3.0, 0.0, 0.0)).getOrThrow()
        val zombie = live(victim)
        val killed = on(zombie) { zombie.hurt(Damage.by(Key.key("minecraft", "player_attack"), 1000.0, player)) }
        val killer = withTimeout(5.seconds) { kills.receive() }
        val graveName = "Gravedigger"
        val graveHandle = entities.spawn(entity<Zombie> { ai = false; invulnerable = true; name(graveName) }, home.clone().add(2.0, 0.0, 0.0)).getOrThrow()
        val grave = live(graveHandle)
        withAsync { bot.skipPending() }
        val unknown = on(player) { player.hurt(Damage.of(Key.key("sculk", "nothing"), 1.0)) }
        while (damageSeen.tryReceive().isSuccess) continue
        val died = on(player) { player.hurt(Damage.by(Key.key("minecraft", "mob_attack"), 1000.0, grave)) }
        val message = withTimeout(5.seconds) { deaths.receive() }
        val read = withTimeout(5.seconds) { damageSeen.receive() }
        val chat = withAsync { bot.sees("CHAT", 5_000) { it.fields.firstOrNull()?.contains("death.attack.mob") == true } }
        // A dead player is not valid, so withEntity reports it gone; the region holding it owns its respawn.
        withRegion(player.location) { player.spigot().respawn() }
        delayTicks(40)
        graveHandle.remove()
        val zombieDealt = (killed as? SculkResult.Success)?.value as? DamageOutcome.Dealt
        val playerDealt = (died as? SculkResult.Success)?.value as? DamageOutcome.Dealt
        val ok = zombieDealt?.killed == true &&
            killer == "killer ${player.name}" &&
            unknown is SculkFailure.UnsupportedCapability &&
            playerDealt?.killed == true &&
            message == "death.attack.mob(${player.name}, $graveName)" &&
            chat &&
            read == "minecraft:mob_attack by ZOMBIE via ZOMBIE"
        ok to "zombie $killed, $killer; unknown type $unknown; player $died, message '$message', event read $read, client got it $chat"
    }

    private suspend fun looks(bot: BotDriver, player: Player) = verdict("variants-poses-and-leashes-reach-the-client") {
        val home = on(player) { player.location }
        val catHandle = entities.spawn(entity<Cat> { ai = false; invulnerable = true }, home.clone().add(2.0, 0.0, 2.0)).getOrThrow()
        val pigHandle = entities.spawn(entity<Pig> { ai = false; invulnerable = true }, home.clone().add(-2.0, 0.0, 2.0)).getOrThrow()
        val zombieHandle = entities.spawn(entity<Zombie> { ai = false; invulnerable = true }, home.clone().add(0.0, 0.0, 3.0)).getOrThrow()
        val cat = live(catHandle)
        val pig = live(pigHandle)
        val zombie = live(zombieHandle)
        delayTicks(20)
        val catId = on(cat) { cat.entityId }
        val zombieId = on(zombie) { zombie.entityId }
        val pigId = on(pig) { pig.entityId }
        val me = on(player) { player.entityId }
        withAsync { bot.skipPending() }
        val target = on(cat) { if (cat.catType.key.key == "all_black") "tabby" else "all_black" }
        val catSet = on(cat) { cat.setVariant(Key.key("minecraft", target)) to cat.catType.key.key }
        val catSeen = withAsync { bot.await("ENTITYDATA", 20) { it.fields[0] == "$catId" && it.fields.any { field -> "variant:" in field } } }
        val pigSet = on(pig) { pig.setVariant(Key.key("minecraft", "warm")) }
        val badVariant = on(cat) { cat.setVariant(Key.key("sculk", "nothing")) }
        val posed = on(zombie) { zombie.fixPose(Pose.SLEEPING) }
        val poseSeen = withAsync { bot.await("ENTITYDATA", 20) { it.fields[0] == "$zombieId" && "pose:SLEEPING" in it.fields.joinToString() } }
        val playerPose = on(player) { player.fixPose(Pose.SLEEPING) }
        val leashed = pig.leashTo(player)
        val leashSeen = withAsync { bot.await("LEASH", 20) { it.fields[0] == "$pigId" && it.fields[1] == "$me" } }
        val unleashed = pig.leashTo(null)
        val free = on(pig) { !pig.isLeashed }
        catHandle.remove()
        pigHandle.remove()
        zombieHandle.remove()
        val pigOk = if (legacy) pigSet is SculkFailure.UnsupportedCapability else pigSet is SculkResult.Success
        val ok = catSet.first is SculkResult.Success && catSet.second == target && pigOk && badVariant is SculkFailure.InvalidInput &&
            posed is SculkResult.Success && playerPose is SculkFailure.InvalidInput && leashed is SculkResult.Success &&
            unleashed is SculkResult.Success && free
        ok to "cat $catSet (client ${catSeen.fields}), pig $pigSet, unknown $badVariant, pose $posed (client ${poseSeen.fields}), " +
            "player pose $playerPose, leash $leashed (client ${leashSeen.fields}), unleashed $unleashed free $free"
    }

    private suspend fun modifiers(bot: BotDriver, player: Player, rejoined: (Player) -> Unit): BotDriver {
        var current = bot
        verdict("a-scoped-modifier-ends-with-its-scope-and-is-gone-after-rejoin") {
            val haste = ScopedModifier(Key.key("sculk-itest", "haste"), 0.5, AttributeModifier.Operation.ADD_SCALAR)
            val base = on(player) { player.getAttribute(Attribute.MOVEMENT_SPEED)?.value }
            val scope = sculk.scope.child("modifiers")
            val handle = entities.modify(player, AttributeKey.MOVEMENT_SPEED, haste, scope.resources).getOrThrow()
            val boosted = on(player) { player.getAttribute(Attribute.MOVEMENT_SPEED)?.value }
            scope.close()
            delayTicks(5)
            val after = on(player) { player.getAttribute(Attribute.MOVEMENT_SPEED)?.value }
            val kept = sculk.scope.child("modifiers-quit")
            val second = entities.modify(player, AttributeKey.MOVEMENT_SPEED, haste, kept.resources).getOrThrow()
            withAsync { current.close() }
            delayTicks(20)
            val endedOnQuit = !second.isActive
            current = withAsync { BotDriver("SculkRider", server.port) }
            withAsync { current.await("JOINED", 60) }
            val again = withTimeout(60.seconds) { joins.receive() }
            rejoined(again)
            delayTicks(20)
            val keys = on(again) { again.getAttribute(Attribute.MOVEMENT_SPEED)?.modifiers?.map { it.key.asString() }.orEmpty() }
            kept.close()
            val ok = base != null && boosted == base * 1.5 && after == base && !handle.isActive && endedOnQuit && "sculk-itest:haste" !in keys
            ok to "base $base, boosted $boosted, after close $after, ended on quit $endedOnQuit, modifiers after rejoin $keys"
        }
        return current
    }

    private fun describe(message: Component?): String = when (message) {
        is TranslatableComponent -> "${message.key()}(${message.arguments().joinToString { plain.serialize(it.asComponent()) }})"
        null -> "none"
        else -> plain.serialize(message)
    }

    private fun <T : Entity> live(handle: EntityHandle<T>): T = checkNotNull(handle.entity) { "${handle.spec} is not loaded: ${handle.state}" }

    private suspend fun <R> on(entity: Entity, block: () -> R): R = when (val result = withEntity(entity) { block() }) {
        is EntityResult.Ran -> result.value
        is EntityResult.Gone -> throw IllegalStateException("${entity.type} ${entity.uniqueId} was gone")
    }
}
