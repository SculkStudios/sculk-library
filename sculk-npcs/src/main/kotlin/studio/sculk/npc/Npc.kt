package studio.sculk.npc

import io.papermc.paper.entity.LookAnchor
import kotlinx.coroutines.Job
import org.bukkit.GameMode
import org.bukkit.Location
import org.bukkit.entity.LivingEntity
import org.bukkit.entity.Player
import studio.sculk.ResourceScope
import studio.sculk.SculkHandle
import studio.sculk.annotation.SculkExperimental
import studio.sculk.execution.ExecutionContext
import studio.sculk.execution.SculkExecutor
import studio.sculk.paper.ref
import studio.sculk.paper.withEntity
import java.util.UUID
import java.util.concurrent.atomic.AtomicBoolean

/**
 * A spawned NPC. It stays until [despawn] or [close], until the scope it was spawned into closes, or
 * until the server removes its entity, whichever comes first; all of them are safe to repeat.
 */
@SculkExperimental
public class Npc internal constructor(
    private val npcs: Npcs,
    public val spec: NpcSpec,
    /**
     * The mannequin, for what the spec does not cover, or null for an NPC an [NpcDrawings] draws
     * without an entity. Touch it only on its own thread, inside `withEntity(entity)`. Never teleport
     * or remove it directly: despawn and spawn again to move an NPC, or its chunk is kept loaded in
     * the wrong place.
     */
    public val entity: LivingEntity?,
    private val hold: ChunkHold?,
    location: Location,
    /** The NPC's id: its mannequin's UUID, or one of its own for a drawn NPC. [Npcs.npc] finds a mannequin's NPC by entity. */
    public val id: UUID,
) : SculkHandle {
    private val spawnedAt = location.clone()
    private val live = AtomicBoolean(true)

    // Set once while spawning; volatile because a closing scope may end the NPC from another thread meanwhile.
    @Volatile private var scope: ResourceScope? = null

    @Volatile private var looking: SculkHandle = SculkHandle.NONE

    @Volatile private var skin: Job? = null

    /** The drawing of an NPC without an entity, or of a mannequin's per-viewer names. */
    @Volatile internal var drawing: NpcDrawing? = null
        private set

    // Entity thread only: whether the head currently follows a player.
    private var following = false

    /** Where the NPC was spawned, facing as it was spawned; a copy each call. */
    public val location: Location get() = spawnedAt.clone()

    /** True until the NPC is despawned, closed or removed by the server. */
    public val isSpawned: Boolean get() = live.get()

    /**
     * Renders each viewer's name again with [NpcSpec.nameFor], on that viewer's thread, and shows the
     * result. Call from any thread when what the names read has changed; does nothing for an NPC
     * whose name is everyone's.
     */
    public fun refreshNames() {
        if (spec.nameFor != null && isSpawned) drawing?.refreshNames()
    }

    /**
     * Removes the NPC and suspends until it is gone: on the mannequin's thread, or at once for a drawn
     * NPC. Call from a coroutine in a Sculk scope; does nothing for an NPC already gone. A caller
     * cancelled while it waits still removes the NPC, as [close] does.
     */
    public suspend fun despawn() {
        if (!end()) return
        val entity = entity ?: return
        try {
            withEntity(entity) { remove(entity) }
        } finally {
            // Cancelled before it ran, or the mannequin had left the world already: nothing else ends this NPC any more.
            if (this in npcs.pending) removeSoon(entity)
        }
    }

    /**
     * Removes the NPC from any thread: at once when the caller owns its mannequin or it has none,
     * otherwise on its next tick. Shutdown removes pending mannequins it owns. If the region no
     * longer accepts work and shutdown does not own it, the mannequin remains until chunk unload.
     */
    override fun close() {
        if (!end()) return
        entity?.let(::removeSoon)
    }

    private fun removeSoon(entity: LivingEntity) {
        try {
            val context = ExecutionContext.Entity(entity.ref)
            if (npcs.executor.owns(context)) return remove(entity)
            npcs.schedule(
                context,
                refused = { finish(later = false) },
                work = object : SculkExecutor.Work {
                    override fun run() = remove(entity)

                    override fun retired() = finish(later = true)
                },
            )
        } catch (failure: Throwable) {
            finish(later = false)
            npcs.log.error("Could not schedule removal of $id.", failure)
        }
    }

    internal fun removeIfOwned() {
        val entity = entity ?: return
        if (npcs.executor.owns(ExecutionContext.Entity(entity.ref))) remove(entity)
    }

    // Removal, shutdown and retirement compete for one claim. Retirement must never touch the entity.
    private fun remove(entity: LivingEntity) {
        if (!npcs.pending.remove(this)) return
        try {
            entity.remove()
        } catch (failure: Throwable) {
            npcs.log.error("Could not remove $id.", failure)
            npcs.cleanup("retry removal of $id") { if (entity.isValid) entity.remove() }
        } finally {
            release(later = false)
        }
    }

    private fun finish(later: Boolean) {
        if (npcs.pending.remove(this)) release(later)
    }

    private fun release(later: Boolean) {
        if (hold != null) npcs.cleanup("release the chunk of $id") { npcs.releaseChunk(hold, later) }
    }

    override fun toString(): String = "Npc(${spec.name?.template ?: id}, spawned=$isSpawned)"

    internal fun start(owner: ResourceScope, look: (Npc, () -> Unit) -> SculkHandle, resolveSkin: (Npc) -> Job?, drawn: NpcDrawing?) {
        drawing = drawn
        if (spec.lookAt != null && entity != null) looking = look(this, ::lookAtNearest)
        skin = resolveSkin(this)
        scope = owner
        owner.own(this)
        // A scope closing while this ran may have ended the NPC before the handles above existed.
        if (!isSpawned) stop()
    }

    /** The server removed the entity without Sculk asking; runs on the entity's thread. */
    internal fun removedByServer() {
        if (end()) finish(later = true)
    }

    internal fun clicked(player: Player, button: NpcClick.Button) {
        val handler = (if (button == NpcClick.Button.LEFT) spec.onLeftClick else spec.onRightClick) ?: return
        if (!isSpawned || !npcs.clicks.admits(player.uniqueId, NpcClickKey(id, button), spec.clickCooldown)) return
        val click = NpcClick(player, this, button, player.isSneaking)
        npcs.onPlayer(player) {
            try {
                handler(click)
            } catch (failure: Exception) {
                npcs.log.error("An NPC's $button-click handler failed for ${player.name}.", failure)
            }
        }
    }

    /** Marks the NPC gone exactly once and stops everything that serves it; false when it already was. */
    private fun end(): Boolean {
        if (!live.compareAndSet(true, false)) return false
        if (entity != null) npcs.pending.add(this)
        npcs.ended(this)
        stop()
        return true
    }

    private fun stop() {
        scope?.release(this)
        npcs.cleanup("stop head tracking for $id") { looking.close() }
        npcs.cleanup("cancel the skin lookup for $id") { skin?.cancel() }
        npcs.cleanup("close the drawing of $id") { drawing?.close() }
    }

    // Entity thread. Only players this thread owns are read: on Folia and Canvas a player in another
    // region is another thread's state, and a tracked player that close is almost always in this region.
    private fun lookAtNearest() {
        if (!isSpawned) return
        val entity = entity ?: return
        val range = spec.lookAt?.range ?: return
        val eye = entity.eyeLocation
        val target = nearestWithin(range, entity.trackedBy) { player ->
            if (!npcs.owns(player) || player.gameMode == GameMode.SPECTATOR) return@nearestWithin null
            val at = player.eyeLocation
            if (at.world != eye.world) null else at.distanceSquared(eye)
        }
        if (target != null) {
            val at = target.eyeLocation
            entity.lookAt(at.x, at.y, at.z, LookAnchor.EYES)
            following = true
        } else if (following) {
            entity.setRotation(spawnedAt.yaw, spawnedAt.pitch)
            following = false
        }
    }
}
