package studio.sculk.scene

import org.bukkit.entity.Player
import studio.sculk.SculkFailure
import studio.sculk.SculkResult
import studio.sculk.annotation.SculkExperimental
import studio.sculk.effect.Track
import studio.sculk.execution.SculkScope
import studio.sculk.paper.PaperRuntime
import studio.sculk.paper.requireSameOption
import studio.sculk.paper.service
import studio.sculk.placeholder.PlaceholderRegistry
import studio.sculk.text.Text

/**
 * Shows [SceneSpec]s as display entities. Every scene it spawns ends when its scope
 * closes, and its entities are never saved with the world, so none outlives the plugin.
 *
 * Thread-safe: call it from any thread. Entities are only ever touched on the thread that owns
 * them, the main thread on Paper and the owning region on Folia and Canvas.
 */
@SculkExperimental
public interface Scenes {
    /** The scenes spawned here and not yet closed. */
    public val open: Collection<Scene>

    /**
     * Shows [spec] at [anchor] to [visibility] and returns at once. The entities appear on the next
     * tick of the region owning the anchor, or when its chunk next loads; nothing loads a chunk. An
     * interaction offset into another chunk appears with that chunk instead.
     *
     * Fails with [SculkFailure.UnsupportedCapability], showing nothing, when a node has per-viewer
     * text, [visibility] is everyone and these scenes were made without [ViewerTexts]: one entity
     * carries one text for all its viewers, and different text per viewer for everyone in range
     * needs packets.
     */
    public fun spawn(spec: SceneSpec, anchor: Anchor, visibility: Visibility = Visibility.Everyone): SculkResult<Scene>

    /**
     * Shows [spec] at [anchor] to [visibility] as the other [spawn] does, owned by [scope]: the scene
     * closes when [scope] does, at the latest, and stops being owned once it ends. Fails as the other
     * [spawn] does. Throws [IllegalStateException] when [scope] is already closed.
     */
    public fun spawn(spec: SceneSpec, anchor: Anchor, visibility: Visibility = Visibility.Everyone, scope: SculkScope): SculkResult<Scene>
}

/**
 * One spawned scene. Every member is thread-safe and returns at once; the change reaches the
 * entities on their own threads within a tick or two.
 */
@SculkExperimental
public interface Scene {
    /** The spec most recently asked for, which the entities show or are about to. */
    public val spec: SceneSpec

    /** Where the scene stands now. */
    public val anchor: Anchor

    /** Who the scene was spawned for, with later shows and hides of chosen players applied. */
    public val visibility: Visibility

    /** False once [close] ran, the scope closed or a followed entity left the world. */
    public val isOpen: Boolean

    /**
     * Whether every node of the current spec exists in the world: false until the chunk each stands
     * in is loaded and its region has spawned it, and again while a chunk unload has removed any.
     */
    public val isSpawned: Boolean

    /**
     * Shows [spec] instead, changing only what differs, by node id: a changed transform slides over
     * its node's `interpolationTicks`, changed text is sent alone, a node whose kind changed is
     * replaced, and nodes no longer in [spec] are removed. Fails as [Scenes.spawn] does. Does nothing
     * once the scene is closed.
     */
    public fun update(spec: SceneSpec): SculkResult<Unit>

    /**
     * Moves the scene to [anchor]. A short move glides over the spec's `teleportTicks`; a move to
     * another world or further than [JUMP_BLOCKS] spawns the displays afresh where they arrive.
     */
    public fun move(anchor: Anchor)

    /** Lets [player] see the scene: adds them to the chosen players, or stops hiding it from them. */
    public fun show(player: Player)

    /** Hides the scene from [player]: removes them from the chosen players, or hides it from them alone. */
    public fun hide(player: Player)

    /** Whether the scene is meant to be shown to [player], whether or not they are in range. */
    public fun isShownTo(player: Player): Boolean

    /** Renders every text again, for values that changed without a placeholder signalling it. */
    public fun refresh()

    /**
     * Renders text node [node] again, alone, for a value that changed without a placeholder signalling it; nothing
     * is sent when it renders as before. Throws [IllegalArgumentException] when the current spec has no text node [node].
     */
    public fun refresh(node: String)

    /**
     * Calls [handler] when a player hits or uses interaction node [node], on that player's thread,
     * where the player may be touched; it replaces an earlier handler of that node and lasts as long
     * as the scene. A click is reported once even when the client sends both halves of a right click.
     * Throws [IllegalArgumentException] when the current spec has no interaction node [node].
     */
    public fun onClick(node: String, handler: (SceneClick) -> Unit)

    /**
     * Drives node [node]'s transform with [track] from the next tick until the animation is closed,
     * replacing any animation of that node. The client interpolates between the points sent: a
     * linear segment of a track blended by [Transform.INTERPOLATOR] is one write, anything else one
     * every [stepTicks]. Throws [IllegalArgumentException] when the current spec has no display node
     * [node] or [stepTicks] is below 1; once the scene is closed it returns an animation that is not running.
     */
    public fun animate(node: String, track: Track<Transform>, stepTicks: Int = DEFAULT_STEP_TICKS): SceneAnimation

    /** Removes the scene's entities and ends it. Closing twice does nothing. */
    public fun close()

    @SculkExperimental
    public companion object {
        /** How far a scene moves in one step before it is spawned afresh rather than glided. */
        public const val JUMP_BLOCKS: Double = 16.0

        /** How often an animation writes a curved segment: every other tick, which the client smooths. */
        public const val DEFAULT_STEP_TICKS: Int = 2
    }
}

/**
 * The [Scenes] of [runtime]'s plugin over Paper's display entities, on Paper, Folia and Canvas: made
 * on the first call, the same instance on every later one, and closed with the runtime, which removes
 * every scene. A later call naming a different option throws [IllegalStateException]. Templates render
 * with [text]'s
 * theme and [placeholders]: shared text with global placeholders, or the followed entity's own
 * when it is a player; per-viewer text for each viewer, and for the pair when following a player.
 * A text redraws when a placeholder it used signals a change, and only when its output differs.
 * With [texts], per-viewer text for everyone is one shared entity whose text [texts] draws per viewer.
 */
@SculkExperimental
public fun Scenes(
    runtime: PaperRuntime,
    placeholders: PlaceholderRegistry? = null,
    text: Text? = null,
    texts: ViewerTexts? = null,
): Scenes {
    val scenes = runtime.service(PaperScenes::class) {
        PaperScenes(runtime.plugin, runtime.ownerTasks, runtime.scope, placeholders, text ?: Text.DEFAULT, texts, runtime.clock)
    }
    requireSameOption("Scenes", "placeholders", placeholders, scenes.placeholders)
    requireSameOption("Scenes", "text", text, scenes.text)
    requireSameOption("Scenes", "texts", texts, scenes.texts)
    return scenes
}
