package studio.sculk.command

import studio.sculk.annotation.SculkStable
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.reflect.KClass

/**
 * Answers an exception of [type] that a command body or its middleware threw, in place of the
 * generic internal-error message: the handler replies, or fails with a message of its own.
 */
@SculkStable
public class ErrorHandler<E : Exception> internal constructor(
    public val type: KClass<E>,
    private val handle: suspend CommandContext.(E) -> Unit,
) {
    internal fun handles(error: Exception): Boolean = type.java.isInstance(error)

    internal suspend fun handle(context: CommandContext, error: Exception) {
        context.handle(type.java.cast(error))
    }

    override fun toString(): String = "ErrorHandler(${type.java.simpleName})"
}

/**
 * A registry's error handlers, which answer exceptions no command declared a handler for. The
 * first one added for a matching type wins. Thread-safe.
 */
@SculkStable
public class CommandErrors {
    private val handlers = CopyOnWriteArrayList<ErrorHandler<*>>()

    /** The handlers, in the order they were added. */
    public val all: List<ErrorHandler<*>> get() = handlers.toList()

    /** Answers exceptions of [type] in every command of this registry that has no handler of its own for them. */
    public fun <E : Exception> on(type: KClass<E>, handler: suspend CommandContext.(E) -> Unit) {
        handlers += ErrorHandler(type, handler)
    }

    /** Answers exceptions of [E]; see [on]. */
    public inline fun <reified E : Exception> on(noinline handler: suspend CommandContext.(E) -> Unit) {
        on(E::class, handler)
    }
}
