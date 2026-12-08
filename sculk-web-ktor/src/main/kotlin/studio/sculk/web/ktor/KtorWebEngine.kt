package studio.sculk.web.ktor

import io.ktor.http.ContentType
import io.ktor.http.HttpStatusCode
import io.ktor.http.content.OutgoingContent
import io.ktor.server.application.ApplicationCall
import io.ktor.server.application.ApplicationCallPipeline
import io.ktor.server.application.call
import io.ktor.server.cio.CIO
import io.ktor.server.engine.EmbeddedServer
import io.ktor.server.engine.applicationEnvironment
import io.ktor.server.engine.connector
import io.ktor.server.engine.embeddedServer
import io.ktor.server.http.content.LocalPathContent
import io.ktor.server.request.httpMethod
import io.ktor.server.request.receiveChannel
import io.ktor.server.request.uri
import io.ktor.server.response.respond
import io.ktor.utils.io.ByteWriteChannel
import io.ktor.utils.io.readAvailable
import io.ktor.utils.io.writeFully
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import studio.sculk.SculkFailure
import studio.sculk.SculkResult
import studio.sculk.annotation.SculkExperimental
import studio.sculk.web.IncomingRequest
import studio.sculk.web.RunningEngine
import studio.sculk.web.WebBody
import studio.sculk.web.WebBodySource
import studio.sculk.web.WebDispatcher
import studio.sculk.web.WebEngine
import studio.sculk.web.WebFailure
import studio.sculk.web.WebHeaders
import studio.sculk.web.WebResponse
import studio.sculk.web.WebSettings
import java.io.ByteArrayOutputStream
import java.net.BindException
import kotlin.coroutines.cancellation.CancellationException
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds

/**
 * The [WebEngine] on Ktor's CIO server: pure Kotlin, no Netty, so it cannot clash with the server's
 * own Netty. Ktor is `compileOnly`; a Paper plugin lists `io.ktor:ktor-server-cio` under `libraries`
 * in its plugin.yml, and never shades it (ADR-0042).
 *
 * Only the engine is used: no Ktor plugins are installed, and every request goes to the
 * [WebDispatcher]. Stopping waits at most [stopTimeout] for open requests.
 */
@SculkExperimental
public class KtorWebEngine(public val stopTimeout: Duration = DEFAULT_STOP_TIMEOUT) : WebEngine {
    init {
        require(stopTimeout >= Duration.ZERO && stopTimeout <= MAX_STOP_TIMEOUT) {
            "stopTimeout is between 0 and $MAX_STOP_TIMEOUT, not $stopTimeout."
        }
    }

    override val name: String get() = "Ktor CIO"

    override suspend fun start(settings: WebSettings, dispatcher: WebDispatcher): SculkResult<RunningEngine> = withContext(Dispatchers.IO) {
        bind(settings, dispatcher)
    }

    private suspend fun bind(settings: WebSettings, dispatcher: WebDispatcher): SculkResult<RunningEngine> {
        val environment = applicationEnvironment {
            classLoader = KtorWebEngine::class.java.classLoader
        }
        val server = embeddedServer(CIO, environment, configure = {
            connector {
                host = settings.host
                port = settings.port
            }
            connectionIdleTimeoutSeconds = settings.limits.idleTimeout.inWholeSeconds.toInt()
            shutdownGracePeriod = 0
            shutdownTimeout = stopTimeout.inWholeMilliseconds
        }) {
            intercept(ApplicationCallPipeline.Call) {
                respond(call, dispatcher)
                finish()
            }
        }
        try {
            server.startSuspend(wait = false)
        } catch (cancelled: CancellationException) {
            stopQuietly(server)
            throw cancelled
        } catch (error: Exception) {
            stopQuietly(server)
            return bindFailure(settings, error)
        }
        val port = server.engine.resolvedConnectors().firstOrNull()?.port
        if (port == null) {
            stopQuietly(server)
            return SculkFailure.OperationFailed("start $name", IllegalStateException("The engine bound no connector."))
        }
        return SculkResult.success(Running(server, port))
    }

    private fun bindFailure(settings: WebSettings, error: Exception): SculkFailure {
        val bind = generateSequence<Throwable>(error) { it.cause }.firstOrNull { it is BindException }
        return when {
            bind == null -> WebFailure.CannotBind(settings.host, settings.port, error)
            bind.message.orEmpty().contains("in use", ignoreCase = true) -> WebFailure.PortInUse(settings.host, settings.port, bind)
            else -> WebFailure.CannotBind(settings.host, settings.port, bind)
        }
    }

    private suspend fun respond(call: ApplicationCall, dispatcher: WebDispatcher) {
        val request = call.request
        val headers = request.headers.entries().flatMap { (name, values) -> values.map { name to it } }
        val body = WebBodySource { limit -> readBody(call, limit) }
        val incoming = IncomingRequest(request.httpMethod.value, request.uri, WebHeaders(headers), request.local.remoteAddress, body)
        val response = dispatcher.dispatch(incoming)
        // Ktor's respond returns once the body is written into the connection, or throws when the client left.
        try {
            for ((name, value) in response.headers) call.response.headers.append(name, value, safeOnly = false)
            response.etag?.let { call.response.headers.append("ETag", it, safeOnly = false) }
            call.respond(content(response, head = request.httpMethod.value == "HEAD"))
        } finally {
            response.sent()
        }
    }

    private suspend fun readBody(call: ApplicationCall, limit: Long): ByteArray? {
        val declared = call.request.headers["Content-Length"]?.toLongOrNull()
        if (declared != null && declared > limit) return null
        val channel = call.receiveChannel()
        val out = ByteArrayOutputStream(declared?.coerceAtMost(INITIAL_BUFFER.toLong())?.toInt() ?: INITIAL_BUFFER)
        val buffer = ByteArray(INITIAL_BUFFER)
        var total = 0L
        while (true) {
            val read = channel.readAvailable(buffer, 0, buffer.size)
            if (read < 0) break
            total += read
            if (total > limit) return null
            out.write(buffer, 0, read)
        }
        return out.toByteArray()
    }

    private fun content(response: WebResponse, head: Boolean): OutgoingContent {
        val status = HttpStatusCode.fromValue(response.status)
        val type = response.contentType?.let(ContentType::parse)
        val body = response.body
        if (head) return headersOnly(status, type, body.size)
        return when (body) {
            is WebBody.Empty -> headersOnly(status, type, null)

            is WebBody.Bytes -> SharedBytesContent(body, type, status)

            is WebBody.File -> object : OutgoingContent.ReadChannelContent() {
                private val file = LocalPathContent(body.path, type ?: ContentType.Application.OctetStream)
                override val status: HttpStatusCode get() = status
                override val contentType: ContentType get() = file.contentType
                override val contentLength: Long get() = body.size

                override fun readFrom() = file.readFrom()
            }
        }
    }

    private fun headersOnly(status: HttpStatusCode, type: ContentType?, length: Long?): OutgoingContent =
        object : OutgoingContent.NoContent() {
            override val status: HttpStatusCode get() = status
            override val contentType: ContentType? get() = type
            override val contentLength: Long? get() = length
        }

    private fun stopQuietly(server: EmbeddedServer<*, *>) {
        try {
            server.stop(0, stopTimeout.inWholeMilliseconds)
        } catch (_: Exception) {
            // Nothing is listening after a failed start; a failure to stop changes nothing for the caller.
        }
    }

    private inner class Running(private val server: EmbeddedServer<*, *>, override val port: Int) : RunningEngine {
        @Volatile
        private var closed = false

        // Ktor's stop blocks until the port is free, so a plugin re-enabled at once can bind it again.
        override fun close() {
            if (closed) return
            closed = true
            server.stop(0, stopTimeout.inWholeMilliseconds)
        }
    }

    @SculkExperimental
    public companion object {
        public val DEFAULT_STOP_TIMEOUT: Duration = 1.seconds
        private val MAX_STOP_TIMEOUT = 30.seconds
        private const val INITIAL_BUFFER = 8 * 1024
    }
}

/**
 * Streams a shared body in chunks from a read-only view, so concurrent responses for one large
 * body never copy it whole; each chunk waits for the connection to drain before the next.
 */
internal class SharedBytesContent(private val body: WebBody.Bytes, type: ContentType?, status: HttpStatusCode) :
    OutgoingContent.WriteChannelContent() {
    override val status: HttpStatusCode = status
    override val contentType: ContentType? = type
    override val contentLength: Long get() = body.size

    override suspend fun writeTo(channel: ByteWriteChannel) {
        val buffer = body.buffer()
        while (buffer.hasRemaining()) {
            val chunk = buffer.slice().limit(minOf(CHUNK, buffer.remaining()))
            buffer.position(buffer.position() + chunk.remaining())
            channel.writeFully(chunk)
            channel.flush()
        }
    }

    private companion object {
        private const val CHUNK = 64 * 1024
    }
}
