package studio.sculk.testkit

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.delay
import net.kyori.adventure.audience.Audience
import net.kyori.adventure.text.Component
import studio.sculk.SculkFailure
import studio.sculk.SculkHandle
import studio.sculk.SculkResult
import studio.sculk.annotation.SculkExperimental
import studio.sculk.connection.ChatVisibility
import studio.sculk.connection.ClientInfo
import studio.sculk.connection.ClientInfos
import studio.sculk.connection.ConfigurationSteps
import studio.sculk.connection.ConfiguringPlayer
import studio.sculk.connection.ConnectFailure
import studio.sculk.connection.CookieCodec
import studio.sculk.connection.CookieKey
import studio.sculk.connection.Cookies
import studio.sculk.connection.KickContext
import studio.sculk.connection.LinkService
import studio.sculk.connection.LoginAttempt
import studio.sculk.connection.LoginConnection
import studio.sculk.connection.LoginDecision
import studio.sculk.connection.LoginGates
import studio.sculk.connection.LoginPipeline
import studio.sculk.connection.MainHand
import studio.sculk.connection.OnFailure
import studio.sculk.connection.ParticleLevel
import studio.sculk.connection.PreloadKey
import studio.sculk.connection.ProxyRouting
import studio.sculk.connection.Route
import studio.sculk.connection.RoutingPipeline
import studio.sculk.connection.RoutingPlayer
import studio.sculk.connection.ServerLinks
import studio.sculk.connection.StepPhase
import studio.sculk.connection.StepPipeline
import studio.sculk.connection.StepResult
import studio.sculk.connection.TransferTarget
import studio.sculk.connection.Transfers
import studio.sculk.connection.decodeReceived
import studio.sculk.connection.encodeChecked
import java.net.InetAddress
import java.util.Locale
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.coroutines.EmptyCoroutineContext
import kotlin.time.Duration

/**
 * Connected clients in memory for [Cookies], [Transfers], [LinkService] and [ClientInfos]: each client
 * keeps a cookie jar the test can read and tamper with, as a modified client can, and records the
 * transfers and links it was sent. Cookie keys default to [pluginName]'s namespace.
 *
 * The fake refuses what it cannot model: payloads above [Cookies.MAX_PAYLOAD] and players who are not
 * connected fail exactly as on a server, and a client marked [silent] never answers a read, which then
 * fails with [SculkFailure.Timeout] after the read's timeout in the test's virtual time.
 *
 * ```kotlin
 * val clients = FakeConnections()
 * clients.connect(steve)
 * clients.store(steve, key, "token")
 * clients.forgeCookie(steve, key.asString, "forged".toByteArray())
 * ```
 */
@SculkExperimental
public class FakeConnections(pluginName: String = "test") :
    Cookies,
    Transfers,
    LinkService,
    ClientInfos {
    private val namespace = CookieKey.namespaceOf(pluginName)
    private val clients = ConcurrentHashMap<UUID, Client>()
    private val sentTransfers = CopyOnWriteArrayList<Pair<UUID, TransferTarget>>()
    private val providers = CopyOnWriteArrayList<(UUID) -> ServerLinks?>()
    private val handlers = CopyOnWriteArrayList<(UUID, ClientInfo) -> Unit>()

    // The cookies of clients a transfer sent away, until they connect again.
    private val travelling = ConcurrentHashMap<UUID, ConcurrentHashMap<String, ByteArray>>()

    private class Client(@Volatile var info: ClientInfo, val jar: ConcurrentHashMap<String, ByteArray>) {
        @Volatile var links: ServerLinks? = null

        @Volatile var transferred = false
    }

    /** Players whose clients never answer a cookie read. */
    public val silent: MutableSet<UUID> = ConcurrentHashMap.newKeySet()

    /** The links every client is sent on [connect]. */
    @Volatile public var globalLinks: ServerLinks = ServerLinks.NONE
        private set

    /** Every transfer sent, in order. */
    public val transfers: List<Pair<UUID, TransferTarget>> get() = sentTransfers.toList()

    /** Connects [playerId] with [info] and sends them their links, as joining does. */
    public fun connect(playerId: UUID, info: ClientInfo = DEFAULT_INFO) {
        val client = Client(info, travelling.remove(playerId) ?: ConcurrentHashMap())
        clients[playerId] = client
        client.links = providers.firstNotNullOfOrNull { it(playerId) } ?: globalLinks
    }

    /**
     * Disconnects [playerId]. A client sent a [transfer] keeps its cookie jar for the next [connect]; any other
     * loses it, as a client that quits does.
     */
    public fun disconnect(playerId: UUID) {
        val client = clients.remove(playerId) ?: return
        if (client.transferred) travelling[playerId] = client.jar
    }

    /** The bytes [playerId]'s client holds under [key], `namespace:name`, or null; also while a transfer has it on its way. */
    public fun clientCookie(playerId: UUID, key: String): ByteArray? = (clients[playerId]?.jar ?: travelling[playerId])?.get(key)?.copyOf()

    /** Replaces what [playerId]'s client holds under [key] with [bytes], as a modified client can. */
    public fun forgeCookie(playerId: UUID, key: String, bytes: ByteArray) {
        client(playerId).jar[key] = bytes.copyOf()
    }

    /** The links [playerId]'s client was last sent, or null when it was sent none. */
    public fun linksOf(playerId: UUID): ServerLinks? = clients[playerId]?.links

    /** The client of [playerId] changes its settings to [info]; change handlers run on this thread. */
    public fun changeSettings(playerId: UUID, info: ClientInfo) {
        client(playerId).info = info
        handlers.forEach { it(playerId, info) }
    }

    override fun <T : Any> key(name: String, codec: CookieCodec<T>): CookieKey<T> = CookieKey.of(namespace, name, codec)

    override fun <T : Any> store(playerId: UUID, key: CookieKey<T>, value: T): SculkResult<Unit> {
        val client = clients[playerId] ?: return offline(playerId)
        return when (val bytes = key.encodeChecked(value)) {
            is SculkResult.Success -> {
                client.jar[key.asString] = bytes.value
                SculkResult.ok()
            }

            is SculkFailure -> bytes
        }
    }

    override suspend fun <T : Any> read(playerId: UUID, key: CookieKey<T>, timeout: Duration): SculkResult<T?> {
        val client = clients[playerId] ?: return offline(playerId)
        if (silent.contains(playerId)) {
            delay(timeout)
            return SculkFailure.Timeout("read cookie ${key.asString}", timeout)
        }
        return key.decodeReceived(client.jar[key.asString]?.copyOf())
    }

    override fun transfer(playerId: UUID, target: TransferTarget): SculkResult<Unit> {
        val client = clients[playerId] ?: return offline(playerId)
        client.transferred = true
        sentTransfers += playerId to target
        return SculkResult.ok()
    }

    override fun global(links: ServerLinks) {
        globalLinks = links
    }

    override fun perPlayer(provider: (UUID) -> ServerLinks?): SculkHandle {
        providers += provider
        return SculkHandle.once { providers.remove(provider) }
    }

    override fun send(playerId: UUID, links: ServerLinks): SculkResult<Unit> {
        val client = clients[playerId] ?: return offline(playerId)
        client.links = links
        return SculkResult.ok()
    }

    override fun info(playerId: UUID): ClientInfo? = clients[playerId]?.info

    override fun onChange(handler: (UUID, ClientInfo) -> Unit): SculkHandle {
        handlers += handler
        return SculkHandle.once { handlers.remove(handler) }
    }

    private fun client(playerId: UUID): Client = clients[playerId] ?: error("$playerId is not connected.")

    private fun <T> offline(playerId: UUID): SculkResult<T> = SculkFailure.InvalidInput("player", "a connected player", playerId.toString())

    @SculkExperimental
    public companion object {
        /** A vanilla English client at render distance 12. */
        public val DEFAULT_INFO: ClientInfo = ClientInfo(
            locale = Locale.US,
            viewDistance = 12,
            chatVisibility = ChatVisibility.FULL,
            chatColours = true,
            mainHand = MainHand.RIGHT,
            particles = ParticleLevel.ALL,
            textFiltering = false,
            allowsServerListing = true,
            brand = "vanilla",
        )
    }
}

/**
 * The real login pipeline driven by the test: [attempt] runs every preload and gate for a made-up
 * login exactly as a server would, in [scope] (a `runTest` scope gives virtual time for timeouts).
 * Cookies at login come from [cookies] when given; without them a read fails as unsupported, as on
 * Paper before 1.21.7 and on Velocity.
 */
@SculkExperimental
public class FakeLoginGates(
    scope: CoroutineScope,
    public val log: RecordingLog = RecordingLog(),
    private val cookies: FakeConnections? = null,
) : LoginGates {
    private val pipeline = LoginPipeline(scope, log, EmptyCoroutineContext)

    /** Players with loaded values held. */
    public val heldCount: Int get() = pipeline.heldCount

    override fun gate(name: String, timeout: Duration, onFailure: OnFailure, check: suspend (LoginAttempt) -> LoginDecision): SculkHandle =
        pipeline.gate(name, timeout, onFailure, check)

    override fun <T : Any> preload(
        key: PreloadKey<T>,
        timeout: Duration,
        onFailure: OnFailure,
        load: suspend (LoginAttempt) -> T,
    ): SculkHandle = pipeline.preload(key, timeout, onFailure, load)

    override fun <T : Any> preloaded(playerId: UUID, key: PreloadKey<T>): T? = pipeline.preloaded(playerId, key)

    /** Logs in [name] as [playerId]; their cookies, when [cookies] was given, are those of that player's fake client. */
    public suspend fun attempt(
        name: String,
        playerId: UUID = UUID.nameUUIDFromBytes("OfflinePlayer:$name".toByteArray()),
        address: InetAddress? = InetAddress.getLoopbackAddress(),
        virtualHost: String? = "localhost",
        transferred: Boolean = false,
    ): LoginDecision = pipeline.admit(
        object : LoginConnection {
            override val playerId: UUID = playerId
            override val name: String = name
            override val address: InetAddress? = address
            override val virtualHost: String? = virtualHost
            override val transferred: Boolean = transferred

            override suspend fun readCookie(key: String): SculkResult<ByteArray?> =
                cookies?.let { SculkResult.success(it.clientCookie(playerId, key)) }
                    ?: SculkFailure.UnsupportedCapability("Login cookies", "this fake was made without a FakeConnections")
        },
    )

    /** The player joined: what was loaded for them is kept until [leave]. */
    public fun join(playerId: UUID): Unit = pipeline.joined(playerId)

    /** The player's connection ended at whatever stage: what was loaded for them is released. */
    public fun leave(playerId: UUID): Unit = pipeline.closed(playerId)
}

/** The real configuration-step runner driven by the test through [configure]. */
@SculkExperimental
public class FakeConfigurationSteps(
    scope: CoroutineScope,
    override val phase: StepPhase = StepPhase.CONFIGURATION,
    public val log: RecordingLog = RecordingLog(),
) : ConfigurationSteps {
    private val pipeline = StepPipeline(scope, EmptyCoroutineContext, log, phase)

    override fun step(
        name: String,
        order: Int,
        timeout: Duration,
        onFailure: OnFailure,
        run: suspend (ConfiguringPlayer) -> StepResult,
    ): SculkHandle = pipeline.step(name, order, timeout, onFailure, run)

    /** Runs every step for [player] in order, as a server does when they configure. */
    public suspend fun configure(player: ConfiguringPlayer): StepResult = pipeline.run(player)
}

/**
 * A player in the configuration phase for [FakeConfigurationSteps]; cookies go through [connections]'s
 * client of [playerId], and [preloads] answers [preloaded].
 */
@SculkExperimental
public class FakeConfiguringPlayer(
    override val playerId: UUID,
    override val name: String,
    private val connections: FakeConnections,
    override val clientBrand: String? = "vanilla",
    override val audience: Audience = Audience.empty(),
    private val preloads: Map<PreloadKey<*>, Any> = emptyMap(),
) : ConfiguringPlayer {
    override val isConnected: Boolean get() = connections.info(playerId) != null

    override fun <T : Any> preloaded(key: PreloadKey<T>): T? {
        // Preloads are given under their own key.
        @Suppress("UNCHECKED_CAST")
        return preloads[key] as T?
    }

    override suspend fun <T : Any> readCookie(key: CookieKey<T>): SculkResult<T?> = connections.read(playerId, key)

    override fun <T : Any> storeCookie(key: CookieKey<T>, value: T): SculkResult<Unit> = connections.store(playerId, key, value)
}

/**
 * A proxy's servers in memory, each up or down, routed by the real routing pipeline. [join] walks a
 * player through the initial route and every fallback a down server triggers, as Velocity does;
 * [kick] does the same for a backend kick. Without a rule, the proxy's own order is [tryOrder].
 */
@SculkExperimental
public class FakeProxyRouting(
    scope: CoroutineScope,
    servers: Map<String, Boolean>,
    /** Velocity's `try` list: where a player goes when no rule decides. */
    private val tryOrder: List<String> = servers.keys.toList(),
    public val log: RecordingLog = RecordingLog(),
) : ProxyRouting {
    private val pipeline = RoutingPipeline(scope, EmptyCoroutineContext, log)
    private val up = ConcurrentHashMap(servers)
    private val current = ConcurrentHashMap<UUID, String>()

    /** Where a routed player ended. */
    @SculkExperimental
    public sealed interface Outcome {
        /** The player is on [server]. */
        @SculkExperimental
        public data class Connected(public val server: String) : Outcome

        /** The player was disconnected, with [reason] when one was given. */
        @SculkExperimental
        public data class Disconnected(public val reason: Component?) : Outcome
    }

    /** Marks [server] up or down. */
    public fun setUp(server: String, isUp: Boolean) {
        require(up.containsKey(server)) { "$server is not a server of this proxy." }
        up[server] = isUp
    }

    /** The server [playerId] is on, or null. */
    public fun serverOf(playerId: UUID): String? = current[playerId]

    override fun servers(): List<String> = up.keys.toList()

    override fun initial(timeout: Duration, rule: suspend (RoutingPlayer) -> Route): SculkHandle = pipeline.addInitial(timeout, rule)

    override fun onKick(timeout: Duration, rule: suspend (KickContext) -> Route): SculkHandle = pipeline.addKick(timeout, rule)

    /** [player] connects to the proxy. */
    public suspend fun join(player: RoutingPlayer): Outcome {
        val tried = LinkedHashSet<String>()
        var target = when (val route = pipeline.initialRoute(player, up::containsKey)) {
            is Route.To -> route.servers.first()
            is Route.Disconnect -> return Outcome.Disconnected(route.reason)
            Route.Default -> tryOrder.firstOrNull() ?: return Outcome.Disconnected(null)
        }
        while (true) {
            tried += target
            if (up[target] == true) {
                current[player.playerId] = target
                pipeline.connected(player.playerId)
                return Outcome.Connected(target)
            }
            target = when (val next = next(KickContext(player, target, null, duringConnect = true), tried)) {
                is Next.Server -> next.name
                is Next.Out -> return Outcome.Disconnected(next.reason)
            }
        }
    }

    /** [player]'s backend kicks them with [reason]. */
    public suspend fun kick(player: RoutingPlayer, reason: Component? = null): Outcome {
        val from = current.remove(player.playerId) ?: error("${player.name} is on no server.")
        val tried = linkedSetOf(from)
        var target = when (val next = next(KickContext(player, from, reason, duringConnect = false), tried)) {
            is Next.Server -> next.name
            is Next.Out -> return Outcome.Disconnected(next.reason ?: reason)
        }
        while (true) {
            tried += target
            if (up[target] == true) {
                current[player.playerId] = target
                pipeline.connected(player.playerId)
                return Outcome.Connected(target)
            }
            target = when (val next = next(KickContext(player, target, null, duringConnect = true), tried)) {
                is Next.Server -> next.name
                is Next.Out -> return Outcome.Disconnected(next.reason)
            }
        }
    }

    private sealed interface Next {
        class Server(val name: String) : Next

        class Out(val reason: Component?) : Next
    }

    private suspend fun next(context: KickContext, tried: Set<String>): Next =
        when (val route = pipeline.kickRoute(context, up::containsKey)) {
            is Route.To -> route.servers.first().takeUnless { it in tried }?.let(Next::Server) ?: Next.Out(null)
            is Route.Disconnect -> Next.Out(route.reason)
            Route.Default -> tryOrder.firstOrNull { it !in tried }?.let(Next::Server) ?: Next.Out(null)
        }

    override suspend fun connect(playerId: UUID, servers: List<String>, timeout: Duration): SculkResult<String> {
        require(servers.isNotEmpty()) { "A connect request needs at least one server." }
        if (!current.containsKey(playerId)) return SculkFailure.InvalidInput("player", "a connected player", playerId.toString())
        val unknown = servers.filterNot(up::containsKey)
        if (unknown.isNotEmpty()) return SculkFailure.InvalidInput("servers", "servers registered on the proxy", unknown.joinToString())
        val attempts = LinkedHashMap<String, String>()
        for (server in servers) {
            if (up[server] == true) {
                current[playerId] = server
                return SculkResult.success(server)
            }
            attempts[server] = "connection refused"
        }
        return ConnectFailure(playerId.toString(), attempts)
    }
}
