package docs.pages.guides_web

import docs.given.unreachable
import org.bukkit.Bukkit
import org.bukkit.entity.Player
import org.junit.jupiter.api.Assertions.assertEquals
import studio.sculk.SculkFailure
import studio.sculk.SculkResult
import studio.sculk.Secret
import studio.sculk.execution.SculkScope
import studio.sculk.execution.withGlobal
import studio.sculk.getOrThrow
import studio.sculk.testkit.FakeWebEngine
import studio.sculk.web.ETag
import studio.sculk.web.FileRoot
import studio.sculk.web.RequestLimit
import studio.sculk.web.Routes
import studio.sculk.web.WebAuth
import studio.sculk.web.WebLimits
import studio.sculk.web.WebResponse
import studio.sculk.web.WebServer
import studio.sculk.web.WebSettings
import java.util.UUID
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds

internal interface Islands {
    fun level(island: UUID): Int?
}

internal interface Rewards {
    fun give(player: Player)
}

internal interface Stats {
    fun json(): String
}

internal interface Orders {
    fun accept(body: String)
}

internal interface Database {
    suspend fun ping(): SculkResult<Unit>
}

internal class WebConfig(val adminToken: Secret, val monitorKey: Secret, val webhookSecret: Secret)

internal val islands: Islands get() = unreachable()
internal val rewards: Rewards get() = unreachable()
internal val stats: Stats get() = unreachable()
internal val orders: Orders get() = unreachable()
internal val database: Database get() = unreachable()
internal val settings: WebConfig get() = unreachable()
internal val voteAuth: WebAuth get() = unreachable()
internal val webServer: WebServer get() = unreachable()
internal val routes: Routes get() = unreachable()
internal val scope: SculkScope get() = unreachable()
internal val body: String get() = unreachable()
internal val signature: String get() = unreachable()

internal fun buildPack(): ByteArray = unreachable()
