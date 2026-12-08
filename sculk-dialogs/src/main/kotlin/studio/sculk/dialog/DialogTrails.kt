package studio.sculk.dialog

import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

/**
 * Each player's way back through dialogs reached by show buttons: the dialogs behind the one they see,
 * newest last. A trail belongs to one showing; a dialog shown any other way, a close, a quit or the
 * plugin disabling starts it again, so a back button never returns to a step the player left by
 * another route. Shared by every [Dialogs] of the plugin, as [DialogShowings] is.
 */
internal class DialogTrails {
    /** How to show one dialog of a trail again, with the values it was shown with. */
    fun interface Step {
        fun show(from: DialogShowings.Showing?)
    }

    private class Trail(var showing: DialogShowings.Showing, var current: Step) {
        val behind = ArrayDeque<Step>()
    }

    private val trails = ConcurrentHashMap<UUID, Trail>()

    /**
     * Records that [showing] shows [step] to its player. When [from] is the showing the trail is at, a show
     * button moved forward and the dialog it left goes behind; when [back] is set, a back button arrived
     * here and the trail keeps what is behind; otherwise the trail starts again.
     */
    fun shown(showing: DialogShowings.Showing, step: Step, from: DialogShowings.Showing?, back: Boolean = false) {
        trails.compute(showing.player) { _, trail ->
            when {
                trail != null && from != null && trail.showing === from -> trail.apply {
                    if (!back) {
                        behind.addLast(current)
                        if (behind.size > MAX_DEPTH) behind.removeFirst()
                    }
                    this.showing = showing
                    current = step
                }

                else -> Trail(showing, step)
            }
        }
    }

    /**
     * The step behind [from], taken off the trail, when [from] is the showing the trail is at; null when
     * it is not, as after any other dialog, or when nothing is behind.
     */
    fun back(from: DialogShowings.Showing): Step? {
        var step: Step? = null
        trails.computeIfPresent(from.player) { _, trail ->
            if (trail.showing === from) step = trail.behind.removeLastOrNull()
            trail
        }
        return step
    }

    /** Forgets [player]'s trail, when their dialog closed or they left. */
    fun forget(player: UUID) {
        trails.remove(player)
    }

    /** Forgets every trail, when the plugin disables. */
    fun clear() {
        trails.clear()
    }

    /** How many dialogs a trail keeps behind the current one; older steps are dropped. */
    companion object {
        const val MAX_DEPTH: Int = 16
    }
}
