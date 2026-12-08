package docs.pages.guides_chat

import docs.given.unreachable
import kotlinx.serialization.Serializable
import net.kyori.adventure.text.Component
import org.bukkit.entity.Player
import studio.sculk.chat.Chat
import studio.sculk.chat.ChatChannel
import studio.sculk.chat.ChatFilters
import studio.sculk.chat.ChatFormat
import studio.sculk.chat.FilterResult
import studio.sculk.chat.FlaggedMessage
import studio.sculk.chat.Recipients
import studio.sculk.chat.testing.FakeChat
import studio.sculk.chat.testing.FakeChatPlayer
import studio.sculk.config.ConfigFile
import studio.sculk.getOrElse
import studio.sculk.getOrThrow
import studio.sculk.permission.Permission
import studio.sculk.ResourceScope
import studio.sculk.text.Text
import studio.sculk.text.TextHover
import studio.sculk.text.onClick
import studio.sculk.text.send
import java.util.UUID
import kotlin.time.Duration.Companion.minutes

// What the guide's prose says a plugin already holds.
val chat: Chat get() = unreachable()
val text: Text get() = unreachable()

interface Ranks {
    suspend fun load(player: UUID): String
}

val ranks: Ranks get() = unreachable()

interface WordList {
    fun matches(text: String): Boolean
}

val words: WordList get() = unreachable()

interface Mutes {
    fun reasonFor(player: UUID): String?
}

val mutes: Mutes get() = unreachable()
val staffLog: MutableList<FlaggedMessage> get() = unreachable()

@Serializable
data class Links(val docsUrl: String)

val settings: ConfigFile<Links> get() = unreachable()
val warpName: String get() = unreachable()
val price: Int get() = unreachable()

val target: Player get() = unreachable()

interface TradeSession {
    val scope: ResourceScope
}

val session: TradeSession get() = unreachable()

interface Trades {
    fun accept(player: UUID)
}

val trades: Trades get() = unreachable()
val alex: UUID get() = unreachable()
val sam: UUID get() = unreachable()
