@file:OptIn(SculkExperimental::class)

package studio.sculk.testkit

import net.kyori.adventure.audience.Audience
import net.kyori.adventure.text.event.ClickEvent
import studio.sculk.ResourceScope
import studio.sculk.annotation.SculkExperimental
import studio.sculk.text.CallbackClick
import studio.sculk.text.CallbackOptions
import studio.sculk.text.CallbackRegistry
import studio.sculk.text.ClickCallbacks
import studio.sculk.text.ClickContext
import studio.sculk.text.ClickOutcome
import studio.sculk.text.TextAction

/**
 * [ClickCallbacks] for tests: [press] stands in for a player clicking, and refuses exactly the presses
 * the server refuses (another player's click, a missing permission, an expired, used or closed
 * callback), because both share one registry. Time comes from [clock].
 *
 * It has no client, so it cannot know whether the player was ever shown the click; and it runs an
 * accepted callback at once on the calling thread, where a server runs it on the player's thread.
 * Pressing anything but a callback click throws, as no server routes one. Thread-safe.
 */
@SculkExperimental
public class FakeClickCallbacks(
    private val clock: FakeClock = FakeClock(),
    override val scope: ResourceScope = ResourceScope.root("fake-click-callbacks"),
) : ClickCallbacks {
    private val registry = CallbackRegistry({ clock.monotonicNanos() }) { id, _ -> ClickEvent.runCommand("/fake-callback $id") }

    override fun register(options: CallbackOptions, scope: ResourceScope, action: (ClickContext) -> Unit): CallbackClick =
        registry.create(scope, options, action)

    /** Presses [action] as [player] holding [permissions]; an accepted press runs before this returns. */
    public fun press(
        action: TextAction,
        player: java.util.UUID,
        audience: Audience = Audience.empty(),
        permissions: Set<String> = emptySet(),
    ): ClickOutcome {
        require(action.kind == TextAction.Kind.CALLBACK) {
            "Only callback clicks reach the server; ${action.kind} is handled by the client."
        }
        return registry.press(action.value, player, audience, permissions::contains) { it() }
    }

    /** How many callbacks are live, expired ones not yet purged included. */
    public val live: Int get() = registry.size
}
