package studio.sculk.execution

import studio.sculk.annotation.SculkExperimental
import studio.sculk.annotation.SculkInternal
import java.util.concurrent.ConcurrentLinkedDeque
import java.util.concurrent.atomic.AtomicInteger

/**
 * The development thread checker (THREADING.md). When [enabled], [require] verifies that the calling
 * thread owns an execution context and, when it does not, records a [ThreadViolation] naming the
 * operation, the thread, the first plugin frame that made the call and the fix, then throws
 * [WrongContextException] with that sentence. When disabled, [require] is one field read.
 *
 * Ownership is the platform's own answer ([SculkExecutor.owns]). On Paper every game context is the main
 * thread, so the checker catches work done off it: from `withAsync`, a database callback or a
 * `CompletableFuture`. On Folia and Canvas it also catches work on the wrong region or entity.
 *
 * Thread-safe; the record keeps the newest [RECORDED] violations.
 */
@SculkExperimental
public class ThreadChecker(private val executor: SculkExecutor, public val enabled: Boolean) {
    private val recorded = ConcurrentLinkedDeque<ThreadViolation>()
    private val size = AtomicInteger()

    /** The newest violations, oldest first, for diagnostics and tests. */
    public val violations: List<ThreadViolation> get() = recorded.toList()

    /**
     * Throws [WrongContextException] when development checks are on and the calling thread does not
     * own [context]. [operation] says what was attempted, such as `set a block` or `open a menu`.
     */
    public fun require(context: ExecutionContext, operation: String) {
        if (!enabled || executor.owns(context)) return
        val violation = ThreadViolation(operation, context, Thread.currentThread().name, CallSites.caller())
        recorded.addLast(violation)
        if (size.incrementAndGet() > RECORDED) {
            recorded.pollFirst()
            size.decrementAndGet()
        }
        throw WrongContextException(operation, context.toString(), detail = violation.describe())
    }

    @SculkExperimental
    public companion object {
        /** How many violations [violations] keeps. */
        public const val RECORDED: Int = 100
    }
}

/**
 * One call that ran on a thread not owning what it needed. [callSite] is the first frame outside
 * Sculk, the JDK, Kotlin and the server, or null when the whole stack is library code.
 */
@SculkExperimental
public class ThreadViolation(
    public val operation: String,
    public val required: ExecutionContext,
    public val thread: String,
    public val callSite: StackTraceElement?,
) {
    /** How to run the operation where it belongs. */
    public val fix: String get() = when (required) {
        ExecutionContext.Global -> "Wrap it in withGlobal { }."
        ExecutionContext.Async -> "It blocks; move it into withAsync { } and come back with the result."
        ExecutionContext.Proxy -> "Run it from the proxy's executor, for example scope.launch { }."
        is ExecutionContext.Region -> "Wrap it in withRegion(${required.world}, ${required.chunkX}, ${required.chunkZ}) { }."
        is ExecutionContext.Entity -> "Wrap it in withEntity(entity) { }, the thread that owns ${required.entity.description}."
    }

    /** The full sentence a developer sees: what, where it was called, on which thread, and the fix. */
    public fun describe(): String {
        val site = callSite?.let { " at ${it.className}.${it.methodName}(${it.fileName}:${it.lineNumber})" }.orEmpty()
        return "$operation needs $required but was called$site on thread '$thread'. $fix"
    }

    override fun toString(): String = "ThreadViolation(${describe()})"
}

/** Finds the plugin frame behind a call into Sculk; relocation-safe, as Sculk's own package is read at runtime. Not API. */
@SculkInternal
@OptIn(SculkExperimental::class)
public object CallSites {
    private val sculkRoot: String = ThreadChecker::class.java.packageName.substringBeforeLast('.') + "."
    private val libraries =
        listOf("java.", "javax.", "jdk.", "sun.", "kotlin.", "kotlinx.", "org.bukkit.", "io.papermc.", "com.destroystokyo.")
    private val walker: StackWalker = StackWalker.getInstance()

    /** The first plugin frame on the calling thread's stack, or null when every frame is library code. */
    public fun caller(): StackTraceElement? = walker.walk { frames ->
        frames.map { it.toStackTraceElement() }.filter { isPluginCode(it.className) }.findFirst().orElse(null)
    }

    // Test plugins, examples and tests live under Sculk's package but are callers, not the library.
    internal fun isPluginCode(className: String): Boolean = when {
        libraries.any(className::startsWith) -> false
        !className.startsWith(sculkRoot) -> true
        else -> listOf(".itest.", ".example").any { it in className } || className.substringBefore('$').endsWith("Test")
    }
}
