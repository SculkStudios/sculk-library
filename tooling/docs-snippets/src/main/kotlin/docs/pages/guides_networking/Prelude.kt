package docs.pages.guides_networking

import docs.given.unreachable
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.Serializable
import net.kyori.adventure.text.Component
import org.bukkit.Bukkit
import org.bukkit.command.CommandSender
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import studio.sculk.SculkFailure
import studio.sculk.SculkResult
import studio.sculk.Secret
import studio.sculk.execution.ExecutionContext
import studio.sculk.getOrThrow
import studio.sculk.network.MessageType
import studio.sculk.network.Network
import studio.sculk.network.NetworkSettings
import studio.sculk.network.PluginMessagingTransport
import studio.sculk.network.RequestType
import studio.sculk.network.valkey.ValkeyTransport
import studio.sculk.onFailure
import studio.sculk.testkit.FakeNetwork
import studio.sculk.testkit.FakePluginNetwork
import studio.sculk.testkit.FakeRuntime
import studio.sculk.valkey.ValkeyConnection
import studio.sculk.valkey.ValkeyKeys
import studio.sculk.valkey.ValkeySettings
import java.nio.file.Files
import java.nio.file.Path
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import kotlin.time.Duration.Companion.seconds

// The page's shared types, as its first example declares them.
@Serializable
internal data class Punished(val player: String, val reason: String)

@Serializable
internal data class WhereIs(val player: String)

@Serializable
internal data class Whereabouts(val server: String?)

internal val PUNISHED = MessageType("myplugin:punished", Punished.serializer())
internal val WHERE_IS = RequestType("myplugin:where-is", WhereIs.serializer(), Whereabouts.serializer())

internal val network: Network get() = unreachable()
internal val secret: Secret get() = unreachable()
internal val valkeyPassword: Secret get() = unreachable()
internal val sender: CommandSender get() = unreachable()

internal val proxyRuntime: FakeRuntime get() = unreachable()
internal val lobbyRuntime: FakeRuntime get() = unreachable()

/** The connection "Valkey reaches every server" opened, this server's name, and what the plugin does on its own. */
internal val valkey: ValkeyConnection get() = unreachable()
internal val serverName: String get() = unreachable()
internal val logger: java.util.logging.Logger get() = unreachable()

internal suspend fun reward(player: String): Unit = unreachable()

internal suspend fun startDailyEvent(): Unit = unreachable()

/** The players on this server, as the join and quit events of "Where players are" keep them, and one of them. */
internal val online: MutableSet<UUID> = ConcurrentHashMap.newKeySet()
internal val steve: UUID get() = unreachable()
