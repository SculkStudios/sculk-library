package docs.pages.guides_discord

import docs.given.unreachable
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import org.bukkit.entity.Player
import org.junit.jupiter.api.Assertions.assertEquals
import studio.sculk.SculkFailure
import studio.sculk.SculkResult
import studio.sculk.Secret
import studio.sculk.discord.Checkbox
import studio.sculk.discord.ChoiceOption
import studio.sculk.discord.ClassicMessage
import studio.sculk.discord.ComponentsMessage
import studio.sculk.discord.DiscordBot
import studio.sculk.discord.DiscordCommandSpec
import studio.sculk.discord.DiscordMarkdown
import studio.sculk.discord.DiscordMessage
import studio.sculk.discord.DiscordPermissions
import studio.sculk.discord.InteractionIds
import studio.sculk.discord.Label
import studio.sculk.discord.Modal
import studio.sculk.discord.OptionValue
import studio.sculk.discord.RadioGroup
import studio.sculk.discord.Snowflake
import studio.sculk.discord.TextInput
import studio.sculk.execution.SculkScope
import studio.sculk.execution.withGlobal
import studio.sculk.getOrElse
import studio.sculk.getOrThrow
import studio.sculk.testkit.FakeAnswer
import studio.sculk.testkit.FakeDiscord
import java.time.Instant
import kotlin.time.Duration.Companion.minutes

internal class DiscordSettings(val statusWebhook: Secret, val botToken: Secret)

internal interface Economy {
    fun balance(name: String): Double
}

internal val settings: DiscordSettings get() = unreachable()
internal val economy: Economy get() = unreachable()
internal val status: ComponentsMessage get() = unreachable()
internal var lastStatusId: Snowflake? = null
internal val serverName: String get() = unreachable()
internal val online: Int get() = unreachable()
internal val version: String get() = unreachable()
internal val bot: DiscordBot get() = unreachable()
internal val staffChannel: Snowflake get() = unreachable()
internal val staff: Set<Snowflake> get() = unreachable()
internal val scope: SculkScope get() = unreachable()
internal val commands: List<DiscordCommandSpec> get() = unreachable()

internal fun confirmBan(player: Player, buttonId: String): DiscordMessage = unreachable()

internal fun banned(player: Player): DiscordMessage = unreachable()
