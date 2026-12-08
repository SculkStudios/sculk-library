@file:OptIn(SculkExperimental::class)

package studio.sculk.itest.entity

import com.destroystokyo.paper.entity.ai.GoalType
import kotlinx.coroutines.future.await
import kotlinx.coroutines.withTimeout
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer
import org.bukkit.Location
import org.bukkit.Material
import org.bukkit.NamespacedKey
import org.bukkit.World
import org.bukkit.attribute.Attribute
import org.bukkit.entity.ArmorStand
import org.bukkit.entity.Entity
import org.bukkit.entity.Pig
import org.bukkit.entity.Zombie
import org.bukkit.event.EventHandler
import org.bukkit.event.EventPriority
import org.bukkit.event.Listener
import org.bukkit.event.entity.CreatureSpawnEvent
import org.bukkit.inventory.EquipmentSlot
import studio.sculk.ResourceScope
import studio.sculk.SculkFailure
import studio.sculk.annotation.SculkExperimental
import studio.sculk.entity.AttributeKey
import studio.sculk.entity.Entities
import studio.sculk.entity.EntityHandle
import studio.sculk.entity.EntityRemoval
import studio.sculk.entity.EntitySpawnRefused
import studio.sculk.entity.EntityState
import studio.sculk.entity.EquipmentItem
import studio.sculk.entity.Passengers
import studio.sculk.entity.TeleportResult
import studio.sculk.entity.WalkResult
import studio.sculk.entity.addGoal
import studio.sculk.entity.ai
import studio.sculk.entity.attribute
import studio.sculk.entity.baseAttribute
import studio.sculk.entity.entity
import studio.sculk.entity.equip
import studio.sculk.entity.goal
import studio.sculk.entity.hasGoal
import studio.sculk.entity.mobGoal
import studio.sculk.entity.removeGoal
import studio.sculk.entity.removeGoals
import studio.sculk.entity.setBaseAttribute
import studio.sculk.entity.teleportThen
import studio.sculk.entity.walkTo
import studio.sculk.execution.EntityResult
import studio.sculk.execution.WrongContextException
import studio.sculk.execution.delayTicks
import studio.sculk.execution.withAsync
import studio.sculk.getOrNull
import studio.sculk.getOrThrow
import studio.sculk.item.item
import studio.sculk.itest.harness.Scenarios
import studio.sculk.itest.harness.SkipScenario
import studio.sculk.itest.harness.suspendingVerdict
import studio.sculk.paper.SculkPaperPlugin
import studio.sculk.paper.withEntity
import studio.sculk.paper.withRegion
import studio.sculk.pdc.PdcCodec
import studio.sculk.pdc.PdcKey
import studio.sculk.pdc.read
import java.io.File
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

/**
 * Spawns specs, follows entities across chunk unloads and removals, teleports them across regions
 * and worlds, walks mobs and runs goals, on whichever server it is loaded into. Writes
 * `results.properties` and stops the server.
 */
class EntityCheckPlugin :
    SculkPaperPlugin(),
    Listener {
    private val results = Scenarios(passDetail = true)
    private val seen = ConcurrentHashMap<String, Map<String, Any?>>()
    private val probe by lazy { PdcKey(NamespacedKey(this, "probe"), PdcCodec.STRING) }
    private val plain = PlainTextComponentSerializer.plainText()

    override suspend fun start() {
        server.pluginManager.registerEvents(this, this)
        val entities = Entities(sculk)
        sculk.scope.launch {
            delayTicks(20)
            try {
                checks(entities, server.worlds.first(), legacy = server.minecraftVersion == "1.21.4")
            } finally {
                results.write(File(dataFolder, "results.properties"))
                server.shutdown()
            }
        }
    }

    // Fires while the entity is being added, after Sculk's setup: what any listener sees first.
    @EventHandler(priority = EventPriority.LOWEST)
    fun onSpawn(event: CreatureSpawnEvent) {
        val entity = event.entity
        val label = entity.read(probe).getOrNull() ?: return
        if (label == "refuse") {
            event.isCancelled = true
            return
        }
        val maxHealth = entity.getAttribute(Attribute.MAX_HEALTH)?.baseValue
        val scale = entity.getAttribute(Attribute.SCALE)?.baseValue
        seen[label] = mapOf(
            "id" to entity.uniqueId,
            "name" to entity.customName()?.let(plain::serialize),
            "nameVisible" to entity.isCustomNameVisible,
            "glowing" to entity.isGlowing,
            "gravity" to entity.hasGravity(),
            "silent" to entity.isSilent,
            "invulnerable" to entity.isInvulnerable,
            "persistent" to entity.isPersistent,
            "ai" to entity.hasAI(),
            "removeWhenFarAway" to entity.removeWhenFarAway,
            "maxHealth" to maxHealth,
            "health" to entity.health,
            "scale" to scale,
            "hand" to entity.equipment?.itemInMainHand?.type,
            "handDrop" to entity.equipment?.getDropChance(EquipmentSlot.HAND),
            "head" to entity.equipment?.helmet?.type,
            "baby" to (entity as? Zombie)?.let { !it.isAdult },
            "targetGoals" to (entity as? Zombie)?.let { server.mobGoals.getAllGoals(it, GoalType.TARGET).size },
            "marker" to (entity as? Zombie)?.let { zombie -> server.mobGoals.getAllGoals(zombie).any { it.key.namespacedKey.key == "marker" } },
            "owned" to server.isOwnedByCurrentRegion(event.location),
        )
    }

    private suspend fun checks(entities: Entities, world: World, legacy: Boolean) {
        world.getChunkAtAsync(0, 0).await()
        val y = withRegion(Location(world, 0.0, 0.0, 0.0)) { world.getHighestBlockYAt(0, 0) + 1.0 }
        val home = Location(world, 0.5, y, 0.5)
        val homeChunks = (-1..1).flatMap { x -> (-1..1).map { z -> x to z } }
        homeChunks.forEach { (x, z) -> ticket(world, x, z, add = true) }
        val marker = mobGoal<Zombie>(NamespacedKey(this, "marker"), GoalType.JUMP) {}
        val still = entity<Zombie> {
            invulnerable = true
            ai = false
        }

        // Far from home, so the chunk unloads while the other checks run; their verdicts come last.
        val temporaryFarSpawn = entities.spawn(still, Location(world, -3000.5, y, 0.5))
        val persistentFarSpawn = entities.spawn(
            still.with {
                persistent = true
                goal(1, marker)
            },
            Location(world, 3000.5, y, 0.5),
        )
        val persistentFirst = persistentFarSpawn.getOrNull()?.entity

        verdict("the-spec-is-applied-before-the-entity-enters-the-world") {
            val spec = entity<Zombie> {
                name("<gold>Guard <who>", "who" to "<red>Ada")
                glowing = true
                gravity = false
                silent = true
                invulnerable = true
                persistent = true
                ai = false
                attribute(AttributeKey.MAX_HEALTH, 40.0)
                attribute(AttributeKey.SCALE, 1.5)
                equip(EquipmentSlot.HAND, item(Material.IRON_SWORD), dropChance = 0f)
                data(probe, "spec")
                removeGoals(GoalType.TARGET)
                goal(3, marker)
            }
            val handle = withAsync { entities.spawn(spec, home) }.getOrThrow()
            val at = seen["spec"] ?: return@verdict false to "no spawn event saw the entity"
            val expected = mapOf(
                "id" to handle.id, "name" to "Guard <red>Ada", "nameVisible" to true, "glowing" to true, "gravity" to false,
                "silent" to true, "invulnerable" to true, "persistent" to true, "ai" to false, "removeWhenFarAway" to false,
                "maxHealth" to 40.0, "health" to 40.0, "scale" to 1.5, "hand" to Material.IRON_SWORD, "handDrop" to 0f,
                "head" to Material.AIR, "baby" to false, "targetGoals" to 0, "marker" to true, "owned" to true,
            )
            val wrong = expected.filter { (key, value) -> at[key] != value }.keys.map { "$it=${at[it]}" }
            val loaded = handle.state == EntityState.LOADED && handle.entity?.uniqueId == handle.id
            handle.remove()
            (wrong.isEmpty() && loaded) to "differs: $wrong, state ${handle.state}"
        }

        verdict("attribute-keys-resolve-on-this-version") {
            val handle = entities.spawn(still, home).getOrThrow()
            val zombie = live(handle)
            val (missing, waypoint, flying) = on(zombie) {
                val missing = AttributeKey.EVERY_VERSION.filter { zombie.baseAttribute(it) is SculkFailure.UnsupportedCapability }
                val waypoint = zombie.baseAttribute(AttributeKey.WAYPOINT_TRANSMIT_RANGE)
                zombie.setBaseAttribute(AttributeKey.FLYING_SPEED, 0.7).getOrThrow()
                Triple(missing, waypoint, zombie.baseAttribute(AttributeKey.FLYING_SPEED).getOrNull())
            }
            handle.remove()
            val waypointOk = if (legacy) waypoint is SculkFailure.UnsupportedCapability else waypoint !is SculkFailure.UnsupportedCapability
            (missing.isEmpty() && waypointOk && flying == 0.7) to "missing $missing, waypoint gave $waypoint, flying speed $flying"
        }

        verdict("an-unusable-spec-spawns-nothing") {
            val unknown = entities.spawn(
                entity<Zombie> {
                    attribute(AttributeKey.of("example:nothing"), 1.0)
                    data(probe, "unknown-attribute")
                },
                home,
            )
            val body = entities.spawn(
                entity<ArmorStand> {
                    equip(EquipmentSlot.BODY, item(Material.LEATHER_HORSE_ARMOR))
                    data(probe, "body")
                },
                home,
            )
            val left = withRegion(home) { world.getNearbyEntities(home, 8.0, 8.0, 8.0).count { it.read(probe).getOrNull() == "body" } }
            val ok = unknown is SculkFailure.UnsupportedCapability &&
                body is SculkFailure.InvalidInput &&
                seen["unknown-attribute"] == null &&
                seen["body"] == null &&
                left == 0
            ok to "unknown attribute gave $unknown, body armour on an armour stand gave $body, entities left $left"
        }

        verdict("a-cancelled-spawn-is-refused") {
            val result = entities.spawn(entity<Zombie> { data(probe, "refuse") }, home)
            (result is EntitySpawnRefused) to "gave $result"
        }

        verdict("removal-is-reported-with-its-reason") {
            val dying = entities.spawn(entity<Zombie> { ai = false }, home).getOrThrow()
            val removed = entities.spawn(still, home).getOrThrow()
            on(live(dying)) { live(dying).damage(1000.0) }
            val removedEntity = live(removed)
            on(removedEntity) { removedEntity.remove() }
            val died = withTimeout(10.seconds) { dying.awaitEnd() }
            val gone = withTimeout(5.seconds) { removed.awaitEnd() }
            val forgotten = entities.handle(dying.id) == null && entities.handle(removed.id) == null
            val ok = died?.reason == EntityRemoval.Reason.DIED &&
                gone == EntityRemoval(EntityRemoval.Reason.REMOVED, "PLUGIN") &&
                dying.state == EntityState.REMOVED &&
                forgotten
            ok to "death gave $died, a plugin's removal gave $gone, forgotten $forgotten"
        }

        verdict("closing-the-scope-removes-temporary-and-releases-persistent") {
            val scope = sculk.scope.resources.child("closing")
            val temporary = entities.spawn(still, home, scope).getOrThrow()
            val kept = entities.spawn(still.with { persistent = true }, home, scope).getOrThrow()
            val temporaryEntity = live(temporary)
            val keptEntity = live(kept)
            scope.close()
            val removed = waitFor(5) { withRegion(home) { !temporaryEntity.isValid } }
            val stays = withRegion(home) { keptEntity.isValid }
            on(keptEntity) { keptEntity.remove() }
            val ok = removed &&
                stays &&
                temporary.removal?.reason == EntityRemoval.Reason.CLOSED &&
                kept.state == EntityState.RELEASED &&
                kept.awaitEnd() == null
            ok to "temporary removed $removed (${temporary.removal}), persistent stayed $stays (${kept.state})"
        }

        verdict("teleport-continues-on-the-destination-thread") {
            val handle = entities.spawn(still, home).getOrThrow()
            val zombie = live(handle)
            val destination = home.clone().add(2000.0, 0.0, 0.0)
            val before = on(zombie) { Thread.currentThread().name }
            val result = zombie.teleportThen(destination) { moved ->
                listOf(
                    server.isOwnedByCurrentRegion(moved),
                    server.isOwnedByCurrentRegion(destination),
                    moved.location.distance(destination) < 1.0,
                ) to Thread.currentThread().name
            }
            val arrived = (result as? TeleportResult.Arrived)?.value
            val tracked = handle.state == EntityState.LOADED && handle.entity?.uniqueId == handle.id
            handle.remove()
            (arrived != null && arrived.first.all { it } && tracked) to
                "result $result, started on $before, handle ${handle.state}"
        }

        verdict("teleport-to-another-world-keeps-the-handle") {
            val nether = server.getWorld("world_nether") ?: throw SkipScenario("the server has no nether world")
            val handle = entities.spawn(still.with { gravity = false }, home).getOrThrow()
            val destination = Location(nether, 0.5, 100.0, 0.5)
            val result = live(handle).teleportThen(destination) { moved ->
                server.isOwnedByCurrentRegion(moved) && moved.world == nether
            }
            val followed = waitFor(5) { handle.state == EntityState.LOADED && handle.entity?.world == nether }
            val stillTracked = entities.handle(handle.id) === handle && handle.removal == null
            val removed = handle.remove()
            (result == TeleportResult.Arrived(true) && followed && stillTracked && removed) to
                "result $result, followed $followed (${handle.entity?.world?.name}), tracked $stillTracked, removed $removed"
        }

        verdict("passengers-ride-along-or-stay-behind") {
            val pigHandle = entities.spawn(entity<Pig> { invulnerable = true; ai = false }, home).getOrThrow()
            val riderHandle = entities.spawn(still, home).getOrThrow()
            val pig = live(pigHandle)
            val rider = live(riderHandle)
            on(pig) { pig.addPassenger(rider) }
            val first = home.clone().add(1000.0, 0.0, 0.0)
            val second = home.clone().add(0.0, 0.0, 1000.0)
            // No player is near the destinations, and a chunk unloading there would discard the non-persistent pig and rider.
            val held = listOf(first, second, second.clone().add(5.0, 0.0, 0.0)).map { it.blockX shr 4 to (it.blockZ shr 4) }.distinct()
            held.forEach { (x, z) -> ticket(world, x, z, add = true) }
            val carried = pig.teleportThen(first, Passengers.CARRY) { moved -> moved.passengers.map(Entity::getUniqueId) }
            val dismounted = pig.teleportThen(second, Passengers.DISMOUNT) { moved -> moved.passengers.isEmpty() }
            val riderNearFirst = on(live(riderHandle)) { live(riderHandle).location.distance(first) < 3.0 }
            // Mount again where the pig is, then teleport the rider alone.
            live(riderHandle).teleportThen(second) { }
            on(live(pigHandle)) { live(pigHandle).addPassenger(live(riderHandle)) }
            val third = second.clone().add(5.0, 0.0, 0.0)
            val riderAlone = live(riderHandle).teleportThen(third) { moved -> !moved.isInsideVehicle }
            pigHandle.remove()
            riderHandle.remove()
            held.forEach { (x, z) -> ticket(world, x, z, add = false) }
            val ok = carried == TeleportResult.Arrived(listOf(riderHandle.id)) &&
                dismounted == TeleportResult.Arrived(true) &&
                riderNearFirst &&
                riderAlone == TeleportResult.Arrived(true)
            ok to "carry gave $carried, dismount gave $dismounted, rider stayed $riderNearFirst, rider alone gave $riderAlone"
        }

        verdict("a-removed-entity-teleports-nowhere") {
            val handle = entities.spawn(still, home).getOrThrow()
            val zombie = live(handle)
            handle.remove()
            var ran = false
            val result = zombie.teleportThen(home.clone().add(10.0, 0.0, 0.0)) { ran = true }
            (result == TeleportResult.Gone && !ran) to "gave $result, continuation ran $ran"
        }

        val walker = entity<Zombie> {
            invulnerable = true
            removeGoals(GoalType.MOVE, GoalType.TARGET)
        }

        verdict("walk-arrives") {
            val handle = entities.spawn(walker, home).getOrThrow()
            val target = home.clone().add(8.0, 0.0, 0.0)
            val result = live(handle).walkTo(target, timeout = 20.seconds)
            val distance = on(live(handle)) { live(handle).location.distance(target) }
            handle.remove()
            (result == WalkResult.ARRIVED && distance <= 1.5) to "gave $result, ended $distance blocks away"
        }

        verdict("walk-gives-up-times-out-or-reports-gone") {
            val handle = entities.spawn(walker, home).getOrThrow()
            val mob = live(handle)
            val unreachable = mob.walkTo(home.clone().add(4.0, 40.0, 0.0), timeout = 10.seconds)
            val timedOut = mob.walkTo(home.clone().add(12.0, 0.0, -6.0), timeout = 100.milliseconds)
            val walking = sculk.scope.async { mob.walkTo(home.clone().add(-14.0, 0.0, 0.0), timeout = 60.seconds) }
            delayTicks(10)
            handle.remove()
            val gone = withTimeout(10.seconds) { walking.await() }
            val ok = unreachable == WalkResult.UNREACHABLE && timedOut == WalkResult.TIMED_OUT && gone == WalkResult.GONE
            ok to "unreachable gave $unreachable, timeout gave $timedOut, removal gave $gone"
        }

        verdict("goals-run-on-the-mobs-thread") {
            val owned = AtomicInteger()
            val elsewhere = AtomicInteger()
            val throws = AtomicInteger()
            val counter = mobGoal<Zombie>(NamespacedKey(this, "counter"), GoalType.LOOK) {
                activateWhen { true }
                onTick { zombie -> if (server.isOwnedByCurrentRegion(zombie)) owned.incrementAndGet() else elsewhere.incrementAndGet() }
            }
            val failing = mobGoal<Zombie>(NamespacedKey(this, "failing"), GoalType.UNKNOWN_BEHAVIOR) {
                activateWhen { true }
                onTick {
                    throws.incrementAndGet()
                    throw IllegalStateException("a goal that fails on purpose")
                }
            }
            val handle = entities.spawn(entity<Zombie> { invulnerable = true }, home).getOrThrow()
            val zombie = live(handle)
            val added = on(zombie) {
                zombie.addGoal(0, counter)
                zombie.addGoal(0, failing)
                zombie.hasGoal(counter) && zombie.hasGoal(failing)
            }
            val ticked = waitFor(10) { owned.get() >= 10 }
            val removed = on(zombie) {
                zombie.removeGoal(counter)
                !zombie.hasGoal(counter)
            }
            val after = owned.get()
            delayTicks(20)
            handle.remove()
            val ok = added && ticked && removed && elsewhere.get() == 0 && owned.get() == after && throws.get() == 1
            ok to "added $added, ticks on the owner ${owned.get()}, elsewhere ${elsewhere.get()}, after removal ${owned.get() - after}, " +
                "failing goal ran ${throws.get()} times"
        }

        verdict("a-scoped-goal-leaves-the-mob-with-its-scope") {
            val runs = AtomicInteger()
            val pacing = mobGoal<Zombie>(NamespacedKey(this, "pacing"), GoalType.LOOK) {
                activateWhen { true }
                onTick { runs.incrementAndGet() }
            }
            val goalScope = ResourceScope.root("goal-check")
            val handle = entities.spawn(entity<Zombie> { invulnerable = true }, home).getOrThrow()
            val zombie = live(handle)
            val given = entities.goal(zombie, 0, pacing, goalScope).getOrThrow()
            val has = on(zombie) { zombie.hasGoal(pacing) }
            val ran = waitFor(10) { runs.get() >= 5 }
            goalScope.close()
            delayTicks(2)
            val kept = on(zombie) { zombie.hasGoal(pacing) }
            handle.remove()
            val ok = has && ran && !kept && !given.isActive
            ok to "had it $has, ran $ran (${runs.get()} ticks), kept after the scope closed $kept, handle active ${given.isActive}"
        }

        verdict("helpers-refuse-the-wrong-thread") {
            val handle = entities.spawn(still, home).getOrThrow()
            val standHandle = entities.spawn(entity<ArmorStand>(), home).getOrThrow()
            val zombie = live(handle)
            val stand = live(standHandle)
            val (attributeRefused, goalRefused) = withAsync {
                val attribute = runCatching { zombie.setBaseAttribute(AttributeKey.ARMOR, 5.0) }.exceptionOrNull()
                val goal = runCatching { zombie.addGoal(1, marker) }.exceptionOrNull()
                attribute to goal
            }
            val armor = on(zombie) {
                zombie.setBaseAttribute(AttributeKey.ARMOR, 5.0).getOrThrow()
                zombie.baseAttribute(AttributeKey.ARMOR).getOrNull()
            }
            val helmet = on(zombie) {
                zombie.equip(EquipmentSlot.HEAD, EquipmentItem(item(Material.DIAMOND_HELMET), 1f)).getOrThrow()
                zombie.equipment.helmet.type to zombie.equipment.getDropChance(EquipmentSlot.HEAD)
            }
            val standDrop = on(stand) { runCatching { stand.equip(EquipmentSlot.HEAD, EquipmentItem(item(Material.STONE), 0.5f)) }.exceptionOrNull() }
            handle.remove()
            standHandle.remove()
            val ok = attributeRefused is WrongContextException &&
                goalRefused is WrongContextException &&
                armor == 5.0 &&
                helmet == (Material.DIAMOND_HELMET to 1f) &&
                standDrop is IllegalArgumentException
            ok to "async attribute $attributeRefused, async goal $goalRefused, armor $armor, helmet $helmet, stand drop chance $standDrop"
        }

        RidingChecks(sculk, entities, legacy, ::verdict).run()

        verdict("a-temporary-entity-ends-when-its-chunk-unloads") {
            val temporaryFar = temporaryFarSpawn.getOrThrow()
            // Paper decides when an unwatched chunk unloads; a server that keeps it says nothing about handles.
            if (!waitFor(90) { temporaryFar.state == EntityState.REMOVED }) throw SkipScenario("the server kept the chunk loaded for 90 seconds")
            (temporaryFar.removal?.reason == EntityRemoval.Reason.UNLOADED) to "ended with ${temporaryFar.removal}"
        }

        verdict("a-persistent-entity-is-followed-across-a-chunk-reload") {
            val persistentFar = persistentFarSpawn.getOrThrow()
            if (!waitFor(90) { persistentFar.state == EntityState.UNLOADED }) {
                persistentFar.remove()
                throw SkipScenario("the server kept the chunk loaded for 90 seconds")
            }
            val far = Location(world, 3000.5, y, 0.5)
            world.getChunkAtAsync(far.blockX shr 4, far.blockZ shr 4).await()
            ticket(world, far.blockX shr 4, far.blockZ shr 4, add = true)
            val loaded = waitFor(30) { persistentFar.state == EntityState.LOADED }
            val second = persistentFar.entity
            val goalBack = second?.let { zombie -> on(zombie) { server.mobGoals.getAllGoals(zombie).any { it.key.namespacedKey == marker.key } } }
            val removed = persistentFar.remove()
            ticket(world, far.blockX shr 4, far.blockZ shr 4, add = false)
            val ok = loaded && second != null && second !== persistentFirst && second.uniqueId == persistentFar.id && goalBack == true && removed
            ok to "loaded again $loaded, new object ${second !== persistentFirst}, goal back $goalBack, removed $removed"
        }

        homeChunks.forEach { (x, z) -> ticket(world, x, z, add = false) }
    }

    private fun <T : Entity> live(handle: EntityHandle<T>): T = checkNotNull(handle.entity) { "${handle.spec} is not loaded: ${handle.state}" }

    private suspend fun <R> on(entity: Entity, block: () -> R): R = when (val result = withEntity(entity) { block() }) {
        is EntityResult.Ran -> result.value
        is EntityResult.Gone -> throw IllegalStateException("${entity.type} ${entity.uniqueId} was gone")
    }

    private suspend fun ticket(world: World, chunkX: Int, chunkZ: Int, add: Boolean) {
        withRegion(Location(world, chunkX * 16.0, 0.0, chunkZ * 16.0)) {
            if (add) world.addPluginChunkTicket(chunkX, chunkZ, this@EntityCheckPlugin) else world.removePluginChunkTicket(chunkX, chunkZ, this@EntityCheckPlugin)
        }
    }

    private suspend fun waitFor(seconds: Int, condition: suspend () -> Boolean): Boolean {
        val deadline = System.nanoTime() + seconds * 1_000_000_000L
        while (System.nanoTime() < deadline) {
            if (condition()) return true
            delayTicks(5)
        }
        return condition()
    }

    private suspend fun verdict(name: String, block: suspend () -> Pair<Boolean, String>) = results.suspendingVerdict(name, 150.seconds, block)

}
