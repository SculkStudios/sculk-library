package studio.sculk.world

import kotlinx.coroutines.future.await
import kotlinx.coroutines.suspendCancellableCoroutine
import net.kyori.adventure.key.Key
import org.bukkit.Bukkit
import org.bukkit.NamespacedKey
import org.bukkit.Server
import org.bukkit.World
import org.bukkit.WorldCreator
import org.bukkit.block.data.BlockData
import org.bukkit.entity.Entity
import org.bukkit.plugin.Plugin
import studio.sculk.ResourceScope
import studio.sculk.SculkFailure
import studio.sculk.SculkHandle
import studio.sculk.SculkResult
import studio.sculk.execution.ExecutionContext
import studio.sculk.execution.WorldKey
import studio.sculk.execution.regionBatch
import studio.sculk.execution.withGlobal
import studio.sculk.paper.PaperRuntime
import java.lang.invoke.MethodHandle
import java.lang.invoke.MethodHandles
import java.lang.invoke.MethodType
import java.util.function.Consumer
import kotlin.coroutines.cancellation.CancellationException
import kotlin.coroutines.resume

/** [Worlds] on Paper, Folia and Canvas. */
internal class PaperWorlds(private val runtime: PaperRuntime) : Worlds {
    private val plugin: Plugin = runtime.plugin
    private val ledger = TicketLedger(BukkitTickets(plugin))

    override val scope: ResourceScope get() = runtime.scope.resources

    override fun loaded(): List<WorldKey> = Bukkit.getWorlds().map(WorldKeys::of)

    override suspend fun ticket(world: WorldKey, area: ChunkArea, scope: ResourceScope): SculkResult<ChunkTicket> {
        check(!scope.isClosed) { "Cannot hold chunks for closed scope '${scope.name}'." }
        if (area.size > ChunkArea.MAX_TICKET_CHUNKS) {
            return SculkFailure.InvalidInput(
                "chunk ticket",
                "at most ${ChunkArea.MAX_TICKET_CHUNKS} chunks",
                "${area.size} chunks in $area",
            )
        }
        val bukkit = WorldKeys.world(world) ?: return notLoaded(world)
        val chunks = area.chunks()
        val ticket = LedgerTicket(world, area, ledger)
        try {
            chunks.map { bukkit.getChunkAtAsync(it.x, it.z, true) }.forEach { it.await() }
            regionBatch(chunks, { ExecutionContext.Region(world, it.x, it.z) }) { ticket.acquire(it) }
            scope.own(ticket)
        } catch (cancelled: CancellationException) {
            ticket.close()
            throw cancelled
        } catch (failure: Exception) {
            ticket.close()
            if (failure is IllegalStateException && scope.isClosed) throw failure
            return SculkFailure.OperationFailed("hold $area in $world", failure)
        }
        return SculkResult.success(ticket)
    }

    override fun edit(world: WorldKey, edits: BlockEdits, options: BatchOptions, scope: ResourceScope): SculkResult<BlockBatch> {
        val bukkit = WorldKeys.world(world) ?: return notLoaded(world)
        for (operation in edits.blockEntities) {
            val entity = operation.entity ?: continue
            val box = operation.box
            if (!entity.fits(operation.block.createBlockState())) {
                return SculkFailure.InvalidInput(
                    "block entity at ${box.minX}, ${box.minY}, ${box.minZ}",
                    entity.needs,
                    operation.block.asString,
                )
            }
            entity.unresolved()?.let { missing ->
                return SculkFailure.InvalidInput("$entity at ${box.minX}, ${box.minY}, ${box.minZ}", "a value this server has", missing)
            }
        }
        val shift = if (runtime.platform.kind.isRegionized) runtime.regionShift else null
        return BatchRun.start(runtime.scope, scope, BukkitChunkAccess(bukkit, world, ledger), edits, options, shift)
    }

    private val gameEvents = PaperGameEvents(runtime)

    override suspend fun emitGameEvent(event: Key, world: WorldKey, x: Double, y: Double, z: Double, source: Entity?): SculkResult<Unit> =
        gameEvents.emit(event, world, x, y, z, source)

    override fun onGameEvent(events: Set<Key>, scope: ResourceScope, handler: (GameEventHeard) -> Unit): SculkHandle =
        gameEvents.onHeard(events, scope, handler)

    override fun onVibration(events: Set<Key>, scope: ResourceScope, handler: (VibrationReceived) -> Unit): SculkHandle =
        gameEvents.onVibration(events, scope, handler)

    override suspend fun create(spec: WorldSpec): SculkResult<WorldKey> = withGlobal {
        WorldKeys.world(spec.key)?.let { return@withGlobal SculkResult.success(WorldKeys.of(it)) }
        val key = NamespacedKey.fromString(spec.key.value)
            ?: return@withGlobal SculkFailure.InvalidInput("world spec", "a valid namespaced key", spec.key.value)
        val creator = spec.name?.let { WorldCreator.ofNameAndKey(it, key) } ?: WorldCreator.ofKey(key)
        creator.environment(spec.environment).type(spec.type).generateStructures(spec.generateStructures).hardcore(spec.hardcore)
        spec.seed?.let(creator::seed)
        spec.generator?.let(creator::generator)
        spec.biomeProvider?.let(creator::biomeProvider)
        try {
            val created = Bukkit.createWorld(creator)
                ?: return@withGlobal SculkFailure.OperationFailed(
                    "create ${spec.key}",
                    IllegalStateException("the server returned no world"),
                )
            SculkResult.success(WorldKeys.of(created))
        } catch (refused: UnsupportedOperationException) {
            SculkFailure.UnsupportedCapability(
                "Creating worlds while the server runs",
                "${runtime.platform.brand} refuses it",
                "Folia loads only the worlds it starts with; create the world on Paper or Canvas, or before Folia starts.",
            )
        } catch (invalid: IllegalArgumentException) {
            SculkFailure.InvalidInput("world spec ${spec.key}", "a world the server accepts", invalid.message ?: spec.toString())
        } catch (refused: IllegalStateException) {
            // Paper refuses a world while the server is still starting, and one whose stem or storage it cannot set up.
            SculkFailure.OperationFailed("create ${spec.key}", refused)
        }
    }

    override suspend fun unload(world: WorldKey, save: Boolean): SculkResult<Unit> {
        val bukkit = WorldKeys.world(world) ?: return notLoaded(world)
        canvasUnload?.let { return unloadOnCanvas(it, bukkit, world, save) }
        return withGlobal {
            try {
                if (Bukkit.unloadWorld(bukkit, save)) return@withGlobal SculkResult.ok()
            } catch (refused: UnsupportedOperationException) {
                return@withGlobal SculkFailure.UnsupportedCapability(
                    "Unloading worlds while the server runs",
                    "${runtime.platform.brand} refuses it",
                    "Folia keeps every world loaded until it stops.",
                )
            }
            // Paper answers only false; the reason is read back the way CraftServer decides it.
            val reason = when {
                Bukkit.getWorlds().firstOrNull() == bukkit -> WorldUnloadRefused.Reason.PRIMARY_WORLD
                bukkit.players.isNotEmpty() -> WorldUnloadRefused.Reason.PLAYERS_PRESENT
                WorldKeys.world(world) == null -> return@withGlobal SculkResult.ok()
                else -> WorldUnloadRefused.Reason.CANCELLED
            }
            WorldUnloadRefused(world, reason)
        }
    }

    private suspend fun unloadOnCanvas(handle: MethodHandle, bukkit: World, world: WorldKey, save: Boolean): SculkResult<Unit> {
        val verdict = withGlobal {
            suspendCancellableCoroutine<String> { continuation ->
                val callback = Consumer<Any> { result -> continuation.resume((result as Enum<*>).name) }
                handle.invoke(Bukkit.getServer(), bukkit, save, callback)
            }
        }
        val reason = when (verdict) {
            "SUCCESS" -> return SculkResult.ok()
            "FAIL_IS_OVERWORLD" -> WorldUnloadRefused.Reason.PRIMARY_WORLD
            "FAIL_PLAYERS_PRESENT", "FAIL_PLAYERS_JOINING" -> WorldUnloadRefused.Reason.PLAYERS_PRESENT
            "FAIL_UNLOAD_EVENT" -> WorldUnloadRefused.Reason.CANCELLED
            "FAIL_ALREADY_UNLOADING" -> WorldUnloadRefused.Reason.ALREADY_UNLOADING
            "FAIL_IS_SHUTDOWN" -> WorldUnloadRefused.Reason.SHUTTING_DOWN
            else -> WorldUnloadRefused.Reason.UNKNOWN
        }
        return WorldUnloadRefused(world, reason)
    }

    private companion object {
        // Canvas refuses Bukkit's synchronous unload and offers Server.unloadWorldAsync, whose
        // callback gets Canvas's WorldUnloadResult; found once by handle so this module needs no Canvas API.
        val canvasUnload: MethodHandle? by lazy {
            try {
                MethodHandles.publicLookup().findVirtual(
                    Server::class.java,
                    "unloadWorldAsync",
                    MethodType.methodType(Void.TYPE, World::class.java, Boolean::class.javaPrimitiveType, Consumer::class.java),
                )
            } catch (missing: NoSuchMethodException) {
                null
            }
        }
    }
}

/** Bukkit's per-plugin chunk tickets. */
private class BukkitTickets(private val plugin: Plugin) : TicketStore {
    override fun add(world: WorldKey, chunk: ChunkPosition): Boolean =
        WorldKeys.world(world)?.addPluginChunkTicket(chunk.x, chunk.z, plugin) ?: false

    // CraftWorld.removePluginChunkTicket checks no thread on any supported server (javap, 1.21.4 and
    // Folia 26.3); the ticket store behind it is locked. A world already unloaded has no tickets left.
    override fun remove(world: WorldKey, chunk: ChunkPosition) {
        WorldKeys.world(world)?.removePluginChunkTicket(chunk.x, chunk.z, plugin)
    }
}

/** A Bukkit world's chunks for a batch. */
private class BukkitChunkAccess(private val bukkit: World, override val world: WorldKey, private val ledger: TicketLedger) : ChunkAccess {
    override val minY: Int = bukkit.minHeight
    override val maxY: Int = bukkit.maxHeight

    override fun prefetch(chunk: ChunkPosition) {
        bukkit.getChunkAtAsync(chunk.x, chunk.z, true)
    }

    override suspend fun load(chunk: ChunkPosition) {
        bukkit.getChunkAtAsync(chunk.x, chunk.z, true).await()
    }

    override fun hold(chunk: ChunkPosition) = ledger.acquire(world, chunk)

    override fun release(chunk: ChunkPosition) = ledger.release(world, chunk)

    override fun place(x: Int, y: Int, z: Int, block: BlockData, physics: Boolean, entity: BlockEntityEdit?) {
        val target = bukkit.getBlockAt(x, y, z)
        target.setBlockData(block, physics)
        if (entity == null) return
        // A snapshot written back with update() sends the block entity to every viewer in one packet.
        val state = target.state
        check(entity.fits(state)) { "Block $x, $y, $z is not ${entity.needs} after it was written." }
        entity.write(state)
        state.update(true, physics)
    }
}
