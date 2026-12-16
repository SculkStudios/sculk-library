package studio.sculk.failure

import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.withContext
import studio.sculk.FailureReporter
import studio.sculk.SculkFailure
import studio.sculk.SculkHandle
import studio.sculk.Secret
import studio.sculk.annotation.SculkExperimental
import studio.sculk.annotation.SculkInternal
import studio.sculk.execution.ExecutionContext
import studio.sculk.execution.SculkScope
import studio.sculk.runtime.SculkLog
import studio.sculk.time.SculkClock
import java.net.URLEncoder
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption
import java.nio.file.StandardOpenOption
import java.time.Instant
import java.util.BitSet
import java.util.concurrent.atomic.AtomicInteger
import kotlin.coroutines.cancellation.CancellationException
import kotlin.time.Duration
import kotlin.time.Duration.Companion.minutes

/**
 * One failure on its way to the sinks, already redacted: [text] is the failure's sentence and its
 * cause chain with every secret and credential-shaped value replaced. [repeats] is how many identical
 * failures were held back since the last report of this one, and [dropped] how many reports of any
 * kind the rate limit discarded since the last report that got through.
 */
@SculkExperimental
public class FailureReport(
    public val kind: String,
    public val text: String,
    public val at: Instant,
    public val repeats: Int,
    public val dropped: Int,
    public val facts: Map<String, String>,
) {
    /** The lines a log or a file shows: the time and text, then the hold-backs and the facts. */
    public fun describe(): String = buildString {
        append("[").append(at).append("] ").append(text)
        if (repeats > 0) append("\n  (the same failure happened $repeats more times since it was last reported)")
        if (dropped > 0) append("\n  ($dropped other failures were not reported: rate limit)")
        facts.forEach { (name, value) -> append("\n  ").append(name).append(": ").append(value) }
    }

    override fun toString(): String = "FailureReport($kind, ${text.lineSequence().first()})"
}

/**
 * Where reports go: a log, a file, a webhook. Called on [ExecutionContext.Async], one report at a time,
 * so a sink may block or suspend. A sink that throws loses that report only; the others still get it.
 */
@SculkExperimental
public fun interface FailureSink {
    /** Delivers [report]; may block or suspend. */
    public suspend fun write(report: FailureReport)

    @SculkExperimental
    public companion object {
        /** Writes each report to [log] as a warning. */
        public fun log(log: SculkLog): FailureSink = FailureSink { report -> log.warn(report.describe()) }

        /**
         * Appends each report to [path], creating it and its directories. When the file passes
         * [maxBytes] it is moved to `<name>.1`, replacing the previous one, so two files at most stay on disk.
         */
        public fun file(path: Path, maxBytes: Long = DEFAULT_FILE_BYTES): FailureSink {
            require(maxBytes > 0) { "maxBytes must be positive, was $maxBytes." }
            return FailureSink { report ->
                path.parent?.let(Files::createDirectories)
                if (Files.exists(path) && Files.size(path) >= maxBytes) {
                    Files.move(path, path.resolveSibling("${path.fileName}.1"), StandardCopyOption.REPLACE_EXISTING)
                }
                Files.writeString(path, report.describe() + System.lineSeparator(), StandardOpenOption.CREATE, StandardOpenOption.APPEND)
            }
        }

        /** One megabyte. */
        public const val DEFAULT_FILE_BYTES: Long = 1_048_576
    }
}

/**
 * How [Failures] filters what reaches its sinks. The same failure, by kind and redacted message, is
 * reported once per [dedupWindow]; at most [perMinute] reports reach the sinks in any minute; [secrets]
 * and anything [redact] matches never leave the process; [facts], such as the plugin and server
 * versions, travel with every report. At most [queue] reports wait for slow sinks; past that the
 * newest are dropped and counted.
 */
@SculkExperimental
public class FailureSettings(
    public val dedupWindow: Duration = 10.minutes,
    public val perMinute: Int = 10,
    public val secrets: List<Secret> = emptyList(),
    public val redact: List<Regex> = DEFAULT_REDACTIONS,
    public val facts: Map<String, String> = emptyMap(),
    public val queue: Int = 256,
) {
    init {
        require(perMinute > 0) { "perMinute must be at least 1, was $perMinute." }
        require(queue > 0) { "queue must be at least 1, was $queue." }
        require(!dedupWindow.isNegative()) { "dedupWindow cannot be negative, was $dedupWindow." }
    }

    @SculkExperimental
    public companion object {
        /**
         * Values that look like credentials wherever they appear: private keys in PEM form, `password=`,
         * `DB_TOKEN=`, `"secret": ` and similar pairs, bearer tokens and `Authorization` headers, user and
         * password in a URL, and Discord webhook URLs.
         */
        public val DEFAULT_REDACTIONS: List<Regex> = listOf(
            // First, as a pair such as `secret=` would otherwise mask only the start of the key behind it.
            CredentialMask.PRIVATE_KEY,
            Regex(
                """(?i)\bhttps?+://(?:(?!discord(?:app)?\.com[:/])[a-z0-9-]++\.)*+""" +
                    """discord(?:app)?\.com(?::\d++)?/api/(?:v\d++/)?webhooks/[^\s"']++""",
            ),
            // Use the last @, allowing an empty user and raw / or @ in the password. Never cross another scheme.
            Regex(
                """(?<=://)(?![^/\s:@]++:\d++[/?#])[^/\s:@?#]*+:(?!@)""" +
                    """(?:(?:[^\s"':@]|:(?!//))*+@(?=(?:[^\s"':@]|:(?!//))*+@))*+(?:[^\s"':@]|:(?!//))*+(?=@)""",
            ),
            // A word can end a longer name, as in DB_PASSWORD or accessToken, and be a quoted key, as in JSON.
            Regex(
                """(?i)(?:(?<![a-z0-9])|(?-i:(?<=[a-z0-9])(?=[A-Z]))|(?=passw)|(?<=auth|access|-D)(?=token))""" +
                    """(passwords?|passwd|pwd|passphrase|(?<=(?:db|sql|redis|mongo|smtp|mail|user|rcon|ftp|pg)[_.-])pass""" +
                    """|secrets?|(?<!unexpected )tokens?""" +
                    """|webhooks?(?:[_-]?urls?)?|(?:api|access|private|licen[sc]e)[_-]?keys?)""" +
                    // MySQL ends a refused login with `(using password: YES)`, which support needs and which holds no secret.
                    """(\\?["']?\h*+[=:]\h*+)(?!(?:YES|NO)\))""" +
                    """("{3}(?:[^"]|"(?!""))*+"{3}|(?:\[[^\]\r\n]*+\]|\{[^}\r\n]*+\})[^\s&;,"\\\]}]*+""" +
                    """|\\"(?:[^"\\\r\n]|\\[^"\r\n])*+\\"|"(?:\\.|[^"\\\r\n])*+"|'(?:''|[^'\r\n])*+'""" +
                    """|[^\s&;,"]++|"[^\r\n]++)""",
            ),
            Regex("""(?i)\bbearer\h++[\w.~+/=-]++"""),
            Regex("""(?i)(\bauthorization)(\\?["']?\h*+[=:]\h*+\\?["']?(?:basic|bot|bearer|digest|token)?+\h*+)([^\s"',\\]++)"""),
        )
    }
}

/** The same literal and pattern passes protect failure sinks and Doctor output. */
@SculkInternal
public class CredentialMask(secrets: Collection<Secret>, minimum: Int) {
    private val values = secrets.map(Secret::reveal).flatMap { listOf(it, it.trim()) }
        .flatMap { listOf(it, it.replace(LINE_BREAK, "\r\n")) }
        .filter { it.isNotEmpty() && it.length >= minimum }
        .flatMap { value ->
            val form = URLEncoder.encode(value, Charsets.UTF_8)
            val uri = form.replace("+", "%20").replace("*", "%2A").replace("%7E", "~")
            // As JSON and YAML write it in double and single quotes, and as a Sculk configuration writes `${`.
            val escaped = value.replace("\\", "\\\\").replace("\"", "\\\"").replace("\n", "\\n").replace("\r", "\\r").replace("\t", "\\t")
            val quoted = value.replace("'", "''")
            listOf(value, form, form.replace("+", "%20"), uri, escaped, quoted, value.replace("${'$'}{", "${'$'}${'$'}{"))
        }.map(::normaliseEscapes).distinct().sortedByDescending { it.length }

    // Percent escapes are case insensitive. Keep the original spelling of everything we do not mask.
    private fun normaliseEscapes(text: String): String = if ('%' in text) ESCAPE.replace(text) { it.value.uppercase() } else text

    private fun maskKnown(text: String): String {
        if (values.isEmpty()) return text
        val escaped = if (values.any { '%' in it }) normaliseEscapes(text) else text
        // Mark on the original input so masking one value cannot break a partially overlapping match.
        val hidden = BitSet()
        for (value in values) {
            val search = if ('%' in value) escaped else text
            var start = search.indexOf(value)
            while (start >= 0) {
                hidden.set(start, start + value.length)
                start = search.indexOf(value, start + value.length)
            }
        }
        if (hidden.isEmpty) return text
        return buildString {
            var from = 0
            var start = hidden.nextSetBit(0)
            while (start >= 0) {
                append(text, from, start)
                append(Secret.REDACTED)
                from = hidden.nextClearBit(start)
                start = hidden.nextSetBit(from)
            }
            append(text, from, text.length)
        }
    }

    /** Mask whole values first, before a shorter secret or a pattern can split one and expose its tail. */
    public fun mask(text: String, patterns: List<Regex>): String {
        var result = maskKnown(text)
        for (pattern in patterns) {
            result = pattern.replace(result) { match ->
                // A key=value pair keeps its key so a report still says which setting was involved.
                if (match.groups.size > 3 && match.groups[2] != null) {
                    match.groupValues[1] + match.groupValues[2] + Secret.REDACTED
                } else {
                    Secret.REDACTED
                }
            }
        }
        return result
    }

    @SculkInternal
    public companion object {
        /** A private key in PEM form, over however many lines; one cut off before its end is matched as far as it goes. */
        public val PRIVATE_KEY: Regex = Regex(
            """-----BEGIN [A-Z0-9 ]{0,40}PRIVATE KEY(?: BLOCK)?-----""" +
                // Never past the next key, so many that are cut off are not each searched to the end.
                """(?:(?:[^-]|-(?!----(?:BEGIN|END) )){0,16384}+-----END [A-Z0-9 ]{0,40}PRIVATE KEY(?: BLOCK)?-----""" +
                """|(?:\s*+(?:Proc-Type|DEK-Info|Version|Comment):[^\r\n]*+)*+""" +
                """(?:(?:[\s"'#]|\\++[nr]|-\h){0,64}+[A-Za-z0-9+/=]{16,}+(?!\h*+:)){0,400}+)""",
        )

        private val ESCAPE = Regex("%[0-9a-fA-F]{2}")
        private val LINE_BREAK = Regex("\r?\n")
    }
}

/**
 * A [FailureReporter] that sends background failures to [FailureSink]s, with duplicates held back,
 * a rate limit and secrets redacted, so an outage produces one useful report instead of a thousand
 * log lines and never a leaked password. Open it in the scope whose failures it reports and pass it
 * as `onFailure` to what that scope opens:
 *
 * ```kotlin
 * val failures = Failures.open(sculk.scope, FailureSettings(secrets = listOf(config.database.password)),
 *     listOf(FailureSink.log(sculk.log), FailureSink.file(dataFolder.resolve("failures.log"))))
 * ```
 *
 * [report] never blocks and may be called from any thread; sinks run one report at a time on
 * [ExecutionContext.Async]. Reports still queued when the scope closes are not delivered.
 */
@SculkExperimental
public class Failures private constructor(private val settings: FailureSettings, private val clock: SculkClock) :
    FailureReporter,
    SculkHandle {
    private val credentials = CredentialMask(settings.secrets, MIN_SECRET_LENGTH)
    private val queue = Channel<FailureReport>(settings.queue)
    private val lock = Any()
    private val lastReported = HashMap<String, Long>()
    private val heldBack = HashMap<String, Int>()
    private val sent = ArrayDeque<Long>()
    private var dropped = 0
    private val sinkFailures = AtomicInteger()
    private var handle: SculkHandle = SculkHandle.NONE

    /** Reports a sink threw for, so a broken webhook is visible in diagnostics. */
    public val failedWrites: Int get() = sinkFailures.get()

    override fun report(failure: SculkFailure) {
        val text = redact(render(failure))
        val kind = failure::class.qualifiedName ?: "SculkFailure"
        val key = "$kind|${text.lineSequence().first()}"
        val now = clock.monotonicNanos()
        val report = synchronized(lock) {
            val last = lastReported[key]
            if (last != null && now - last < settings.dedupWindow.inWholeNanoseconds) {
                heldBack.merge(key, 1, Int::plus)
                return
            }
            while (sent.isNotEmpty() && now - sent.first() >= ONE_MINUTE_NANOS) sent.removeFirst()
            if (sent.size >= settings.perMinute) {
                dropped++
                return
            }
            sent.addLast(now)
            lastReported[key] = now
            FailureReport(kind, text, clock.now(), heldBack.remove(key) ?: 0, dropped, settings.facts).also { dropped = 0 }
        }
        if (queue.trySend(report).isFailure) synchronized(lock) { dropped++ }
    }

    override fun close() {
        queue.close()
        handle.close()
    }

    private fun render(failure: SculkFailure): String = buildString {
        append(failure.describe())
        var cause = failure.cause
        var depth = 0
        while (cause != null && depth < MAX_CAUSES) {
            append("\n  caused by ").append(cause::class.qualifiedName).append(cause.message?.let { ": $it" }.orEmpty())
            cause.stackTrace.take(FRAMES_PER_CAUSE).forEach { append("\n    at ").append(it) }
            cause = cause.cause
            depth++
        }
    }

    private fun redact(text: String): String = credentials.mask(text, settings.redact)

    private suspend fun deliver(sinks: List<FailureSink>) {
        for (report in queue) {
            for (sink in sinks) {
                try {
                    sink.write(report)
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (failure: Exception) {
                    sinkFailures.incrementAndGet()
                    LOG.log(System.Logger.Level.WARNING, "A failure sink could not write a report: $failure")
                }
            }
        }
    }

    @SculkExperimental
    public companion object {
        private val LOG: System.Logger = System.getLogger("studio.sculk.failure")
        private const val ONE_MINUTE_NANOS = 60_000_000_000L
        private const val MAX_CAUSES = 5
        private const val FRAMES_PER_CAUSE = 8
        private const val MIN_SECRET_LENGTH = 4

        /** Opens the reporter in [scope], delivering to [sinks] until the scope or the returned handle closes. */
        public fun open(
            scope: SculkScope,
            settings: FailureSettings,
            sinks: List<FailureSink>,
            clock: SculkClock = SculkClock.SYSTEM,
        ): Failures {
            require(sinks.isNotEmpty()) { "Failures needs at least one sink, such as FailureSink.log(runtime.log)." }
            val failures = Failures(settings, clock)
            val job = scope.launch { withContext(scope.execution.dispatcher(ExecutionContext.Async)) { failures.deliver(sinks) } }
            failures.handle = scope.resources.ownedHandle { job.cancel() }
            return failures
        }
    }
}
