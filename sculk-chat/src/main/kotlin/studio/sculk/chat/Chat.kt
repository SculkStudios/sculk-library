package studio.sculk.chat

import net.kyori.adventure.audience.Audience
import net.kyori.adventure.key.Key
import net.kyori.adventure.sound.Sound
import net.kyori.adventure.text.Component
import studio.sculk.SculkHandle
import studio.sculk.SculkResult
import studio.sculk.annotation.SculkExperimental
import studio.sculk.permission.Permission
import studio.sculk.text.TagNames
import java.util.UUID
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

/**
 * Chat for one plugin: channels with per-viewer formats, mentions, an ordered filter pipeline and
 * moderation hooks, built on Paper's `AsyncChatEvent` and `ChatRenderer` so a player's signed message
 * keeps its signature and stays reportable (ADR-0054). Create it with `Chat(runtime)`; it ends with
 * the runtime's scope.
 *
 * Thread-safe. Paper fires chat off the main thread, and on Folia off every region thread, so
 * formats, [ChatValues], [Recipients], filters and [MuteCheck]s run there and must neither block nor
 * touch the world: read what they need from caches ([values], [prefetch]). A mention's sound plays
 * on the mentioned player's own thread.
 */
@SculkExperimental
public interface Chat {
    /** Every channel, the default first. */
    public val channels: List<ChatChannel>

    /** Where a player's chat goes until they focus another channel. */
    public val defaultChannel: ChatChannel

    /** Values kept per player for formats to read without blocking: `<rank>` from `values.put(id, mapOf("rank" to ...))`. */
    public val values: ChatValueCache

    /**
     * Adds [channel]; closing the handle removes it and its members. A name already in use is
     * [studio.sculk.SculkFailure.InvalidInput].
     */
    public fun addChannel(channel: ChatChannel): SculkResult<SculkHandle>

    /** The channel named [name], or null. */
    public fun channel(name: String): ChatChannel?

    /** Joins [player] to [channel]; refused when they lack its read permission or it does not exist. */
    public fun join(player: UUID, channel: String): SculkResult<Unit>

    /** Removes [player] from [channel]; their focus returns to the default channel if it was there. */
    public fun leave(player: UUID, channel: String): SculkResult<Unit>

    /** Sends [player]'s plain chat to [channel] from now on; they join it if they may. */
    public fun focus(player: UUID, channel: String): SculkResult<Unit>

    /** The channel [player]'s chat goes to. */
    public fun focused(player: UUID): ChatChannel

    /** The channels [player] reads. */
    public fun memberships(player: UUID): Set<String>

    /** Adds [filter] to the pipeline; lower [order] runs first, equal orders in the order added. */
    public fun filter(filter: ChatFilter, order: Int = 0): SculkHandle

    /** Adds a mute check, asked before every filter. One that throws blocks the message, as a filter that throws does. */
    public fun mute(check: MuteCheck): SculkHandle

    /** Runs [handler] for every message a filter flagged, after it was delivered or blocked. */
    public fun onFlag(handler: (FlaggedMessage) -> Unit): SculkHandle

    /**
     * Loads values for each player who joins with [loader], off the tick threads, into [values], so a
     * format never waits on a database. A load belongs to one login and is discarded after quit, even if the player rejoins.
     */
    public fun prefetch(loader: suspend (UUID) -> Map<String, Any?>): SculkHandle

    /**
     * Sends [text] from [player] to [channel] (their focused one when null) through the same pipeline as
     * typed chat, as a system message: unsigned, so not reportable. For channel commands such as
     * `/g hello`. A blocked message returns [studio.sculk.SculkFailure.InvalidInput] with the reason.
     */
    public fun speak(player: UUID, text: String, channel: String? = null): SculkResult<Unit>

    /** The last messages delivered, newest last, at most [ChatSettings.history]. */
    public fun recent(): List<ChatRecord>

    /**
     * Removes [record] from every client's chat, through the signature it was sent with. Unsigned
     * messages (offline mode, [speak], relayed) cannot be removed:
     * [studio.sculk.SculkFailure.UnsupportedCapability].
     */
    public fun delete(record: ChatRecord): SculkResult<Unit>

    /** Removes every recent signed message from [sender]; returns how many. */
    public fun deleteRecent(sender: UUID): Int

    /** Hands every message on a cross-server channel to [relay] after delivery here. */
    public fun relay(relay: ChatRelay): SculkHandle

    /**
     * Shows a message another server relayed, to the readers of its channel here, as a system message.
     * The text is checked again here: control characters removed, length bounded.
     */
    public fun receive(message: RelayedChat): SculkResult<Unit>
}

/** A player as chat sees them: enough to format, filter and route a message, read without blocking. */
@SculkExperimental
public interface ChatPlayer {
    public val id: UUID
    public val name: String
    public val displayName: Component

    /** Where to send what this player should see; on Paper, the `Player`. */
    public val audience: Audience

    /** Where the player stood when last seen moving, or null when unknown (a relayed sender). */
    public val position: ChatPosition?

    /** Whether the player holds [node]; always false for a sender on another server. */
    public fun hasPermission(node: String): Boolean

    /** Whether this player may see [other]: false for a player vanished from them. */
    public fun canSee(other: UUID): Boolean
}

/** A block position in a world, captured on the player's own thread. */
@SculkExperimental
public class ChatPosition(public val world: String, public val x: Double, public val y: Double, public val z: Double) {
    /** Squared distance to [other], or null when they are in different worlds. */
    public fun distanceSquared(other: ChatPosition): Double? {
        if (world != other.world) return null
        val dx = x - other.x
        val dy = y - other.y
        val dz = z - other.z
        return dx * dx + dy * dy + dz * dz
    }
}

/**
 * A named channel. [read] and [speak] are checked when a player joins and on every message; who of
 * the readers sees a message is then narrowed by [recipients]. [crossServer] channels go to the
 * [ChatRelay], when one is set.
 */
@SculkExperimental
public class ChatChannel(
    public val name: String,
    public val format: ChatFormat = ChatFormat.DEFAULT,
    public val read: Permission? = null,
    public val speak: Permission? = null,
    public val recipients: Recipients = Recipients.EVERYONE,
    /** Whether every player who may read it joins it on joining the server. */
    public val autoJoin: Boolean = true,
    public val crossServer: Boolean = false,
    /** Extra placeholders for the format, per sender and viewer (null: the console). Must not block. */
    public val values: ChatValues = ChatValues.NONE,
) {
    init {
        TagNames.requireValid(name, "Channel")
    }

    override fun toString(): String = "ChatChannel($name)"
}

/**
 * The trusted MiniMessage template a viewer sees a message in. Templates come from code or
 * configuration, never from players. Placeholders: `<sender>` (display name), `<sender_name>`,
 * `<message>`, `<channel>`, the sender's [ChatValueCache] entries and the channel's [ChatValues].
 */
@SculkExperimental
public fun interface ChatFormat {
    /** The template [viewer] sees [sender]'s message in; [viewer] is null for the console. */
    public fun template(sender: ChatPlayer, viewer: ChatPlayer?): String

    @SculkExperimental
    public companion object {
        /** `<sender>: <message>`, roughly vanilla's look. */
        public val DEFAULT: ChatFormat = of("<sender><gray>:</gray> <message>")

        /** The same [template] for every viewer. */
        public fun of(template: String): ChatFormat = ChatFormat { _, _ -> template }
    }
}

/** Placeholders a channel adds per sender and viewer; read from caches only. */
@SculkExperimental
public fun interface ChatValues {
    /** Placeholder values for a message from [sender] as [viewer] sees it, or for the console and logs when [viewer] is null. */
    public fun values(sender: ChatPlayer, viewer: ChatPlayer?): Map<String, Any?>

    @SculkExperimental
    public companion object {
        public val NONE: ChatValues = ChatValues { _, _ -> emptyMap() }
    }
}

/** Which of a channel's readers see a sender's message. Runs on the chat thread; must not block. */
@SculkExperimental
public fun interface Recipients {
    /** Whether [viewer] receives a message [sender] wrote. */
    public fun includes(sender: ChatPlayer, viewer: ChatPlayer): Boolean

    @SculkExperimental
    public companion object {
        public val EVERYONE: Recipients = Recipients { _, _ -> true }

        /** Viewers in the sender's world. A sender or viewer with no known position is left out. */
        public val SAME_WORLD: Recipients = Recipients { sender, viewer ->
            val from = sender.position
            val to = viewer.position
            from != null && to != null && from.world == to.world
        }

        /** Viewers within [blocks] of the sender in the same world, by the positions last seen. */
        public fun range(blocks: Double): Recipients {
            require(blocks > 0) { "A chat range must be positive, not $blocks." }
            val limit = blocks * blocks
            return Recipients { sender, viewer ->
                val from = sender.position
                val to = viewer.position
                val distance = if (from != null && to != null) from.distanceSquared(to) else null
                sender.id == viewer.id || (distance != null && distance <= limit)
            }
        }

        /** Viewers holding [permission]. */
        public fun permission(permission: Permission): Recipients = Recipients { _, viewer -> viewer.hasPermission(permission.node) }

        /** Viewers every one of [all] includes. */
        public fun all(vararg all: Recipients): Recipients {
            val copy = all.toList()
            return Recipients { sender, viewer -> copy.all { it.includes(sender, viewer) } }
        }
    }
}

/** Answers whether a player is muted, from a cache: the reason shown to them, or null when they may speak. */
@SculkExperimental
public fun interface MuteCheck {
    /** The reason shown to [player] when they are muted, or null when they may speak. */
    public fun muted(player: ChatPlayer): String?
}

/** Style tags a player with [ChatSettings.formatting] may use in their own messages. */
@SculkExperimental
public enum class PlayerTag {
    /** Named and hex colours: `<red>`, `<#ff8800>`. */
    COLOR,

    /** Bold, italic, underlined, strikethrough and obfuscated. */
    DECORATION,
    GRADIENT,
    RAINBOW,
    RESET,
}

/** How mentions work. Null [sound] plays none. */
@SculkExperimental
public class MentionSettings(
    public val enabled: Boolean = true,
    /** The trusted template a mention is shown in to the mentioned player; `<mention>` is the `@name` text. */
    public val highlight: String = "<yellow><mention></yellow>",
    public val sound: Sound? = Sound.sound(Key.key("minecraft", "entity.experience_orb.pickup"), Sound.Source.PLAYER, 1f, 1f),
    /** Distinct players one message can notify; further mentions show as plain text. */
    public val maxPerMessage: Int = 3,
    /** Notifications one sender may cause per [window]; past that, mentions show as plain text. */
    public val perSender: Int = 6,
    public val window: Duration = 30.seconds,
) {
    init {
        require(maxPerMessage >= 0 && perSender >= 0) { "Mention limits cannot be negative." }
        require(window.isPositive()) { "A mention window must be positive." }
    }
}

/** Settings fixed for the life of a [Chat]. */
@SculkExperimental
public class ChatSettings(
    /** Longest message accepted, in UTF-16 units; the vanilla client sends at most 256. Longer is blocked. */
    public val maxLength: Int = 256,
    /** Who may style their own messages, and with which tags. Null: nobody; every message is plain text. */
    public val formatting: Permission? = null,
    public val allowedTags: Set<PlayerTag> = setOf(PlayerTag.COLOR, PlayerTag.DECORATION, PlayerTag.RESET),
    public val mentions: MentionSettings = MentionSettings(),
    /** The trusted template a blocked sender sees; `<reason>` is the filter's reason, unparsed. */
    public val blocked: String = "<red><reason></red>",
    /**
     * When a filter rewrote a message, send it as unsigned system messages so the original text never
     * reaches a client. Off by default: the message stays signed and reportable, and the original
     * still travels in the signed body a modified client can read.
     */
    public val unsignedWhenRewritten: Boolean = false,
    /** Messages kept for [Chat.recent] and [Chat.deleteRecent]. */
    public val history: Int = 100,
    /** A filter slower than this is logged by name; it is not interrupted. */
    public val slowFilter: Duration = 5.milliseconds,
) {
    init {
        require(maxLength in 1..MAX_LENGTH) { "maxLength must be 1 to $MAX_LENGTH, not $maxLength." }
        require(history >= 0) { "history cannot be negative." }
    }

    @SculkExperimental
    public companion object {
        /** The most any message may hold, whatever a plugin sets. */
        public const val MAX_LENGTH: Int = 4096
    }
}

/** A message delivered here: kept for moderation. [signature] is Paper's `SignedMessage.Signature`, if any. */
@SculkExperimental
public class ChatRecord internal constructor(
    public val sender: UUID,
    public val senderName: String,
    public val channel: String,
    public val text: String,
    internal val signature: Any?,
) {
    /** Whether [Chat.delete] can remove it from clients. */
    public val signed: Boolean get() = signature != null

    override fun toString(): String = "ChatRecord($senderName in $channel: $text)"
}

/** A message a filter flagged; [delivered] is false when another filter blocked it. */
@SculkExperimental
public class FlaggedMessage(
    public val sender: ChatPlayer,
    public val channel: String,
    public val text: String,
    public val reasons: List<String>,
    public val delivered: Boolean,
)

/** A message crossing servers on a [ChatChannel.crossServer] channel. */
@SculkExperimental
public class RelayedChat(
    public val channel: String,
    public val sender: UUID,
    public val senderName: String,
    public val text: String,
    /** The server it was typed on, for formats that show it; null when unknown. */
    public val server: String? = null,
)

/**
 * Carries cross-server messages, typically over `sculk-network`: publish each message as a typed
 * message and call [Chat.receive] where it arrives. Called on the chat thread; must not block.
 */
@SculkExperimental
public fun interface ChatRelay {
    /** Sends [message] to the other servers; delivery is the relay's concern and must not block the chat thread. */
    public fun publish(message: RelayedChat)
}

/**
 * Per-player values for formats, filled by [Chat.prefetch] or by the plugin, removed when the player
 * leaves. Thread-safe.
 */
@SculkExperimental
public class ChatValueCache internal constructor() {
    private val entries = java.util.concurrent.ConcurrentHashMap<UUID, Map<String, Any?>>()

    /** Replaces [player]'s values; names follow the placeholder naming rule. */
    public fun put(player: UUID, values: Map<String, Any?>) {
        values.keys.forEach { TagNames.requireValid(it, "Chat value") }
        entries[player] = values.toMap()
    }

    /** Sets [name] to [value] for [player], keeping their other values; [name] follows the placeholder naming rule. */
    public fun set(player: UUID, name: String, value: Any?) {
        TagNames.requireValid(name, "Chat value")
        entries.compute(player) { _, old -> (old ?: emptyMap()) + (name to value) }
    }

    /** [player]'s values; empty when none were set. */
    public fun of(player: UUID): Map<String, Any?> = entries[player] ?: emptyMap()

    /** Forgets every value set for [player]; call it when they leave. */
    public fun remove(player: UUID) {
        entries.remove(player)
    }
}
