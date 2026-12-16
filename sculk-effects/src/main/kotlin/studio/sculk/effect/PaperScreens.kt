package studio.sculk.effect

import net.kyori.adventure.key.Key
import org.bukkit.Color
import org.bukkit.NamespacedKey
import org.bukkit.entity.Entity
import org.bukkit.entity.LivingEntity
import org.bukkit.entity.Player
import studio.sculk.SculkFailure
import studio.sculk.SculkHandle
import studio.sculk.SculkResult
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

/**
 * Per-entity state for post effects and waypoints. Calls record what is wanted; a reconcile on the
 * entity's thread then changes the entity until it shows exactly that, so calls from any thread in
 * any order converge on the last state asked for. A state is retired, under its own lock, once it
 * leaves the table, so a call never records into a state nobody will reconcile again.
 */
internal abstract class EntityStates<S : EntityStates.State>(private val effects: EntityWork) {
    abstract class State {
        // Guarded by this state.
        var retired = false
    }

    private val states = ConcurrentHashMap<UUID, S>()

    protected fun <R> record(id: UUID, create: () -> S, change: (S) -> R): R {
        check(!effects.scope.isClosed) { "Sculk effects for ${effects.plugin.name} are closed; nothing new can be shown." }
        while (true) {
            val state = states.computeIfAbsent(id) { create() }
            synchronized(state) { if (!state.retired) return change(state) }
        }
    }

    protected fun existing(id: UUID): S? = states[id]

    /** Takes [id]'s state out of the table for good. The caller holds its lock. */
    protected fun retire(id: UUID, state: S) {
        state.retired = true
        states.remove(id, state)
    }

    /** Every state, each taken out of the table for good. */
    protected fun retireAll(): List<S> = states.values.toList().onEach { state -> synchronized(state) { retire(idOf(state), state) } }

    /** How many entities have state here. */
    internal val size: Int get() = states.size

    protected abstract fun idOf(state: S): UUID
}

/** Post effects on Paper; see [EntityStates]. */
internal class PaperPostEffects(private val effects: EntityWork, adapter: () -> PostEffectAdapter?) :
    EntityStates<PaperPostEffects.Viewer>(effects),
    PostEffects {
    private val adapter: PostEffectAdapter? by lazy(adapter)

    class Viewer(val player: Player) : EntityStates.State() {
        // Guarded by this state: effect to how many open handles want it, in first-shown order.
        val wanted = LinkedHashMap<Key, Int>()

        // Guarded by this state: what this plugin added and must take away again.
        val applied = LinkedHashSet<Key>()
    }

    override val isAvailable: Boolean get() = adapter != null

    override fun idOf(state: Viewer): UUID = state.player.uniqueId

    override fun show(player: Player, effect: PostEffect): SculkResult<SculkHandle> {
        if (adapter == null) return unsupported()
        val state = record(player.uniqueId, { Viewer(player) }) { state ->
            state.wanted.merge(effect.key, 1, Int::plus)
            state
        }
        effects.onEntity(player) { reconcile(state) }
        return SculkResult.success(
            SculkHandle.once {
                synchronized(state) { state.wanted.computeIfPresent(effect.key) { _, count -> (count - 1).takeIf { it > 0 } } }
                effects.onEntity(player) { reconcile(state) }
            },
        )
    }

    override fun shownTo(player: Player): List<PostEffect> {
        val state = existing(player.uniqueId) ?: return emptyList()
        return synchronized(state) { state.wanted.keys.map(::PostEffect) }
    }

    override fun clear(player: Player) {
        val state = existing(player.uniqueId) ?: return
        synchronized(state) { state.wanted.clear() }
        effects.onEntity(player) { reconcile(state) }
    }

    /** [player] is leaving, on their own thread, before Minecraft saves them. */
    fun left(player: Player) {
        val state = existing(player.uniqueId) ?: return
        synchronized(state) {
            state.wanted.clear()
            retire(player.uniqueId, state)
        }
        reconcile(state)
    }

    fun closeAll() {
        for (state in retireAll()) {
            synchronized(state) { state.wanted.clear() }
            effects.finallyOn(state.player) { reconcile(state) }
        }
    }

    /** Makes the player show what is wanted. The player's thread only. */
    private fun reconcile(state: Viewer) {
        val paper = adapter ?: return
        synchronized(state) {
            val wanted = state.wanted.keys.toSet()
            state.applied.filter { it !in wanted }.forEach { key ->
                paper.remove(state.player, key)
                state.applied -= key
            }
            // An effect the player already has belongs to whoever added it; this plugin never removes it.
            wanted.filter { it !in state.applied }.forEach { key -> if (paper.add(state.player, key)) state.applied += key }
            if (state.wanted.isEmpty() && state.applied.isEmpty() && !state.retired) retire(state.player.uniqueId, state)
        }
    }

    private fun unsupported(): SculkFailure = SculkFailure.UnsupportedCapability(
        "Post effects",
        "they were added in Paper 26.3, and this server's API does not have them",
    )
}

/**
 * Waypoints on Paper; see [EntityStates]. Ranges change through transient modifiers keyed by this
 * plugin, which Minecraft never saves.
 */
internal class PaperWaypoints(private val effects: EntityWork, adapter: () -> WaypointAdapter?, private val locatorBarDisabled: Boolean) :
    EntityStates<PaperWaypoints.Marked>(effects),
    Waypoints {
    private val adapter: WaypointAdapter? by lazy(adapter)
    private val showKey = NamespacedKey(effects.plugin, "sculk_waypoint")
    private val hideKey = NamespacedKey(effects.plugin, "sculk_waypoint_hidden")

    class Lease(val spec: WaypointSpec)

    class Marked(val entity: LivingEntity) : EntityStates.State() {
        // Guarded by this state.
        var wanted: Lease? = null
        var hides = 0
        var applied: WaypointSpec? = null
        var hidden = false

        // The style and colour the entity had before this plugin first changed them.
        var before: Pair<Key, Color?>? = null
    }

    override val isAvailable: Boolean get() = adapter != null

    override fun idOf(state: Marked): UUID = state.entity.uniqueId

    override fun show(entity: LivingEntity, waypoint: WaypointSpec): SculkResult<SculkHandle> {
        if (adapter == null) return unsupported()
        val lease = Lease(waypoint)
        val state = record(entity.uniqueId, { Marked(entity) }) { state ->
            state.wanted = lease
            state
        }
        apply(state)
        return SculkResult.success(
            SculkHandle.once {
                synchronized(state) { if (state.wanted === lease) state.wanted = null }
                apply(state)
            },
        )
    }

    override fun hide(entity: LivingEntity): SculkResult<SculkHandle> {
        if (adapter == null) return unsupported()
        val state = record(entity.uniqueId, { Marked(entity) }) { state ->
            state.hides++
            state
        }
        apply(state)
        return SculkResult.success(
            SculkHandle.once {
                synchronized(state) { state.hides-- }
                apply(state)
            },
        )
    }

    /** [player] is leaving, on their own thread, before Minecraft saves their style and colour. */
    fun left(player: Player) {
        existing(player.uniqueId)?.let(::giveBack)
    }

    /** [entity] is leaving the world for good, on its own thread and while it still stands there. Players [left] instead. */
    fun removed(entity: Entity) {
        if (entity is Player) return
        existing(entity.uniqueId)?.takeIf { it.entity === entity }?.let(::giveBack)
    }

    private fun giveBack(state: Marked) {
        end(state)
        reconcile(state)
    }

    // An entity that left before this ran keeps no state: nothing would ever take it out of the table again.
    private fun apply(state: Marked) = effects.onEntity(state.entity, gone = { end(state) }) { reconcile(state) }

    private fun end(state: Marked) {
        synchronized(state) {
            release(state)
            retire(idOf(state), state)
        }
    }

    fun closeAll() {
        for (state in retireAll()) {
            synchronized(state) { release(state) }
            effects.finallyOn(state.entity) { reconcile(state) }
        }
    }

    private fun release(state: Marked) {
        state.wanted = null
        state.hides = 0
    }

    /** Makes the entity show what is wanted. The entity's thread only. */
    private fun reconcile(state: Marked) {
        val paper = adapter ?: return
        val entity = state.entity
        synchronized(state) {
            val want = state.wanted?.spec
            if (want != state.applied) {
                if (want == null) {
                    paper.unmodifyRange(entity, showKey)
                    state.before?.let { (style, color) ->
                        paper.setStyle(entity, style)
                        paper.setColor(entity, color)
                    }
                    state.before = null
                } else {
                    if (state.before == null) state.before = paper.style(entity) to paper.color(entity)
                    paper.setStyle(entity, want.style.key)
                    paper.setColor(entity, want.color)
                    paper.modifyRange(entity, showKey, want.range, multiply = false)
                }
                state.applied = want
            }
            val hide = state.hides > 0
            if (hide != state.hidden) {
                if (hide) paper.modifyRange(entity, hideKey, -1.0, multiply = true) else paper.unmodifyRange(entity, hideKey)
                state.hidden = hide
            }
            val idle = state.wanted == null && state.applied == null && state.hides == 0 && !state.hidden
            if (idle && !state.retired) retire(entity.uniqueId, state)
        }
    }

    private fun unsupported(): SculkFailure = if (locatorBarDisabled) {
        SculkFailure.UnsupportedCapability("Waypoints", "Folia turns the locator bar off: its waypoint manager tracks nothing")
    } else {
        SculkFailure.UnsupportedCapability(
            "Waypoints",
            "Paper exposes waypoint style, colour and range from Minecraft 1.21.11 in Sculk's range, and this server's API does not",
            hint = "Players still show on the locator bar wherever Minecraft has one.",
        )
    }
}
