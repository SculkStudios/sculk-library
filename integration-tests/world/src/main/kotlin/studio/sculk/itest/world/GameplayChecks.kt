@file:OptIn(SculkExperimental::class)

package studio.sculk.itest.world

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.withTimeout
import net.kyori.adventure.key.Key
import net.kyori.adventure.text.Component
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer
import org.bukkit.Location
import org.bukkit.Material
import org.bukkit.Server
import org.bukkit.block.Chest
import org.bukkit.block.CreatureSpawner
import org.bukkit.block.Sign
import org.bukkit.block.Skull
import org.bukkit.block.sign.Side
import org.bukkit.entity.EntityType
import org.bukkit.entity.Player
import org.bukkit.inventory.ItemStack
import studio.sculk.SculkFailure
import studio.sculk.annotation.SculkExperimental
import studio.sculk.execution.delayTicks
import studio.sculk.execution.withAsync
import studio.sculk.getOrThrow
import studio.sculk.itest.bot.BotDriver
import studio.sculk.paper.PaperRuntime
import studio.sculk.paper.withRegion
import studio.sculk.world.BlockEdits
import studio.sculk.world.BlockEntityEdit
import studio.sculk.world.WorldKeys
import studio.sculk.world.Worlds
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.time.Duration.Companion.seconds

/** Block entities written in batches and game events emitted and heard, beside a real client (W6). */
internal class GameplayChecks(
    private val sculk: PaperRuntime,
    private val server: Server,
    private val worlds: Worlds,
    private val verdict: suspend (String, suspend () -> Pair<Boolean, String>) -> Unit,
) {
    private val plain = PlainTextComponentSerializer.plainText()

    // A skin's textures property, as a skin service returns it; any well-formed value draws a head.
    private val textures =
        "eyJ0ZXh0dXJlcyI6eyJTS0lOIjp7InVybCI6Imh0dHA6Ly90ZXh0dXJlcy5taW5lY3JhZnQubmV0L3RleHR1cmUvYjNmODFmMjRlMjU0" +
            "YmRkNTg3ZjNiMmE5ZTg2ZDY4MjE3NjkyMjVkNDRmZmM5N2M4MzY4MmE4NzBhYmFhYjg1In19fQ=="

    suspend fun run(bot: BotDriver, player: Player) {
        val at = withRegion(player.location) { player.location.block.location.add(3.0, 0.0, 0.0) }
        blockEntities(at)
        refusal(at)
        seenByClient(bot, at.clone().add(0.0, 0.0, 3.0))
        gameEvents(at.clone().add(-6.0, 0.0, 0.0))
    }

    private suspend fun blockEntities(at: Location) = verdict("block-entities-are-written-with-their-blocks") {
        val world = WorldKeys.of(checkNotNull(at.world))
        val (x, y, z) = Triple(at.blockX, at.blockY, at.blockZ)
        val edits = BlockEdits.of {
            set(x, y, z, server.createBlockData(Material.OAK_SIGN), BlockEntityEdit.SignText(listOf(Component.text("Hello")), glowing = true))
            set(x, y, z + 1, server.createBlockData(Material.SPAWNER), BlockEntityEdit.Spawner(Key.key("minecraft", "zombie"), 100, 300))
            set(x, y, z + 2, server.createBlockData(Material.PLAYER_HEAD), BlockEntityEdit.SkullProfile(textures, name = "Sculk"))
            set(x, y, z - 1, server.createBlockData(Material.CHEST), BlockEntityEdit.Contents(mapOf(4 to ItemStack(Material.DIAMOND, 3))))
        }
        worlds.edit(world, edits).getOrThrow().await().getOrThrow()
        val read = withRegion(at) {
            val sign = at.block.state as? Sign
            val spawner = at.clone().add(0.0, 0.0, 1.0).block.state as? CreatureSpawner
            val skull = at.clone().add(0.0, 0.0, 2.0).block.state as? Skull
            val chest = at.clone().add(0.0, 0.0, -1.0).block.state as? Chest
            listOf(
                sign?.getSide(Side.FRONT)?.line(0)?.let(plain::serialize) == "Hello",
                sign?.getSide(Side.FRONT)?.isGlowingText == true,
                sign?.isWaxed == true,
                spawner?.spawnedType == EntityType.ZOMBIE && spawner.minSpawnDelay == 100 && spawner.maxSpawnDelay == 300,
                skull?.playerProfile?.properties?.any { it.name == "textures" && it.value == textures } == true,
                chest?.blockInventory?.getItem(4)?.let { it.type == Material.DIAMOND && it.amount == 3 } == true,
            )
        }
        clear(at, listOf(0, 1, 2, -1))
        read.all { it } to "sign text, glow, wax, spawner, skull, chest: $read"
    }

    private suspend fun refusal(at: Location) = verdict("a-block-entity-that-does-not-fit-is-refused") {
        val world = WorldKeys.of(checkNotNull(at.world))
        val wrongBlock = worlds.edit(
            world,
            BlockEdits.of { set(at.blockX, at.blockY, at.blockZ, server.createBlockData(Material.STONE), BlockEntityEdit.SignText(emptyList())) },
        )
        val unknownMob = worlds.edit(
            world,
            BlockEdits.of {
                set(at.blockX, at.blockY, at.blockZ, server.createBlockData(Material.SPAWNER), BlockEntityEdit.Spawner(Key.key("sculk", "nothing")))
            },
        )
        val untouched = withRegion(at) { at.block.type }
        (wrongBlock is SculkFailure.InvalidInput && unknownMob is SculkFailure.InvalidInput && untouched != Material.STONE) to
            "a sign on stone gave $wrongBlock, an unknown mob gave $unknownMob, the block is $untouched"
    }

    private suspend fun seenByClient(bot: BotDriver, at: Location) = verdict("a-block-entity-batch-reaches-the-client") {
        withAsync { bot.skipPending() }
        val world = WorldKeys.of(checkNotNull(at.world))
        val sign = BlockEntityEdit.SignText(listOf(Component.text("Welcome"), Component.text("to Sculk")))
        worlds.edit(world, BlockEdits.of { set(at.blockX, at.blockY, at.blockZ, server.createBlockData(Material.OAK_SIGN), sign) })
            .getOrThrow().await().getOrThrow()
        val seen = withAsync {
            bot.await("BLOCKENTITY", 20) { event ->
                event.fields[0].toInt() == at.blockX && event.fields[1].toInt() == at.blockY && event.fields[2].toInt() == at.blockZ &&
                    event.fields[4].contains("Welcome")
            }
        }
        clear(at, listOf(0))
        true to "the client saw ${seen.fields.take(4)} with its text"
    }

    private suspend fun gameEvents(at: Location) = verdict("game-events-are-emitted-heard-and-received-by-sensors") {
        val scope = sculk.scope.child("game-events")
        val world = WorldKeys.of(checkNotNull(at.world))
        val sensor = at.clone()
        withRegion(sensor) { sensor.block.type = Material.SCULK_SENSOR }
        delayTicks(20)
        val heard = CopyOnWriteArrayList<String>()
        val received = CompletableDeferred<String>()
        val place = Key.key("minecraft", "block_place")
        worlds.onGameEvent(setOf(place), scope.resources) { event ->
            heard += "${event.event.asString()} at ${event.x},${event.z} owned ${server.isOwnedByCurrentRegion(sensor)}"
        }
        worlds.onVibration(setOf(place), scope.resources) { event ->
            received.complete("${event.event.asString()} at ${event.x},${event.y},${event.z} owned ${server.isOwnedByCurrentRegion(sensor)}")
        }
        val source = sensor.clone().add(0.5, 0.5, 3.5)
        val emitted = worlds.emitGameEvent(place, world, source.x, source.y, source.z)
        val sensed = withTimeout(10.seconds) { received.await() }
        val unknown = worlds.emitGameEvent(Key.key("sculk", "nothing"), world, source.x, source.y, source.z)
        scope.close()
        withRegion(sensor) { sensor.block.type = Material.AIR }
        val ok = emitted.isSuccess() &&
            heard.any { it.startsWith("minecraft:block_place") && it.endsWith("owned true") } &&
            sensed.endsWith("owned true") &&
            sensed.contains("${sensor.blockX},${sensor.blockY},${sensor.blockZ}") &&
            unknown is SculkFailure.UnsupportedCapability
        ok to "emit gave $emitted, heard $heard, the sensor received $sensed, an unknown event gave $unknown"
    }

    private suspend fun clear(at: Location, offsets: List<Int>) = withRegion(at) {
        offsets.forEach { dz -> at.clone().add(0.0, 0.0, dz.toDouble()).block.type = Material.AIR }
    }
}

private fun studio.sculk.SculkResult<*>.isSuccess(): Boolean = this is studio.sculk.SculkResult.Success
