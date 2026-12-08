package studio.sculk.http

import studio.sculk.annotation.SculkInternal
import java.io.IOException
import java.net.http.HttpResponse
import java.nio.ByteBuffer
import java.util.concurrent.CompletableFuture
import java.util.concurrent.CompletionStage
import java.util.concurrent.Flow

/** A response body larger than the reader allows; nothing past [limit] bytes was kept. */
@SculkInternal
public class BodyTooLargeException(public val limit: Long) : IOException("The response body is larger than $limit bytes.")

/**
 * Response bodies read whole into memory, but never past a cap: a mistyped or hostile server cannot
 * make a plugin buffer an unbounded body. The read stops, and the connection is released, as soon as
 * the cap is passed or a `Content-Length` announces more.
 */
@SculkInternal
public object BoundedBody {
    /** A handler reading at most [maxBytes]; a longer body fails the response with [BodyTooLargeException]. */
    public fun bytes(maxBytes: Long): HttpResponse.BodyHandler<ByteArray> {
        require(maxBytes in 0..MAX_ARRAY) { "maxBytes is between 0 and $MAX_ARRAY, not $maxBytes." }
        return HttpResponse.BodyHandler { info ->
            val announced = info.headers().firstValueAsLong("Content-Length")
            if (announced.isPresent && announced.asLong > maxBytes) Refused(maxBytes) else Collecting(maxBytes)
        }
    }

    /** As [bytes], decoded as UTF-8. */
    public fun text(maxBytes: Long): HttpResponse.BodyHandler<String> = HttpResponse.BodyHandler { info ->
        HttpResponse.BodySubscribers.mapping(bytes(maxBytes).apply(info)) { String(it, Charsets.UTF_8) }
    }

    private const val MAX_ARRAY: Long = Int.MAX_VALUE - 8L

    private class Refused(private val limit: Long) : HttpResponse.BodySubscriber<ByteArray> {
        private val result = CompletableFuture<ByteArray>().apply { completeExceptionally(BodyTooLargeException(limit)) }

        override fun getBody(): CompletionStage<ByteArray> = result

        override fun onSubscribe(subscription: Flow.Subscription) = subscription.cancel()

        override fun onNext(item: List<ByteBuffer>) = Unit

        override fun onError(throwable: Throwable) = Unit

        override fun onComplete() = Unit
    }

    // The client calls these serially (Flow's rule), so the buffer needs no lock.
    private class Collecting(private val limit: Long) : HttpResponse.BodySubscriber<ByteArray> {
        private val result = CompletableFuture<ByteArray>()
        private val parts = ArrayList<ByteArray>()
        private var size = 0L
        private var subscription: Flow.Subscription? = null

        override fun getBody(): CompletionStage<ByteArray> = result

        override fun onSubscribe(subscription: Flow.Subscription) {
            this.subscription = subscription
            subscription.request(Long.MAX_VALUE)
        }

        override fun onNext(item: List<ByteBuffer>) {
            if (result.isDone) return
            for (buffer in item) {
                size += buffer.remaining()
                if (size > limit) {
                    subscription?.cancel()
                    parts.clear()
                    result.completeExceptionally(BodyTooLargeException(limit))
                    return
                }
                parts += ByteArray(buffer.remaining()).also(buffer::get)
            }
        }

        override fun onError(throwable: Throwable) {
            result.completeExceptionally(throwable)
        }

        override fun onComplete() {
            if (result.isDone) return
            val out = ByteArray(size.toInt())
            var at = 0
            for (part in parts) {
                part.copyInto(out, at)
                at += part.size
            }
            result.complete(out)
        }
    }
}
