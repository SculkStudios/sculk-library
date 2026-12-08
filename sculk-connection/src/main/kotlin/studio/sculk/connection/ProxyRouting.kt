package studio.sculk.connection

import kotlinx.coroutines.CoroutineScope
import net.kyori.adventure.text.Component
import studio.sculk.SculkFailure
import studio.sculk.SculkHandle
import studio.sculk.SculkResult
import studio.sculk.annotation.SculkExperimental
import studio.sculk.annotation.SculkInternal
import studio.sculk.runtime.SculkLog
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.coroutines.CoroutineContext
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds

/** A player as routing sees them, on a proxy. */
@SculkExperimental
public data class RoutingPlayer(
    public val playerId: UUID,
    public val name: String,
    /** The host the client connected to, without the port, for forced-host style routing. */
    public val virtualHost: String?,
)

/** Why a player left a backend, as a kick rule sees it. */
@SculkExperimental
public data class KickContext(
    public val player: RoutingPlayer,
    /** The server that kicked the player or could not be reached. */
    public val server: String,
    /** The backend's reason, when it sent one. */
    public val reason: Component?,
    /** True when the player never got onto [server]: it was down, full or refused the login. */
    public val duringConnect: Boolean,
)

/** Where a routing rule sends a player. */
@SculkExperimental
public sealed interface Route {
    /** No opinion: the next rule decides, and the proxy's own configuration after the last. */
    @SculkExperimental
    public data object Default : Route

    /**
     * Each server in [servers] in turn, by its registered name, until one takes the player. A server
     * that cannot be reached or kicks the player while connecting moves on to the next.
     */
    @SculkExperimental
    public class To(public val servers: List<String>) : Route {
        init {
            require(servers.isNotEmpty()) { "A route needs at least one server." }
        }

        override fun toString(): String = "To($servers)"
    }

    /** Disconnects the player from the proxy with [reason]. */
    @SculkExperimental
    public class Disconnect(public val reason: Component) : Route {
        override fun toString(): String = "Disconnect($reason)"
    }
}

/** No server in a connect request took the player. */
@SculkExperimental
public class ConnectFailure(public val player: String, public val attempts: Map<String, String>) : SculkFailure() {
    override val message: String
        get() = "No server took $player: " + attempts.entries.joinToString("; ") { (server, why) -> "$server ($why)" } + "."
    override val hint: String get() = "Check that the servers are running and registered on the proxy."
}

/**
 * Routing on a proxy: which server a player joins first, where they go when a backend kicks them or
 * cannot be reached, and moving them on demand with a fallback chain. Rules run in the order added;
 * the first that answers anything other than [Route.Default] decides. Server names are the proxy's
 * registered names. Context: [studio.sculk.execution.ExecutionContext.Proxy]; rules may suspend
 * within their timeout, after which the proxy's own choice stands.
 */
@SculkExperimental
public interface ProxyRouting {
    /** The proxy's registered servers, by name. */
    public fun servers(): List<String>

    /** Adds a rule for the first server of every player who connects. */
    public fun initial(timeout: Duration = DEFAULT_TIMEOUT, rule: suspend (RoutingPlayer) -> Route): SculkHandle

    /** Adds a rule for players a backend kicked or could not take. */
    public fun onKick(timeout: Duration = DEFAULT_TIMEOUT, rule: suspend (KickContext) -> Route): SculkHandle

    /**
     * Moves [playerId] to the first of [servers] that takes them and returns its name; [ConnectFailure]
     * when none does, `InvalidInput` for an unknown server or a player who is not connected.
     */
    public suspend fun connect(playerId: UUID, servers: List<String>, timeout: Duration = CONNECT_TIMEOUT): SculkResult<String>

    @SculkExperimental
    public companion object {
        public val DEFAULT_TIMEOUT: Duration = 5.seconds
        public val CONNECT_TIMEOUT: Duration = 15.seconds
    }
}

/**
 * The rule runner and per-player fallback chains a proxy platform shares: [initialRoute] picks the
 * first hop and remembers the rest of the chain; [kickRoute] continues that chain when a connect
 * fails, and asks the kick rules otherwise.
 */
@SculkInternal
public class RoutingPipeline(private val scope: CoroutineScope, private val work: CoroutineContext, private val log: SculkLog) {
    private class Rule<C>(val timeout: Duration, val rule: suspend (C) -> Route)

    private val initialRules = CopyOnWriteArrayList<Rule<RoutingPlayer>>()
    private val kickRules = CopyOnWriteArrayList<Rule<KickContext>>()

    // What is left of the chain a route chose for each player, consumed as servers fail them.
    private val chains = ConcurrentHashMap<UUID, List<String>>()

    /** Adds an initial-route rule, abandoned after [timeout]; closing the handle removes it. */
    public fun addInitial(timeout: Duration, rule: suspend (RoutingPlayer) -> Route): SculkHandle = add(initialRules, Rule(timeout, rule))

    /** Adds a kick-route rule, abandoned after [timeout]; closing the handle removes it. */
    public fun addKick(timeout: Duration, rule: suspend (KickContext) -> Route): SculkHandle = add(kickRules, Rule(timeout, rule))

    private fun <C> add(rules: MutableList<Rule<C>>, rule: Rule<C>): SculkHandle {
        require(rule.timeout.isPositive()) { "A routing rule needs a positive timeout, but had ${rule.timeout}." }
        rules += rule
        return SculkHandle.once { rules.remove(rule) }
    }

    /** The first server for [player], keeping the rest of a chosen chain; null to leave the proxy's choice. */
    public suspend fun initialRoute(player: RoutingPlayer, known: (String) -> Boolean): Route {
        val route = decide(initialRules, player, player.name, "Initial route")
        return remember(player.playerId, route, known, exclude = null)
    }

    /** Where [context]'s player goes next: the rest of their chain on a failed connect, else what the kick rules say. */
    public suspend fun kickRoute(context: KickContext, known: (String) -> Boolean): Route {
        val id = context.player.playerId
        val remaining = chains.remove(id)?.filter { it != context.server && known(it) }.orEmpty()
        if (context.duringConnect && remaining.isNotEmpty()) {
            if (remaining.size > 1) chains[id] = remaining.drop(1)
            return Route.To(listOf(remaining.first()))
        }
        val route = decide(kickRules, context, context.player.name, "Kick route")
        return remember(id, route, known, exclude = context.server)
    }

    /** The player reached a server: the chain that got them there is done. */
    public fun connected(playerId: UUID) {
        chains.remove(playerId)
    }

    /** The player left the proxy: forget their chain. */
    public fun left(playerId: UUID) {
        chains.remove(playerId)
    }

    private fun remember(playerId: UUID, route: Route, known: (String) -> Boolean, exclude: String?): Route {
        if (route !is Route.To) return route
        val usable = route.servers.filter { it != exclude && known(it) }
        if (usable.size < route.servers.size) {
            log.warn("A route named servers the proxy does not have or that just failed: ${route.servers - usable.toSet()}.")
        }
        if (usable.isEmpty()) return Route.Default
        if (usable.size > 1) chains[playerId] = usable.drop(1) else chains.remove(playerId)
        return Route.To(listOf(usable.first()))
    }

    private suspend fun <C> decide(rules: List<Rule<C>>, context: C, player: String, what: String): Route {
        for (rule in rules.toList()) {
            val outcome = guarded(scope, work, log, player, what, rule.timeout, OnFailure.Allow) { rule.rule(context) }
            val route = (outcome as? Guarded.Done)?.value ?: Route.Default
            if (route != Route.Default) return route
        }
        return Route.Default
    }
}
