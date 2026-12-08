package studio.sculk.chat.testing

import net.kyori.adventure.audience.Audience
import net.kyori.adventure.sound.Sound
import net.kyori.adventure.text.Component
import studio.sculk.SculkHandle
import studio.sculk.annotation.SculkExperimental
import studio.sculk.chat.Chat
import studio.sculk.chat.ChatChannel
import studio.sculk.chat.ChatEngine
import studio.sculk.chat.ChatPlatform
import studio.sculk.chat.ChatPlayer
import studio.sculk.chat.ChatPosition
import studio.sculk.chat.ChatSettings
import studio.sculk.chat.Decision
import studio.sculk.text.Text
import studio.sculk.time.SculkClock
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList

/**
 * A player for [FakeChat]: [permissions] are the nodes it holds, [hiddenFrom] the players it is
 * vanished from (they cannot see or mention it), [position] where range and world filters place it.
 */
@SculkExperimental
public class FakeChatPlayer(
    override val id: UUID,
    override val name: String,
    public val permissions: Set<String> = emptySet(),
    @Volatile override var position: ChatPosition? = ChatPosition("world", 0.0, 64.0, 0.0),
    public val hiddenFrom: Set<UUID> = emptySet(),
) : ChatPlayer {
    override val displayName: Component get() = Component.text(name)
    override val audience: Audience get() = Audience.empty()

    override fun hasPermission(node: String): Boolean = node in permissions

    // Only this fake's own players exist, so another fake's hiddenFrom is read through the chat.
    internal var visibility: (UUID) -> Boolean = { true }

    override fun canSee(other: UUID): Boolean = visibility(other)
}

/** What [FakeChat.chat] did with one message. */
@SculkExperimental
public class FakeDelivery(
    /** The reason the sender was shown, or null when it was delivered. */
    public val blocked: String?,
    /** What each reader saw, by id; the console's view is under null. Empty when blocked. */
    public val seen: Map<UUID?, Component>,
    /** Players the message mentioned, who also heard the cue when one is set. */
    public val mentioned: Set<UUID>,
    public val rewritten: Boolean,
)

/**
 * A [Chat] for tests of formats, channels, filters and mentions, without a server. It runs the same
 * pipeline as the Paper chat; [chat] stands in for a player typing and returns what every reader would
 * see.
 *
 * It cannot model signatures, so every message is unsigned and [delete] fails as on an offline-mode
 * server; and it cannot run suspending loaders without a scheduler, so [prefetch] throws: put values
 * into [values] directly. Thread-safe.
 */
@SculkExperimental
public class FakeChat private constructor(private val engine: ChatEngine, private val platform: FakePlatform) : Chat by engine {
    public constructor(
        defaultChannel: ChatChannel = ChatChannel("global"),
        channels: List<ChatChannel> = emptyList(),
        settings: ChatSettings = ChatSettings(),
        text: Text = Text.DEFAULT,
        clock: SculkClock = SculkClock.SYSTEM,
    ) : this(FakePlatform(), defaultChannel, channels, settings, text, clock)

    private constructor(
        platform: FakePlatform,
        defaultChannel: ChatChannel,
        channels: List<ChatChannel>,
        settings: ChatSettings,
        text: Text,
        clock: SculkClock,
    ) : this(ChatEngine(channels, defaultChannel, settings, text, clock, platform), platform)

    /** Warnings the chat would have logged: slow or failing filters, failing hooks. */
    public val warnings: List<String> get() = platform.warnings.toList()

    /** Joins [player] to the server: it joins every auto-join channel it may read. */
    public fun connect(player: FakeChatPlayer) {
        player.visibility = { other -> platform.players[other]?.let { player.id !in it.hiddenFrom } ?: false }
        platform.players[player.id] = player
        engine.playerJoined(player)
    }

    /** [player] leaves the server. */
    public fun disconnect(player: UUID) {
        platform.players.remove(player)
        engine.playerLeft(player)
    }

    /** [player] types [text] into chat, as Paper's chat event would deliver it. */
    public fun chat(player: UUID, text: String): FakeDelivery {
        val sender = requireNotNull(platform.players[player]) { "Connect $player before it chats." }
        return when (val decision = engine.decide(sender, text, null, null)) {
            is Decision.Blocked -> FakeDelivery(decision.reason, emptyMap(), emptySet(), false)

            is Decision.Deliver -> {
                val message = decision.message
                val seen = LinkedHashMap<UUID?, Component>()
                message.recipients.forEach { seen[it.id] = message.render(it) }
                seen[null] = message.render(null)
                engine.delivered(message)
                FakeDelivery(null, seen, message.mentioned.keys, message.rewritten)
            }
        }
    }

    /** The blocked notice [reason] renders as for the sender. */
    public fun blockedNotice(reason: String): Component = engine.blockedNotice(reason)
}

internal class FakePlatform : ChatPlatform {
    val players = ConcurrentHashMap<UUID, FakeChatPlayer>()
    val warnings = CopyOnWriteArrayList<String>()

    override fun online(): Collection<ChatPlayer> = players.values

    override fun player(id: UUID): ChatPlayer? = players[id]

    override val console: Audience = Audience.empty()

    override fun notify(viewer: ChatPlayer, sound: Sound) {}

    override fun delete(signature: Any) {
        error("A fake chat never has signed messages.")
    }

    override fun prefetch(loader: suspend (UUID) -> Map<String, Any?>): SculkHandle =
        throw UnsupportedOperationException("FakeChat runs no coroutines; put the values into chat.values instead.")

    override fun warn(message: String, error: Throwable?) {
        warnings += listOfNotNull(message, error?.toString()).joinToString(": ")
    }
}
