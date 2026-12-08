package studio.sculk.scene

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import net.kyori.adventure.text.Component
import net.kyori.adventure.text.minimessage.Context
import net.kyori.adventure.text.minimessage.tag.Tag
import net.kyori.adventure.text.minimessage.tag.resolver.ArgumentQueue
import net.kyori.adventure.text.minimessage.tag.resolver.TagResolver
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
import org.bukkit.plugin.IllegalPluginAccessException
import studio.sculk.SculkResult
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

    // Every tag a render has asked for, so a change to any other costs no command. Guarded by lock when written.
    @Volatile private var watched: Set<String> = emptySet()

    // The chunk this scene waits for, read when it closes.
    @Volatile private var awaited: ChunkKey? = null

    // Every live entity: written by the driver, read by close and by the follow loop.
    private val live = ConcurrentHashMap<UUID, Entity>()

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
    private val slots = LinkedHashMap<SlotKey, Slot>()
    private val animated = HashMap<String, Pair<Animation, Transform>>()

    private class Slot(val key: SlotKey, node: SceneNode) {
        @Volatile var node: SceneNode = node
        var entity: Entity? = null
        var sent: Component? = null
        var tags: Set<String> = emptySet()

        // Set on the region thread in the spawn callback, for per-viewer text drawn on one shared entity.
        @Volatile var perViewer: ViewerText? = null
        val viewerTags: MutableSet<String> = ConcurrentHashMap.newKeySet()

        val drawnPerViewer: Boolean get() = key.viewer == null && (node as? TextNode)?.perViewer == true
    }

    private sealed interface Command {
        data object Reconcile : Command

        data object Refresh : Command

        data object ChunkLoaded : Command

        data object Relocate : Command

        class Dirty(val change: PlaceholderChange) : Command

        class Removed(val entity: UUID) : Command

        class Joined(val viewer: UUID) : Command

        class MoveTo(val location: Location) : Command

        class Animate(val animation: Animation, val move: AnimationMove) : Command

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
                is Anchor.At -> send(Command.MoveTo(anchor.location))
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
        if (isOpen && tag in watched) send(Command.Dirty(change))
    }

    fun removed(entity: UUID) {
        send(Command.Removed(entity))
    }

    fun chunkLoaded() {
        send(Command.ChunkLoaded)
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
        if (!scenes.gate.admit(player.uniqueId, viewers, entity, action, cooldown)) return
        try {
            handler(SceneClick(this, node, player, action, hand))
        } catch (failure: Exception) {
            scenes.plugin.logger.log(Level.SEVERE, "$this: the click handler of '$node' failed for ${player.name}", failure)
        }
    }

    private fun send(command: Command) {
        commands.trySend(command)
    }

    private suspend fun handle(command: Command) {
        try {
            when (command) {
                Command.Reconcile, Command.ChunkLoaded -> reconcile()
                Command.Refresh -> rerender { _, viewers -> viewers }
                Command.Relocate -> relocate()
                is Command.Dirty -> dirty(command.change)
                is Command.Removed -> removed(command)
                is Command.Joined -> rejoined(command.viewer)
                is Command.MoveTo -> moveTo(command.location)
                is Command.Animate -> animateTo(command.animation, command.move)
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
        keys.forEach { key -> slots.getOrPut(key) { Slot(key, target.requireNode(key.node)) } }
        val changed = applied.changed(wanted)
        applied = wanted
        applyViews(views(changed, slots.values.filter { it.key.viewer == null }))
        spawnMissing()
    }

    private fun slotsOf(node: String): List<Slot> = slots.values.filter { it.key.node == node }

    private suspend fun rejoined(viewer: UUID) {
        reconcile()
        applyViews(views(setOf(viewer), slots.values.filter { it.key.viewer == null }))
    }

    private suspend fun removed(command: Command.Removed) {
        val slot = slots.values.firstOrNull { it.entity?.uniqueId == command.entity } ?: return
        forget(slot)
        isSpawned = false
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
    }

    private suspend fun go(from: Location?, to: Location) {
        when (stepFrom(from, to)) {
            SceneRules.Step.STAY -> {}

            SceneRules.Step.GLIDE -> live.values.forEach { entity ->
                withEntity(entity) { entity.teleportAsync(placeOf(entity.uniqueId, to)) }
            }

            SceneRules.Step.RESPAWN -> relocate()
        }
    }

    private fun placeOf(entity: UUID, at: Location): Location =
        offsets[entity]?.let { at.clone().add(it.x.toDouble(), it.y.toDouble(), it.z.toDouble()) } ?: at

    private suspend fun spawnMissing() {
        val missing = slots.values.filter { it.entity == null }
        if (missing.isEmpty()) {
            isSpawned = true
            return
        }
        isSpawned = false
        val at = position ?: return
        val chunk = chunkOf(at) ?: return
        val world = at.world ?: return
        // Registered before the check, so a load between the two is never missed.
        awaitChunk(chunk)
        val loaded = withRegion(at) {
            if (!world.isChunkLoaded(chunk.x, chunk.z)) return@withRegion false
            try {
                // Set before the last entity joins the world, which sends it to clients at once:
                // isSpawned must never lag what they can see.
                missing.forEachIndexed { index, slot -> spawn(slot, world, at) { if (index == missing.lastIndex) isSpawned = true } }
            } finally {
                isSpawned = slots.values.all { it.entity != null }
            }
            true
        }
        if (!loaded) return
        stopAwaiting()
        val owners = missing.mapNotNull { it.key.viewer }
        applyViews(views(applied.listed + owners, missing))
        isSpawned = slots.values.all { it.entity != null }
        // The followed entity may have moved on while the displays were being made.
        position?.let { now -> if (now != at) go(at, now) }
    }

    /** Spawns [slot]'s entity, fully drawn before it joins the world, calling [joining] just before it does. Region thread only. */
    private fun spawn(slot: Slot, world: World, at: Location, joining: () -> Unit) {
        slot.sent = null
        val node = drawn(slot.node)
        val content = if (slot.drawnPerViewer) Content.Text(SHARED_TEXT) else content(slot, node, Part.entries.toSet())
        val visible = slot.key.viewer == null && applied.everyone
        val ticks = shown.teleportTicks
        val entity: Entity = when (node) {
            is TextNode -> world.spawn(at, TextDisplay::class.java) { display ->
                DisplayWriter.configure(display, node, content, ticks, visible)
                // Attached before the entity is tracked, so no client ever gets the shared placeholder.
                if (slot.drawnPerViewer) attachPerViewer(slot, world, display)
                joining()
            }

            is ItemNode -> world.spawn(at, ItemDisplay::class.java) {
                DisplayWriter.configure(it, node, content, ticks, visible)
                joining()
            }

            is BlockNode -> world.spawn(at, BlockDisplay::class.java) {
                DisplayWriter.configure(it, node, content, ticks, visible)
                joining()
            }

            is InteractionNode -> world.spawn(placeAt(at, node.offset), Interaction::class.java) {
                DisplayWriter.configure(it, node, visible)
                joining()
            }
        }
        slot.entity = entity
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

    private fun attachPerViewer(slot: Slot, world: World, display: TextDisplay) {
        val texts = scenes.texts ?: return
        val handle = texts.attach(world.uid, display.entityId) { viewer -> renderFor(slot, viewer) }
        slot.perViewer = handle
        drawnPerViewer += handle
    }

    private fun placeAt(at: Location, offset: Vec3): Location =
        at.clone().add(offset.x.toDouble(), offset.y.toDouble(), offset.z.toDouble())

    /** [node] as it is drawn now: with the transform of a running animation, if any. */
    private fun drawn(node: SceneNode): SceneNode {
        val (_, transform) = animated[node.id] ?: return node
        return node.withDisplay(node.display.copy(transform = transform, interpolationTicks = 0, interpolationDelayTicks = 0))
    }

    private suspend fun redraw(slot: Slot, parts: Set<Part>) {
        val entity = slot.entity ?: return
        val node = slot.node
        val own = if (slot.drawnPerViewer) parts - Part.TEXT else parts
        val content = content(slot, node, own)
        val place = position?.let { at -> (node as? InteractionNode)?.let { placeAt(at, it.offset) } }
        val result = withEntity(entity) {
            when {
                entity is Display -> DisplayWriter.write(entity, node, own, content)

                entity is Interaction && node is InteractionNode -> {
                    if (Part.HITBOX in own) DisplayWriter.writeHitbox(entity, node)
                    if (Part.TRANSFORM in own && place != null) entity.teleportAsync(place)
                }
            }
        }
        if (result is EntityResult.Gone) {
            forget(slot)
            return
        }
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
    private suspend fun rerender(which: (Slot, Set<UUID>) -> Set<UUID>) {
        for (slot in slots.values.filter { it.node is TextNode && it.entity != null }) {
            val perViewer = slot.perViewer
            if (slot.drawnPerViewer && perViewer != null) {
                redrawViewers(slot, which(slot, perViewer.viewers))
            } else if (which(slot, ONE).isNotEmpty()) {
                redraw(slot, setOf(Part.TEXT))
            }
        }
    }

    private fun redrawViewers(slot: Slot, viewers: Set<UUID>) {
        val perViewer = slot.perViewer ?: return
        viewers.forEach { perViewer.send(it, renderFor(slot, it)) }
    }

    private fun content(slot: Slot, node: SceneNode, parts: Set<Part>): Content? = when (node) {
        is TextNode -> if (Part.TEXT in parts) render(slot, node)?.let { Content.Text(it) } else null
        is ItemNode -> if (Part.ITEM in parts) Content.Item(node.item.create(scenes.text)) else null
        is BlockNode -> if (Part.BLOCK in parts) Content.Block(Bukkit.createBlockData(node.state)) else null
        is InteractionNode -> null
    }

    /** The text for [slot], or null when it renders as what was last sent. */
    private fun render(slot: Slot, node: TextNode): Component? {
        val used = HashSet<String>()
        val resolver = resolver(slot.key.viewer)?.let { Recording(it, used, ::watch) } ?: TagResolver.empty()
        val rendered = scenes.text.render(node.text, resolver)
        slot.tags = used
        if (rendered == slot.sent) return null
        slot.sent = rendered
        return rendered
    }

    /** [viewer]'s text of a shared per-viewer slot. Any thread, the network's included: it reads only volatile and concurrent state. */
    private fun renderFor(slot: Slot, viewer: UUID): Component {
        val node = slot.node as? TextNode ?: return Component.empty()
        val resolver = resolver(viewer)?.let { Recording(it, slot.viewerTags, ::watch) } ?: TagResolver.empty()
        return scenes.text.render(node.text, resolver)
    }

    private fun resolver(viewer: UUID?): TagResolver? {
        val registry = scenes.placeholders ?: return null
        val target = (anchor as? Anchor.Following)?.entity
        val player = viewer?.let(scenes::player)
        return when {
            player != null && target != null -> registry.resolver(player, target)
            player != null -> registry.resolver(player)
            target != null -> registry.resolver(target)
            else -> registry.resolver()
        }
    }

    private fun watch(tag: String) {
        if (tag in watched) return
        synchronized(lock) { watched = watched + tag }
    }

    private fun targetId(): UUID? = (anchor as? Anchor.Following)?.entity?.uniqueId

    /** For each viewer, the entities among [among] to show or hide for them now. */
    private fun views(players: Collection<UUID>, among: Collection<Slot>): Map<UUID, List<Pair<Entity, Boolean>>> {
        val views = HashMap<UUID, MutableList<Pair<Entity, Boolean>>>()
        for (slot in among) {
            val entity = slot.entity ?: continue
            val owner = slot.key.viewer
            if (owner != null) {
                if (owner in players) views.getOrPut(owner) { ArrayList() } += entity to true
                continue
            }
            players.forEach { views.getOrPut(it) { ArrayList() } += entity to applied.sees(it) }
        }
        return views
    }

    // Paper keeps who sees what on the viewer, so the viewer's own thread changes it.
    private suspend fun applyViews(views: Map<UUID, List<Pair<Entity, Boolean>>>) {
        for ((viewer, entities) in views) {
            val player = scenes.player(viewer) ?: continue
            withEntity(player) {
                entities.forEach { (entity, show) ->
                    if (show) player.showEntity(scenes.plugin, entity) else player.hideEntity(scenes.plugin, entity)
                }
            }
        }
    }

    private suspend fun despawn(slot: Slot, keepSlot: Boolean = false) {
        val entity = slot.entity
        forget(slot)
        if (!keepSlot) slots.remove(slot.key)
        if (entity != null) withEntity(entity) { entity.remove() }
    }

    private fun forget(slot: Slot) {
        slot.entity?.let { entity ->
            live.remove(entity.uniqueId)
            offsets.remove(entity.uniqueId)
            nodeOf.remove(entity.uniqueId)
            scenes.disown(entity.uniqueId)
        }
        slot.perViewer?.let { handle ->
            drawnPerViewer -= handle
            handle.close()
        }
        slot.perViewer = null
        slot.entity = null
        slot.sent = null
    }

    private suspend fun play(animation: Animation, plan: AnimationPlan) {
        var tick = 0L
        while (animation.isRunning) {
            val move = plan.next(tick) ?: return
            send(Command.Animate(animation, move))
            val wait = maxOf(move.ticks, 1)
            delayTicks(wait.toLong())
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
            if (result is EntityResult.Gone) forget(slot)
        }
    }

    private suspend fun unanimate(animation: Animation) {
        if (animated[animation.node]?.first !== animation) return
        animated.remove(animation.node)
        slotsOf(animation.node).forEach { redraw(it, setOf(Part.TRANSFORM, Part.TIMING)) }
    }

    private fun awaitChunk(chunk: ChunkKey) {
        if (awaited == chunk) return
        stopAwaiting()
        scenes.await(chunk, this)
        awaited = chunk
    }

    private fun stopAwaiting() {
        awaited?.let { scenes.stopAwaiting(it, this) }
        awaited = null
    }

    private fun chunkOf(location: Location?): ChunkKey? {
        if (location == null || !location.isWorldLoaded) return null
        val world = location.world ?: return null
        return ChunkKey(world.uid, location.blockX shr 4, location.blockZ shr 4)
    }

    private fun stepFrom(last: Location?, next: Location): SceneRules.Step {
        if (last == null || !last.isWorldLoaded || !next.isWorldLoaded) return SceneRules.Step.RESPAWN
        val sameWorld = last.world == next.world
        return SceneRules.step(sameWorld, if (sameWorld) last.distanceSquared(next) else 0.0)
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
        when (stepFrom(position, next)) {
            SceneRules.Step.STAY -> {}

            SceneRules.Step.RESPAWN -> {
                position = next
                send(Command.Relocate)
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
            }
        }
    }

    private fun shutDown() {
        isOpen = false
        scenes.ended(this)
        commands.close()
        stopAwaiting()
        drawnPerViewer.toList().forEach { it.close() }
        drawnPerViewer.clear()
        for (entity in live.values.toList()) {
            live.remove(entity.uniqueId)
            scenes.disown(entity.uniqueId)
            try {
                remove(entity)
            } catch (failure: RuntimeException) {
                scenes.plugin.logger.log(Level.WARNING, "$this could not remove ${entity.uniqueId}", failure)
            }
        }
    }

    // At shutdown every ownership check passes and nothing scheduled would run (THREADING.md rule 8),
    // so the owner removes at once; anyone else hands the removal to the entity's own scheduler.
    private fun remove(entity: Entity) {
        if (Bukkit.isOwnedByCurrentRegion(entity)) {
            entity.remove()
            return
        }
        try {
            entity.scheduler.run(scenes.plugin, { entity.remove() }, null)
        } catch (_: IllegalPluginAccessException) {
            // The plugin is already disabled. The entity is never saved, so it goes with its chunk.
        }
    }

    private inner class Animation(override val node: String, override val track: Track<Transform>) : SceneAnimation {
        private val running = AtomicBoolean(true)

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

    /** Records which tags a render resolved, watching each before its value is read so no change races past. */
    private class Recording(private val delegate: TagResolver, private val used: MutableSet<String>, private val watch: (String) -> Unit) :
        TagResolver {
        override fun resolve(name: String, arguments: ArgumentQueue, ctx: Context): Tag? {
            if (delegate.has(name)) {
                watch(name)
                used += name
            }
            return delegate.resolve(name, arguments, ctx)
        }

        override fun has(name: String): Boolean = delegate.has(name)
    }

    private companion object {
        // What the shared entity of per-viewer text holds itself: never shown, since every client gets its own.
        // Not empty, so the server always sends metadata when a client starts tracking the entity.
        val SHARED_TEXT: Component = Component.space()

        // The one stand-in viewer of a slot drawn as a single entity, for rerender's choice.
        val ONE: Set<UUID> = setOf(UUID(0, 0))
    }
}
