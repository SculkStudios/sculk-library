package studio.sculk.connection.paper

import com.destroystokyo.paper.ClientOption
import com.destroystokyo.paper.event.player.PlayerClientOptionsChangeEvent
import com.destroystokyo.paper.event.player.PlayerConnectionCloseEvent
import com.destroystokyo.paper.event.server.PaperServerListPingEvent
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.future.asCompletableFuture
import kotlinx.coroutines.future.await
import kotlinx.coroutines.withTimeoutOrNull
import net.kyori.adventure.audience.Audience
import org.bukkit.Location
import org.bukkit.NamespacedKey
import org.bukkit.entity.Player
import org.bukkit.event.Event
import org.bukkit.event.EventPriority
import org.bukkit.event.HandlerList
import org.bukkit.event.Listener
import org.bukkit.event.player.AsyncPlayerPreLoginEvent
import org.bukkit.event.player.PlayerEvent
import org.bukkit.event.player.PlayerJoinEvent
import org.bukkit.event.player.PlayerLinksSendEvent
import org.bukkit.event.server.ServerListPingEvent
import org.bukkit.plugin.EventExecutor
import org.bukkit.util.CachedServerIcon
import org.spigotmc.event.player.PlayerSpawnLocationEvent
import studio.sculk.SculkFailure
import studio.sculk.SculkHandle
import studio.sculk.SculkResult
import studio.sculk.annotation.SculkExperimental
import studio.sculk.connection.ChatVisibility
import studio.sculk.connection.ClientInfo
import studio.sculk.connection.ClientInfos
import studio.sculk.connection.ConfigurationSteps
import studio.sculk.connection.ConfiguringPlayer
import studio.sculk.connection.CookieCodec
import studio.sculk.connection.CookieKey
import studio.sculk.connection.Cookies
import studio.sculk.connection.Favicon
import studio.sculk.connection.LinkService
import studio.sculk.connection.LinkType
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
import studio.sculk.connection.ServerLinks
import studio.sculk.connection.StepPhase
import studio.sculk.connection.StepPipeline
import studio.sculk.connection.StepResult
import studio.sculk.connection.TransferTarget
import studio.sculk.connection.Transfers
import studio.sculk.connection.decodeReceived
import studio.sculk.connection.encodeChecked
import studio.sculk.execution.ExecutionContext
import studio.sculk.execution.SculkScope
import studio.sculk.paper.PaperRuntime
import studio.sculk.paper.ref
import studio.sculk.paper.service
import java.io.ByteArrayInputStream
import java.lang.reflect.Method
import java.util.Locale
import java.util.UUID
import java.util.concurrent.CancellationException
import java.util.concurrent.CompletableFuture
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.ExecutionException
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException
import javax.imageio.ImageIO
import kotlin.time.Duration
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds
import org.bukkit.ServerLinks as BukkitServerLinks
import org.bukkit.inventory.MainHand as BukkitMainHand

/** Where a spawn handler is asked: what Paper proposes for the player, before they enter the world. */
@SculkExperimental
public class SpawnRequest(
    public val playerId: UUID,
    public val name: String,
    /** True when the server has no saved data for the player. */
    public val isNewPlayer: Boolean,
    /** Where the player would spawn: their saved position, or the world spawn for a new player. */
    public val proposed: Location,
)

/**
 * Connection-level services for [runtime]'s plugin, ending when [scope] closes: the plugin's own
 * scope unless given a shorter one. Create it once, in `start`, before players can join.
 *
 * Each service uses the newest Paper hook the server has, found by probing: the login gate is
 * `AsyncPlayerPreLoginEvent` everywhere, reading cookies during login from 1.21.7; configuration
 * steps run in the configuration phase from 1.21.7 and right after join before; the spawn hook is
 * `AsyncPlayerSpawnLocationEvent` from 1.21.9 and `PlayerSpawnLocationEvent` before.
 */
@SculkExperimental
public class PaperConnections internal constructor(
    private val runtime: PaperRuntime,
    private val scope: SculkScope,
    private val loginCookieAdapter: LoginCookieAdapter?,
    configuration: ConfigurationHookAdapter?,
    private val spawnAdapter: SpawnAdapter?,
    private val linksAdapter: LinksAdapter?,
) {
    private val plugin = runtime.plugin
    private val server = plugin.server
    private val async = scope.execution.dispatcher(ExecutionContext.Async)

    // Sculk's async dispatcher runs work inline on a thread it already owns, as login threads are, so a blocking
    // preload or gate would hold the login thread past its timeout. This pool always dispatches.
    private val work = Dispatchers.IO.limitedParallelism(WORK_PARALLELISM, "sculk-${runtime.name}-connections")
    private val listener = object : Listener {}
    private val loginPipeline = LoginPipeline(scope, runtime.log, work)

    // Logins this pipeline let in whose pre-login event has not reached MONITOR yet; events compare by identity.
    private val admitting = ConcurrentHashMap<AsyncPlayerPreLoginEvent, LoginConnection>()
    private val stepPhase = if (configuration != null) StepPhase.CONFIGURATION else StepPhase.JOIN
    private val stepPipeline = StepPipeline(scope, work, runtime.log, stepPhase)

    /** Who may log in, and the data loaded for them before they join. */
    public val login: LoginGates get() = loginPipeline

    /** Steps every player goes through before playing; [ConfigurationSteps.phase] says when they run here. */
    public val steps: ConfigurationSteps get() = stepPipeline

    /** True when [studio.sculk.connection.LoginAttempt.readCookie] works on this server (Paper 1.21.7+). */
    public val readsCookiesAtLogin: Boolean get() = loginCookieAdapter != null

    /** True when spawn handlers run before the player exists, off the main thread (Paper 1.21.9+). */
    public val spawnsWhileConfiguring: Boolean get() = spawnAdapter != null

    /** Cookies of connected players, under this plugin's namespace by default. */
    public val cookies: Cookies = PaperCookies()

    /** Transfers of connected players to another server or proxy. */
    public val transfers: Transfers = Transfers { playerId, target -> transfer(playerId, target) }

    /** The pause menu's server links. */
    public val links: LinkService = PaperLinks()

    /** What clients report about themselves. */
    public val clients: ClientInfos = PaperClients()

    private val pingHandlers = CopyOnWriteArrayList<PingHandler>()
    private val spawnHandlers = CopyOnWriteArrayList<(SpawnRequest) -> Location?>()
    private val linkProviders = CopyOnWriteArrayList<(UUID) -> ServerLinks?>()
    private val clientHandlers = CopyOnWriteArrayList<(UUID, ClientInfo) -> Unit>()
    private val icons = ConcurrentHashMap<Favicon, CachedServerIcon>()

    init {
        on<AsyncPlayerPreLoginEvent>(EventPriority.NORMAL, ::preLogin)
        on<AsyncPlayerPreLoginEvent>(EventPriority.MONITOR) { event ->
            // A later plugin refused a login this pipeline let in: release exactly that login, not another of the same player.
            val connection = admitting.remove(event)
            if (connection != null && event.loginResult != AsyncPlayerPreLoginEvent.Result.ALLOWED) loginPipeline.closed(connection)
        }
        on<PlayerJoinEvent>(EventPriority.LOWEST) { event -> loginPipeline.joined(event.player.uniqueId) }
        on<PlayerJoinEvent>(EventPriority.MONITOR) { event -> if (stepPipeline.phase == StepPhase.JOIN) joinSteps(event.player) }
        on<PlayerConnectionCloseEvent>(EventPriority.MONITOR) { event ->
            // Also fired for a login the server refused; a player still listed then plays on over another connection.
            val online = plugin.server.getPlayer(event.playerUniqueId) != null
            loginPipeline.closed(event.playerUniqueId, event.playerName, online)
        }
        on<PaperServerListPingEvent>(EventPriority.NORMAL, ::ping)
        on<PlayerLinksSendEvent>(EventPriority.NORMAL, ::linksSent)
        on<PlayerClientOptionsChangeEvent>(EventPriority.MONITOR) { event ->
            if (clientHandlers.isNotEmpty()) {
                val info = clientInfo(event.player)
                clientHandlers.forEach { handler -> report("A client settings handler") { handler(event.player.uniqueId, info) } }
            }
        }
        if (spawnAdapter != null) {
            scope.resources.own(spawnAdapter.install(plugin, ::spawnAt))
        } else {
            on<PlayerSpawnLocationEvent>(EventPriority.NORMAL) { event ->
                val player = event.player
                spawnAt(player.uniqueId, player.name, event.spawnLocation, !player.hasPlayedBefore())?.let(event::setSpawnLocation)
            }
        }
        configuration?.let { scope.resources.own(it.install(plugin, ::configure)) }
        scope.launch(async) {
            while (true) {
                delay(SWEEP)
                loginPipeline.sweep()
            }
        }
        scope.resources.onClose {
            HandlerList.unregisterAll(listener)
            loginPipeline.releaseAll()
        }
    }

    /**
     * Answers server-list pings with [handler]; handlers run in the order added and each sees the ping
     * as the previous one left it. Context: the network thread that received the ping; see [PingHandler].
     */
    public fun ping(handler: PingHandler): SculkHandle = add(pingHandlers, handler)

    /**
     * Chooses where players spawn: the first handler that returns a location decides. Context: Paper's
     * configuration thread from 1.21.9 ([spawnsWhileConfiguring]), the main thread before; either way
     * the handler must not block, and it may only build a location, not load chunks or touch entities.
     */
    public fun spawnLocation(handler: (SpawnRequest) -> Location?): SculkHandle = add(spawnHandlers, handler)

    /** A key in this plugin's cookie namespace. */
    public fun <T : Any> cookieKey(name: String, codec: CookieCodec<T>): CookieKey<T> = cookies.key(name, codec)

    private fun <T> add(list: MutableList<T>, item: T): SculkHandle {
        list += item
        return scope.resources.own(SculkHandle.once { list.remove(item) })
    }

    private inline fun <reified E : Event> on(priority: EventPriority, noinline handler: (E) -> Unit) {
        val executor = EventExecutor { _, event -> if (event is E) report("A ${E::class.simpleName} handler") { handler(event) } }
        server.pluginManager.registerEvent(E::class.java, listener, priority, executor, plugin, false)
    }

    private inline fun report(what: String, action: () -> Unit) {
        try {
            action()
        } catch (failure: Exception) {
            runtime.log.error("$what in ${runtime.name} failed.", failure)
        }
    }

    // Paper's authenticator thread, which may block: the client waits on "Logging in" meanwhile.
    private fun preLogin(event: AsyncPlayerPreLoginEvent) {
        if (event.loginResult != AsyncPlayerPreLoginEvent.Result.ALLOWED || loginPipeline.isEmpty) return
        val connection = PaperLoginConnection(event)
        val decision = block(loginPipeline.worstCase(), LoginDecision.Deny(DEFAULT_REASON)) { loginPipeline.admit(connection) }
        if (decision == LoginDecision.Allow) admitting[event] = connection
        if (decision is LoginDecision.Deny) event.disallow(AsyncPlayerPreLoginEvent.Result.KICK_OTHER, decision.reason)
    }

    /**
     * Runs [work] on the async context and waits for it on this thread, which must be one that may block.
     * Past [limit] the login is refused, fail-closed, rather than let a stuck step admit a player.
     */
    private fun <T : Any> block(limit: Duration, refusal: T, work: suspend () -> T): T {
        val deferred = try {
            scope.async(async) { work() }
        } catch (closed: IllegalStateException) {
            runtime.log.warn("${runtime.name} is shutting down; refusing the player.", closed)
            return refusal
        }
        return try {
            deferred.asCompletableFuture().get((limit + MARGIN).inWholeMilliseconds, TimeUnit.MILLISECONDS)
        } catch (timedOut: TimeoutException) {
            deferred.cancel()
            runtime.log.warn("Connection work in ${runtime.name} overran ${limit + MARGIN}; refusing the player.")
            refusal
        } catch (failed: ExecutionException) {
            runtime.log.error("Connection work in ${runtime.name} failed; refusing the player.", failed.cause)
            refusal
        } catch (cancelled: CancellationException) {
            runtime.log.warn("Connection work in ${runtime.name} was cancelled; refusing the player.", cancelled)
            refusal
        } catch (interrupted: InterruptedException) {
            Thread.currentThread().interrupt()
            deferred.cancel()
            refusal
        }
    }

    private inner class PaperLoginConnection(private val event: AsyncPlayerPreLoginEvent) : LoginConnection {
        override val playerId: UUID = event.uniqueId
        override val name: String = event.name
        override val address = event.address
        override val virtualHost: String? = event.hostname.substringBeforeLast(':').ifEmpty { null }
        override val transferred: Boolean = event.isTransferred

        override suspend fun readCookie(key: String): SculkResult<ByteArray?> {
            val adapter = loginCookieAdapter
                ?: return SculkFailure.UnsupportedCapability("Login cookies", "Paper reads cookies during login from Minecraft 1.21.7")
            return await("read cookie $key at login") { adapter.retrieve(event, namespaced(key)) }
        }
    }

    // Paper's configuration thread, which may block: the client stays on the loading screen meanwhile.
    private fun configure(connection: ConfigurationConnection) {
        val id = connection.playerId ?: return
        if (stepPipeline.isEmpty) return
        // A reconfiguration of a player already in the world does not repeat the join steps.
        if (server.getPlayer(id) != null) return
        val player = ConfiguringConnectionPlayer(id, connection)
        val result = block(stepPipeline.worstCase(), StepResult.Disconnect(DEFAULT_REASON)) { stepPipeline.run(player) }
        if (result is StepResult.Disconnect && connection.isConnected) connection.disconnect(result.reason)
    }

    private fun joinSteps(player: Player) {
        if (stepPipeline.isEmpty || scope.isClosed) return
        val configuring = JoinedPlayer(player)
        scope.launch(async) {
            val result = stepPipeline.run(configuring)
            if (result is StepResult.Disconnect && player.isConnected) {
                scope.launch(scope.execution.dispatcher(ExecutionContext.Entity(player.ref))) { player.kick(result.reason) }
            }
        }
    }

    private inner class ConfiguringConnectionPlayer(override val playerId: UUID, private val connection: ConfigurationConnection) :
        ConfiguringPlayer {
        override val name: String = connection.playerName ?: playerId.toString()
        override val audience: Audience get() = connection.audience
        override val clientBrand: String? get() = connection.clientBrand
        override val isConnected: Boolean get() = connection.isConnected

        override fun <T : Any> preloaded(key: PreloadKey<T>): T? = loginPipeline.preloaded(playerId, key)

        override suspend fun <T : Any> readCookie(key: CookieKey<T>): SculkResult<T?> =
            when (val raw = await("read cookie ${key.asString}") { connection.retrieveCookie(namespaced(key.asString)) }) {
                is SculkResult.Success -> key.decodeReceived(raw.value)
                is SculkFailure -> raw
            }

        override fun <T : Any> storeCookie(key: CookieKey<T>, value: T): SculkResult<Unit> = when (val bytes = key.encodeChecked(value)) {
            is SculkResult.Success -> SculkResult.catching("store cookie ${key.asString}") {
                connection.storeCookie(namespaced(key.asString), bytes.value)
            }

            is SculkFailure -> bytes
        }
    }

    private inner class JoinedPlayer(private val player: Player) : ConfiguringPlayer {
        override val playerId: UUID = player.uniqueId
        override val name: String = player.name
        override val audience: Audience get() = player
        override val clientBrand: String? get() = player.clientBrandName
        override val isConnected: Boolean get() = player.isConnected

        override fun <T : Any> preloaded(key: PreloadKey<T>): T? = loginPipeline.preloaded(playerId, key)

        override suspend fun <T : Any> readCookie(key: CookieKey<T>): SculkResult<T?> = cookies.read(playerId, key)

        override fun <T : Any> storeCookie(key: CookieKey<T>, value: T): SculkResult<Unit> = cookies.store(playerId, key, value)
    }

    private fun spawnAt(id: UUID?, name: String?, proposed: Location, isNew: Boolean): Location? {
        if (id == null || spawnHandlers.isEmpty()) return null
        val request = SpawnRequest(id, name ?: id.toString(), isNew, proposed)
        for (handler in spawnHandlers) {
            try {
                handler(request)?.let { return it }
            } catch (failure: Exception) {
                runtime.log.error("A spawn location handler in ${runtime.name} failed for ${request.name}; asking the next.", failure)
            }
        }
        return null
    }

    private inner class PaperCookies : Cookies {
        private val namespace = CookieKey.namespaceOf(runtime.name)

        override fun <T : Any> key(name: String, codec: CookieCodec<T>): CookieKey<T> = CookieKey.of(namespace, name, codec)

        override fun <T : Any> store(playerId: UUID, key: CookieKey<T>, value: T): SculkResult<Unit> {
            val player = online(playerId) ?: return offline(playerId)
            return when (val bytes = key.encodeChecked(value)) {
                is SculkResult.Success -> SculkResult.catching("store cookie ${key.asString}") {
                    player.storeCookie(namespaced(key.asString), bytes.value)
                }

                is SculkFailure -> bytes
            }
        }

        override suspend fun <T : Any> read(playerId: UUID, key: CookieKey<T>, timeout: Duration): SculkResult<T?> {
            val player = online(playerId) ?: return offline(playerId)
            return when (
                val raw = await("read cookie ${key.asString}", timeout) {
                    player.retrieveCookie(namespaced(key.asString)).thenApply { it }
                }
            ) {
                is SculkResult.Success -> key.decodeReceived(raw.value)
                is SculkFailure -> raw
            }
        }
    }

    private fun transfer(playerId: UUID, target: TransferTarget): SculkResult<Unit> {
        val player = online(playerId) ?: return offline(playerId)
        return SculkResult.catching("transfer ${player.name} to $target") { player.transfer(target.host, target.port) }
    }

    private inner class PaperLinks : LinkService {
        override fun global(links: ServerLinks) {
            fill(server.serverLinks, links)
        }

        override fun perPlayer(provider: (UUID) -> ServerLinks?): SculkHandle = add(linkProviders, provider)

        override fun send(playerId: UUID, links: ServerLinks): SculkResult<Unit> {
            val player = online(playerId) ?: return offline(playerId)
            return SculkResult.catching("send server links to ${player.name}") {
                player.sendLinks(server.serverLinks.copy().also { fill(it, links) })
            }
        }
    }

    // The links event names a player before 1.21.7 and a connection after; either way it is sent while joining.
    private fun linksSent(event: PlayerLinksSendEvent) {
        if (linkProviders.isEmpty()) return
        val generic: Event = event
        val id = (generic as? PlayerEvent)?.player?.uniqueId ?: linksAdapter?.playerId(event) ?: return
        val chosen = linkProviders.firstNotNullOfOrNull { provider -> provider(id) } ?: return
        fill(event.links, chosen)
    }

    private fun fill(target: BukkitServerLinks, links: ServerLinks) {
        target.links.toList().forEach(target::removeLink)
        links.links.forEach { link ->
            when (val type = link.type) {
                null -> target.addLink(checkNotNull(link.label), link.url)
                else -> target.addLink(BukkitServerLinks.Type.valueOf(type.bukkitName), link.url)
            }
        }
    }

    private inner class PaperClients : ClientInfos {
        override fun info(playerId: UUID): ClientInfo? = online(playerId)?.let(::clientInfo)

        override fun onChange(handler: (UUID, ClientInfo) -> Unit): SculkHandle = add(clientHandlers, handler)
    }

    private fun clientInfo(player: Player): ClientInfo = ClientInfo(
        locale = Locale.forLanguageTag(player.getClientOption(ClientOption.LOCALE).replace('_', '-')),
        viewDistance = player.getClientOption(ClientOption.VIEW_DISTANCE),
        chatVisibility = when (player.getClientOption(ClientOption.CHAT_VISIBILITY)) {
            ClientOption.ChatVisibility.FULL -> ChatVisibility.FULL
            ClientOption.ChatVisibility.SYSTEM -> ChatVisibility.SYSTEM_ONLY
            ClientOption.ChatVisibility.HIDDEN -> ChatVisibility.HIDDEN
            else -> ChatVisibility.UNKNOWN
        },
        chatColours = player.getClientOption(ClientOption.CHAT_COLORS_ENABLED),
        mainHand = if (player.getClientOption(ClientOption.MAIN_HAND) == BukkitMainHand.LEFT) MainHand.LEFT else MainHand.RIGHT,
        particles = when (player.getClientOption(ClientOption.PARTICLE_VISIBILITY)) {
            ClientOption.ParticleVisibility.DECREASED -> ParticleLevel.DECREASED
            ClientOption.ParticleVisibility.MINIMAL -> ParticleLevel.MINIMAL
            else -> ParticleLevel.ALL
        },
        textFiltering = player.getClientOption(ClientOption.TEXT_FILTERING_ENABLED),
        allowsServerListing = player.getClientOption(ClientOption.ALLOW_SERVER_LISTINGS),
        brand = player.clientBrandName,
    )

    // A Netty thread: nothing here may block, and handlers are documented not to.
    private fun ping(event: PaperServerListPingEvent) {
        if (pingHandlers.isEmpty()) return
        val request = PingRequest(event.address, event.client.virtualHost?.hostString, event.client.protocolVersion)
        for (handler in pingHandlers) {
            val response = try {
                handler.respond(request)
            } catch (failure: Exception) {
                runtime.log.error("A ping handler in ${runtime.name} failed; the ping keeps what it had.", failure)
                continue
            }
            response.description?.let(event::motd)
            response.versionName?.let(event::setVersion)
            response.onlinePlayers?.let(event::setNumPlayers)
            response.maxPlayers?.let(event::setMaxPlayers)
            response.sample?.let { names ->
                event.listedPlayers.clear()
                names.forEach { event.listedPlayers += PaperServerListPingEvent.ListedPlayerInfo(it, SAMPLE_ID) }
            }
            if (response.hidePlayers) event.setHidePlayers(true)
            response.favicon?.let { favicon -> icon(favicon)?.let(event::setServerIcon) }
            response.contact?.let { contact -> SET_CONTACT?.invoke(event, contact) }
        }
    }

    private fun icon(favicon: Favicon): CachedServerIcon? = icons[favicon] ?: try {
        val image = ImageIO.read(ByteArrayInputStream(favicon.bytes))
        server.loadServerIcon(image).also { icons[favicon] = it }
    } catch (failure: Exception) {
        runtime.log.error("The server icon could not be loaded; the ping keeps the server's.", failure)
        null
    }

    private fun online(playerId: UUID): Player? = server.getPlayer(playerId)?.takeIf { it.isConnected }

    private fun <T> offline(playerId: UUID): SculkResult<T> = SculkFailure.InvalidInput("player", "a connected player", playerId.toString())

    private suspend fun await(
        what: String,
        timeout: Duration = Cookies.DEFAULT_TIMEOUT,
        start: () -> CompletableFuture<ByteArray?>,
    ): SculkResult<ByteArray?> {
        val future = try {
            start()
        } catch (failure: Exception) {
            return SculkFailure.OperationFailed(what, failure)
        }
        return try {
            withTimeoutOrNull(timeout) { SculkResult.success(future.await()) } ?: SculkFailure.Timeout(what, timeout)
        } catch (failure: Exception) {
            if (failure is kotlinx.coroutines.CancellationException) throw failure
            SculkFailure.OperationFailed(what, failure)
        }
    }

    private companion object {
        val SWEEP = 1.minutes
        val MARGIN = 2.seconds

        // Logins in flight at once, each holding a thread only while a body blocks.
        const val WORK_PARALLELISM = 64
        val SAMPLE_ID = UUID(0, 0)
        val DEFAULT_REASON = OnFailure.DEFAULT_REASON

        // The server-list contact line exists from Paper 26.4; this module compiles against the 1.21.4 floor.
        val SET_CONTACT: Method? by lazy {
            runCatching { ServerListPingEvent::class.java.getMethod("setContact", String::class.java) }.getOrNull()
        }

        fun namespaced(key: String): NamespacedKey = checkNotNull(NamespacedKey.fromString(key)) { "$key is not a namespaced key" }

        val LinkType.bukkitName: String get() = name
    }
}

/**
 * The connection services of [runtime]'s plugin: made on the first call, the same instance on every
 * later one, and closed with the runtime; see [PaperConnections].
 */
@SculkExperimental
public fun PaperConnections(runtime: PaperRuntime): PaperConnections = runtime.service(PaperConnections::class) {
    PaperConnections(
        runtime,
        runtime.scope.child("connections"),
        ConnectionAdapters.loginCookies(),
        ConnectionAdapters.configuration(),
        ConnectionAdapters.spawn(),
        ConnectionAdapters.links(),
    )
}
