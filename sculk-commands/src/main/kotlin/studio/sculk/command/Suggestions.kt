package studio.sculk.command

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.future.asCompletableFuture
import kotlinx.coroutines.withTimeoutOrNull
import net.kyori.adventure.text.Component
import studio.sculk.annotation.SculkInternal
import studio.sculk.annotation.SculkStable
import studio.sculk.text.Text
import java.util.concurrent.CompletableFuture
import java.util.concurrent.CompletionException
import java.util.concurrent.ConcurrentHashMap
import kotlin.coroutines.CoroutineContext
import kotlin.coroutines.cancellation.CancellationException
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds

/** One completion offered while the sender types, with a [tooltip] the client shows when it is highlighted. */
@SculkStable
public class Suggestion(public val text: String, public val tooltip: Component? = null) {
    override fun equals(other: Any?): Boolean = other is Suggestion && other.text == text && other.tooltip == tooltip

    override fun hashCode(): Int = 31 * text.hashCode() + (tooltip?.hashCode() ?: 0)

    override fun toString(): String = if (tooltip == null) text else "$text ($tooltip)"
}

/**
 * The completions for one argument, collected while the sender types it. A value that does not
 * start with [partial], ignoring case, is dropped, so a provider may offer everything it knows and
 * the sender sees only what fits; a value offered twice keeps its first tooltip.
 */
@SculkStable
public class Suggestions internal constructor(
    /** Who is typing. */
    public val source: CommandSource,
    /** This argument's text typed so far; empty when the sender has only typed the space before it. */
    public val partial: String,
    /** Everything typed, without the leading slash. */
    public val input: String,
    internal val text: Text,
) {
    private val entries = LinkedHashMap<String, Suggestion>()

    /** Offers [value], with [tooltip] beside it. */
    public fun add(value: String, tooltip: Component? = null) {
        if (value.startsWith(partial, ignoreCase = true)) entries.putIfAbsent(value, Suggestion(value, tooltip))
    }

    /** Offers [value] with a tooltip rendered from [tooltip] with the registry's theme; [values] never parse as markup. */
    public fun add(value: String, tooltip: String, vararg values: Pair<String, Any?>) {
        if (value.startsWith(partial, ignoreCase = true)) entries.putIfAbsent(value, Suggestion(value, text.render(tooltip, *values)))
    }

    /** Offers every one of [values], without tooltips. */
    public fun addAll(values: Iterable<String>) {
        values.forEach { add(it) }
    }

    /** Suggestions for a value inside this argument, such as a flag's, whose text starts at [partial]. */
    internal fun nested(partial: String): Suggestions = Suggestions(source, partial, input, text)

    /** What has been offered so far, in the order it was offered. */
    public val offered: List<Suggestion> get() = entries.values.toList()

    @SculkStable
    public companion object {
        /** Suggestions a platform collects for [source] while it types [partial] as the last argument of [input]. */
        @SculkInternal
        public fun of(source: CommandSource, partial: String, input: String, text: Text): Suggestions =
            Suggestions(source, partial, input, text)
    }
}

/**
 * Completes an argument from what only the server knows: homes, warps, offline players. It may
 * suspend, for a database or a network call; each platform runs it on Async, drops it when the same
 * sender asks again before it answered, and stops waiting for it after a few seconds.
 */
@SculkStable
public fun interface SuggestionProvider {
    /** Adds completions to [suggestions]. Runs on Async, so it may suspend for I/O but must not touch the world. */
    public suspend fun suggest(suggestions: Suggestions)
}

/**
 * Runs suggestion providers for a platform: each request in [scope] on [context], at most one at a
 * time per sender, since a sender who typed further no longer reads the older answer. A request that
 * is superseded or outlives [timeout] answers with nothing, so the client never waits on it; one that
 * throws answers with nothing and hands the error to [onFailure].
 */
@SculkInternal
public class SuggestionRunner(
    private val scope: CoroutineScope,
    private val context: CoroutineContext,
    private val timeout: Duration = 5.seconds,
    private val onFailure: (Throwable) -> Unit = {},
) {
    private val running = ConcurrentHashMap<String, Job>()

    /** Senders with a request still running. */
    internal val pending: Int get() = running.size

    /** Completes [suggestions] with [provider] and answers what it offered. */
    public fun run(provider: SuggestionProvider, suggestions: Suggestions): CompletableFuture<List<Suggestion>> {
        val key = senderKey(suggestions.source)
        val request = scope.async(context, start = CoroutineStart.LAZY) {
            withTimeoutOrNull(timeout) { provider.suggest(suggestions) }
            suggestions.offered
        }
        // Registered before it starts, so a request that finishes at once never leaves its entry behind.
        running.put(key, request)?.cancel()
        request.start()
        return request.asCompletableFuture().handle { offered, error ->
            running.remove(key, request)
            if (error != null && error.rootCause() !is CancellationException) onFailure(error.rootCause())
            offered.orEmpty()
        }
    }

    private fun Throwable.rootCause(): Throwable = if (this is CompletionException) cause ?: this else this
}
