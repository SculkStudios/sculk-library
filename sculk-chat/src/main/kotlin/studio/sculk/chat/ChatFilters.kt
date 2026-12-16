package studio.sculk.chat

import studio.sculk.annotation.SculkExperimental
import studio.sculk.time.SculkClock
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds

/**
 * One stage of the filter pipeline. Runs on the chat thread for every message, in order; a stage
 * sees the text as earlier stages left it. It must not block and should be linear in the text's
 * length: a message is at most [ChatSettings.maxLength] characters by the time it gets here.
 * A stage that throws blocks the message and is logged: a broken filter fails closed.
 */
@SculkExperimental
public fun interface ChatFilter {
    /** What happens to [input]: allowed, rewritten for later stages, flagged, or blocked. */
    public fun check(input: FilterInput): FilterResult
}

/** What a filter sees: the sender, the channel and the text so far. */
@SculkExperimental
public class FilterInput(public val sender: ChatPlayer, public val channel: ChatChannel, public val text: String)

/** A filter's verdict. */
@SculkExperimental
public sealed class FilterResult {
    /** Let it through unchanged. */
    @SculkExperimental
    public data object Allow : FilterResult()

    /** Stop it; [reason] is shown to the sender as an unparsed value. */
    @SculkExperimental
    public class Block(public val reason: String) : FilterResult()

    /** Replace the text with [text] for the rest of the pipeline and every viewer. */
    @SculkExperimental
    public class Rewrite(public val text: String, public val reason: String) : FilterResult()

    /** Let it through and report it to [Chat.onFlag] handlers. */
    @SculkExperimental
    public class Flag(public val reason: String) : FilterResult()
}

/** Built-in filters. */
@SculkExperimental
public object ChatFilters {
    /** [text] with every character in [ranges] replaced by `*`. */
    public fun mask(text: String, ranges: List<IntRange>): String {
        val chars = text.toCharArray()
        for (range in ranges) {
            for (index in range) if (index in chars.indices) chars[index] = '*'
        }
        return String(chars)
    }

    /**
     * Rate, repetition, capitals and character floods per sender, all linear in the text. A message
     * over [AntiSpam.messages] per [AntiSpam.window], or the same text as one of the last
     * [AntiSpam.repeats] within [AntiSpam.repeatWindow], is blocked; shouting is lower-cased and a
     * run of one character longer than [AntiSpam.flood] is cut to it.
     */
    public fun antiSpam(settings: AntiSpam = AntiSpam(), clock: SculkClock = SculkClock.SYSTEM): ChatFilter = SpamFilter(settings, clock)

    /**
     * Links and IP addresses: `scheme://`, `www.`, `name.tld` and dotted IPv4 with an optional port.
     * Hosts in [allowed] (and their subdomains) pass. With [block] the message is stopped; otherwise
     * each link is masked. Spelled-out evasions (`dot com`) are not caught.
     */
    public fun links(allowed: Set<String> = emptySet(), block: Boolean = false): ChatFilter =
        LinkFilter(allowed.map { it.lowercase() }.toSet(), block)
}

/** Limits for [ChatFilters.antiSpam]. */
@SculkExperimental
public class AntiSpam(
    public val messages: Int = 4,
    public val window: Duration = 5.seconds,
    public val repeats: Int = 2,
    public val repeatWindow: Duration = 30.seconds,
    /** Share of upper-case letters above which a message is lower-cased, when it has at least [capsMinLetters]. */
    public val capsRatio: Double = 0.7,
    public val capsMinLetters: Int = 8,
    /** Longest run of one character kept. */
    public val flood: Int = 4,
) {
    init {
        require(messages >= 1 && repeats >= 0 && flood >= 1 && capsMinLetters >= 1) { "Anti-spam limits must be positive." }
        require(capsRatio in 0.0..1.0) { "capsRatio is a share from 0 to 1." }
    }
}

internal class SpamFilter(private val settings: AntiSpam, private val clock: SculkClock) : ChatFilter {
    private class History {
        val times = ArrayDeque<Long>()
        val texts = ArrayDeque<Pair<Long, String>>()
    }

    private val history = ConcurrentHashMap<UUID, History>()
    private val checks = AtomicInteger()

    override fun check(input: FilterInput): FilterResult {
        val now = clock.monotonicNanos()
        if (checks.incrementAndGet() % PURGE_EVERY == 0) purge(now)
        val normalized = input.text.trim().lowercase()
        val own = history.computeIfAbsent(input.sender.id) { History() }
        synchronized(own) {
            val window = settings.window.inWholeNanoseconds
            while (own.times.isNotEmpty() && now - own.times.first() > window) own.times.removeFirst()
            if (own.times.size >= settings.messages) return FilterResult.Block("You are sending messages too quickly.")
            val repeatWindow = settings.repeatWindow.inWholeNanoseconds
            while (own.texts.isNotEmpty() && now - own.texts.first().first > repeatWindow) own.texts.removeFirst()
            if (settings.repeats > 0 && own.texts.any { it.second == normalized }) return FilterResult.Block("You already said that.")
            own.times.addLast(now)
            own.texts.addLast(now to normalized)
            while (own.texts.size > maxOf(settings.repeats, 1)) own.texts.removeFirst()
        }
        var text = collapse(input.text, settings.flood)
        if (shouting(text)) text = text.lowercase()
        return if (text == input.text) FilterResult.Allow else FilterResult.Rewrite(text, "spam")
    }

    private fun shouting(text: String): Boolean {
        var letters = 0
        var upper = 0
        for (char in text) {
            if (!char.isLetter()) continue
            letters++
            if (char.isUpperCase()) upper++
        }
        return letters >= settings.capsMinLetters && upper > letters * settings.capsRatio
    }

    private fun purge(now: Long) {
        val idle = maxOf(settings.window, settings.repeatWindow).inWholeNanoseconds
        history.entries.removeIf { (_, own) -> synchronized(own) { own.times.lastOrNull()?.let { now - it > idle } ?: true } }
    }

    private companion object {
        const val PURGE_EVERY = 256

        fun collapse(text: String, longest: Int): String {
            val out = StringBuilder(text.length)
            var run = 0
            var previous = -1
            var index = 0
            while (index < text.length) {
                val point = text.codePointAt(index)
                run = if (point == previous) run + 1 else 1
                previous = point
                if (run <= longest) out.appendCodePoint(point)
                index += Character.charCount(point)
            }
            return out.toString()
        }
    }
}

internal class LinkFilter(private val allowed: Set<String>, private val block: Boolean) : ChatFilter {
    override fun check(input: FilterInput): FilterResult {
        val text = input.text
        val found = ArrayList<IntRange>()
        var start = 0
        while (start < text.length) {
            while (start < text.length && text[start].isWhitespace()) start++
            var end = start
            while (end < text.length && !text[end].isWhitespace()) end++
            if (end > start) {
                var from = start
                var to = end
                while (from < to && text[from] in TRIM) from++
                while (to > from && text[to - 1] in TRIM) to--
                if (to > from && isLink(text.substring(from, to))) found += from until to
            }
            start = end
        }
        if (found.isEmpty()) return FilterResult.Allow
        return if (block) FilterResult.Block("Links are not allowed here.") else FilterResult.Rewrite(ChatFilters.mask(text, found), "link")
    }

    private fun isLink(token: String): Boolean {
        val lower = token.lowercase()
        val scheme = lower.indexOf("://")
        val rest = if (scheme > 0) lower.substring(scheme + 3) else lower.removePrefix("www.")
        val authority = rest.substringBefore('/').substringBefore('?').substringBefore('#')
        // What stands before the '@' is a user name: the site opened is the one after it. A plain address like
        // steve@mail.example opens nothing.
        if (scheme <= 0 && authority == rest && '@' in rest && '.' !in rest.substringBefore('@')) return false
        val hostPort = authority.substringAfterLast('@')
        val port = hostPort.substringAfterLast(':', "")
        if (port.all { it in '0'..'9' }) return opens(hostPort.substringBeforeLast(':'), scheme > 0 || lower.startsWith("www."))
        // Without a scheme a colon before anything but a port joins words, and either side of it may be a link.
        return if (scheme > 0) opens(hostPort, surely = true) else hostPort.split(':').any { opens(it, surely = false) }
    }

    /** Whether [host] is a site that is not allowed: any name after a scheme is [surely] one, another has to look like it. */
    private fun opens(host: String, surely: Boolean): Boolean {
        if (allowed.any { host == it || host.endsWith(".$it") }) return false
        if (surely || isIpv4(host)) return true
        val labels = host.split('.')
        if (labels.size < 2 || labels.any { it.isEmpty() }) return false
        val tld = labels.last()
        return tld.length in 2..MAX_TLD && tld.all { it in 'a'..'z' } &&
            labels.all { label -> label.all { it.isLetterOrDigit() || it == '-' } }
    }

    private fun isIpv4(host: String): Boolean {
        val parts = host.split('.')
        return parts.size == 4 && parts.all { part -> part.length in 1..3 && part.all { it in '0'..'9' } && part.toInt() <= MAX_OCTET }
    }

    private companion object {
        const val TRIM = "()[]{}<>\"',.!?;:"
        const val MAX_TLD = 24
        const val MAX_OCTET = 255
    }
}
