package docs.pages.guides_connections

import docs.given.unreachable
import kotlinx.coroutines.test.runTest
import net.kyori.adventure.text.Component
import org.bukkit.Location
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import studio.sculk.SculkResult
import studio.sculk.Secret
import studio.sculk.connection.CookieCodec
import studio.sculk.connection.CookieSigner
import studio.sculk.connection.Favicon
import studio.sculk.connection.LinkType
import studio.sculk.connection.LoginAttempt
import studio.sculk.connection.LoginDecision
import studio.sculk.connection.LoginGates
import studio.sculk.connection.Motd
import studio.sculk.connection.OnFailure
import studio.sculk.connection.PingResponse
import studio.sculk.connection.PreloadKey
import studio.sculk.connection.Route
import studio.sculk.connection.ServerLinks
import studio.sculk.connection.StepResult
import studio.sculk.connection.TransferTarget
import studio.sculk.connection.paper.PaperConnections
import studio.sculk.connection.velocity.VelocityConnections
import studio.sculk.getOrThrow
import studio.sculk.testkit.FakeLoginGates
import studio.sculk.text.Text
import java.util.Locale
import java.util.UUID
import java.util.concurrent.atomic.AtomicInteger
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds

internal val connections: PaperConnections get() = unreachable()
internal val proxyConnections: VelocityConnections get() = unreachable()

internal class Ban(val reason: String)

internal class Profile(val ban: Ban?) : AutoCloseable {
    override fun close() {}
}

internal class Cosmetics

internal interface Database {
    suspend fun loadProfile(playerId: UUID): Profile
}

internal interface Store {
    suspend fun cosmetics(playerId: UUID): Cosmetics
}

internal interface LoginQueue {
    suspend fun admit(attempt: LoginAttempt): LoginDecision
}

internal interface Rules {
    suspend fun accepted(playerId: UUID): Boolean
}

internal interface Locales {
    fun update(playerId: UUID, locale: Locale)
}

internal val database: Database get() = unreachable()
internal val store: Store get() = unreachable()
internal val queue: LoginQueue get() = unreachable()
internal val rules: Rules get() = unreachable()
internal val locales: Locales get() = unreachable()
internal val cosmetics: PreloadKey<Cosmetics> get() = unreachable()
internal val cookieSecret: Secret get() = unreachable()
internal val staff: Set<UUID> get() = unreachable()
internal val staffLinks: ServerLinks get() = unreachable()
internal val iconBytes: ByteArray get() = unreachable()
internal val online: AtomicInteger get() = unreachable()
internal val tutorialSpawn: Location get() = unreachable()

internal fun installBans(gates: LoginGates) {
    gates.gate("bans") { LoginDecision.Allow }
}
