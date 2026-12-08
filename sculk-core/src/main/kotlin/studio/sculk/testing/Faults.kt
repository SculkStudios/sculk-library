package studio.sculk.testing

import studio.sculk.SculkFailure
import studio.sculk.annotation.SculkExperimental
import studio.sculk.annotation.SculkInternal

/**
 * Faults a fake is told to inject into its next operations, so a test can see what the code under
 * test does when a database, a network or Discord fails. Every fake that takes faults has one, as its
 * `faults`, and documents its operation names and what each kind means for it.
 *
 * Each call plans the next [times] operations whose name contains [matching] (every operation when
 * null). Plans are used in the order given; an operation takes the first plan that matches it and
 * that its kind applies to, and a plan used [times] times is gone. A fake throws
 * [IllegalArgumentException] for a kind it cannot model, with the reason, rather than pretend.
 * Thread-safe.
 */
@SculkExperimental
public class Faults @SculkInternal constructor(private val owner: String, private val unsupported: Map<Kind, String>) {
    /** What an injected fault does. */
    @SculkExperimental
    public enum class Kind {
        /** The operation fails with a given failure, having done nothing. */
        FAIL,

        /** The operation takes longer than its caller waits: the caller's timeout reports it. */
        TIME_OUT,

        /** The operation is lost on the way: the caller is told it went, but it never arrives or its answer never returns. */
        DROP,
    }

    /** A fault an operation took; [failure] is set for [Kind.FAIL]. */
    @SculkInternal
    public class Fault(public val kind: Kind, public val failure: SculkFailure?)

    private class Plan(val kind: Kind, val failure: SculkFailure?, var left: Int, val matching: String?)

    private val plans = ArrayList<Plan>()

    /** The next [times] operations matching [matching] fail with [failure]. */
    public fun failNext(failure: SculkFailure, times: Int = 1, matching: String? = null): Unit = plan(Kind.FAIL, failure, times, matching)

    /** The next [times] operations matching [matching] take longer than their caller waits. */
    public fun timeOutNext(times: Int = 1, matching: String? = null): Unit = plan(Kind.TIME_OUT, null, times, matching)

    /** The next [times] operations matching [matching] are lost on the way. */
    public fun dropNext(times: Int = 1, matching: String? = null): Unit = plan(Kind.DROP, null, times, matching)

    /** Forgets every plan not used yet. */
    public fun clear(): Unit = synchronized(plans) { plans.clear() }

    /** How many planned faults are not used yet. */
    public val pending: Int get() = synchronized(plans) { plans.sumOf { it.left } }

    /** The fault the operation named [operation] takes, of a kind in [kinds], or null to run it normally. */
    @SculkInternal
    public fun take(operation: String, kinds: Set<Kind>): Fault? = synchronized(plans) {
        val plan = plans.firstOrNull { it.kind in kinds && (it.matching == null || it.matching in operation) } ?: return null
        if (--plan.left == 0) plans.remove(plan)
        Fault(plan.kind, plan.failure)
    }

    private fun plan(kind: Kind, failure: SculkFailure?, times: Int, matching: String?) {
        unsupported[kind]?.let { reason -> throw IllegalArgumentException("$owner cannot inject ${kind.name.lowercase()}: $reason.") }
        require(times >= 1) { "A fault applies to at least one operation, not $times." }
        synchronized(plans) { plans += Plan(kind, failure, times, matching) }
    }

    override fun toString(): String = "Faults($owner, $pending pending)"
}
