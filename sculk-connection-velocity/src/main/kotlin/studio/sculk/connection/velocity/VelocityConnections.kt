package studio.sculk.connection.velocity

import com.velocitypowered.api.event.EventHandler
import com.velocitypowered.api.event.EventTask
import com.velocitypowered.api.event.ResultedEvent
import com.velocitypowered.api.event.connection.DisconnectEvent
import com.velocitypowered.api.event.connection.LoginEvent
import com.velocitypowered.api.event.connection.PostLoginEvent
import com.velocitypowered.api.event.player.CookieReceiveEvent
import com.velocitypowered.api.event.player.KickedFromServerEvent
import com.velocitypowered.api.event.player.PlayerChooseInitialServerEvent
import com.velocitypowered.api.event.player.PlayerSettingsChangedEvent
import com.velocitypowered.api.event.player.ServerPostConnectEvent
import com.velocitypowered.api.event.player.configuration.PlayerConfigurationEvent
import com.velocitypowered.api.event.proxy.ProxyPingEvent
import com.velocitypowered.api.network.ProtocolVersion
import com.velocitypowered.api.proxy.Player
import com.velocitypowered.api.proxy.player.PlayerSettings
import com.velocitypowered.api.proxy.server.ServerPing
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.future.await
import kotlinx.coroutines.withTimeoutOrNull
import net.kyori.adventure.audience.Audience
import net.kyori.adventure.key.Key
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
import studio.sculk.connection.Favicon
import studio.sculk.connection.KickContext
import studio.sculk.connection.LinkService
import studio.sculk.connection.LoginConnection
import studio.sculk.connection.LoginDecision
import studio.sculk.connection.LoginGates
import studio.sculk.connection.LoginPipeline
import studio.sculk.connection.MainHand
import studio.sculk.connection.OnFailure
import studio.sculk.connection.ParticleLevel
import studio.sculk.connection.PingHandler
import studio.sculk.connection.PingRequest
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
import studio.sculk.execution.SculkScope
import studio.sculk.velocity.VelocityRuntime
import java.net.InetSocketAddress
import java.util.UUID
import java.util.concurrent.CompletableFuture
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.time.Duration
import com.velocitypowered.api.util.Favicon as VelocityFavicon
import com.velocitypowered.api.util.ServerLink as VelocityServerLink

/**
 * Connection-level services on a Velocity proxy for [runtime]'s plugin, ending when [scope] closes.
 * Create it once, in `start`, before players can connect.
 *
 * Every awaited hook holds the event it answers for no longer than its rules' timeouts allow, and
 * runs on the plugin's proxy executor, never on a network thread. Cookies cannot be read during
 * Velocity's login: [studio.sculk.connection.LoginAttempt.readCookie] fails as unsupported there;
 * read them in a configuration step instead.
 */
@SculkExperimental
public class VelocityConnections internal constructor(private val scope: SculkScope, private val runtime: VelocityRuntime) {
    private val proxy = runtime.proxy
    private val plugin: Any = runtime.container.instance.orElseThrow {
        IllegalStateException("${runtime.name} has no plugin instance yet.")
    }

    // Sculk's async dispatcher runs work inline on a thread it already owns, as login threads are, so a blocking
    // preload or gate would hold the login thread past its timeout. This pool always dispatches.
    private val work = Dispatchers.IO.limitedParallelism(WORK_PARALLELISM, "sculk-${runtime.name}-connections")
    private val loginPipeline = LoginPipeline(scope, runtime.log, work)

    // The login each connected player was let in by; Velocity keeps one Player object from LoginEvent to DisconnectEvent.
    private val admitted = ConcurrentHashMap<Player, LoginConnection>()
    private val stepPipeline = StepPipeline(scope, work, runtime.log, StepPhase.CONFIGURATION)
    private val routingPipeline = RoutingPipeline(scope, work, runtime.log)
    private val pendingCookies = ConcurrentHashMap<Pair<UUID, String>, CompletableFuture<ByteArray?>>()

    // Keyed by the connection, so what an older one of the same player leaves behind never skips a newer one's steps.
    private val configured = ConcurrentHashMap.newKeySet<Player>()
    private val pingHandlers = CopyOnWriteArrayList<PingHandler>()
    private val linkProviders = CopyOnWriteArrayList<(UUID) -> ServerLinks?>()
    private val clientHandlers = CopyOnWriteArrayList<(UUID, ClientInfo) -> Unit>()
    private val favicons = ConcurrentHashMap<Favicon, VelocityFavicon>()

    @Volatile private var globalLinks: ServerLinks? = null

    /** Who may log in to the proxy, and the data loaded for them first. */
    public val login: LoginGates get() = loginPipeline

    /** Steps every player goes through in their first configuration phase on the proxy. */
    public val steps: ConfigurationSteps get() = stepPipeline

    /** Initial server, kick fallback and on-demand moves. */
    public val routing: ProxyRouting = VelocityRouting()

    /** Cookies of connected players, read and stored by the proxy itself. */
    public val cookies: Cookies = VelocityCookies()

    /** Transfers of connected players to another proxy or server. */
    public val transfers: Transfers = Transfers { playerId, target -> transfer(playerId, target) }

    /** The pause menu's server links, applied each time a player reaches a backend. */
    public val links: LinkService = VelocityLinks()

    /** What clients report about themselves. */
    public val clients: ClientInfos = VelocityClients()

    init {
        awaited(LoginEvent::class.java, EARLY, ::refuseLogin) { event -> login(event) }
        listen(PostLoginEvent::class.java) { event -> loginPipeline.joined(event.player.uniqueId) }
        listen(DisconnectEvent::class.java) { event ->
            val id = event.player.uniqueId
            admitted.remove(event.player)?.let(loginPipeline::closed)
            routingPipeline.left(id)
            configured.remove(event.player)
            pendingCookies.keys.filter { it.first == id }.forEach { key -> pendingCookies.remove(key)?.complete(null) }
        }
        awaited(PlayerConfigurationEvent::class.java, NORMAL, { refuseUnconfigured(it.player()) }) { event -> configure(event.player()) }
        awaited(
            PlayerChooseInitialServerEvent::class.java,
            NORMAL,
            { if (configuresLate(it.player)) refuseUnconfigured(it.player) },
        ) { event -> chooseInitial(event) }
        awaited(KickedFromServerEvent::class.java, NORMAL) { event -> kicked(event) }
        listen(ServerPostConnectEvent::class.java) { event ->
            routingPipeline.connected(event.player.uniqueId)
            applyLinks(event.player)
        }
        listen(CookieReceiveEvent::class.java, EARLY) { event ->
            val pending = pendingCookies.remove(event.player.uniqueId to event.originalKey.asString())
            if (pending != null) {
                // Asked for by this plugin, not by a backend: answering it here keeps it from the backend.
                event.result = CookieReceiveEvent.ForwardResult.handled()
                pending.complete(event.originalData)
            }
        }
        listen(PlayerSettingsChangedEvent::class.java) { event ->
            if (clientHandlers.isNotEmpty()) {
                val info = clientInfo(event.player, event.playerSettings)
                clientHandlers.forEach { handler -> report("A client settings handler") { handler(event.player.uniqueId, info) } }
            }
        }
        listen(ProxyPingEvent::class.java, NORMAL) { event -> ping(event) }
        scope.resources.onClose {
            loginPipeline.releaseAll()
            pendingCookies.values.forEach { it.complete(null) }
            pendingCookies.clear()
        }
    }

    /** Answers server-list pings with [handler], in the order added. Context: Velocity's event thread; see [PingHandler]. */
    public fun ping(handler: PingHandler): SculkHandle = add(pingHandlers, handler)

    /** A key in this plugin's cookie namespace. */
    public fun <T : Any> cookieKey(name: String, codec: CookieCodec<T>): CookieKey<T> = cookies.key(name, codec)

    private fun <T> add(list: MutableList<T>, item: T): SculkHandle {
        list += item
        return scope.resources.own(SculkHandle.once { list.remove(item) })
    }

    private fun <E : Any> listen(type: Class<E>, priority: Short = NORMAL, handler: (E) -> Unit) {
        val registered = object : EventHandler<E> {
            override fun execute(event: E) = report("A ${type.simpleName} handler") { handler(event) }
        }
        proxy.eventManager.register(plugin, type, priority, registered)
        scope.resources.own(SculkHandle.once { proxy.eventManager.unregister(plugin, registered) })
    }

    // Unlike sculk-velocity's await, this runs for denied results too: a kick whose default is to
    // disconnect is exactly what a fallback rule must see. [unhandled] answers an event whose handler never began.
    private fun <E : Any> awaited(type: Class<E>, priority: Short, unhandled: (E) -> Unit = {}, handler: suspend (E) -> Unit) {
        val registered = object : EventHandler<E> {
            override fun execute(event: E) {}

            override fun executeAsync(event: E): EventTask = EventTask.withContinuation { continuation ->
                scope.hold(
                    unbegun = { report("Refusing at ${type.simpleName}") { unhandled(event) } },
                    release = continuation::resume,
                ) {
                    try {
                        handler(event)
                    } catch (cancelled: CancellationException) {
                        throw cancelled
                    } catch (failure: Exception) {
                        runtime.log.error("A ${type.simpleName} handler in ${runtime.name} failed.", failure)
                    }
                }
            }
        }
        proxy.eventManager.register(plugin, type, priority, registered)
        scope.resources.own(SculkHandle.once { proxy.eventManager.unregister(plugin, registered) })
    }

    private inline fun report(what: String, action: () -> Unit) {
        try {
            action()
        } catch (failure: Exception) {
            runtime.log.error("$what in ${runtime.name} failed.", failure)
        }
    }

    private suspend fun login(event: LoginEvent) {
        if (!event.result.isAllowed) return
        val player = event.player
        val connection = object : LoginConnection {
            override val playerId: UUID = player.uniqueId
            override val name: String = player.username
            override val address = player.remoteAddress.address
            override val virtualHost: String? = player.virtualHost.map { it.hostString }.orElse(null)
            override val transferred: Boolean = player.handshakeIntent.name == "TRANSFER"

            override suspend fun readCookie(key: String): SculkResult<ByteArray?> = SculkFailure.UnsupportedCapability(
                "Login cookies",
                "Velocity cannot read cookies during its login event; read them in a configuration step",
            )
        }
        // Security boundary: the event stays allowed unless told otherwise, so it is refused until the gates have answered.
        val allowed = event.result
        event.result = ResultedEvent.ComponentResult.denied(DEFAULT_REASON)
        when (val decision = loginPipeline.admit(connection)) {
            is LoginDecision.Deny -> event.result = ResultedEvent.ComponentResult.denied(decision.reason)

            LoginDecision.Allow -> {
                event.result = allowed
                admitted[player] = connection
                // A disconnect while the login ran has already passed DisconnectEvent, which found nothing to release.
                if (!player.isActive) admitted.remove(player)?.let(loginPipeline::closed)
            }
        }
    }

    // Security boundary: gates that could not be asked have let nobody in, and neither have steps that never ran.
    private fun refuseLogin(event: LoginEvent) {
        if (event.result.isAllowed && !loginPipeline.isEmpty) event.result = ResultedEvent.ComponentResult.denied(DEFAULT_REASON)
    }

    private fun refuseUnconfigured(player: Player) {
        if (!stepPipeline.isEmpty && player !in configured && player.isActive) player.disconnect(DEFAULT_REASON)
    }

    private suspend fun configure(player: Player) {
        if (stepPipeline.isEmpty || !configured.add(player)) return
        // A player who left before this began has already passed DisconnectEvent, which found no mark to remove.
        if (!player.isActive) {
            configured.remove(player)
            return
        }
        var result: StepResult = StepResult.Disconnect(DEFAULT_REASON)
        try {
            result = stepPipeline.run(ProxyConfiguringPlayer(player))
        } finally {
            (result as? StepResult.Disconnect)?.let { if (player.isActive) player.disconnect(it.reason) }
        }
    }

    private inner class ProxyConfiguringPlayer(private val player: Player) : ConfiguringPlayer {
        override val playerId: UUID = player.uniqueId
        override val name: String = player.username
        override val audience: Audience get() = player
        override val clientBrand: String? get() = player.clientBrand
        override val isConnected: Boolean get() = player.isActive

        override fun <T : Any> preloaded(key: PreloadKey<T>): T? = loginPipeline.preloaded(playerId, key)

        override suspend fun <T : Any> readCookie(key: CookieKey<T>): SculkResult<T?> = cookies.read(playerId, key)

        override fun <T : Any> storeCookie(key: CookieKey<T>, value: T): SculkResult<Unit> = cookies.store(playerId, key, value)
    }

    private fun routingPlayer(player: Player) = RoutingPlayer(
        player.uniqueId,
        player.username,
        player.virtualHost.map {
            it.hostString
        }.orElse(null),
    )

    private fun known(name: String): Boolean = proxy.getServer(name).isPresent

    // A client older than 1.20.2 has no configuration phase, so its steps run before its first server.
    private fun configuresLate(player: Player): Boolean = player.protocolVersion.lessThan(ProtocolVersion.MINECRAFT_1_20_2)

    private suspend fun chooseInitial(event: PlayerChooseInitialServerEvent) {
        if (configuresLate(event.player)) {
            configure(event.player)
            if (!event.player.isActive) return
        }
        when (val route = routingPipeline.initialRoute(routingPlayer(event.player), ::known)) {
            is Route.To -> proxy.getServer(route.servers.first()).ifPresent(event::setInitialServer)
            is Route.Disconnect -> event.player.disconnect(route.reason)
            Route.Default -> {}
        }
    }

    private suspend fun kicked(event: KickedFromServerEvent) {
        val context = KickContext(
            routingPlayer(event.player),
            event.server.serverInfo.name,
            event.serverKickReason.orElse(null),
            event.kickedDuringServerConnect(),
        )
        when (val route = routingPipeline.kickRoute(context, ::known)) {
            is Route.To -> proxy.getServer(route.servers.first()).ifPresent {
                event.result = KickedFromServerEvent.RedirectPlayer.create(it)
            }

            is Route.Disconnect -> event.result = KickedFromServerEvent.DisconnectPlayer.create(route.reason)

            Route.Default -> {}
        }
    }

    private inner class VelocityRouting : ProxyRouting {
        override fun servers(): List<String> = proxy.allServers.map { it.serverInfo.name }

        override fun initial(timeout: Duration, rule: suspend (RoutingPlayer) -> Route): SculkHandle =
            scope.resources.own(routingPipeline.addInitial(timeout, rule))

        override fun onKick(timeout: Duration, rule: suspend (KickContext) -> Route): SculkHandle =
            scope.resources.own(routingPipeline.addKick(timeout, rule))

        override suspend fun connect(playerId: UUID, servers: List<String>, timeout: Duration): SculkResult<String> {
            require(servers.isNotEmpty()) { "A connect request needs at least one server." }
            val player = proxy.getPlayer(playerId).orElse(null) ?: return offline(playerId)
            val unknown = servers.filterNot(::known)
            if (unknown.isNotEmpty()) return SculkFailure.InvalidInput("servers", "servers registered on the proxy", unknown.joinToString())
            val attempts = LinkedHashMap<String, String>()
            for (name in servers) {
                val target = proxy.getServer(name).orElseThrow()
                if (player.currentServer.map { it.serverInfo.name == name }.orElse(false)) return SculkResult.success(name)
                val result = try {
                    withTimeoutOrNull(timeout) { player.createConnectionRequest(target).connect().await() }
                } catch (failure: Exception) {
                    if (failure is kotlinx.coroutines.CancellationException) throw failure
                    attempts[name] = failure.message ?: failure::class.simpleName.orEmpty()
                    continue
                }
                when {
                    result == null -> attempts[name] = "no answer within $timeout"
                    result.isSuccessful -> return SculkResult.success(name)
                    else -> attempts[name] = result.status.name.lowercase().replace('_', ' ')
                }
            }
            return ConnectFailure(player.username, attempts)
        }
    }

    private inner class VelocityCookies : Cookies {
        private val namespace = CookieKey.namespaceOf(runtime.name)

        override fun <T : Any> key(name: String, codec: CookieCodec<T>): CookieKey<T> = CookieKey.of(namespace, name, codec)

        override fun <T : Any> store(playerId: UUID, key: CookieKey<T>, value: T): SculkResult<Unit> {
            val player = proxy.getPlayer(playerId).orElse(null) ?: return offline(playerId)
            return when (val bytes = key.encodeChecked(value)) {
                is SculkResult.Success -> SculkResult.catching("store cookie ${key.asString}") {
                    player.storeCookie(Key.key(key.namespace, key.name), bytes.value)
                }

                is SculkFailure -> bytes
            }
        }

        override suspend fun <T : Any> read(playerId: UUID, key: CookieKey<T>, timeout: Duration): SculkResult<T?> {
            val player = proxy.getPlayer(playerId).orElse(null) ?: return offline(playerId)
            val slot = playerId to key.asString
            val future = CompletableFuture<ByteArray?>()
            if (pendingCookies.putIfAbsent(slot, future) != null) {
                return SculkFailure.InvalidInput(
                    "cookie ${key.asString}",
                    "one read at a time per player and key",
                    "a second read while one waits",
                )
            }
            return try {
                // Velocity throws for a client older than 1.20.5, which has no cookies.
                val asked = SculkResult.catching("read cookie ${key.asString}") { player.requestCookie(Key.key(key.namespace, key.name)) }
                if (asked is SculkFailure) return asked
                // Wrapped, since a client without the cookie answers null, which is not the silence of a timeout.
                val answer = withTimeoutOrNull(timeout) { SculkResult.Success(future.await()) }
                if (answer == null) SculkFailure.Timeout("read cookie ${key.asString}", timeout) else key.decodeReceived(answer.value)
            } finally {
                pendingCookies.remove(slot, future)
            }
        }
    }

    private fun transfer(playerId: UUID, target: TransferTarget): SculkResult<Unit> {
        val player = proxy.getPlayer(playerId).orElse(null) ?: return offline(playerId)
        return SculkResult.catching("transfer ${player.username} to $target") {
            player.transferToHost(InetSocketAddress.createUnresolved(target.host, target.port))
        }
    }

    private inner class VelocityLinks : LinkService {
        override fun global(links: ServerLinks) {
            globalLinks = links
        }

        override fun perPlayer(provider: (UUID) -> ServerLinks?): SculkHandle = add(linkProviders, provider)

        override fun send(playerId: UUID, links: ServerLinks): SculkResult<Unit> {
            val player = proxy.getPlayer(playerId).orElse(null) ?: return offline(playerId)
            return SculkResult.catching("send server links to ${player.username}") { player.setServerLinks(links.velocity()) }
        }
    }

    private fun applyLinks(player: Player) {
        val chosen = linkProviders.firstNotNullOfOrNull { provider -> provider(player.uniqueId) } ?: globalLinks ?: return
        report("Sending server links") { player.setServerLinks(chosen.velocity()) }
    }

    private fun ServerLinks.velocity(): List<VelocityServerLink> = links.map { link ->
        val type = link.type
        if (type != null) {
            VelocityServerLink.serverLink(
                VelocityServerLink.Type.valueOf(
                    if (type.name == "REPORT_BUG") {
                        "BUG_REPORT"
                    } else {
                        type.name
                    },
                ),
                link.url.toString(),
            )
        } else {
            VelocityServerLink.serverLink(checkNotNull(link.label), link.url.toString())
        }
    }

    private inner class VelocityClients : ClientInfos {
        override fun info(playerId: UUID): ClientInfo? = proxy.getPlayer(playerId).orElse(null)?.let { clientInfo(it, it.playerSettings) }

        override fun onChange(handler: (UUID, ClientInfo) -> Unit): SculkHandle = add(clientHandlers, handler)
    }

    private fun clientInfo(player: Player, settings: PlayerSettings): ClientInfo = ClientInfo(
        locale = settings.locale,
        viewDistance = settings.viewDistance.toInt(),
        chatVisibility = when (settings.chatMode) {
            PlayerSettings.ChatMode.SHOWN -> ChatVisibility.FULL
            PlayerSettings.ChatMode.COMMANDS_ONLY -> ChatVisibility.SYSTEM_ONLY
            PlayerSettings.ChatMode.HIDDEN -> ChatVisibility.HIDDEN
            null -> ChatVisibility.UNKNOWN
        },
        chatColours = settings.hasChatColors(),
        mainHand = if (settings.mainHand == PlayerSettings.MainHand.LEFT) MainHand.LEFT else MainHand.RIGHT,
        particles = when (settings.particleStatus) {
            PlayerSettings.ParticleStatus.DECREASED -> ParticleLevel.DECREASED
            PlayerSettings.ParticleStatus.MINIMAL -> ParticleLevel.MINIMAL
            else -> ParticleLevel.ALL
        },
        textFiltering = settings.isTextFilteringEnabled,
        allowsServerListing = settings.isClientListingAllowed,
        brand = player.clientBrand,
    )

    private fun ping(event: ProxyPingEvent) {
        if (pingHandlers.isEmpty()) return
        val connection = event.connection
        val request = PingRequest(
            connection.remoteAddress.address,
            connection.virtualHost.map { it.hostString }.orElse(null),
            connection.protocolVersion.protocol,
        )
        var ping: ServerPing = event.ping
        for (handler in pingHandlers) {
            val response = try {
                handler.respond(request)
            } catch (failure: Exception) {
                runtime.log.error("A ping handler in ${runtime.name} failed; the ping keeps what it had.", failure)
                continue
            }
            val builder = ping.asBuilder()
            response.description?.let(builder::description)
            response.versionName?.let { builder.version(ServerPing.Version(ping.version.protocol, it)) }
            response.onlinePlayers?.let(builder::onlinePlayers)
            response.maxPlayers?.let(builder::maximumPlayers)
            response.sample?.let { names ->
                builder.clearSamplePlayers().samplePlayers(names.map { ServerPing.SamplePlayer(it, SAMPLE_ID) })
            }
            if (response.hidePlayers) builder.nullPlayers()
            response.favicon?.let { favicon -> builder.favicon(favicons.computeIfAbsent(favicon) { VelocityFavicon(it.dataUri) }) }
            ping = builder.build()
        }
        event.ping = ping
    }

    private fun <T> offline(playerId: UUID): SculkResult<T> = SculkFailure.InvalidInput("player", "a connected player", playerId.toString())

    private companion object {
        // Velocity runs higher priorities first.
        const val EARLY: Short = 1_000
        const val NORMAL: Short = 0

        // Logins in flight at once, each holding a thread only while a body blocks.
        const val WORK_PARALLELISM = 64
        val SAMPLE_ID = UUID(0, 0)
        val DEFAULT_REASON = OnFailure.DEFAULT_REASON
    }
}

/** Connection services for [runtime]'s plugin until [scope] closes; see [VelocityConnections]. */
@SculkExperimental
public fun VelocityConnections(runtime: VelocityRuntime, scope: SculkScope = runtime.scope): VelocityConnections =
    VelocityConnections(scope.child("connections"), runtime)
