package studio.sculk.chat

import net.kyori.adventure.audience.Audience
import net.kyori.adventure.sound.Sound
import net.kyori.adventure.text.Component
import net.kyori.adventure.text.TextReplacementConfig
import net.kyori.adventure.text.minimessage.MiniMessage
import net.kyori.adventure.text.minimessage.tag.resolver.TagResolver
import net.kyori.adventure.text.minimessage.tag.standard.StandardTags
import studio.sculk.SculkFailure
import studio.sculk.SculkHandle
import studio.sculk.SculkResult
import studio.sculk.text.Text
import studio.sculk.time.SculkClock
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicLong
import java.util.regex.Pattern

/** What the engine needs from a server, or from a test. */
internal interface ChatPlatform {
    fun online(): Collection<ChatPlayer>

    fun player(id: UUID): ChatPlayer?

    val console: Audience

    /** Plays [sound] to [viewer] on the viewer's own thread. */
    fun notify(viewer: ChatPlayer, sound: Sound)

    /** Removes the signed message with Paper signature [signature] from every client. */
    fun delete(signature: Any)

    fun prefetch(loader: suspend (UUID) -> Map<String, Any?>): SculkHandle

    fun warn(message: String, error: Throwable?)
}

/** A message the pipeline let through, ready to render per viewer. */
internal class Prepared(
    val sender: ChatPlayer,
    val channel: ChatChannel,
    val text: String,
    val rewritten: Boolean,
    val flags: List<String>,
    val recipients: List<ChatPlayer>,
    val mentioned: Map<UUID, Pattern>,
    /** Paper's signature of the original message, for deletion; null when unsigned. */
    val signature: Any?,
    private val render: (Prepared, ChatPlayer?) -> Component,
) {
    private val rendered = ConcurrentHashMap<Any, Component>()

    // Viewers who see the same template and values share one render; a mentioned viewer gets their own.
    fun render(viewer: ChatPlayer?): Component {
        val mention = viewer?.id?.takeIf { it in mentioned }
        val key = listOf(channel.format.template(sender, viewer), channel.values.values(sender, viewer), mention)
        return rendered.getOrPut(key) { render(this, viewer) }
    }
}

internal sealed class Decision {
    class Blocked(val reason: String) : Decision()

    class Deliver(val message: Prepared) : Decision()
}

/** The platform-free core every [Chat] shares: membership, the pipeline, mentions, rendering and records. */
internal class ChatEngine(
    channels: List<ChatChannel>,
    defaultChannel: ChatChannel,
    val settings: ChatSettings,
    private val text: Text,
    private val clock: SculkClock,
    private val platform: ChatPlatform,
) : Chat {
    private val all = CopyOnWriteArrayList<ChatChannel>()
    private val members = ConcurrentHashMap<String, MutableSet<UUID>>()
    private val focus = ConcurrentHashMap<UUID, String>()
    private val filters = CopyOnWriteArrayList<OrderedFilter>()
    private val mutes = CopyOnWriteArrayList<MuteCheck>()
    private val flagHandlers = CopyOnWriteArrayList<(FlaggedMessage) -> Unit>()
    private val relays = CopyOnWriteArrayList<ChatRelay>()
    private val records = ArrayDeque<ChatRecord>()
    private val mentionTimes = ConcurrentHashMap<UUID, ArrayDeque<Long>>()
    private val sequence = AtomicLong()
    private val playerMini: MiniMessage = MiniMessage.builder().tags(TagResolver.resolver(settings.allowedTags.map(::tagsOf))).build()

    override val values: ChatValueCache = ChatValueCache()

    override val defaultChannel: ChatChannel = defaultChannel

    init {
        all += defaultChannel
        channels.filter { it !== defaultChannel }.forEach { channel ->
            require(all.none { it.name == channel.name }) { "Two chat channels are named '${channel.name}'; rename one." }
            all += channel
        }
        all.forEach { members[it.name] = ConcurrentHashMap.newKeySet() }
    }

    override val channels: List<ChatChannel> get() = all.toList()

    override fun channel(name: String): ChatChannel? = all.firstOrNull { it.name == name }

    override fun addChannel(channel: ChatChannel): SculkResult<SculkHandle> {
        synchronized(all) {
            if (channel(channel.name) != null) return SculkFailure.InvalidInput("channel", "a name not in use", channel.name)
            members[channel.name] = ConcurrentHashMap.newKeySet()
            all += channel
        }
        if (channel.autoJoin) platform.online().filter { canRead(it, channel) }.forEach { members[channel.name]?.add(it.id) }
        return SculkResult.success(
            SculkHandle.once {
                all.remove(channel)
                members.remove(channel.name)
                focus.entries.removeIf { it.value == channel.name }
            },
        )
    }

    override fun join(player: UUID, channel: String): SculkResult<Unit> {
        val found = channel(channel) ?: return unknown(channel)
        val chatter = platform.player(player) ?: return offline(player)
        if (!canRead(chatter, found)) return SculkFailure.InvalidInput("channel", "a channel ${chatter.name} may read", channel)
        members[found.name]?.add(player)
        return SculkResult.ok()
    }

    override fun leave(player: UUID, channel: String): SculkResult<Unit> {
        channel(channel) ?: return unknown(channel)
        members[channel]?.remove(player)
        focus.remove(player, channel)
        return SculkResult.ok()
    }

    override fun focus(player: UUID, channel: String): SculkResult<Unit> {
        val joined = join(player, channel)
        if (joined is SculkFailure) return joined
        focus[player] = channel
        return SculkResult.ok()
    }

    override fun focused(player: UUID): ChatChannel = focus[player]?.let(::channel) ?: defaultChannel

    override fun memberships(player: UUID): Set<String> = members.filterValues { player in it }.keys.toSet()

    override fun filter(filter: ChatFilter, order: Int): SculkHandle {
        val entry = OrderedFilter(filter, order, sequence.incrementAndGet())
        synchronized(filters) {
            filters += entry
            val sorted = filters.sortedWith(compareBy({ it.order }, { it.sequence }))
            filters.clear()
            filters.addAll(sorted)
        }
        return SculkHandle.once { filters.remove(entry) }
    }

    override fun mute(check: MuteCheck): SculkHandle {
        mutes += check
        return SculkHandle.once { mutes.remove(check) }
    }

    override fun onFlag(handler: (FlaggedMessage) -> Unit): SculkHandle {
        flagHandlers += handler
        return SculkHandle.once { flagHandlers.remove(handler) }
    }

    override fun prefetch(loader: suspend (UUID) -> Map<String, Any?>): SculkHandle = platform.prefetch(loader)

    override fun relay(relay: ChatRelay): SculkHandle {
        relays += relay
        return SculkHandle.once { relays.remove(relay) }
    }

    override fun recent(): List<ChatRecord> = synchronized(records) { records.toList() }

    override fun delete(record: ChatRecord): SculkResult<Unit> {
        val signature = record.signature
            ?: return SculkFailure.UnsupportedCapability(
                "Deleting this message",
                "it carries no signature (offline mode, an unsigned client, or a message Sculk sent as a system message)",
            )
        platform.delete(signature)
        synchronized(records) { records.remove(record) }
        return SculkResult.ok()
    }

    override fun deleteRecent(sender: UUID): Int = recent().filter {
        it.sender == sender && it.signed
    }.count { delete(it) is SculkResult.Success }

    override fun speak(player: UUID, text: String, channel: String?): SculkResult<Unit> {
        val sender = platform.player(player) ?: return offline(player)
        return when (val decision = decide(sender, text, channel, null)) {
            is Decision.Blocked -> SculkFailure.InvalidInput("Chat message", "a message the filters allow", decision.reason)

            is Decision.Deliver -> {
                deliverAsSystem(decision.message)
                delivered(decision.message)
                SculkResult.ok()
            }
        }
    }

    override fun receive(message: RelayedChat): SculkResult<Unit> {
        val channel = channel(message.channel)?.takeIf { it.crossServer }
            ?: return SculkFailure.InvalidInput("relayed chat", "a cross-server channel", message.channel)
        val clean = sanitize(message.text).take(settings.maxLength)
        if (clean.isBlank()) return SculkFailure.InvalidInput("relayed chat", "text", "nothing")
        val sender = RemotePlayer(message.sender, sanitize(message.senderName).take(MAX_NAME))
        val prepared = Prepared(sender, channel, clean, false, emptyList(), readers(sender, channel), emptyMap(), null, ::build)
        deliverAsSystem(prepared)
        return SculkResult.ok()
    }

    fun playerJoined(player: ChatPlayer) {
        all.filter { it.autoJoin && canRead(player, it) }.forEach { members[it.name]?.add(player.id) }
    }

    fun playerLeft(player: UUID) {
        members.values.forEach { it.remove(player) }
        focus.remove(player)
        values.remove(player)
        mentionTimes.remove(player)
    }

    /**
     * Runs [raw] from [sender] through length, sanitising, mutes, the channel's speak rule and the
     * filters, then works out who reads it and who is mentioned. [signature] is kept for deletion.
     */
    fun decide(sender: ChatPlayer, raw: String, channelName: String?, signature: Any?): Decision {
        val channel = if (channelName ==
            null
        ) {
            focused(sender.id)
        } else {
            channel(channelName) ?: return Decision.Blocked("There is no channel $channelName.")
        }
        if (raw.length > settings.maxLength) return Decision.Blocked("Your message is longer than ${settings.maxLength} characters.")
        var text = sanitize(raw)
        if (text.isBlank()) return Decision.Blocked("Your message is empty.")
        for (check in mutes) {
            val reason = guarded("mute check", { check.muted(sender) }) { null }
            if (reason != null) return Decision.Blocked(reason)
        }
        if (sender.id !in members[channel.name].orEmpty()) return Decision.Blocked("You are not in ${channel.name}.")
        if (channel.speak?.let { sender.hasPermission(it.node) } == false) return Decision.Blocked("You cannot speak in ${channel.name}.")
        var rewritten = false
        val flags = ArrayList<String>()
        for (entry in filters) {
            val started = clock.monotonicNanos()
            val result = guarded("filter ${entry.filter.javaClass.name}", { entry.filter.check(FilterInput(sender, channel, text)) }) {
                FilterResult.Block("Your message could not be checked.")
            }
            val took = clock.monotonicNanos() - started
            if (took >
                settings.slowFilter.inWholeNanoseconds
            ) {
                platform.warn("Chat filter ${entry.filter.javaClass.name} took ${took / NANOS_PER_MICRO} µs", null)
            }
            when (result) {
                is FilterResult.Allow -> {}

                is FilterResult.Block -> {
                    if (flags.isNotEmpty()) flagged(FlaggedMessage(sender, channel.name, text, flags, false))
                    return Decision.Blocked(result.reason)
                }

                is FilterResult.Rewrite -> {
                    text = sanitize(result.text).take(settings.maxLength)
                    rewritten = true
                }

                is FilterResult.Flag -> flags += result.reason
            }
        }
        if (text.isBlank()) return Decision.Blocked("Your message is empty.")
        val readers = readers(sender, channel)
        val mentioned = mentions(sender, text, readers)
        return Decision.Deliver(Prepared(sender, channel, text, rewritten, flags, readers, mentioned, signature, ::build))
    }

    /** After a message reached its readers: mention cues, history, flags and relays. */
    fun delivered(message: Prepared, keepSignature: Boolean = true) {
        val sound = settings.mentions.sound
        if (sound != null) message.recipients.filter { it.id in message.mentioned }.forEach { platform.notify(it, sound) }
        if (message.sender !is RemotePlayer) {
            synchronized(records) {
                records.addLast(
                    ChatRecord(
                        message.sender.id,
                        message.sender.name,
                        message.channel.name,
                        message.text,
                        message.signature.takeIf {
                            keepSignature
                        },
                    ),
                )
                while (records.size > settings.history) records.removeFirst()
            }
        }
        if (message.flags.isNotEmpty()) flagged(FlaggedMessage(message.sender, message.channel.name, message.text, message.flags, true))
        if (message.channel.crossServer && message.sender !is RemotePlayer) {
            val relayed = RelayedChat(message.channel.name, message.sender.id, message.sender.name, message.text)
            relays.forEach { relay -> guarded("chat relay", { relay.publish(relayed) }) {} }
        }
    }

    /** The feedback a blocked sender sees. */
    fun blockedNotice(reason: String): Component = text.render(settings.blocked, "reason" to reason)

    /** Sends [message] to each reader and the console as a system message: unsigned. */
    fun deliverAsSystem(message: Prepared) {
        message.recipients.forEach { it.audience.sendMessage(message.render(it)) }
        platform.console.sendMessage(message.render(null))
    }

    private fun readers(sender: ChatPlayer, channel: ChatChannel): List<ChatPlayer> {
        val joined = members[channel.name] ?: return emptyList()
        return platform.online().filter { viewer ->
            viewer.id in joined && canRead(viewer, channel) &&
                guarded("recipients of ${channel.name}", { channel.recipients.includes(sender, viewer) }) { false }
        }
    }

    // Mentions reach readers the sender can see, a few per message and per window, so a vanished player never learns more than anyone else.
    private fun mentions(sender: ChatPlayer, text: String, readers: List<ChatPlayer>): Map<UUID, Pattern> {
        val mentions = settings.mentions
        if (!mentions.enabled || mentions.maxPerMessage == 0 || '@' !in text) return emptyMap()
        val found = LinkedHashMap<UUID, Pattern>()
        for (match in MENTION.findAll(text)) {
            if (found.size >= mentions.maxPerMessage) break
            val name = match.groupValues[1]
            val target = readers.firstOrNull { it.name.equals(name, ignoreCase = true) } ?: continue
            if (target.id == sender.id || target.id in found || !sender.canSee(target.id)) continue
            if (!allowMention(sender.id)) break
            found[target.id] =
                Pattern.compile("(?<![A-Za-z0-9_])@" + Pattern.quote(target.name) + "(?![A-Za-z0-9_])", Pattern.CASE_INSENSITIVE)
        }
        return found
    }

    private fun allowMention(sender: UUID): Boolean {
        val now = clock.monotonicNanos()
        val window = settings.mentions.window.inWholeNanoseconds
        val times = mentionTimes.computeIfAbsent(sender) { ArrayDeque() }
        synchronized(times) {
            while (times.isNotEmpty() && now - times.first() > window) times.removeFirst()
            if (times.size >= settings.mentions.perSender) return false
            times.addLast(now)
            return true
        }
    }

    private fun build(message: Prepared, viewer: ChatPlayer?): Component {
        val sender = message.sender
        var body = if (settings.formatting?.let { sender.hasPermission(it.node) } == true) {
            playerMini.deserialize(message.text)
        } else {
            Component.text(message.text)
        }
        val mention = viewer?.let { message.mentioned[it.id] }
        if (mention != null) {
            body = body.replaceText(
                TextReplacementConfig.builder()
                    .match(mention)
                    .replacement { match, _ -> text.render(settings.mentions.highlight, "mention" to match.group()) }
                    .build(),
            )
        }
        val values = LinkedHashMap<String, Any?>()
        values.putAll(this.values.of(sender.id))
        values.putAll(message.channel.values.values(sender, viewer))
        values["sender"] = sender.displayName
        values["sender_name"] = sender.name
        values["message"] = body
        values["channel"] = message.channel.name
        return text.render(message.channel.format.template(sender, viewer), values)
    }

    private fun canRead(player: ChatPlayer, channel: ChatChannel): Boolean = channel.read?.let { player.hasPermission(it.node) } ?: true

    private fun flagged(message: FlaggedMessage) {
        flagHandlers.forEach { handler -> guarded("flag handler", { handler(message) }) {} }
    }

    private inline fun <T> guarded(what: String, block: () -> T, fallback: () -> T): T = try {
        block()
    } catch (failure: Exception) {
        platform.warn("Chat $what failed", failure)
        fallback()
    }

    private fun unknown(channel: String): SculkResult<Unit> = SculkFailure.InvalidInput("channel", "a channel's name", channel)

    private fun offline(player: UUID): SculkResult<Unit> = SculkFailure.InvalidInput("player", "an online player", player.toString())

    private class OrderedFilter(val filter: ChatFilter, val order: Int, val sequence: Long)

    /** A sender on another server: no permissions, no position, seen by everyone. */
    private class RemotePlayer(override val id: UUID, override val name: String) : ChatPlayer {
        override val displayName: Component = Component.text(name)
        override val audience: Audience = Audience.empty()
        override val position: ChatPosition? = null

        override fun hasPermission(node: String): Boolean = false

        override fun canSee(other: UUID): Boolean = true
    }

    companion object {
        private val MENTION = Regex("(?<![A-Za-z0-9_])@([A-Za-z0-9_]{1,16})(?![A-Za-z0-9_])")
        private const val NANOS_PER_MICRO = 1_000
        private const val MAX_NAME = 32

        /**
         * [raw] without control characters, the `§` formatting sign or lone surrogates: the client would
         * obey a `§` inside plain text, and the others break lines or rendering.
         */
        fun sanitize(raw: String): String {
            val out = StringBuilder(raw.length)
            var index = 0
            while (index < raw.length) {
                val char = raw[index]
                when {
                    char.isHighSurrogate() && index + 1 < raw.length && raw[index + 1].isLowSurrogate() -> {
                        out.append(char).append(raw[index + 1])
                        index++
                    }

                    char.isSurrogate() || char.isISOControl() || char == '§' -> {}

                    else -> out.append(char)
                }
                index++
            }
            return out.toString()
        }

        private fun tagsOf(tag: PlayerTag): TagResolver = when (tag) {
            PlayerTag.COLOR -> StandardTags.color()
            PlayerTag.DECORATION -> StandardTags.decorations()
            PlayerTag.GRADIENT -> StandardTags.gradient()
            PlayerTag.RAINBOW -> StandardTags.rainbow()
            PlayerTag.RESET -> StandardTags.reset()
        }
    }
}
