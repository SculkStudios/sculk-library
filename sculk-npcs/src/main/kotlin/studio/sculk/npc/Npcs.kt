package studio.sculk.npc

import com.destroystokyo.paper.event.entity.EntityRemoveFromWorldEvent
import io.papermc.paper.event.player.PrePlayerAttackEntityEvent
import kotlinx.coroutines.Job
import kotlinx.coroutines.future.await
import net.kyori.adventure.text.Component
import org.bukkit.Bukkit
import org.bukkit.Location
import org.bukkit.entity.Entity
import org.bukkit.entity.LivingEntity
import org.bukkit.entity.Player
import org.bukkit.entity.Pose
import org.bukkit.event.EventHandler
import org.bukkit.event.EventPriority
import org.bukkit.event.HandlerList
import org.bukkit.event.Listener
import org.bukkit.event.player.PlayerInteractEntityEvent
import org.bukkit.event.player.PlayerQuitEvent
import org.bukkit.inventory.EquipmentSlot
import org.bukkit.plugin.Plugin
import studio.sculk.ResourceScope
import studio.sculk.SculkFailure
import studio.sculk.SculkHandle
import studio.sculk.SculkResult
import studio.sculk.annotation.SculkExperimental
import studio.sculk.annotation.SculkInternal
import studio.sculk.capability.Capability
import studio.sculk.execution.ExecutionContext
import studio.sculk.execution.SculkExecutor
import studio.sculk.execution.WorldKey
import studio.sculk.paper.PaperCapabilities
import studio.sculk.paper.PaperRuntime
import studio.sculk.paper.PluginChunkTickets
import studio.sculk.paper.ref
import studio.sculk.paper.requireSameOption
import studio.sculk.paper.service
import studio.sculk.paper.withEntity
import studio.sculk.paper.withRegion
import studio.sculk.runtime.SculkLog
import studio.sculk.runtime.SculkRuntime
import studio.sculk.text.Text
import studio.sculk.time.ClickLimiter
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean

/**
 * The [Npcs] of [runtime]'s plugin: made on the first call, the same instance on every later one, and
 * closed with the runtime. Names and descriptions render with [text], `Text.DEFAULT` unless the first call
 * gave one, and [drawings] draws what mannequins cannot; a later call naming a different [text] or
 * [drawings] throws [IllegalStateException].
 */
@OptIn(SculkInternal::class)
@SculkExperimental
public fun Npcs(runtime: PaperRuntime, text: Text? = null, drawings: NpcDrawings? = null): Npcs {
    val npcs = runtime.service(Npcs::class) {
        Npcs(runtime, runtime.plugin, text ?: Text.DEFAULT, drawings, runtime.chunkTickets, MannequinAdapters::load)
    }
    requireSameOption("Npcs", "text", text, npcs.text)
    requireSameOption("Npcs", "drawings", drawings, npcs.drawings)
    return npcs
}

/**
 * Spawns [NpcSpec]s as Paper mannequins. One per plugin; every NPC it spawned is removed
 * when the runtime's scope closes, and each also when the scope it was spawned into closes.
 *
 * Mannequins exist from Minecraft 1.21.9. Given [NpcDrawings], such as `sculk-npcs-packets`'
 * `PacketNpcs`, NPCs are drawn by it where mannequins are missing (or everywhere, when it replaces
 * them), and mannequins get per-viewer names ([NpcSpec.nameFor]). Without, [spawn] returns
 * [SculkFailure.UnsupportedCapability] on a server without mannequins, and there nothing is
 * registered and nothing runs.
 *
 * Thread-safe. A mannequin lives on its region's thread: spawning runs on the region owning the
 * location, head turning on the NPC's own thread, and click handlers on the clicking player's. A
 * drawn NPC has no thread of its own; its drawing says where it works.
 */
@OptIn(SculkInternal::class)
@SculkExperimental
public class Npcs internal constructor(
    private val runtime: SculkRuntime,
    internal val plugin: Plugin,
    internal val text: Text,
    internal val drawings: NpcDrawings? = null,
    private val tickets: PluginChunkTickets = PluginChunkTickets(plugin),
    adapters: () -> MannequinAdapter,
) {
    private val npcs = ConcurrentHashMap<UUID, Npc>()

    // An NPC leaves the lookup before its entity can be removed. Shutdown still needs to find it.
    internal val pending = ConcurrentHashMap.newKeySet<Npc>()
    private val listener = NpcListener()
    private val listening = AtomicBoolean()
    private val adapter: MannequinAdapter by lazy(adapters)

    @Volatile private var closed = false

    internal val executor: SculkExecutor get() = runtime.scope.execution.executor
    internal val log: SculkLog get() = runtime.log

    // Per player, NPC and button: at most one click per the NPC's cooldown.
    internal val clicks = ClickLimiter<NpcClickKey>(runtime.clock)

    private val skins = SkinCache(runtime.scope, runtime.scope.execution.dispatcher(ExecutionContext.Async), ::lookUpSkin)

    init {
        runtime.scope.resources.onClose(::shutDown)
    }

    /** Whether NPCs can be spawned: this server has mannequins (Paper, Folia and Canvas from Minecraft 1.21.9), or [NpcDrawings] were given. */
    public val isAvailable: Boolean get() = drawings != null || hasMannequins

    private val hasMannequins: Boolean get() = runtime.capabilities[PaperCapabilities.MANNEQUINS].isAvailable

    /** The NPCs spawned and not yet gone, for diagnostics. */
    public val spawned: Collection<Npc> get() = npcs.values.toCollection(ArrayList())

    /** The NPC whose mannequin is [entity], or null when it is not one of this `Npcs`'s. */
    public fun npc(entity: Entity): Npc? = npcs[entity.uniqueId]

    /**
     * Spawns [spec] at [location] and returns it once it stands in the world. Call from a coroutine
     * in a Sculk scope, on any thread: the chunk is loaded without blocking a tick and the mannequin
     * is spawned on the region that owns it, and the caller resumes in its own context.
     *
     * The NPC belongs to [scope] and goes when it closes, or when this `Npcs`'s runtime does. Its
     * chunk stays loaded while it lives, and the mannequin is never saved with the world. A drawn
     * NPC touches no chunk and no region: it is returned as soon as its drawing started.
     *
     * Returns [SculkFailure.UnsupportedCapability] on a server without mannequins and no
     * [NpcDrawings], or for a spec with [NpcSpec.nameFor] and no [NpcDrawings];
     * [SculkFailure.InvalidInput] for equipment the server cannot build or a chunk that unloaded
     * again before the mannequin could stand in it, or [SculkFailure.OperationFailed] when the
     * server cancels the spawn. Throws
     * [IllegalArgumentException] for a location without a world and [IllegalStateException] when
     * [scope] or the runtime is already closed.
     */
    public suspend fun spawn(location: Location, spec: NpcSpec, scope: ResourceScope = runtime.scope.resources): SculkResult<Npc> =
        spawnAt(location, spec, scope)

    // Its location is `at`, not `location`: with the same names, a call naming every argument would match both overloads.

    /** Spawns [spec] at [at], owned by [scope], exactly as the location-first [spawn] does, in the order `Entities.spawn` takes. */
    @SculkExperimental
    public suspend fun spawn(spec: NpcSpec, at: Location, scope: ResourceScope = runtime.scope.resources): SculkResult<Npc> =
        spawnAt(at, spec, scope)

    private suspend fun spawnAt(location: Location, spec: NpcSpec, scope: ResourceScope): SculkResult<Npc> {
        val drawer = drawings?.takeIf { it.replacesMannequins || !hasMannequins }
        if (drawer == null) {
            unsupported()?.let { return it }
            if (spec.nameFor != null && drawings == null) return perViewerNamesUnsupported()
        }
        val world = requireNotNull(location.world) { "An NPC needs a location with a world: $location" }
        check(!closed && !scope.isClosed) { "Cannot spawn an NPC into closed scope '${scope.name}'." }
        spec.equipment.values.forEach { item -> (item.check() as? SculkFailure)?.let { return it } }
        listen()
        if (drawer != null) return SculkResult.success(spawnDrawn(drawer, location, spec, scope))
        val at = location.clone()
        val chunkX = at.blockX shr CHUNK_SHIFT
        val chunkZ = at.blockZ shr CHUNK_SHIFT
        world.getChunkAtAsync(chunkX, chunkZ).await()
        val known = skins.known(spec.skin)
        // A successful owner hop can still lose its result to cancellation or a retired caller.
        var provisional: Npc? = null
        try {
            return withRegion(at) {
                if (!world.isChunkLoaded(chunkX, chunkZ)) {
                    return@withRegion SculkFailure.InvalidInput(
                        "NPC location",
                        "a chunk that stays loaded",
                        "chunk $chunkX, $chunkZ of ${world.name} unloaded again before the NPC could stand in it",
                    )
                }
                val entity = adapter.spawn(at) { mannequin -> setUp(mannequin, spec, known) }
                if (!entity.isValid) {
                    return@withRegion SculkFailure.OperationFailed("spawn an NPC", IllegalStateException("The server cancelled the spawn."))
                }
                val hold = try {
                    ChunkHold(world.uid, chunkX, chunkZ, tickets.acquire(world, chunkX, chunkZ))
                } catch (failure: Throwable) {
                    cleanup("remove a mannequin after ticket refusal") { entity.remove() }
                    throw failure
                }
                val npc = Npc(this@Npcs, spec, entity, hold, at, entity.uniqueId)
                settingUp(npc) {
                    val names = if (spec.nameFor != null) drawings?.nameMannequin(drawn(npc, known), entity) else null
                    npc.start(scope, ::lookEvery, { started -> if (known == null) resolveSkin(started) else null }, names)
                }
                provisional = npc
                SculkResult.success(npc)
            }
        } catch (failure: Throwable) {
            provisional?.close()
            throw failure
        }
    }

    internal inline fun cleanup(step: String, action: () -> Unit) {
        try {
            action()
        } catch (failure: Throwable) {
            log.error("Could not $step.", failure)
        }
    }

    /** Lists [npc] and runs the rest of its [setUp]; when that fails nobody gets the NPC to end it, so it ends here. */
    private inline fun settingUp(npc: Npc, setUp: () -> Unit) {
        npcs[npc.id] = npc
        try {
            setUp()
        } catch (failure: Throwable) {
            npc.close()
            throw failure
        }
    }

    private fun spawnDrawn(drawer: NpcDrawings, location: Location, spec: NpcSpec, scope: ResourceScope): Npc {
        val known = skins.known(spec.skin)
        val npc = Npc(this, spec, null, null, location, UUID.randomUUID())
        settingUp(npc) {
            val drawing = drawer.draw(drawn(npc, known))
            npc.start(scope, { _, _ -> SculkHandle.NONE }, { started -> if (known == null) resolveSkin(started) else null }, drawing)
        }
        return npc
    }

    private fun drawn(npc: Npc, known: SkinTexture?): DrawnNpc {
        val spec = npc.spec
        val shared = spec.name?.render(text)
        return DrawnNpc(
            npc.id,
            npc.location,
            spec,
            shared,
            if (spec.showDescription) spec.description?.render(text) else null,
            known?.value,
            known?.signature,
            spec.equipment.mapValues { (_, item) -> item.create(text) },
            { viewer -> nameFor(spec, viewer, shared) },
            npc::clicked,
        )
    }

    // The viewer's thread: the spec's function may read the viewer.
    private fun nameFor(spec: NpcSpec, viewer: Player, shared: Component?): Component? {
        val render = spec.nameFor ?: return shared
        return try {
            render(viewer).render(text)
        } catch (failure: Exception) {
            log.error("An NPC's per-viewer name failed for ${viewer.name}; they see the shared name.", failure)
            shared
        }
    }

    private fun perViewerNamesUnsupported(): SculkFailure = SculkFailure.UnsupportedCapability(
        "Per-viewer NPC names",
        "a mannequin's name is the same for every viewer without NpcDrawings",
        hint = "Add sculk-npcs-packets and pass PacketNpcs to Npcs, or give the spec one name for everyone.",
    )

    internal fun owns(player: Player): Boolean = executor.owns(ExecutionContext.Entity(player.ref))

    /** Runs [action] on [player]'s thread: at once when the caller owns the player, else on their next tick. */
    internal fun onPlayer(player: Player, action: () -> Unit) {
        val context = ExecutionContext.Entity(player.ref)
        if (executor.owns(context)) {
            action()
            return
        }
        schedule(
            context,
            work = object : SculkExecutor.Work {
                override fun run() = action()
            },
        )
    }

    /** Schedules [work] for the next tick; a refusal means the server or plugin is shutting down, and [refused] runs here instead. */
    internal fun schedule(context: ExecutionContext, refused: () -> Unit = {}, work: SculkExecutor.Work) {
        try {
            executor.schedule(context, 0, work)
        } catch (_: IllegalStateException) {
            refused()
        }
    }

    internal fun ended(npc: Npc) {
        npcs.remove(npc.id, npc)
    }

    /**
     * Gives up [hold], one NPC's. With [later] it waits for the region's next tick: retired entity
     * tasks and entity-removal events run where Paper forbids touching the world.
     */
    internal fun releaseChunk(hold: ChunkHold, later: Boolean) {
        val world = if (later) Bukkit.getWorld(hold.world) else null
        if (world == null) {
            hold.ticket.close()
            return
        }
        // A closing runtime may both retire this and refuse it; the ticket is given up once all the same.
        schedule(
            ExecutionContext.Region(WorldKey(world.key.asString()), hold.x, hold.z),
            refused = hold.ticket::close,
            work = object : SculkExecutor.Work {
                override fun run() = hold.ticket.close()

                override fun retired() = hold.ticket.close()
            },
        )
    }

    private fun unsupported(): SculkFailure? {
        val capability = runtime.capabilities[PaperCapabilities.MANNEQUINS]
        if (capability !is Capability.Unavailable) return null
        return SculkFailure.UnsupportedCapability(
            "NPCs",
            capability.reason,
            hint = "Sculk's NPCs are Mannequin entities, which Paper has from Minecraft 1.21.9; check Npcs.isAvailable before spawning.",
        )
    }

    // Region thread, before the mannequin enters the world.
    private fun setUp(entity: LivingEntity, spec: NpcSpec, texture: SkinTexture?) {
        entity.isPersistent = false
        entity.isInvulnerable = spec.invulnerable
        entity.isSilent = spec.silent
        entity.isCollidable = spec.collidable
        // With per-viewer names the entity always carries one, so every metadata packet has a name to rewrite.
        val name = spec.name?.render(text) ?: if (spec.nameFor != null) Component.empty() else null
        if (name != null) {
            entity.customName(name)
            entity.isCustomNameVisible = true
        }
        entity.setPose(spec.pose.bukkit(), true)
        entity.equipment?.let { equipment ->
            spec.equipment.forEach { (slot, item) -> equipment.setItem(slot.bukkit(), item.create(text)) }
        }
        adapter.dress(entity, spec.mainHand, spec.immovable, spec.description?.render(text), spec.showDescription)
        if (texture != null) adapter.skin(entity, texture.value, texture.signature)
    }

    private fun lookEvery(npc: Npc, look: () -> Unit): SculkHandle {
        val ticks = npc.spec.lookAt?.everyTicks ?: return SculkHandle.NONE
        val entity = npc.entity ?: return SculkHandle.NONE
        return try {
            executor.scheduleRepeating(
                ExecutionContext.Entity(entity.ref),
                ticks,
                ticks,
                object : SculkExecutor.Work {
                    override fun run() = look()
                },
            )
        } catch (_: IllegalStateException) {
            SculkHandle.NONE
        }
    }

    private fun resolveSkin(npc: Npc): Job? {
        val skin = npc.spec.skin as? Skin.OfPlayer ?: return null
        return runtime.scope.launch(runtime.scope.execution.dispatcher(ExecutionContext.Async)) {
            val texture = skins.resolve(skin.uuid) ?: return@launch
            val entity = npc.entity
            if (entity == null) {
                if (npc.isSpawned) npc.drawing?.skin(texture.value, texture.signature)
            } else {
                withEntity(entity) { if (npc.isSpawned) adapter.skin(entity, texture.value, texture.signature) }
            }
        }
    }

    // Async context: a profile lookup may wait on Mojang, which is exactly what this context is for.
    private suspend fun lookUpSkin(uuid: UUID): SkinTexture? = try {
        val profile = Bukkit.createProfile(uuid)
        if (!profile.complete(true, true)) {
            log.warn("No skin was found for player $uuid; their NPCs keep the default skin.")
            null
        } else {
            profile.properties.firstOrNull { it.name == "textures" }?.let { SkinTexture(it.value, it.signature) }
        }
    } catch (failure: Exception) {
        log.warn("Looking up the skin of player $uuid failed; their NPCs keep the default skin.", failure)
        null
    }

    private fun listen() {
        if (listening.compareAndSet(false, true)) plugin.server.pluginManager.registerEvents(listener, plugin)
    }

    private fun shutDown() {
        closed = true
        npcs.values.forEach { npc -> cleanup("close $npc") { npc.close() } }
        pending.forEach { npc -> cleanup("remove $npc during shutdown") { npc.removeIfOwned() } }
        if (listening.get()) HandlerList.unregisterAll(listener)
    }

    private inner class NpcListener : Listener {
        // Clicks count even when another plugin, such as a spawn protection, cancelled the event first.
        @EventHandler(priority = EventPriority.LOW)
        fun onInteract(event: PlayerInteractEntityEvent) {
            val npc = npcs[event.rightClicked.uniqueId] ?: return
            event.isCancelled = true
            if (event.hand == EquipmentSlot.HAND) npc.clicked(event.player, NpcClick.Button.RIGHT)
        }

        @EventHandler(priority = EventPriority.LOW)
        fun onAttack(event: PrePlayerAttackEntityEvent) {
            val npc = npcs[event.attacked.uniqueId] ?: return
            event.isCancelled = true
            npc.clicked(event.player, NpcClick.Button.LEFT)
        }

        @EventHandler(priority = EventPriority.MONITOR)
        fun onRemove(event: EntityRemoveFromWorldEvent) {
            npcs[event.entity.uniqueId]?.removedByServer()
        }

        @EventHandler(priority = EventPriority.MONITOR)
        fun onQuit(event: PlayerQuitEvent) {
            clicks.forget(event.player.uniqueId)
        }
    }

    private companion object {
        const val CHUNK_SHIFT = 4
    }
}

internal fun NpcPose.bukkit(): Pose = when (this) {
    NpcPose.STANDING -> Pose.STANDING
    NpcPose.SNEAKING -> Pose.SNEAKING
    NpcPose.SWIMMING -> Pose.SWIMMING
    NpcPose.GLIDING -> Pose.FALL_FLYING
    NpcPose.SLEEPING -> Pose.SLEEPING
}

internal fun NpcSlot.bukkit(): EquipmentSlot = when (this) {
    NpcSlot.MAIN_HAND -> EquipmentSlot.HAND
    NpcSlot.OFF_HAND -> EquipmentSlot.OFF_HAND
    NpcSlot.HEAD -> EquipmentSlot.HEAD
    NpcSlot.CHEST -> EquipmentSlot.CHEST
    NpcSlot.LEGS -> EquipmentSlot.LEGS
    NpcSlot.FEET -> EquipmentSlot.FEET
}
