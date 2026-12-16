package studio.sculk.scene.testing

import net.kyori.adventure.audience.Audience
import net.kyori.adventure.text.Component
import net.kyori.adventure.text.minimessage.tag.resolver.TagResolver
import org.bukkit.entity.Player
import studio.sculk.SculkHandle
import studio.sculk.SculkResult
import studio.sculk.annotation.SculkExperimental
import studio.sculk.effect.Track
import studio.sculk.execution.SculkScope
import studio.sculk.failureOrNull
import studio.sculk.placeholder.PlaceholderRegistry
import studio.sculk.scene.Anchor
import studio.sculk.scene.InteractionNode
import studio.sculk.scene.Scene
import studio.sculk.scene.SceneAnimation
import studio.sculk.scene.SceneClick
import studio.sculk.scene.SceneRules
import studio.sculk.scene.SceneSpec
import studio.sculk.scene.Scenes
import studio.sculk.scene.TextNode
import studio.sculk.scene.Transform
import studio.sculk.scene.Viewers
import studio.sculk.scene.Visibility
import studio.sculk.scene.render
import studio.sculk.text.Text
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList

/**
 * A [Scenes] for tests of code that spawns and updates scenes, without a server. It keeps every
 * scene, spec, show and hide, refuses what the real one refuses with the same failures, and renders
 * text exactly as the real one would with [placeholders] and [text].
 *
 * [perViewerForEveryone] stands for the `ViewerTexts` a real `Scenes` may be given: with it,
 * per-viewer text for everyone is accepted, and [FakeScene.textOf] renders it for any viewer.
 *
 * It has no world, so it cannot model chunks or entities: [FakeScene.isSpawned] throws until a test says what a
 * chunk would do with [FakeScene.markSpawned]. Test what a client sees on a server, as `integration-tests/scenes`
 * does. Thread-safe.
 */
@SculkExperimental
public class FakeScenes(
    private val placeholders: PlaceholderRegistry? = null,
    private val text: Text = Text.DEFAULT,
    private val perViewerForEveryone: Boolean = false,
) : Scenes {
    private val all = CopyOnWriteArrayList<FakeScene>()

    /** Every scene spawned here, closed or not, in spawn order. */
    public val spawned: List<FakeScene> get() = all.toList()

    override val open: Collection<Scene> get() = all.filter { it.isOpen }

    override fun spawn(spec: SceneSpec, anchor: Anchor, visibility: Visibility): SculkResult<Scene> = create(spec, anchor, visibility, null)

    override fun spawn(spec: SceneSpec, anchor: Anchor, visibility: Visibility, scope: SculkScope): SculkResult<Scene> {
        check(!scope.isClosed) { "Cannot spawn a scene into closed scope '${scope.name}'." }
        return create(spec, anchor, visibility, scope)
    }

    private fun create(spec: SceneSpec, anchor: Anchor, visibility: Visibility, owner: SculkScope?): SculkResult<Scene> {
        val viewers = Viewers.of(visibility)
        SceneRules.check(spec, viewers, perViewerForEveryone).failureOrNull()?.let { return it }
        val scene = FakeScene(spec, anchor, viewers, placeholders, text, perViewerForEveryone)
        all += scene
        if (owner != null) scene.owner = owner.resources.ownedHandle(scene::close)
        return SculkResult.success(scene)
    }
}

/** A scene of [FakeScenes]: what was asked of it, and the text it would show. */
@SculkExperimental
public class FakeScene internal constructor(
    spec: SceneSpec,
    anchor: Anchor,
    viewers: Viewers,
    private val placeholders: PlaceholderRegistry?,
    private val text: Text,
    private val perViewerForEveryone: Boolean,
) : Scene {
    private val lock = Any()
    private val specs = CopyOnWriteArrayList(listOf(spec))
    private val moves = CopyOnWriteArrayList(listOf(anchor))
    private val clicks = ConcurrentHashMap<String, (SceneClick) -> Unit>()
    private val started = CopyOnWriteArrayList<FakeAnimation>()

    @Volatile private var viewers: Viewers = viewers

    @Volatile override var isOpen: Boolean = true
        private set

    @Volatile internal var owner: SculkHandle? = null

    /** How many times [refresh] was called. */
    @Volatile public var refreshes: Int = 0
        private set

    override val spec: SceneSpec get() = specs.last()

    override val anchor: Anchor get() = moves.last()

    override val visibility: Visibility get() = viewers.asVisibility()

    /** Every spec this scene showed, the spawned one first; an update while closed adds none. */
    public val history: List<SceneSpec> get() = specs.toList()

    /** Every anchor this scene stood at, the spawned one first. */
    public val anchors: List<Anchor> get() = moves.toList()

    @Volatile private var inWorld: Boolean? = null

    override val isSpawned: Boolean
        get() = inWorld ?: throw UnsupportedOperationException(
            "FakeScenes has no world, so nothing spawns; say what a chunk would do with markSpawned, or test spawning on a server.",
        )

    /**
     * Says whether the scene's displays are in the world, as its chunk loading or unloading would, for code that
     * skips scenes nobody can see; until then [isSpawned] throws.
     */
    @SculkExperimental
    public fun markSpawned(spawned: Boolean) {
        inWorld = spawned
    }

    /** Every animation started on this scene, in order, closed ones included. */
    public val animations: List<SceneAnimation> get() = started.toList()

    override fun update(spec: SceneSpec): SculkResult<Unit> {
        SceneRules.check(spec, viewers, perViewerForEveryone).failureOrNull()?.let { return it }
        if (isOpen) specs += spec
        return SculkResult.ok()
    }

    override fun move(anchor: Anchor) {
        if (isOpen) moves += anchor
    }

    override fun show(player: Player) {
        synchronized(lock) { viewers = viewers.show(player.uniqueId) }
    }

    override fun hide(player: Player) {
        synchronized(lock) { viewers = viewers.hide(player.uniqueId) }
    }

    override fun isShownTo(player: Player): Boolean = viewers.sees(player.uniqueId)

    override fun refresh() {
        synchronized(lock) { refreshes++ }
    }

    /** The text nodes refreshed alone, in order. */
    public val refreshedNodes: List<String> get() = synchronized(lock) { nodeRefreshes.toList() }
    private val nodeRefreshes = mutableListOf<String>()

    override fun refresh(node: String) {
        require(spec.node(node) is TextNode) { "this scene has no text node '$node'" }
        synchronized(lock) { nodeRefreshes += node }
    }

    override fun onClick(node: String, handler: (SceneClick) -> Unit) {
        require(spec.node(node) is InteractionNode) { "this scene has no interaction node '$node'" }
        clicks[node] = handler
    }

    /**
     * Calls the handler of [click]'s node as a server would when its player clicks; false when that
     * node has no handler or the scene is hidden from the player. The test plays the player's thread. The
     * cooldown between two clicks is not modelled.
     */
    public fun click(click: SceneClick): Boolean {
        if (!isShownTo(click.player)) return false
        val handler = clicks[click.node] ?: return false
        handler(click)
        return true
    }

    override fun animate(node: String, track: Track<Transform>, stepTicks: Int): SceneAnimation {
        require(spec.requireNode(node) !is InteractionNode) { "node '$node' is an interaction, which cannot turn or scale" }
        require(stepTicks >= 1) { "an animation writes at most once a tick, so a step is at least 1, not $stepTicks" }
        val animation = FakeAnimation(node, track)
        if (!isOpen) return animation.also { it.close() }
        started.filter { it.node == node && it.isRunning }.forEach { it.close() }
        started += animation
        return animation
    }

    override fun close() {
        isOpen = false
        started.forEach { it.close() }
        owner?.close()
    }

    /**
     * The text node [id] as [viewer] would see it now, or as everyone sees shared text when [viewer]
     * is null: rendered with the node's own values and the placeholders a server render would use. Throws when the current
     * spec has no text node [id], or when per-viewer text is asked for without a viewer.
     */
    public fun textOf(id: String, viewer: Audience? = null): Component {
        val node = spec.requireNode(id)
        require(node is TextNode) { "node '$id' is not a text node" }
        require(viewer != null || !node.perViewer) { "node '$id' has per-viewer text; name the viewer" }
        val target = (anchor as? Anchor.Following)?.entity
        val shownTo = viewer.takeIf { node.perViewer }
        val resolver = placeholders?.let { registry ->
            when {
                shownTo != null && target != null -> registry.resolver(shownTo, target)
                shownTo != null -> registry.resolver(shownTo)
                target != null -> registry.resolver(target)
                else -> registry.resolver()
            }
        } ?: TagResolver.empty()
        return text.render(node, resolver)
    }
}

/** An animation of a [FakeScene]: it records the track and runs until closed; nothing moves. */
@SculkExperimental
public class FakeAnimation internal constructor(override val node: String, override val track: Track<Transform>) : SceneAnimation {
    @Volatile override var isRunning: Boolean = true
        private set

    override fun close() {
        isRunning = false
    }
}
