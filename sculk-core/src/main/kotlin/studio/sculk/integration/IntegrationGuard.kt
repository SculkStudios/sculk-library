package studio.sculk.integration

import studio.sculk.FailureReporter
import studio.sculk.SculkFailure
import studio.sculk.SculkFailureException
import studio.sculk.SculkResult
import java.lang.reflect.InvocationHandler
import java.lang.reflect.InvocationTargetException
import java.lang.reflect.Method
import java.lang.reflect.ParameterizedType
import java.lang.reflect.Proxy
import java.lang.reflect.Type
import java.lang.reflect.WildcardType
import java.util.concurrent.atomic.AtomicReference
import kotlin.coroutines.Continuation
import kotlin.coroutines.CoroutineContext
import kotlin.coroutines.intrinsics.COROUTINE_SUSPENDED

/**
 * Stands between a loaded adapter and its callers, so an upstream that changes under a running server
 * (a plugin reloaded or replaced at runtime, a method reached only on a rare path) is a typed failure
 * rather than a [LinkageError] thrown into the caller. The first one disables the adapter for good and
 * is reported once; every later call fails at once without reaching it.
 *
 * A method returning [SculkResult], suspending or not, returns the [SculkFailure.IncompatibleIntegration];
 * any other method throws it as [SculkFailureException]. Interfaces from the adapter's own package that
 * a method returns, bare or in a success, are guarded the same way, since they call upstream too.
 */
internal class IntegrationGuard(
    private val integration: String,
    private val version: () -> String?,
    private val onBroken: FailureReporter,
    private val packageName: String,
) {
    private val broken = AtomicReference<SculkFailure.IncompatibleIntegration?>()

    fun <T : Any> wrap(type: Class<T>, target: T): T = type.cast(Proxy.newProxyInstance(type.classLoader, arrayOf(type), Handler(target)))

    private fun broke(error: LinkageError): SculkFailure.IncompatibleIntegration {
        val failure = SculkFailure.IncompatibleIntegration(integration, version(), error)
        if (broken.compareAndSet(null, failure)) onBroken.report(failure)
        return checkNotNull(broken.get())
    }

    // A value the adapter returned goes back to it as itself, so the adapter recognises its own objects.
    private fun unwrap(value: Any?): Any? = if (value != null && Proxy.isProxyClass(value.javaClass)) {
        (Proxy.getInvocationHandler(value) as? Handler)?.target ?: value
    } else {
        value
    }

    private inner class Handler(val target: Any) : InvocationHandler {
        override fun invoke(proxy: Any, method: Method, arguments: Array<out Any?>?): Any? {
            val args = arguments ?: NO_ARGUMENTS
            when (method.name) {
                "equals" -> if (args.size == 1 && method.parameterTypes[0] == Any::class.java) return proxy === args[0]
                "hashCode" -> if (args.isEmpty()) return System.identityHashCode(proxy)
                "toString" -> if (args.isEmpty()) return "$integration adapter"
            }
            val shape = shapeOf(method)
            broken.get()?.let { return shape.fail(it) }
            val completion = if (shape.suspending) args.last() else null
            val passed: Array<Any?> = Array(args.size) { unwrap(args[it]) }
            if (completion != null) passed[passed.lastIndex] = Resumed(shape, completion.asContinuation())
            val returned = try {
                method.invoke(target, *passed)
            } catch (thrown: InvocationTargetException) {
                val cause = thrown.cause ?: thrown
                if (cause is LinkageError) return shape.fail(broke(cause))
                throw cause
            }
            return if (returned === COROUTINE_SUSPENDED) returned else shape.guard(returned)
        }
    }

    // Maps a suspending method's eventual outcome the way a direct return is mapped.
    private inner class Resumed(private val shape: Shape, private val completion: Continuation<Any?>) : Continuation<Any?> {
        override val context: CoroutineContext get() = completion.context

        override fun resumeWith(result: Result<Any?>) {
            val error = result.exceptionOrNull()
            val mapped = when {
                error is LinkageError -> runCatching { shape.fail(broke(error)) }
                error != null -> result
                else -> Result.success(shape.guard(result.getOrNull()))
            }
            completion.resumeWith(mapped)
        }
    }

    private inner class Shape(val suspending: Boolean, private val returnsResult: Boolean, private val guarded: Class<*>?) {
        fun fail(failure: SculkFailure.IncompatibleIntegration): Any = if (returnsResult) failure else throw SculkFailureException(failure)

        fun guard(value: Any?): Any? {
            if (guarded == null || value == null) return value
            if (!returnsResult) return wrapAny(value)
            val success = value as? SculkResult.Success<*> ?: return value
            return success.value?.let { SculkResult.success(wrapAny(it)) } ?: success
        }

        private fun wrapAny(value: Any): Any =
            if (Proxy.isProxyClass(value.javaClass)) value else wrapUnchecked(checkNotNull(guarded), value)
    }

    private fun <T : Any> wrapUnchecked(type: Class<T>, value: Any): T = wrap(type, type.cast(value))

    private fun shapeOf(method: Method): Shape {
        val parameters = method.genericParameterTypes
        val continuation = parameters.lastOrNull()?.takeIf { raw(it) == Continuation::class.java }
        val logical = if (continuation != null) argument(continuation) else method.genericReturnType
        val returnsResult = logical != null && raw(logical) == SculkResult::class.java
        val value = if (logical != null && returnsResult) argument(logical) else logical
        // A sealed interface cannot be proxied; its permitted classes are the adapter's own values.
        val guarded = value?.let(::raw)?.takeIf { it.isInterface && !it.isSealed && it.packageName == packageName }
        return Shape(continuation != null, returnsResult, guarded)
    }

    private companion object {
        val NO_ARGUMENTS = emptyArray<Any?>()

        fun raw(type: Type): Class<*>? = when (type) {
            is Class<*> -> type
            is ParameterizedType -> type.rawType as? Class<*>
            is WildcardType -> (type.lowerBounds.firstOrNull() ?: type.upperBounds.firstOrNull())?.let(::raw)
            else -> null
        }

        fun argument(type: Type): Type? {
            val bound = if (type is WildcardType) type.lowerBounds.firstOrNull() ?: type.upperBounds.firstOrNull() else type
            return (bound as? ParameterizedType)?.actualTypeArguments?.firstOrNull()
        }

        // Only called on the continuation argument of a suspending interface method.
        @Suppress("UNCHECKED_CAST")
        fun Any?.asContinuation(): Continuation<Any?> = this as Continuation<Any?>
    }
}
