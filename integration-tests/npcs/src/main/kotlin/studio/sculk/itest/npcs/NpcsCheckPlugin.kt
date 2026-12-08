@file:OptIn(SculkExperimental::class)

package studio.sculk.itest.npcs

import studio.sculk.paper.Sculk
import kotlinx.coroutines.future.asCompletableFuture
import org.bukkit.Bukkit
import org.bukkit.Location
import org.bukkit.Material
import org.bukkit.entity.Entity
import org.bukkit.entity.Player
import org.bukkit.event.EventHandler
import org.bukkit.event.Listener
import org.bukkit.event.player.PlayerInteractEntityEvent
import org.bukkit.event.player.PlayerJoinEvent
import org.bukkit.inventory.MainHand
import studio.sculk.SculkFailure
import studio.sculk.annotation.SculkExperimental
import studio.sculk.execution.getOrNull
import studio.sculk.getOrThrow
import studio.sculk.item.item
import studio.sculk.itest.bot.BotDriver
import studio.sculk.itest.bot.BotEvent
import studio.sculk.itest.harness.Scenarios
import studio.sculk.npc.Npc
import studio.sculk.npc.NpcPose
import studio.sculk.npc.NpcSlot
import studio.sculk.npc.NpcText
import studio.sculk.npc.Npcs
import studio.sculk.npc.Skin
import studio.sculk.npc.npc
import studio.sculk.npc.npcActions
import studio.sculk.npc.packets.PacketNpcs
import studio.sculk.npc.packets.packetNpcs
import studio.sculk.paper.SculkPaperPlugin
import studio.sculk.paper.teleportTo
import studio.sculk.paper.withEntity
import studio.sculk.paper.withRegion
import java.io.File
import java.util.Base64
import java.util.concurrent.CompletableFuture
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread
import kotlin.math.abs
import kotlin.time.Duration.Companion.seconds

/**
 * Spawns NPCs next to the test client and checks what it sees: the mannequin with its skin, name and
 * description, clicks handled on the player's thread, the head following the player, and removal
 * when the NPC's scope closes. On a server without mannequins it checks the failure instead. Writes
 * `results.properties` and stops the server.
 */
class NpcsCheckPlugin : SculkPaperPlugin(), Listener {
    private val results = Scenarios()
    private val joined = CompletableFuture<Player>()
    private val otherJoined = CompletableFuture<Player>()
    private val rightClicks = LinkedBlockingQueue<String>()
    private val leftClicks = LinkedBlockingQueue<String>()

    // An unsigned property is enough for the client to report it back; it is never drawn.
    private val textures = Base64.getEncoder().encodeToString(
        """{"textures":{"SKIN":{"url":"http://textures.minecraft.net/texture/5c4ee1c1"}}}""".toByteArray(),
    )

    override suspend fun start() {
        val npcs = Npcs(sculk)
        server.pluginManager.registerEvents(this, this)
        val work = if (System.getProperty("sculk.itest.npcs.packets") != null) packetRun(npcs) else ({ check(npcs) })
        server.globalRegionScheduler.runDelayed(this, { thread(name = "npcs-check") { work() } }, 20)
    }

    @EventHandler
    fun onJoin(event: PlayerJoinEvent) {
        if (event.player.name == "OtherBot") otherJoined.complete(event.player) else joined.complete(event.player)
    }

    // With a packet backend: NPCs drawn with packets everywhere, and per-viewer names on mannequins where they exist.
    private fun packetRun(mannequins: Npcs): () -> Unit {
        val drawn = packetNpcs(sculk, replacesMannequins = true)
        val named = if (mannequins.isAvailable) packetNpcs(sculk) else null
        return {
            try {
                BotDriver("SculkBot", server.port).use { bot ->
                    bot.await("JOINED", 60)
                    val player = joined.get(30, TimeUnit.SECONDS)
                    BotDriver("OtherBot", server.port).use { other ->
                        other.await("JOINED", 60)
                        val otherPlayer = otherJoined.get(30, TimeUnit.SECONDS)
                        checkPacketNpcs(drawn.getOrThrow(), named?.getOrThrow(), bot, other, player, otherPlayer)
                    }
                }
            } catch (failure: Throwable) {
                results.putIfAbsent("packet-npcs-are-found", "FAIL: ${failure::class.simpleName}: ${failure.message}")
            }
            dataFolder.mkdirs()
            results.write(File(dataFolder, "results.properties"))
            server.globalRegionScheduler.run(this) { server.shutdown() }
        }
    }

    private fun checkPacketNpcs(drawings: PacketNpcs, naming: PacketNpcs?, bot: BotDriver, other: BotDriver, player: Player, otherPlayer: Player) {
        val npcs = Npcs(Sculk.attach(this).also { sculk.scope.resources.onClose(it::close) }, drawings = drawings)
        val base = onEntity(player) { player.location }
        // Both bots stand together, so both see what is drawn near them.
        onSculk { otherPlayer.teleportTo(base.clone().add(-1.0, 0.0, 0.0)) }
        val scope = sculk.scope.resources.child("packet-npcs-check")
        val guideAt = base.clone().add(3.0, 0.0, 0.0).apply { yaw = 90f }
        lateinit var guide: Npc
        results.verdict("packet-npcs-are-found") {
            guide = onSculk {
                npcs.spawn(
                    guideAt,
                    npc {
                        name("<gold>Guide <who>", "who" to "<red>Ada")
                        description("Right-click me")
                        skin = Skin.textures(textures)
                        pose = NpcPose.SNEAKING
                        mainHand = MainHand.LEFT
                        equip(NpcSlot.MAIN_HAND, item(Material.EMERALD))
                        clickCooldown = 2.seconds
                        onRightClick { click -> rightClicks.put("${click.button} owned=${Bukkit.isOwnedByCurrentRegion(click.player)}") }
                        onLeftClick { click -> leftClicks.put("${click.button} owned=${Bukkit.isOwnedByCurrentRegion(click.player)}") }
                    },
                    scope,
                )
            }.getOrThrow()
            (npcs.isAvailable && guide.isSpawned && guide.entity == null) to "spawned $guide with entity ${guide.entity}"
        }
        lateinit var guideId: String
        lateinit var guideUuid: String
        lateinit var profile: String
        results.verdict("a-packet-npc-shows-its-skin-name-pose-and-equipment") {
            val added = bot.await("PLAYER") { near(it, guideAt) }
            guideId = added.fields[0]
            guideUuid = added.fields[1]
            // The description follows the player; awaiting it first leaves the rest to their latest state.
            val description = bot.await("DISPLAY") { near(it, guideAt) }
            val info = bot.awaitState("PLAYERINFO", guideUuid) { true }
            profile = info.fields[1]
            bot.awaitState("NAMETAG", profile) { it.fields[1] == "Guide <red>Ada" }
            val rules = bot.awaitState("TEAMRULES", profile) { true }
            val data = bot.awaitState("PLAYERDATA", guideId) { event -> event.fields.any { it.endsWith("POSE:SNEAKING") } }
            val equipment = bot.awaitState("PLAYEREQUIP", guideId) { true }
            val seen = listOf(
                info.fields[3] == textures,
                data.fields.any { it.endsWith("BYTE:127") },
                data.fields.any { it.endsWith("ARM:LEFT") },
                equipment.fields.any { it.startsWith("MAIN_HAND=") && it != "MAIN_HAND=0" },
                rules.fields[1] == "ALWAYS" && rules.fields[2] == "NEVER",
                description.fields[1] == "TEXT_DISPLAY",
            )
            seen.all { it } to "textures, skin parts, left arm, emerald, tag shown without collision, description: $seen; $data $equipment $rules"
        }
        results.verdict("a-packet-npc-stays-out-of-the-tab-list") {
            val info = bot.awaitState("PLAYERINFO", guideUuid) { true }
            val name = info.fields[1]
            // A profile name of colour codes prints nothing, so the nametag shows only the team prefix.
            val invisible = name.length == 16 && name.chunked(2).all { it[0] == '§' }
            (info.fields[2] == "false" && invisible && Bukkit.getPlayerExact(name) == null) to "listed ${info.fields[2]}, name '$name'"
        }
        results.verdict("packet-npc-clicks-run-on-the-players-thread") {
            val id = guideId.toInt()
            bot.interact(id)
            val right = rightClicks.poll(10, TimeUnit.SECONDS)
            bot.interact(id)
            val again = rightClicks.poll(1, TimeUnit.SECONDS)
            bot.attack(id)
            val left = leftClicks.poll(10, TimeUnit.SECONDS)
            (right == "RIGHT owned=true" && again == null && left == "LEFT owned=true") to
                "right $right, again within the cooldown $again, left $left"
        }
        results.verdict("a-packet-npc-looks-at-the-player") {
            // South of the player and facing away from them; turning round means facing north.
            val watcherAt = base.clone().add(0.0, 0.0, 3.0).apply {
                yaw = 0f
                pitch = 0f
            }
            val watcher = onSculk { npcs.spawn(watcherAt, npc { lookAtPlayers(range = 8.0) }, scope) }.getOrThrow()
            val id = bot.await("PLAYER") { near(it, watcherAt) }.fields[0]
            bot.awaitState("PLAYERHEAD", id) { facing(it.fields[1].toFloat(), 180f) }
            onSculk { player.teleportTo(base.clone().add(0.0, 0.0, 6.0)) }
            bot.awaitState("PLAYERHEAD", id) { facing(it.fields[1].toFloat(), 0f) }
            onSculk { watcher.despawn() }
            bot.awaitState("PLAYERGONE", id) { true }
            onSculk { player.teleportTo(base) }
            (!watcher.isSpawned) to "spawned ${watcher.isSpawned}"
        }
        results.verdict("click-actions-run-in-order-and-spend-items-once") {
            val ferry = npcActions {
                requireItem(Material.GOLD_NUGGET, amount = 2, take = true, otherwise = "No gold for <player>")
                message("Ferry for <player>")
                delay(1.seconds)
                message("Arrived")
            }
            val ferryAt = base.clone().add(0.0, 0.0, -3.0)
            val ferryman = onSculk {
                npcs.spawn(ferryAt, npc { onRightClick(ferry.handler(sculk)) }, scope)
            }.getOrThrow()
            onEntity(player) {
                player.inventory.clear()
                player.inventory.addItem(org.bukkit.inventory.ItemStack(Material.GOLD_NUGGET, 3))
            }
            val id = bot.await("PLAYER") { near(it, ferryAt) }.fields[0].toInt()
            repeat(5) {
                bot.interact(id)
                Thread.sleep(250)
            }
            bot.await("CHAT") { it.fields[0] == "Ferry for SculkBot" }
            bot.await("CHAT") { it.fields[0] == "Arrived" }
            val twice = bot.sees("CHAT", 1_500) { it.fields[0] == "Ferry for SculkBot" }
            val left = onEntity(player) { player.inventory.all(Material.GOLD_NUGGET).values.sumOf { it.amount } }
            bot.interact(id)
            bot.await("CHAT") { it.fields[0] == "No gold for SculkBot" }
            onSculk { ferryman.despawn() }
            (!twice && left == 1) to "ran twice $twice, nuggets left $left"
        }
        results.verdict("a-packet-npc-leaves-and-returns-with-range") {
            onSculk { player.teleportTo(base.clone().add(200.0, 0.0, 0.0)) }
            bot.awaitState("PLAYERGONE", guideId) { true }
            bot.awaitState("PLAYERINFOGONE", guideUuid) { true }
            other.skipPending()
            onSculk { player.teleportTo(base) }
            val back = bot.await("PLAYER", 60) { it.fields[1] == guideUuid }
            guideId = back.fields[0]
            val info = bot.awaitState("PLAYERINFO", guideUuid) { true }
            // The other viewer stayed in range and was never sent anything again.
            val otherLost = other.sees("PLAYERINFOGONE", 500) { it.fields[0] == guideUuid }
            (info.fields[1] == profile && !otherLost) to "profile ${info.fields[1]} vs $profile, other lost it $otherLost"
        }
        results.verdict("each-viewer-sees-their-own-name-on-a-packet-npc") {
            val namedAt = base.clone().add(-3.0, 0.0, 0.0)
            onSculk { npcs.spawn(namedAt, npc { nameFor { viewer -> NpcText("Hi <who>", mapOf("who" to viewer.name)) } }, scope) }.getOrThrow()
            val mine = bot.await("PLAYER") { near(it, namedAt) }
            val theirs = other.await("PLAYER") { near(it, namedAt) }
            val myProfile = bot.awaitState("PLAYERINFO", mine.fields[1]) { true }.fields[1]
            val theirProfile = other.awaitState("PLAYERINFO", theirs.fields[1]) { true }.fields[1]
            bot.awaitState("NAMETAG", myProfile) { it.fields[1] == "Hi SculkBot" }
            other.awaitState("NAMETAG", theirProfile) { it.fields[1] == "Hi OtherBot" }
            (myProfile == theirProfile) to "one profile for both viewers: $myProfile, $theirProfile"
        }
        if (naming == null) {
            results["each-viewer-sees-their-own-name-on-a-mannequin"] = "SKIP: no mannequins before Minecraft 1.21.9"
        } else {
            results.verdict("each-viewer-sees-their-own-name-on-a-mannequin") {
                val mannequins = Npcs(Sculk.attach(this).also { sculk.scope.resources.onClose(it::close) }, drawings = naming)
                val namedAt = base.clone().add(0.0, 0.0, -3.0)
                val named = onSculk {
                    mannequins.spawn(namedAt, npc { nameFor { viewer -> NpcText("Hi <who>", mapOf("who" to viewer.name)) } }, scope)
                }.getOrThrow()
                val mine = bot.await("MANNEQUIN") { it.fields[1] == named.id.toString() }.fields[0]
                val theirs = other.await("MANNEQUIN") { it.fields[1] == named.id.toString() }.fields[0]
                bot.awaitState("MANNEQUINNAME", mine) { it.fields[1] == "Hi SculkBot" }
                other.awaitState("MANNEQUINNAME", theirs) { it.fields[1] == "Hi OtherBot" }
                (named.entity != null) to "mannequin ${named.entity}"
            }
        }
        results.verdict("packet-npcs-despawn-when-their-scope-closes") {
            scope.close()
            bot.awaitState("PLAYERGONE", guideId) { true }
            bot.awaitState("PLAYERINFOGONE", guideUuid) { true }
            (!guide.isSpawned && npcs.spawned.isEmpty()) to "spawned ${guide.isSpawned}, left ${npcs.spawned}"
        }
    }

    // A drawn NPC or display stands exactly where it was spawned; x and z are an add event's third and fifth fields.
    private fun near(event: BotEvent, at: Location): Boolean =
        abs(event.fields[2].toDouble() - at.x) < 0.01 && abs(event.fields[4].toDouble() - at.z) < 0.01

    private fun check(npcs: Npcs) {
        try {
            BotDriver("SculkBot", server.port).use { bot ->
                bot.await("JOINED", 60)
                val player = joined.get(30, TimeUnit.SECONDS)
                if (npcs.isAvailable) checkNpcs(npcs, bot, player) else checkUnsupported(npcs, player)
            }
        } catch (failure: Throwable) {
            results.putIfAbsent("capability-matches-the-server", "FAIL: ${failure::class.simpleName}: ${failure.message}")
        }
        dataFolder.mkdirs()
        results.write(File(dataFolder, "results.properties"))
        server.globalRegionScheduler.run(this) { server.shutdown() }
    }

    private fun checkUnsupported(npcs: Npcs, player: Player) {
        results.verdict("capability-matches-the-server") {
            val at = onEntity(player) { player.location }
            val result = onSculk { npcs.spawn(at, npc { name("Guide") }) }
            val failure = result as? SculkFailure.UnsupportedCapability
            // Nothing may be registered on a server where nothing can be spawned.
            val listening = PlayerInteractEntityEvent.getHandlerList().registeredListeners.any { it.plugin == this }
            (failure?.capability == "NPCs" && !npcs.isAvailable && npcs.spawned.isEmpty() && !listening) to
                "spawn gave $result, listening $listening"
        }
        SPAWNED.forEach { results[it] = "SKIP: no mannequins before Minecraft 1.21.9" }
    }

    private fun checkNpcs(npcs: Npcs, bot: BotDriver, player: Player) {
        val base = onEntity(player) { player.location }
        val scope = sculk.scope.resources.child("npcs-check")
        val guideAt = base.clone().add(3.0, 0.0, 0.0).apply { yaw = 90f }
        val guideSpec = npc {
            name("<gold>Guide <who>", "who" to "<red>Ada")
            description("Right-click me")
            skin = Skin.textures(textures)
            equip(NpcSlot.MAIN_HAND, item(Material.EMERALD))
            clickCooldown = 2.seconds
            onRightClick { click -> rightClicks.put("${click.button} owned=${Bukkit.isOwnedByCurrentRegion(click.player)}") }
            onLeftClick { click -> leftClicks.put("${click.button} owned=${Bukkit.isOwnedByCurrentRegion(click.player)}") }
        }
        lateinit var guide: Npc
        lateinit var guideId: String
        results.verdict("capability-matches-the-server") {
            guide = onSculk { npcs.spawn(guideAt, guideSpec, scope) }.getOrThrow()
            (npcs.isAvailable && guide.isSpawned) to "spawned $guide"
        }
        results.verdict("spawns-with-skin-and-name") {
            // The client reports only mannequins, so seeing it at all proves the entity type.
            guideId = bot.await("MANNEQUIN") { it.fields[1] == guide.id.toString() }.fields[0]
            bot.awaitState("MANNEQUINNAME", guideId) { it.fields[1] == "Guide <red>Ada" }
            bot.awaitState("MANNEQUINDESC", guideId) { it.fields[1] == "Right-click me" }
            bot.awaitState("MANNEQUINSKIN", guideId) { it.fields[1] == textures }
            val entity = requireNotNull(guide.entity) { "a mannequin NPC has an entity" }
            val seen = onEntity(entity) {
                listOf(
                    entity.isPersistent,
                    entity.isInvulnerable,
                    entity.equipment?.itemInMainHand?.type == Material.EMERALD,
                    entity.world.getPluginChunkTickets(guideAt.blockX shr 4, guideAt.blockZ shr 4).contains(this),
                )
            }
            (seen == listOf(false, true, true, true)) to "persistent, invulnerable, emerald, ticket: $seen"
        }
        results.verdict("clicks-run-on-the-players-thread") {
            val id = guideId.toInt()
            bot.interact(id)
            val right = rightClicks.poll(10, TimeUnit.SECONDS)
            bot.interact(id)
            val again = rightClicks.poll(1, TimeUnit.SECONDS)
            bot.attack(id)
            val left = leftClicks.poll(10, TimeUnit.SECONDS)
            (right == "RIGHT owned=true" && again == null && left == "LEFT owned=true") to
                "right $right, again within the cooldown $again, left $left"
        }
        results.verdict("looks-at-the-nearest-player") {
            // South of the player and facing away from them; turning round means facing north.
            val watcherAt = base.clone().add(0.0, 0.0, 3.0).apply {
                yaw = 0f
                pitch = 0f
            }
            val watcher = onSculk {
                npcs.spawn(
                    watcherAt,
                    npc {
                        name("Watcher")
                        lookAtPlayers(range = 8.0)
                    },
                    scope,
                )
            }.getOrThrow()
            val added = bot.await("MANNEQUIN") { it.fields[1] == watcher.id.toString() }
            val id = added.fields[0]
            // It may already face the player when the client first sees it.
            if (!facing(added.fields[2].toFloat(), 180f)) bot.awaitState("MANNEQUINHEAD", id) { facing(it.fields[1].toFloat(), 180f) }
            onSculk { player.teleportTo(base.clone().add(0.0, 0.0, 6.0)) }
            bot.awaitState("MANNEQUINHEAD", id) { facing(it.fields[1].toFloat(), 0f) }
            onSculk { watcher.despawn() }
            bot.awaitState("MANNEQUINGONE", id) { true }
            val ticket = !sameChunk(watcherAt, guideAt) && !ticketReleased(watcherAt)
            (!watcher.isSpawned && !ticket) to "spawned ${watcher.isSpawned}, ticket kept $ticket"
        }
        results.verdict("despawns-when-its-scope-closes") {
            scope.close()
            bot.awaitState("MANNEQUINGONE", guideId) { true }
            val released = ticketReleased(guideAt)
            (!guide.isSpawned && npcs.spawned.isEmpty() && released) to
                "spawned ${guide.isSpawned}, left ${npcs.spawned}, released $released"
        }
    }

    // The ticket goes on the region's next tick after the mannequin, so give it a moment.
    private fun ticketReleased(at: Location): Boolean {
        val world = requireNotNull(at.world)
        val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5)
        while (System.nanoTime() < deadline) {
            if (onRegion(at) { this !in world.getPluginChunkTickets(at.blockX shr 4, at.blockZ shr 4) }) return true
        }
        return false
    }

    private fun sameChunk(a: Location, b: Location): Boolean = a.blockX shr 4 == b.blockX shr 4 && a.blockZ shr 4 == b.blockZ shr 4

    // Head yaw arrives as a byte angle, so allow for its rounding and for -180 meaning 180.
    private fun facing(yaw: Float, expected: Float): Boolean = abs(((yaw - expected) % 360f + 540f) % 360f - 180f) < 20f

    private fun <T> onSculk(block: suspend () -> T): T = sculk.scope.async { block() }.asCompletableFuture().get(30, TimeUnit.SECONDS)

    private fun <T : Any> onEntity(entity: Entity, block: () -> T): T =
        onSculk { withEntity(entity) { block() }.getOrNull() } ?: error("$entity was removed")

    private fun <T> onRegion(location: Location, block: () -> T): T = onSculk { withRegion(location) { block() } }

    private companion object {
        val SPAWNED = listOf(
            "spawns-with-skin-and-name",
            "clicks-run-on-the-players-thread",
            "looks-at-the-nearest-player",
            "despawns-when-its-scope-closes",
        )
    }
}
