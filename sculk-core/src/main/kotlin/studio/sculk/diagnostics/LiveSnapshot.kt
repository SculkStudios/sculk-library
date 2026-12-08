package studio.sculk.diagnostics

import studio.sculk.annotation.SculkExperimental

/**
 * A scope at one instant: what it still owns, how many of its coroutines are running and its child
 * scopes. [resources] counts owned resources other than child scopes. A snapshot is a copy; it never
 * changes after it is taken.
 */
@SculkExperimental
public class ScopeSnapshot(
    public val name: String,
    public val closed: Boolean,
    public val resources: Int,
    public val coroutines: Int,
    public val children: List<ScopeSnapshot>,
) {
    /** This scope and every scope below it, parents first. */
    public fun all(): List<ScopeSnapshot> = listOf(this) + children.flatMap(ScopeSnapshot::all)

    override fun toString(): String = "$name${if (closed) " (closed)" else ""}: $resources resources, $coroutines coroutines"
}

/** A task scheduled and not yet finished: its context, whether it repeats and, in development mode, where it was scheduled. */
@SculkExperimental
public class TaskSnapshot(public val context: String, public val repeating: Boolean, public val scheduledAt: StackTraceElement?) {
    override fun toString(): String = "${if (repeating) "repeating" else "once"} in $context${scheduledAt.suffix()}"
}

/** A registered event handler: the event, the handler kind and priority and, in development mode, where it was registered. */
@SculkExperimental
public class HandlerSnapshot(
    public val event: String,
    public val kind: String,
    public val priority: String,
    public val registeredAt: StackTraceElement?,
) {
    override fun toString(): String = "$kind $event at $priority${registeredAt.suffix()}"
}

/**
 * What a runtime has alive at one instant, for `/<plugin> doctor live`, a debug command or a leak
 * test: its scopes, its pending tasks, its event handlers and the development thread checker's
 * recent violations.
 */
@SculkExperimental
public class RuntimeSnapshot(
    public val scopes: ScopeSnapshot,
    public val tasks: List<TaskSnapshot>,
    public val handlers: List<HandlerSnapshot>,
    public val violations: List<String>,
) {
    /** Lines for a chat message or a log: totals first, then each scope, task, handler and violation. */
    public fun describe(): List<String> = buildList {
        val scopes = scopes.all()
        add(
            "${scopes.count { !it.closed }} scopes, ${scopes.sumOf { it.coroutines }} coroutines, ${tasks.size} tasks, " +
                "${handlers.size} handlers, ${violations.size} thread violations",
        )
        describe(this@RuntimeSnapshot.scopes, 0)
        tasks.forEach { add("task: $it") }
        handlers.forEach { add("handler: $it") }
        violations.forEach { add("violation: $it") }
    }

    private fun MutableList<String>.describe(scope: ScopeSnapshot, depth: Int) {
        add("${"  ".repeat(depth)}scope $scope")
        scope.children.forEach { describe(it, depth + 1) }
    }

    override fun toString(): String = describe().first()
}

private fun StackTraceElement?.suffix(): String = this?.let {
    " from ${it.className}.${it.methodName}(${it.fileName}:${it.lineNumber})"
}.orEmpty()
