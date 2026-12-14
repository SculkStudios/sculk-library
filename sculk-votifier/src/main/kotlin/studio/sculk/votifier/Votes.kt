package studio.sculk.votifier

import studio.sculk.SculkHandle
import studio.sculk.annotation.SculkExperimental
import studio.sculk.execution.SculkScope

/**
 * Votes from server lists as the Votifier plugin on this server or proxy receives them, or as this
 * plugin's own [VoteReceiver] does. Get the first with `votes(runtime)` from `sculk-votifier-paper` or
 * `sculk-votifier-velocity`, the second with `voteReceiver(runtime, settings)` or [VoteReceiver.open];
 * test with `studio.sculk.votifier.testing.FakeVotes`.
 *
 * The handler kinds are those of `sculk-events`: [listen] runs on the thread the Votifier plugin
 * delivers the vote on and must return quickly; [observe] starts a suspending handler after every
 * listener, for rewards that save or wait. Where each runs is stated by the function that returns
 * this. A handler that throws is reported and never stops the others.
 *
 * A vote reaches the handlers registered when it arrives, once. Nothing is kept: a vote for a player
 * who is offline, or one that arrives while the plugin is disabled, is the plugin's to store.
 */
@SculkExperimental
public interface Votes {
    /** The scope handlers belong to when none is given: the plugin's. */
    public val scope: SculkScope

    /**
     * Runs [handler] for each vote, on the thread delivering it, until the handle or [scope] closes.
     * Registering in a closed scope throws.
     */
    public fun listen(scope: SculkScope = this.scope, handler: (Vote) -> Unit): SculkHandle

    /**
     * Starts [handler] in [scope] for each vote, after every [listen] handler has run, until the
     * handle or [scope] closes. Registering in a closed scope throws.
     */
    public fun observe(scope: SculkScope = this.scope, handler: suspend (Vote) -> Unit): SculkHandle
}
