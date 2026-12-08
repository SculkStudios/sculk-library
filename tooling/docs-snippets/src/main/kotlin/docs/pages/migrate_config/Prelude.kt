package docs.pages.migrate_config

import docs.given.unreachable
import kotlinx.serialization.Serializable
import studio.sculk.SculkFailure
import studio.sculk.SculkResult
import studio.sculk.command.command
import studio.sculk.config.ConfigFile
import studio.sculk.config.Range
import studio.sculk.execution.withAsync

/** The configuration from step 1. */
@Serializable
data class Settings(val welcomeMessage: String = "<primary>Welcome!", val maxPlayers: Int = 100)

/** The loaded file from step 1. */
val settings: ConfigFile<Settings> get() = unreachable()
