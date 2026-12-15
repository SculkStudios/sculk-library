package studio.sculk.itest.bot

import java.io.File
import java.util.HexFormat
import java.io.PrintStream
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread

/**
 * One line the test client printed: a kind such as `WINDOW` and its fields. [receivedNanos] is when the
 * driver read it, so timing checks do not include how late the checking thread got round to it.
 */
class BotEvent(val kind: String, val fields: List<String>, val receivedNanos: Long = System.nanoTime()) {
    override fun toString(): String = (listOf(kind) + fields).joinToString(" ")
}

/** The single consumer of the client's event stream. A terminal event ends every subsequent observation. */
open class BotEvents internal constructor(private val name: String) {
    private val events = LinkedBlockingQueue<BotEvent>()
    private val seen = mutableListOf<BotEvent>()

    // The newest event per kind and first field, for events that report a state rather than a change.
    private val latest = HashMap<String, BotEvent>()

    // What each window shows as the client was told, by window id, from every CONTENT and SLOT event seen.
    private val windows = HashMap<String, MutableMap<Int, String>>()
    private val eof = BotEvent("EOF", emptyList())
    private var terminal: String? = null

    internal fun receive(event: BotEvent) {
        events.put(event)
    }

    internal fun end() = receive(eof)

    protected open fun exitFailure(): String? = null

    private fun poll(nanos: Long): BotEvent? {
        terminal?.let { error(it) }
        val event = events.poll(nanos, TimeUnit.NANOSECONDS)
        if (event === eof || event == null) {
            val failure = exitFailure() ?: if (event === eof) "$name closed its output" else return null
            terminal = failure
            error(failure)
        }
        see(event)
        if (event.kind == "DISCONNECTED") terminal = "$name was disconnected: ${event.fields}"
        return event
    }

    private fun observe(kind: String, deadline: Long, matches: (BotEvent) -> Boolean): BotEvent? {
        while (true) {
            val left = deadline - System.nanoTime()
            val event = poll(minOf(left.coerceAtLeast(0), TimeUnit.SECONDS.toNanos(1)))
            if (event == null) {
                if (System.nanoTime() >= deadline) return null
                continue
            }
            if (event.kind == kind && matches(event)) return event
            terminal?.let { error(it) }
        }
    }

    /** The next event matching [kind] and [matches] within [seconds], skipping others. */
    fun await(kind: String, seconds: Long = 30, matches: (BotEvent) -> Boolean = { true }): BotEvent =
        observe(kind, System.nanoTime() + TimeUnit.SECONDS.toNanos(seconds), matches)
            ?: error("$name saw no $kind within ${seconds}s; it saw ${seen.takeLast(12)}")

    /**
     * Waits until the state that [kind] events report for [key], their first field, matches: at once
     * when the newest such event already did, even if an earlier wait skipped past it.
     */
    fun awaitState(kind: String, key: String, seconds: Long = 30, matches: (BotEvent) -> Boolean): BotEvent {
        latest["$kind\t$key"]?.takeIf(matches)?.let { return it }
        return await(kind, seconds) { it.fields.firstOrNull() == key && matches(it) }
    }

    private fun see(event: BotEvent) {
        seen += event
        event.fields.firstOrNull()?.let { latest["${event.kind}\t$it"] = event }
        when (event.kind) {
            "CONTENT" -> windows[event.fields[0]] = event.slots().toMutableMap()
            "SLOT" -> windows.getOrPut(event.fields[0]) { mutableMapOf() }[event.fields[2].toInt()] = event.fields.getOrElse(3) { "" }
        }
    }

    /**
     * Waits until [window], as the client has been told so far, satisfies [matches], and returns its slots by
     * name. Unlike [awaitSlot] it loses no update: every slot event, including those earlier waits skipped past,
     * goes into the view.
     */
    fun awaitView(window: String, seconds: Long = 30, matches: (Map<Int, String>) -> Boolean): Map<Int, String> {
        val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(seconds)
        while (true) {
            windows[window]?.let { if (matches(it)) return it.toMap() }
            val left = deadline - System.nanoTime()
            if (left <= 0) error("window $window never matched; the client shows ${windows[window]}")
            val event = poll(minOf(left, TimeUnit.SECONDS.toNanos(1))) ?: continue
            if (event.kind == "DISCONNECTED") error("$name was disconnected: ${event.fields}")
        }
    }

    /** Passes over every event received so far, so a later [sees] watches only what arrives after this call. */
    fun skipPending() {
        while (events.isNotEmpty()) poll(0)
    }

    /** How many events received so far, including those earlier waits skipped past, match [kind] and [matches]. */
    fun count(kind: String, matches: (BotEvent) -> Boolean = { true }): Int {
        skipPending()
        return seen.count { it.kind == kind && matches(it) }
    }

    /** Whether an event matching [kind] and [matches] arrives within [millis]; for proving something did not happen. */
    fun sees(kind: String, millis: Long, matches: (BotEvent) -> Boolean = { true }): Boolean =
        observe(kind, System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(millis), matches) != null

    /**
     * Waits until the open window shows [name] in [slot], whether the server sent that slot alone or
     * the whole window, as it does when it resynchronises after a refused click.
     */
    fun awaitSlot(slot: Int, name: String, seconds: Long = 30): BotEvent {
        val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(seconds)
        while (true) {
            val left = TimeUnit.NANOSECONDS.toSeconds(deadline - System.nanoTime()).coerceAtLeast(1)
            val event = awaitAny(setOf("SLOT", "CONTENT"), left)
            val shown = if (event.kind == "SLOT") event.fields[2].toInt() == slot && event.fields[3] == name else event.slots()[slot] == name
            if (shown) return event
            if (System.nanoTime() >= deadline) error("$name never showed in slot $slot; last ${seen.takeLast(6)}")
        }
    }

    private fun awaitAny(kinds: Set<String>, seconds: Long): BotEvent {
        val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(seconds)
        while (true) {
            val event = poll(TimeUnit.SECONDS.toNanos(1))
            if (event == null) {
                if (System.nanoTime() >= deadline) error("$name saw none of $kinds within ${seconds}s; it saw ${seen.takeLast(12)}")
                continue
            }
            if (event.kind == "DISCONNECTED") error("$name was disconnected: ${event.fields}")
            if (event.kind in kinds) return event
        }
    }
}

/**
 * A real Minecraft client joining this server as [name], driven line by line (ADR-0029). The jar
 * and the Java that runs it come from the system properties the build sets on servers that ask for
 * a client, as does whether ViaVersion bridges the client to this server. [packs] is how it answers
 * resource pack offers, `LOAD`, `LATE`, `DECLINE` or `SILENT` (the default), from the first offer on, the
 * configuration phase included. [cookies] start in the client's cookie jar, keyed `namespace:name`. Blocking: call it from a thread that may wait, never from a server
 * thread.
 */
class BotDriver(
    private val name: String,
    port: Int,
    packs: String? = null,
    cookies: Map<String, ByteArray> = emptyMap(),
) : BotEvents(name), AutoCloseable {
    private val process: Process
    private val input: PrintStream
    private val log = File("bot-$name.log")

    init {
        val jar = requireNotNull(System.getProperty("sculk.itest.bot.jar")) { "this server was not started with a test client" }
        val java = requireNotNull(System.getProperty("sculk.itest.bot.java")) { "this server was not started with a test client" }
        val translated = System.getProperty("sculk.itest.bot.translated").toBoolean()
        val command = listOf(java, "-Xmx256m", "-jar", jar, "127.0.0.1", port.toString(), name) +
            listOfNotNull(packs?.let { "packs=$it" }, "translated".takeIf { translated }) +
            cookies.map { (key, bytes) -> "cookie=$key=${HexFormat.of().formatHex(bytes)}" }
        process = ProcessBuilder(command)
            .redirectError(ProcessBuilder.Redirect.appendTo(log))
            .start()
        input = PrintStream(process.outputStream, true, Charsets.UTF_8)
        thread(name = "bot-$name", isDaemon = true) {
            try {
                process.inputStream.bufferedReader(Charsets.UTF_8).forEachLine { line ->
                    val parts = line.split('\t')
                    receive(BotEvent(parts.first(), parts.drop(1)))
                }
            } finally {
                end()
            }
        }
    }

    override fun exitFailure(): String? =
        if (process.isAlive) null else "$name exited with ${process.exitValue()}: ${log.readLines().takeLast(5)}"

    /** Types [text] into the open anvil's rename field. */
    fun rename(text: String) = send("RENAME", text)

    /** Selects the open merchant's offer at [index], which moves its ingredients into place. */
    fun selectTrade(index: Int) = send("TRADE", index.toString())

    fun click(slot: Int, kind: String = "LEFT", hotbar: Int? = null) {
        send("CLICK", slot.toString(), kind, *listOfNotNull(hotbar?.toString()).toTypedArray())
    }

    /** A whole drag with [button] (`LEFT`, `RIGHT` or `MIDDLE`) over [slots]: begin, each slot, end. */
    fun drag(button: String, vararg slots: Int) = send("DRAG", button, *slots.map(Int::toString).toTypedArray())

    /** A click exactly as given, as a modified client can send: any [window] and [state], mcprotocollib's [type] and [action] names. */
    fun rawClick(window: Int, state: Int, slot: Int, type: String, action: String) =
        send("RAWCLICK", window.toString(), state.toString(), slot.toString(), type, action)

    /** Sends [command], a bot command line split into its fields, [times] back to back; the bot reports `BURST times` once sent. */
    fun burst(times: Int, vararg command: String) = send("BURST", times.toString(), *command)

    /** Sends [command] [times] at [perSecond], as a macro would; the bot reports `BURST times` once sent. */
    fun burstAt(times: Int, perSecond: Int, vararg command: String) = send("BURST", times.toString(), perSecond.toString(), *command)

    fun closeWindow() = send("CLOSE")

    /** Presses the dialog button labelled [label] with [values] for its inputs, as `key` to text. */
    fun answerDialog(label: String, vararg values: Pair<String, Any>) =
        send("DIALOGCLICK", label, *values.map { (key, value) -> "$key=$value" }.toTypedArray())

    /** Presses [label] in the dialog shown before the current one, as a client forging an out-of-order press would. */
    fun replayDialog(label: String, vararg values: Pair<String, Any>) =
        send("DIALOGREPLAY", label, *values.map { (key, value) -> "$key=$value" }.toTypedArray())

    /** Opens entry [index] of the open dialog list, which a client does without telling the server. */
    fun openDialogEntry(index: Int) = send("DIALOGENTRY", index.toString())

    /** Closes the open sign editor with [lines], as a client's Done would. */
    fun sign(vararg lines: String) = send("SIGN", *lines)

    fun command(text: String) = send("COMMAND", text)

    private var transaction = 0

    /**
     * Asks the server to complete [text], as typing in the chat box does, and returns what it offered:
     * each completion with its plain-text tooltip, empty when it has none.
     */
    fun suggest(text: String, seconds: Long = 30): Map<String, String> {
        val id = (++transaction).toString()
        send("SUGGEST", id, text)
        val answer = await("SUGGESTIONS", seconds) { it.fields.first() == id }
        return answer.fields.drop(3).associate { it.substringBefore('=') to it.substringAfter('=') }
    }

    /** Types [text] into chat, unsigned as an offline-mode client sends it. */
    fun chat(text: String) = send("CHAT", text)

    /** Sends the custom click [key] (`namespace:value`), as clicking text that carries it does. */
    fun customClick(key: String) = send("CUSTOMCLICK", key)

    /** Answers later resource pack offers as [mode] says: `LOAD`, `LATE`, `DECLINE` or `SILENT`. */
    fun packMode(mode: String) = send("PACKMODE", mode)

    /** Replaces the client's cookie under [key], `namespace:name`, with [bytes], as a modified client can. */
    fun setCookie(key: String, bytes: ByteArray) = send("COOKIESET", key, HexFormat.of().formatHex(bytes))

    /** Sends [payload] on plugin channel [channel], as a modified client can. */
    fun pluginMessage(channel: String, payload: ByteArray) = send("PAYLOAD", channel, HexFormat.of().formatHex(payload))

    /** Hits entity [id], as a left click on it. */
    fun attack(id: Int) = send("ATTACK", id.toString())

    /** Uses entity [id] with [hand], `MAIN_HAND` or `OFF_HAND`, as a right click on it. */
    fun interact(id: Int, hand: String = "MAIN_HAND") = send("INTERACT", id.toString(), hand)

    /** Holds sneak for a moment and lets go, as a player standing up from a seat does. */
    fun sneak() {
        send("SNEAK", "ON")
        Thread.sleep(SNEAK_MILLIS)
        send("SNEAK", "OFF")
    }

    /** Holds exactly [keys] (forward, backward, left, right, jump, sneak, sprint) until the next call; none releases all. */
    fun hold(vararg keys: String) = send("INPUT", if (keys.isEmpty()) "NONE" else keys.joinToString(","))

    private fun send(vararg fields: String) {
        input.println(fields.joinToString("\t"))
    }

    override fun close() {
        runCatching { send("QUIT") }
        if (!process.waitFor(5, TimeUnit.SECONDS)) process.destroyForcibly()
    }
}

/** Long enough for the server to see sneak held across a tick. */
private const val SNEAK_MILLIS = 200L

/** The slots of a `CONTENT` event as slot number to name. */
fun BotEvent.slots(): Map<Int, String> = fields.drop(2).associate { field ->
    val (slot, name) = field.split(':', limit = 2)
    slot.toInt() to name
}
