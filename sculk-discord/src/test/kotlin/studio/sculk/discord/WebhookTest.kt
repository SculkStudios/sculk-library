package studio.sculk.discord

import com.sun.net.httpserver.HttpServer
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertInstanceOf
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import studio.sculk.SculkFailure
import studio.sculk.SculkResult
import studio.sculk.Secret
import studio.sculk.getOrThrow
import java.net.InetSocketAddress
import java.net.URI
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicInteger
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds
import kotlin.time.TimeSource

/** Webhooks against a local HTTP server that answers as Discord does. Nothing reaches Discord. */
class WebhookTest {
    private class Received(val method: String, val uri: URI, val contentType: String?, val body: String)

    private class Answer(val status: Int, val body: String, val headers: Map<String, String> = emptyMap())

    private val received = CopyOnWriteArrayList<Received>()
    private val answers = ConcurrentLinkedQueue<Answer>()
    private val server: HttpServer = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0).apply {
        createContext("/") { exchange ->
            val body = exchange.requestBody.readAllBytes().toString(Charsets.UTF_8)
            received += Received(exchange.requestMethod, exchange.requestURI, exchange.requestHeaders.getFirst("Content-Type"), body)
            val answer = answers.poll() ?: Answer(200, """{"id":"900","channel_id":"800"}""")
            answer.headers.forEach { (name, value) -> exchange.responseHeaders.add(name, value) }
            val bytes = answer.body.toByteArray()
            exchange.sendResponseHeaders(answer.status, if (bytes.isEmpty()) -1 else bytes.size.toLong())
            if (bytes.isNotEmpty()) exchange.responseBody.use { it.write(bytes) }
            exchange.close()
        }
        start()
    }

    private val settings =
        WebhookSettings(apiBase = URI.create("http://127.0.0.1:${server.address.port}/api/v10"), requestTimeout = 5.seconds)
    private val token = "tok_EN-secret123"

    private fun webhook(settings: WebhookSettings = this.settings): DiscordWebhook =
        DiscordWebhook.parse(Secret("https://discord.com/api/webhooks/123456789/$token"), settings).getOrThrow()

    private fun text(content: String) = ClassicMessage(content = content)

    @AfterEach
    fun stop() {
        server.stop(0)
    }

    // Real sockets need real time: runTest's virtual clock would fire the exchange timeout at once.
    private fun real(block: suspend () -> Unit) = runTest { withContext(Dispatchers.IO) { block() } }

    /** A Discord that holds every request until [open] completes, counting what reached it. */
    private class Stalled {
        val open = CompletableDeferred<Unit>()
        val reached = AtomicInteger()
        val http = DiscordHttp { _ ->
            reached.incrementAndGet()
            open.await()
            DiscordHttpResponse(200, emptyList(), """{"id":"900","channel_id":"800"}""".toByteArray())
        }
    }

    private fun stalledWebhook(stalled: Stalled, overflow: WebhookOverflow) = DiscordWebhook.parse(
        Secret("https://discord.com/api/webhooks/123456789/$token"),
        WebhookSettings(maxQueued = 2, overflow = overflow, requestTimeout = 1.minutes),
        stalled.http,
    ).getOrThrow()

    @Test
    fun `a flood while Discord stalls queues only up to the limit and refuses the rest as busy`() = runTest {
        val stalled = Stalled()
        val webhook = stalledWebhook(stalled, WebhookOverflow.REJECT_NEWEST)
        val sends = (1..6).map { n -> async(start = CoroutineStart.UNDISPATCHED) { webhook.send(text("update $n")) } }

        val refused = (3..5).map { sends[it].await() }
        stalled.open.complete(Unit)
        val delivered = sends.take(3).map { it.await() }

        refused.forEach { assertInstanceOf(DiscordFailure.Busy::class.java, it) }
        delivered.forEach { assertInstanceOf(SculkResult.Success::class.java, it) }
        assertEquals(3, stalled.reached.get())
    }

    @Test
    fun `dropping the oldest keeps the newest sends and fails the ones it dropped as busy`() = runTest {
        val stalled = Stalled()
        val webhook = stalledWebhook(stalled, WebhookOverflow.DROP_OLDEST)
        val sends = (1..5).map { n -> async(start = CoroutineStart.UNDISPATCHED) { webhook.send(text("update $n")) } }

        stalled.open.complete(Unit)
        val outcomes = sends.map { it.await() }

        assertInstanceOf(SculkResult.Success::class.java, outcomes[0])
        assertInstanceOf(DiscordFailure.Busy::class.java, outcomes[1])
        assertInstanceOf(DiscordFailure.Busy::class.java, outcomes[2])
        assertInstanceOf(SculkResult.Success::class.java, outcomes[3])
        assertInstanceOf(SculkResult.Success::class.java, outcomes[4])
        assertEquals(3, stalled.reached.get())
    }

    @Test
    fun `a queued send cancelled while waiting frees its place and the queue keeps moving`() = runTest {
        val stalled = Stalled()
        val webhook = stalledWebhook(stalled, WebhookOverflow.REJECT_NEWEST)
        val first = async(start = CoroutineStart.UNDISPATCHED) { webhook.send(text("first")) }
        val abandoned = async(start = CoroutineStart.UNDISPATCHED) { webhook.send(text("abandoned")) }
        abandoned.cancel()
        val last = async(start = CoroutineStart.UNDISPATCHED) { webhook.send(text("last")) }

        stalled.open.complete(Unit)

        assertInstanceOf(SculkResult.Success::class.java, first.await())
        assertInstanceOf(SculkResult.Success::class.java, last.await())
        assertEquals(2, stalled.reached.get())
    }

    @Test
    fun `a send waits for Discord and returns the stored message`() = real {
        val sent = webhook().send(text("hello")).getOrThrow()
        assertEquals(Snowflake(900), sent.id)
        assertEquals(Snowflake(800), sent.channelId)
        val request = received.single()
        assertEquals("POST", request.method)
        assertEquals("/api/v10/webhooks/123456789/$token", request.uri.path)
        assertEquals("wait=true", request.uri.query)
        assertEquals("application/json", request.contentType)
    }

    @Test
    fun `a components message asks for components and sets the Components V2 flag`() = real {
        val options = WebhookOptions(username = "Status", threadId = Snowflake(55))
        webhook().send(premiumStatus("Sculk_SMP", 42, "26.3", EXAMPLE_TIME), options).getOrThrow()
        val request = received.single()
        assertEquals("wait=true&thread_id=55&with_components=true", request.uri.query)
        assertTrue(""""flags":32768""" in request.body, request.body)
        assertTrue(""""username":"Status"""" in request.body, request.body)
    }

    @Test
    fun `a blank username and avatar are no override, neither refused nor sent`() = real {
        val options = WebhookOptions(username = "  ", avatarUrl = "")

        webhook().send(text("one"), options).getOrThrow()

        val body = received.single().body
        assertFalse("username" in body, body)
        assertFalse("avatar_url" in body, body)
    }

    @Test
    fun `a 429 is retried after retry_after and then succeeds`() = real {
        answers +=
            Answer(429, """{"message":"You are being rate limited.","retry_after":0.2,"global":false}""", mapOf("Retry-After" to "1"))
        val start = TimeSource.Monotonic.markNow()
        val result = webhook().send(text("one"))
        assertInstanceOf(SculkResult.Success::class.java, result)
        assertEquals(2, received.size)
        assertTrue(start.elapsedNow() >= 200.milliseconds, "waited ${start.elapsedNow()}")
    }

    @Test
    fun `a rate limit longer than allowed fails at once without retrying`() = real {
        answers += Answer(429, """{"message":"You are being rate limited.","retry_after":120.0,"global":true}""")
        val failure = webhook().send(text("one"))
        assertInstanceOf(DiscordFailure.RateLimited::class.java, failure)
        assertTrue((failure as DiscordFailure.RateLimited).global)
        assertEquals(1, received.size)
    }

    @Test
    fun `a rate limit longer than allowed also holds back the sends after it, without asking Discord`() = real {
        val hook = webhook()
        answers += Answer(429, """{"message":"You are being rate limited.","retry_after":120.0,"global":true}""")
        assertInstanceOf(DiscordFailure.RateLimited::class.java, hook.send(text("one")))
        assertTrue((hook.send(text("two")) as DiscordFailure.RateLimited).global)
        assertEquals(1, received.size)

        val other = webhook()
        answers += Answer(200, """{"id":"1","channel_id":"2"}""", mapOf("X-RateLimit-Remaining" to "0", "X-RateLimit-Reset-After" to "120"))
        other.send(text("one")).getOrThrow()
        assertInstanceOf(DiscordFailure.RateLimited::class.java, other.send(text("two")))
        assertEquals(2, received.size)
    }

    @Test
    fun `a request prints without the webhook's token, whatever it does`() = real {
        val printed = CopyOnWriteArrayList<String>()
        val http = DiscordHttp { request ->
            printed += "$request"
            DiscordHttpResponse(200, emptyList(), """{"id":"900","channel_id":"800"}""".toByteArray())
        }
        val hook = DiscordWebhook.parse(Secret("https://discord.com/api/webhooks/123456789/$token"), http = http).getOrThrow()
        hook.send(text("one"))
        hook.edit(Snowflake(900), text("two"))
        hook.delete(Snowflake(900))
        assertEquals(3, printed.size)
        printed.forEach { assertTrue(token !in it && "/webhooks/123456789/…" in it, it) }
    }

    @Test
    fun `an exhausted bucket is slept out before the next request instead of earning a 429`() = real {
        answers += Answer(200, """{"id":"1","channel_id":"2"}""", mapOf("X-RateLimit-Remaining" to "0", "X-RateLimit-Reset-After" to "0.3"))
        val hook = webhook()
        hook.send(text("first")).getOrThrow()
        val start = TimeSource.Monotonic.markNow()
        hook.send(text("second")).getOrThrow()
        assertTrue(start.elapsedNow() >= 250.milliseconds, "waited ${start.elapsedNow()}")
    }

    @Test
    fun `a deleted webhook is reported as gone and Discord's field errors are repeated without the token`() = real {
        answers += Answer(404, """{"message":"Unknown Webhook","code":10015}""")
        assertInstanceOf(DiscordFailure.WebhookGone::class.java, webhook().send(text("x")))
        answers += Answer(
            400,
            """{"code":50035,"message":"Invalid Form Body","errors":{"content":{"_errors":[{"code":"BASE_TYPE_MAX_LENGTH","message":"Must be 2000 or fewer in length."}]}}}""",
        )
        val rejected = webhook().send(text("x")) as DiscordFailure.Rejected
        assertEquals(50035, rejected.code)
        assertTrue("content: Must be 2000 or fewer in length." in rejected.describe(), rejected.describe())
        assertFalse(token in rejected.describe())
    }

    @Test
    fun `a server error to an edit is retried, and a dead endpoint fails without leaking the token`() = real {
        answers += Answer(502, "")
        assertInstanceOf(SculkResult.Success::class.java, webhook(settings).edit(Snowflake(900), text("x")))
        assertEquals(listOf("PATCH", "PATCH"), received.map { it.method })
        server.stop(0)
        val failure = webhook(WebhookSettings(apiBase = settings.apiBase, maxRetries = 0, requestTimeout = 2.seconds)).send(text("x"))
        assertInstanceOf(DiscordFailure.Unreachable::class.java, failure)
        assertFalse(token in (failure as SculkFailure).describe())
    }

    @Test
    fun `a server error to a send is not retried, since Discord may have posted the message`() = real {
        answers += Answer(500, "")
        val failure = webhook(settings).send(text("once"))
        assertInstanceOf(DiscordFailure.Unreachable::class.java, failure)
        assertTrue("not retried" in (failure as SculkFailure).describe(), failure.describe())
        assertEquals(1, received.size)
    }

    @Test
    fun `an answer larger than any Discord sends fails instead of being buffered`() = real {
        answers += Answer(200, "x".repeat(DiscordHttp.MAX_RESPONSE_BYTES.toInt() + 1))
        assertInstanceOf(DiscordFailure.Unreachable::class.java, webhook(settings).send(text("x")))
    }

    @Test
    fun `an invalid message never reaches Discord`() = real {
        val failure = webhook().send(text("c".repeat(2001)))
        assertInstanceOf(DiscordFailure.Invalid::class.java, failure)
        assertTrue(received.isEmpty())
    }

    @Test
    fun `a webhook not owned by the app refuses interactive buttons but sends link buttons`() = real {
        val interactive = ComponentsMessage(listOf(ActionRow(listOf(InteractiveButton("go", "Go")))))
        val refused = webhook().send(interactive) as DiscordFailure.Invalid
        assertTrue(refused.problems.single().startsWith("interactive buttons"))
        assertTrue(received.isEmpty())
        val owned = webhook(WebhookSettings(applicationOwned = true, apiBase = settings.apiBase))
        assertInstanceOf(SculkResult.Success::class.java, owned.send(interactive))
    }

    @Test
    fun `attachments go as multipart with the payload as JSON`() = real {
        val message =
            ComponentsMessage(listOf(FileDisplay("log.txt")), attachments = listOf(DiscordAttachment("log.txt", "hello".toByteArray())))
        webhook().send(message).getOrThrow()
        val request = received.single()
        assertTrue(request.contentType?.startsWith("multipart/form-data; boundary=") == true)
        assertTrue("name=\"payload_json\"" in request.body)
        assertTrue("name=\"files[0]\"; filename=\"log.txt\"" in request.body)
        assertTrue("\"attachments\":[{\"id\":0,\"filename\":\"log.txt\"}]" in request.body)
    }

    @Test
    fun `edits and deletes address the message and the URL parser accepts only Discord webhooks`() = real {
        val hook = webhook()
        hook.edit(Snowflake(900), text("edited")).getOrThrow()
        answers += Answer(204, "")
        hook.delete(Snowflake(900)).getOrThrow()
        assertEquals(listOf("PATCH", "DELETE"), received.map { it.method })
        assertTrue(received.all { it.uri.path.endsWith("/messages/900") })
        assertInstanceOf(
            DiscordFailure.InvalidWebhookUrl::class.java,
            DiscordWebhook.parse(Secret("https://evil.example/api/webhooks/1/x")),
        )
        assertInstanceOf(SculkResult.Success::class.java, DiscordWebhook.parse(Secret("https://canary.discordapp.com/api/webhooks/1/abc")))
        assertEquals("DiscordWebhook(123456789)", hook.toString())
    }
}
