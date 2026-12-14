package docs.pages.guides_events

import com.velocitypowered.api.event.ResultedEvent
import com.velocitypowered.api.event.connection.LoginEvent
import docs.given.unreachable
import io.papermc.paper.event.player.AsyncChatEvent
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds
import net.kyori.adventure.text.Component
import org.bukkit.Location
import org.bukkit.entity.Player
import org.bukkit.event.player.PlayerJoinEvent
import org.bukkit.event.player.PlayerMoveEvent
import org.bukkit.event.player.PlayerQuitEvent
import studio.sculk.execution.SculkScope
import studio.sculk.annotation.SculkExperimental
import studio.sculk.event.Cancellable
import studio.sculk.event.EventPriority
import studio.sculk.event.Expiry
import studio.sculk.event.LocalEventBus
import studio.sculk.event.await
import studio.sculk.event.listen
import studio.sculk.event.next
import studio.sculk.event.observe
import studio.sculk.execution.delayTicks
import studio.sculk.paper.PlayerScopes
import studio.sculk.testkit.FakeExecutor
import studio.sculk.text.send
import studio.sculk.velocity.VelocityRuntime
import java.util.UUID
import studio.sculk.text.toPlainText

internal interface Accounts {
    fun save(id: UUID)
}

internal val accounts: Accounts get() = unreachable()

internal interface Bans {
    suspend fun isBanned(id: UUID): Boolean
}

internal val bans: Bans get() = unreachable()

interface Round {
    val players: Collection<Player>
    val isRunning: Boolean

    fun checkpoint(player: Player, to: Location)

    fun announceFirst(player: Player)
}

class ShopPurchase(val player: String, val item: String, var price: Int) : Cancellable {
    override var isCancelled: Boolean = false
}

internal val scope: SculkScope get() = unreachable()
internal val events: LocalEventBus get() = unreachable()
internal val sales: MutableList<String> get() = unreachable()
internal val executor: FakeExecutor get() = unreachable()

/** The player a vote was for. */
internal val voter: Player get() = unreachable()

internal fun grant(player: Player, points: Int): Unit = unreachable()

class VoteRewardEvent(val player: Player, var points: Int) :
    org.bukkit.event.Event(),
    org.bukkit.event.Cancellable {
    private var cancelled = false

    override fun isCancelled(): Boolean = cancelled

    override fun setCancelled(cancel: Boolean) {
        cancelled = cancel
    }

    override fun getHandlers(): org.bukkit.event.HandlerList = HANDLERS

    companion object {
        private val HANDLERS = org.bukkit.event.HandlerList()

        @JvmStatic
        fun getHandlerList(): org.bukkit.event.HandlerList = HANDLERS
    }
}
