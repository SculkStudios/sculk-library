@file:OptIn(SculkInternal::class)

package studio.sculk.scene

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import net.kyori.adventure.text.Component
import org.bukkit.Bukkit
import org.bukkit.Location
import org.bukkit.World
import org.bukkit.entity.BlockDisplay
import org.bukkit.entity.Display
import org.bukkit.entity.Entity
import org.bukkit.entity.Interaction
import org.bukkit.entity.ItemDisplay
import org.bukkit.entity.Player
import org.bukkit.entity.TextDisplay
import org.bukkit.inventory.EquipmentSlot
import studio.sculk.SculkResult
import studio.sculk.annotation.SculkInternal
import studio.sculk.effect.Track
import studio.sculk.execution.EntityGoneException
import studio.sculk.execution.EntityResult
import studio.sculk.execution.ExecutionContext
import studio.sculk.execution.SculkScope
import studio.sculk.execution.delayTicks
import studio.sculk.failureOrNull
import studio.sculk.paper.ref
import studio.sculk.paper.withEntity
import studio.sculk.paper.withRegion
import studio.sculk.placeholder.PlaceholderChange
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference
import java.util.logging.Level
import kotlin.coroutines.cancellation.CancellationException

/**
 * One scene on Paper, Folia or Canvas. Public calls only record what is wanted and post a command;
 * one coroutine, the driver, applies commands in order and hops to whichever thread owns the chunk,
 * entity or viewer each step touches, so the state below the driver line is never shared.
 */
internal class PaperScene(private val scenes: PaperScenes, spec: SceneSpec, anchor: Anchor, viewers: Viewers, private val number: Long) :
    Scene {
    private val scope: SculkScope = scenes.scope.child("scene-$number")
    private val commands = Channel<Command>(Channel.UNLIMITED)
    private val lock = Any()

    @Volatile override var spec: SceneSpec = spec
        private set

    @Volatile override var anchor: Anchor = anchor
        private set

    @Volatile private var viewers: Viewers = viewers

    @Volatile override var isOpen: Boolean = true
        private set

    @Volatile override var isSpawned: Boolean = false
        private set

    // Where the displays stand or are about to: written by the driver, and by the target's thread while following.
    @Volatile private var position: Location? = (anchor as? Anchor.At)?.location

    // The chunks this scene waits for: changed by the driver, read by the follow loop and when it closes.
    private val awaited: MutableSet<ChunkKey> = ConcurrentHashMap.newKeySet()

    // Those of them seen unloaded since: their region is not asked again before their load event, so a scene that
    // moves while it waits costs nothing. Added and taken out on the region's own thread, which orders the two.
    private val unloaded: MutableSet<ChunkKey> = ConcurrentHashMap.newKeySet()

    // Whether a Recheck is queued: however often a followed entity moves, one waits at a time.
    private val rechecking = AtomicBoolean()
    private val relocating = AtomicBoolean()
    private val moving = AtomicBoolean()
    private val reconciling = AtomicBoolean()

    // One entry per physical offset still missing, even when many viewers need their own copy.
    @Volatile private var waitingAt: Map<Vec3, ChunkKey> = emptyMap()

    // Every live entity: written by the driver, read by close and by the follow loop.
    private val live = ConcurrentHashMap<UUID, Entity>()

    // Despawned, but still in the world until their own thread removes them: written by the driver, read by close.
    private val leaving = ConcurrentHashMap<UUID, Entity>()

    // Entities the world lost, kept until the driver gets to them: an unload removes them by the thousand, one event
    // each on the region's thread, and all of them share one Restore.
    private val lost: MutableSet<UUID> = ConcurrentHashMap.newKeySet()
    private val restoring = AtomicBoolean()

    // Interactions stand at the anchor plus their offset; displays carry theirs in the transform.
    private val offsets = ConcurrentHashMap<UUID, Vec3>()

    // Which node each live entity draws, read by click events on the clicking player's thread.
    private val nodeOf = ConcurrentHashMap<UUID, String>()
    private val clicks = ConcurrentHashMap<String, (SceneClick) -> Unit>()
    private val animations = ConcurrentHashMap<String, Animation>()
    private val drawnPerViewer: MutableSet<ViewerText> = ConcurrentHashMap.newKeySet()

    // Guarded by lock.
    private var follow: Job? = null

    // Driver only.
    private var shown: SceneSpec = SceneSpec.EMPTY
    private var applied: Viewers = viewers
    private val slots = LinkedHashMap<SlotKey, SceneSlot>()
    private val pendingViews = LinkedHashSet<SceneSlot>()
    private val animated = HashMap<String, Pair<Animation, Transform>>()

    private val renderer = SceneTextRenderer(scenes) { this.anchor }

    private sealed interface Command {
        data object Reconcile : Command

        data object Refresh : Command

        class RefreshNode(val id: String) : Command

        data object Recheck : Command

        data object Relocate : Command

        class Dirty(val change: PlaceholderChange) : Command

        data object Restore : Command

        class Joined(val viewer: UUID) : Command

        data object MoveTo : Command

        class Animate(val animation: Animation) : Command

        class Unanimate(val animation: Animation) : Command
    }

    override val visibility: Visibility get() = viewers.asVisibility()

    override fun update(spec: SceneSpec): SculkResult<Unit> {
        SceneRules.check(spec, viewers, scenes.texts != null).failureOrNull()?.let { return it }
        if (!isOpen) return SculkResult.ok()
        this.spec = spec
        send(Command.Reconcile)
        return SculkResult.ok()
    }

    override fun move(anchor: Anchor) {
        synchronized(lock) {
            if (!isOpen) return
            this.anchor = anchor
            follow?.cancel()
            follow = null
            when (anchor) {
                is Anchor.At -> send(Command.MoveTo)
                is Anchor.Following -> follow = following(anchor)
            }
        }
    }

    override fun show(player: Player) {
        synchronized(lock) { viewers = viewers.show(player.uniqueId) }
        send(Command.Reconcile)
    }

    override fun hide(player: Player) {
        synchronized(lock) { viewers = viewers.hide(player.uniqueId) }
        send(Command.Reconcile)
    }

    override fun isShownTo(player: Player): Boolean = viewers.sees(player.uniqueId)

    override fun refresh() {
        send(Command.Refresh)
    }

    override fun refresh(node: String) {
        require(spec.node(node) is TextNode) { "this scene has no text node '$node'" }
        send(Command.RefreshNode(node))
    }

    override fun onClick(node: String, handler: (SceneClick) -> Unit) {
        require(spec.node(node) is InteractionNode) { "this scene has no interaction node '$node'" }
        clicks[node] = handler
    }

    override fun animate(node: String, track: Track<Transform>, stepTicks: Int): SceneAnimation {
        val target = spec.requireNode(node)
        require(target !is InteractionNode) { "node '$node' is an interaction, which cannot turn or scale" }
        val plan = AnimationPlan(track, stepTicks)
        val animation = Animation(node, track)
        if (!isOpen) return animation.also { it.close() }
        animations.put(node, animation)?.close()
        val job = try {
            scope.launch(scope.execution.dispatcher(ExecutionContext.Async), CoroutineStart.LAZY) { play(animation, plan) }
        } catch (_: IllegalStateException) {
            // The scope closed in the meantime; there is nothing left to animate.
            return animation.also { it.close() }
        }
        animation.job = job
        job.start()
        return animation
    }

    override fun close() {
        scope.close()
    }

    /** Runs [action] once the scene has ended; at once, on this thread, when it already has. */
    fun onEnd(action: () -> Unit) {
        try {
            scope.resources.onClose(action)
        } catch (_: IllegalStateException) {
            // The scope had closed: registering ran [action] instead.
        }
    }

    override fun toString(): String = "Scene($number, ${spec.nodes.size} nodes, $anchor)"

    fun start() {
        scope.resources.onClose(::shutDown)
        scope.launch(scope.execution.dispatcher(ExecutionContext.Async)) {
            for (command in commands) handle(command)
        }
        when (val at = anchor) {
            is Anchor.At -> send(Command.Reconcile)
            is Anchor.Following -> synchronized(lock) { follow = following(at) }
        }
    }

    fun signal(change: PlaceholderChange, tag: String) {
        if (isOpen && renderer.watches(tag)) send(Command.Dirty(change))
    }

    fun removed(entity: UUID) {
        lost += entity
        if (restoring.compareAndSet(false, true)) send(Command.Restore)
    }

    /** [chunk], which this scene waits for, has loaded; on its region's thread. */
    fun chunkLoaded(chunk: ChunkKey) {
        unloaded -= chunk
        recheck()
    }

    /** Has the driver look again for what still waits for a chunk. */
    private fun recheck() {
        if (rechecking.compareAndSet(false, true)) send(Command.Recheck)
    }

    // Chosen viewers lose Paper's per-plugin show when they leave; hidden ones lose the hide.
    fun joined(viewer: UUID) {
        if (viewer in viewers.listed) send(Command.Joined(viewer))
    }

    fun left(viewer: UUID) {
        if (viewer in viewers.listed) send(Command.Reconcile)
    }

    /** [player] clicked [entity], one of this scene's; on the player's thread, from the server's event. A player who does not see the scene is ignored. */
    fun clicked(entity: UUID, player: Player, action: SceneClick.Action, hand: EquipmentSlot?) {
        val node = nodeOf[entity] ?: return
        val handler = clicks[node] ?: return
        val cooldown = (spec.node(node) as? InteractionNode)?.clickCooldown ?: InteractionNode.DEFAULT_CLICK_COOLDOWN
        if (!viewers.sees(player.uniqueId) || !scenes.admitsClick(player.uniqueId, entity, action, cooldown)) return
        try {
            handler(SceneClick(this, node, player, action, hand))
        } catch (failure: Exception) {
            scenes.plugin.logger.log(Level.SEVERE, "$this: the click handler of '$node' failed for ${player.name}", failure)
        }
    }

    private fun send(command: Command) {
        if (command == Command.MoveTo && !moving.compareAndSet(false, true)) return
        if (command == Command.Reconcile && !reconciling.compareAndSet(false, true)) return
        commands.trySend(command)
    }

    private suspend fun handle(command: Command) {
        try {
            when (command) {
                Command.Reconcile -> {
                    reconciling.set(false)
                    reconcile()
                }

                Command.Recheck -> {
                    // Cleared first: what happens from here on is either seen below or queues its own.
                    rechecking.set(false)
                    spawnMissing()
                }

                Command.Refresh -> rerender { _, viewers -> viewers }

                is Command.RefreshNode -> rerender { slot, viewers -> if (slot.node.id == command.id) viewers else emptySet() }

                Command.Relocate -> {
                    relocating.set(false)
                    relocate()
                }

                is Command.Dirty -> dirty(command.change)

                Command.Restore -> restore()

                is Command.Joined -> rejoined(command.viewer)

                Command.MoveTo -> {
                    moving.set(false)
                    (anchor as? Anchor.At)?.let { moveTo(it.location) }
                }

                is Command.Animate -> command.animation.next.getAndSet(null)?.let { animateTo(command.animation, it) }

                is Command.Unanimate -> unanimate(command.animation)
            }
        } catch (cancelled: CancellationException) {
            // A hop refused because its region or entity went away; the scene goes on unless it was closed itself.
            currentCoroutineContext().ensureActive()
        } catch (failure: Exception) {
            scenes.plugin.logger.log(Level.SEVERE, "$this could not apply ${command::class.simpleName}", failure)
        }
    }

    private suspend fun reconcile() {
        // A failed entity hop leaves the removal outstanding for the next pass or shutdown.
        for (entity in leaving.values) removeLeaving(entity)
        val target = spec
        val wanted = viewers
        for (change in SceneDiff.between(shown, target)) {
            when (change) {
                is NodeChange.Removed, is NodeChange.Replaced -> {
                    animations[change.id]?.close()
                    slotsOf(change.id).forEach { despawn(it) }
                }

                is NodeChange.Changed -> slotsOf(change.id).forEach { slot ->
                    slot.node = change.node
                    // A running animation owns the transform and its timing.
                    val parts = if (change.id in animated) change.parts - Part.TRANSFORM - Part.TIMING else change.parts
                    redraw(slot, parts)
                }

                is NodeChange.Added -> {}
            }
        }
        if (shown.teleportTicks != target.teleportTicks) {
            for (entity in live.values) {
                if (entity is Display) withEntity(entity) { entity.teleportDuration = target.teleportTicks }
            }
        }
        shown = target
        val keys = SceneRules.slots(target, wanted) { scenes.player(it) != null }
        val keep = keys.toSet()
        slots.values.filter { it.key !in keep }.forEach { despawn(it) }
        keys.forEach { key -> slots.getOrPut(key) { SceneSlot(key, target.requireNode(key.node)) } }
        val changed = applied.changed(wanted)
        ScenePlacement.apply(scenes, ScenePlacement.views(changed, slots.values.filter { it.key.viewer == null }, wanted))
        applied = wanted
        spawnMissing()
    }

    private fun slotsOf(node: String): List<SceneSlot> = slots.values.filter { it.key.node == node }

    private suspend fun rejoined(viewer: UUID) {
        reconcile()
        ScenePlacement.apply(scenes, ScenePlacement.views(setOf(viewer), slots.values.filter { it.key.viewer == null }, applied))
    }

    private suspend fun restore() {
        // Cleared first: an entity lost from here on is either drained below or sends a Restore of its own.
        restoring.set(false)
        val gone = HashSet<UUID>()
        lost.removeIf(gone::add)
        slots.values.filter { it.entity?.uniqueId in gone }.forEach(::forget)
        // After an unload the region sees the chunk unloaded and the scene waits for it; a chunk that
        // loaded again before this command ran has already fired its load event, so it is checked, not awaited.
        spawnMissing()
    }

    private suspend fun relocate() {
        slots.values.forEach { despawn(it, keepSlot = true) }
        reconcile()
    }

    private suspend fun moveTo(location: Location) {
        val last = position
        position = location
        go(last, location)
        // A node still waiting for its chunk may now stand in another one.
        if (movedWhileWaiting(location)) spawnMissing()
    }

    private suspend fun go(from: Location?, to: Location) {
        when (ScenePlacement.step(from, to)) {
            SceneRules.Step.STAY -> {}

            SceneRules.Step.GLIDE -> live.values.forEach { entity ->
                withEntity(entity) { entity.teleportAsync(placeOf(entity.uniqueId, to)) }
            }

            SceneRules.Step.RESPAWN -> relocate()
        }
    }

    private fun placeOf(entity: UUID, at: Location): Location = offsets[entity]?.let { ScenePlacement.at(at, it) } ?: at

    private fun placeOf(node: SceneNode, at: Location): Location = if (node is InteractionNode) ScenePlacement.at(at, node.offset) else at

    private fun movedWhileWaiting(now: Location): Boolean =
        waitingAt.any { (offset, chunk) -> ScenePlacement.chunkOf(ScenePlacement.at(now, offset)) != chunk }

    /** Spawns what has no entity, on the region owning the chunk it stands in; a node whose chunk is not loaded waits for it. */
    private suspend fun spawnMissing() {
        applyPendingViews()
        val missing = slots.values.filter { it.entity == null }
        if (missing.isEmpty()) {
            waitingAt = emptyMap()
            awaitOnly(emptySet())
            isSpawned = true
            return
        }
        isSpawned = false
        val at = position ?: return
        val world = at.world ?: return
        val groups = missing.groupBy { ScenePlacement.chunkOf(placeOf(it.node, at)) ?: return }
        // Registered before the checks, so a load between the two is never missed.
        awaitOnly(groups.keys)
        var left = missing.size
        try {
            for ((chunk, group) in groups) {
                if (chunk in unloaded) continue
                val loaded = withRegion(placeOf(group.first().node, at)) {
                    if (!world.isChunkLoaded(chunk.x, chunk.z)) {
                        unloaded += chunk
                        return@withRegion false
                    }
                    for (slot in group) {
                        spawn(slot, world, at)
                        if (--left == 0 && isOpen) isSpawned = true
                    }
                    true
                }
                if (loaded) stopAwaiting(chunk)
            }
        } finally {
            waitingAt = buildMap {
                for ((chunk, group) in groups) {
                    for (slot in group) {
                        if (slot.entity == null) put((slot.node as? InteractionNode)?.offset ?: Vec3.ZERO, chunk)
                    }
                }
            }
            // The target may have crossed a boundary before the follow loop could see these waiters.
            position?.let { if (movedWhileWaiting(it)) recheck() }
        }
        applyPendingViews()
        // Several glides during a spawn can add up to a jump. Queue it without recursing into another spawn.
        val now = position ?: return
        if (left < missing.size && now != at) {
            if (ScenePlacement.step(at, now) == SceneRules.Step.RESPAWN) requestRelocation() else go(at, now)
        }
    }

    // A later spawn or viewer hop can fail. Until every hop succeeds, these slots still need their initial visibility.
    private suspend fun applyPendingViews() {
        if (pendingViews.isEmpty()) return
        val owners = pendingViews.mapNotNull { it.key.viewer }
        ScenePlacement.apply(scenes, ScenePlacement.views(applied.listed + owners, pendingViews, applied))
        pendingViews.clear()
    }

    /** Configures the entity before it joins the world and publishes it only once the server accepts it. Region thread only. */
    private fun spawn(slot: SceneSlot, world: World, at: Location) {
        slot.sent = null
        val node = drawn(slot.node)
        val content = if (slot.drawnPerViewer) Content.Text(SHARED_TEXT) else content(slot, node, Part.entries.toSet())
        val visible = slot.key.viewer == null && applied.everyone
        val ticks = shown.teleportTicks
        val entity = try {
            when (node) {
                is TextNode -> world.spawn(at, TextDisplay::class.java) { display ->
                    DisplayWriter.configure(display, node, content, ticks, visible)
                    // Attached before the entity is tracked, so no client ever gets the shared placeholder.
                    if (slot.drawnPerViewer) attachPerViewer(slot, world, display)
                }

                is ItemNode -> world.spawn(at, ItemDisplay::class.java) { DisplayWriter.configure(it, node, content, ticks, visible) }

                is BlockNode -> world.spawn(at, BlockDisplay::class.java) { DisplayWriter.configure(it, node, content, ticks, visible) }

                is InteractionNode -> world.spawn(placeOf(node, at), Interaction::class.java) { DisplayWriter.configure(it, node, visible) }
            }.also { check(it.isValid) { "The server cancelled the spawn of scene node '${node.id}'." } }
        } catch (failure: Throwable) {
            forget(slot)
            throw failure
        }
        slot.entity = entity
        pendingViews += slot
        live[entity.uniqueId] = entity
        nodeOf[entity.uniqueId] = node.id
        if (node is InteractionNode) offsets[entity.uniqueId] = node.offset
        scenes.own(entity.uniqueId, this)
        // Paired with shutDown: either it sees this entity in live, or this sees the scene closed.
        if (!isOpen) {
            forget(slot)
            entity.remove()
        }
    }

    private fun attachPerViewer(slot: SceneSlot, world: World, display: TextDisplay) {
        val texts = scenes.texts ?: return
        val handle = texts.attach(world.uid, display.entityId) { viewer -> renderer.renderFor(slot, viewer) }
        slot.perViewer = handle
        drawnPerViewer += handle
    }

    /** [node] as it is drawn now: with the transform of a running animation, if any. */
    private fun drawn(node: SceneNode): SceneNode {
        val (_, transform) = animated[node.id] ?: return node
        return node.withDisplay(node.display.copy(transform = transform, interpolationTicks = 0, interpolationDelayTicks = 0))
    }

    private suspend fun redraw(slot: SceneSlot, parts: Set<Part>) {
        val entity = slot.entity ?: return
        val node = slot.node
        val own = if (slot.drawnPerViewer) parts - Part.TEXT else parts
        val content = content(slot, node, own)
        val place = position?.let { at -> (node as? InteractionNode)?.let { ScenePlacement.at(at, it.offset) } }
        val result = withEntity(entity) {
            when {
                entity is Display -> DisplayWriter.write(entity, node, own, content)

                entity is Interaction && node is InteractionNode -> {
                    if (Part.HITBOX in own) DisplayWriter.writeHitbox(entity, node)
                    if (Part.TRANSFORM in own && place != null) entity.teleportAsync(place)
                }
            }
        }
        if (result is EntityResult.Gone) return lose(slot, entity)
        if (node is InteractionNode) offsets[entity.uniqueId] = node.offset
        if (slot.drawnPerViewer && Part.TEXT in parts) {
            slot.viewerTags.clear()
            redrawViewers(slot, slot.perViewer?.viewers.orEmpty())
        }
    }

    private suspend fun dirty(change: PlaceholderChange) {
        val target = targetId()
        rerender { slot, viewers ->
            when {
                change.key.tag in slot.viewerTags -> SceneRules.affected(change, viewers, target)
                change.key.tag in slot.tags && SceneRules.affects(change, slot.key, target) -> viewers
                else -> emptySet()
            }
        }
    }

    /** Draws again the texts [which] picks, given each slot and its per-viewer viewers, for those viewers. */
    private suspend fun rerender(which: (SceneSlot, Set<UUID>) -> Set<UUID>) {
        for (slot in slots.values.filter { it.node is TextNode && it.entity != null }) {
            val perViewer = slot.perViewer
            if (slot.drawnPerViewer && perViewer != null) {
                redrawViewers(slot, which(slot, perViewer.viewers))
            } else if (which(slot, ONE).isNotEmpty()) {
                redraw(slot, setOf(Part.TEXT))
            }
        }
    }

    private fun redrawViewers(slot: SceneSlot, viewers: Set<UUID>) {
        val perViewer = slot.perViewer ?: return
        viewers.forEach { viewer ->
            if (perViewer is RenderedText) {
                perViewer.redraw(viewer) { renderer.renderFor(slot, viewer) }
            } else {
                perViewer.send(viewer, renderer.renderFor(slot, viewer))
            }
        }
    }

    private fun content(slot: SceneSlot, node: SceneNode, parts: Set<Part>): Content? = when (node) {
        is TextNode -> if (Part.TEXT in parts) renderer.render(slot, node)?.let { Content.Text(it) } else null
        is ItemNode -> if (Part.ITEM in parts) Content.Item(node.item.create(scenes.text)) else null
        is BlockNode -> if (Part.BLOCK in parts) Content.Block(Bukkit.createBlockData(node.state)) else null
        is InteractionNode -> null
    }

    private fun targetId(): UUID? = (anchor as? Anchor.Following)?.entity?.uniqueId

    private suspend fun despawn(slot: SceneSlot, keepSlot: Boolean = false) {
        val entity = slot.entity
        // Before it leaves live, so a close in between always finds it in one of the two.
        if (entity != null) leaving[entity.uniqueId] = entity
        forget(slot)
        if (!keepSlot) slots.remove(slot.key)
        if (entity != null) removeLeaving(entity)
    }

    private suspend fun removeLeaving(entity: Entity) {
        withEntity(entity) { entity.remove() }
        // Not reached when the close cancels the removal, which leaves the entity to shutDown.
        leaving.remove(entity.uniqueId)
    }

    private fun forget(slot: SceneSlot) {
        slot.entity?.let { entity ->
            live.remove(entity.uniqueId)
            offsets.remove(entity.uniqueId)
            nodeOf.remove(entity.uniqueId)
            scenes.disown(entity.uniqueId)
        }
        pendingViews -= slot
        slot.perViewer?.let(::detach)
        slot.perViewer = null
        slot.entity = null
        slot.sent = null
    }

    private fun detach(handle: ViewerText) {
        if (drawnPerViewer.remove(handle)) scenes.cleanup("detach a scene text") { handle.close() }
    }

    private suspend fun play(animation: Animation, plan: AnimationPlan) {
        var tick = 0L
        while (animation.isRunning) {
            val move = plan.next(tick) ?: return
            if (animation.next.getAndSet(move) == null) send(Command.Animate(animation))
            val wait = maxOf(move.ticks, 1)
            delayTicks(wait)
            tick += wait
        }
    }

    private suspend fun animateTo(animation: Animation, move: AnimationMove) {
        if (!animation.isRunning || animations[animation.node] !== animation) return
        animated[animation.node] = animation to move.value
        for (slot in slotsOf(animation.node)) {
            val entity = slot.entity as? Display ?: continue
            val result = withEntity(entity) {
                // Duration before the delay, which the client takes as the start of a new interpolation.
                entity.interpolationDuration = move.ticks
                entity.interpolationDelay = 0
                entity.transformation = move.value.toBukkit()
            }
            if (result is EntityResult.Gone) lose(slot, entity)
        }
    }

    /** The driver found [slot]'s [entity] gone before its removal event told; forgotten here, that event no longer finds the scene. */
    private fun lose(slot: SceneSlot, entity: Entity) {
        forget(slot)
        isSpawned = false
        removed(entity.uniqueId)
    }

    private suspend fun unanimate(animation: Animation) {
        if (animated[animation.node]?.first !== animation) return
        animated.remove(animation.node)
        slotsOf(animation.node).forEach { redraw(it, setOf(Part.TRANSFORM, Part.TIMING)) }
    }

    private fun awaitOnly(chunks: Set<ChunkKey>) {
        awaited.filter { it !in chunks }.forEach(::stopAwaiting)
        chunks.forEach { if (awaited.add(it)) scenes.await(it, this) }
        // Paired with shutDown: either it sees these, or this sees the scene closed. Left registered, they would
        // keep the closed scene in memory until their chunks load.
        if (!isOpen) chunks.forEach(::stopAwaiting)
    }

    private fun stopAwaiting(chunk: ChunkKey) {
        scenes.stopAwaiting(chunk, this)
        awaited.remove(chunk)
        // Nobody reports its loads any more.
        unloaded.remove(chunk)
    }

    /** Follows [anchor]'s entity on its own thread; the scene closes when the entity leaves the world. */
    private fun following(anchor: Anchor.Following): Job? {
        val offset = anchor.offset
        val job = try {
            scope.launch(scope.execution.dispatcher(ExecutionContext.Entity(anchor.entity.ref))) {
                while (true) {
                    val next = anchor.entity.location.add(offset.x.toDouble(), offset.y.toDouble(), offset.z.toDouble())
                    next.yaw = 0f
                    next.pitch = 0f
                    track(next)
                    delayTicks(anchor.periodTicks)
                }
            }
        } catch (_: IllegalStateException) {
            // The scope closed in the meantime; there is nothing left to follow for.
            return null
        }
        job.invokeOnCompletion { cause -> if (cause is EntityGoneException) close() }
        return job
    }

    /** One observed position of the followed entity, on its thread. */
    private fun CoroutineScope.track(next: Location) {
        when (ScenePlacement.step(position, next)) {
            SceneRules.Step.STAY -> {}

            SceneRules.Step.RESPAWN -> {
                position = next
                requestRelocation()
            }

            SceneRules.Step.GLIDE -> {
                position = next
                for (entity in live.values) {
                    val place = placeOf(entity.uniqueId, next)
                    if (Bukkit.isOwnedByCurrentRegion(entity)) {
                        entity.teleportAsync(place)
                    } else {
                        launch { withEntity(entity) { entity.teleportAsync(place) } }
                    }
                }
                // A node still waiting for its chunk may now stand in another one.
                if (movedWhileWaiting(next)) recheck()
            }
        }
    }

    private fun requestRelocation() {
        if (relocating.compareAndSet(false, true)) send(Command.Relocate)
    }

    private fun shutDown() {
        isOpen = false
        scenes.ended(this)
        isSpawned = false
        commands.cancel()
        awaited.forEach(::stopAwaiting)
        drawnPerViewer.forEach(::detach)
        // Copy live before leaving. Either may lose its last element between a size read and iteration.
        val entities = LinkedHashSet<Entity>()
        for (entity in live.values) entities.add(entity)
        for (entity in leaving.values) entities.add(entity)
        for (entity in entities) {
            live.remove(entity.uniqueId)
            leaving.remove(entity.uniqueId)
            scenes.disown(entity.uniqueId)
            scenes.cleanup("remove a scene entity") { scenes.remove(entity) }
        }
    }

    private inner class Animation(override val node: String, override val track: Track<Transform>) : SceneAnimation {
        private val running = AtomicBoolean(true)
        val next = AtomicReference<AnimationMove?>()

        @Volatile var job: Job? = null

        override val isRunning: Boolean get() = running.get() && isOpen

        override fun close() {
            if (!running.compareAndSet(true, false)) return
            job?.cancel()
            // A replaced animation leaves the transform to its successor.
            if (animations.remove(node, this)) send(Command.Unanimate(this))
        }

        override fun toString(): String = "SceneAnimation('$node', $track)"
    }

    private companion object {
        // What the shared entity of per-viewer text holds itself: never shown, since every client gets its own.
        // Not empty, so the server always sends metadata when a client starts tracking the entity.
        val SHARED_TEXT: Component = Component.space()

        // The one stand-in viewer of a slot drawn as a single entity, for rerender's choice.
        val ONE: Set<UUID> = setOf(UUID(0, 0))
    }
}
