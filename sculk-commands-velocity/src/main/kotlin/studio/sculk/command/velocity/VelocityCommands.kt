package studio.sculk.command.velocity

import com.mojang.brigadier.Command
import com.mojang.brigadier.builder.LiteralArgumentBuilder
import com.mojang.brigadier.context.CommandContext
import com.velocitypowered.api.command.BrigadierCommand
import com.velocitypowered.api.proxy.ConsoleCommandSource
import com.velocitypowered.api.proxy.Player
import com.velocitypowered.api.proxy.ProxyServer
import com.velocitypowered.api.proxy.server.RegisteredServer
import net.kyori.adventure.audience.Audience
import studio.sculk.SculkFailure
import studio.sculk.SculkHandle
import studio.sculk.SculkResult
import studio.sculk.annotation.SculkExperimental
import studio.sculk.annotation.SculkStable
import studio.sculk.command.ArgumentRef
import studio.sculk.command.ArgumentShape
import studio.sculk.command.ArgumentType
import studio.sculk.command.BuiltinArgument
import studio.sculk.command.CommandBuilder
import studio.sculk.command.CommandErrors
import studio.sculk.command.CommandExecutor
import studio.sculk.command.CommandMessages
import studio.sculk.command.CommandNode
import studio.sculk.command.CommandRegistry
import studio.sculk.command.CommandResult
import studio.sculk.command.CommandSource
import studio.sculk.command.CommandSpec
import studio.sculk.command.LabelCase
import studio.sculk.command.PlayerContext
import studio.sculk.command.SenderKind
import studio.sculk.command.SuggestionRunner
import studio.sculk.command.Suggestions
import studio.sculk.execution.ExecutionContext
import studio.sculk.execution.SculkScope
import studio.sculk.permission.Permission
import studio.sculk.permission.PermissionContext
import studio.sculk.service.find
import studio.sculk.service.register
import studio.sculk.text.Text
import studio.sculk.velocity.VelocityPermissionSubject
import studio.sculk.velocity.VelocityPermissions
import studio.sculk.velocity.VelocityRuntime
import java.util.UUID
import com.velocitypowered.api.command.CommandSource as VelocitySource
import studio.sculk.command.CommandContext as SculkContext

/**
 * Registers command specs with Velocity as [BrigadierCommand]s. Velocity forwards only Mojang's
 * primitive argument types to the client and supports no custom ones, so numbers, booleans and
 * strings travel natively and every other type travels as a string the proxy parses before the
 * executor runs; a parse failure reaches the sender as the usual invalid-argument message.
 */
@SculkStable
public class VelocityCommands internal constructor(
    private val runtime: VelocityRuntime,
    public val text: Text,
    public val messages: CommandMessages,
) : CommandRegistry {
    private val registered = java.util.concurrent.CopyOnWriteArrayList<CommandSpec>()

    override val commands: List<CommandSpec> get() = registered.toList()

    /** Handlers for exceptions no command handles itself. */
    public val errors: CommandErrors = CommandErrors()

    /**
     * How Velocity matches a command's name: it lowercases it before dispatching. Give it to a
     * [studio.sculk.command.CommandDispatcher] that should agree with the proxy.
     */
    public val labelCase: LabelCase = LabelCase.IGNORE_CASE

    /**
     * Registers [spec] at once; Velocity accepts commands at any time, so config-driven commands
     * register and close as their config changes. A taken label is a wiring bug and throws. Closing
     * the handle unregisters the command; the plugin scope closes it otherwise.
     */
    public fun register(spec: CommandSpec): SculkHandle {
        val manager = runtime.proxy.commandManager
        (listOf(spec.name) + spec.aliases).forEach { label ->
            check(!manager.hasCommand(label)) { "/$label is already registered on this proxy." }
        }
        val command = BrigadierCommand(compile(spec))
        val plugin = runtime.container.instance.orElseThrow { IllegalStateException("${runtime.name} has no plugin instance yet.") }
        val meta = manager.metaBuilder(command).aliases(*spec.aliases.toTypedArray()).plugin(plugin).build()
        manager.register(meta, command)
        registered += spec
        // Unregistering by name would remove only that label and leave the aliases registered.
        val onClose = runtime.scope.resources.onClose { manager.unregister(meta) }
        return SculkHandle.once {
            onClose.close()
            registered -= spec
            manager.unregister(meta)
        }
    }

    /** Adds every spec in [specs] as [register] adds one; the plugin scope closes them. */
    public fun register(vararg specs: CommandSpec) {
        specs.forEach(::register)
    }

    /** Registers [spec] as [register] does, owned by [scope]: closing the handle, or the scope, unregisters the command. */
    @SculkExperimental
    public fun register(spec: CommandSpec, scope: SculkScope): SculkHandle {
        val handle = register(spec)
        return scope.resources.ownedHandle(handle::close)
    }

    /**
     * Registers every spec in [specs] as [register] does, owned by [scope]; closing the handle
     * unregisters them all. A taken label throws and leaves none of [specs] registered.
     */
    @SculkExperimental
    public fun register(specs: List<CommandSpec>, scope: SculkScope = runtime.scope): SculkHandle {
        val handles = ArrayList<SculkHandle>(specs.size)
        try {
            specs.forEach { handles += register(it) }
        } catch (taken: IllegalStateException) {
            SculkHandle.all(handles).close()
            throw taken
        }
        return scope.resources.ownedHandle(SculkHandle.all(handles)::close)
    }

    private fun sourceOf(source: VelocitySource): VelocityCommandSource = VelocityCommandSource(source, runtime.proxy, runtime.permissions)

    private val suggestionRunner = SuggestionRunner(
        runtime.scope,
        runtime.scope.execution.dispatcher(ExecutionContext.Async),
        onFailure = { error -> runtime.log.warn("A command suggestion provider failed.", error) },
    )

    private val compiler = VelocityTreeCompiler(
        ::sourceOf,
        text,
        messages,
        suggestionRunner::run,
        refuse = { result, context -> reject(sourceOf(context.source), result) },
        execute = ::execute,
    )

    private fun compile(spec: CommandSpec): LiteralArgumentBuilder<VelocitySource> = compiler.compile(spec)

    private fun execute(executor: CommandExecutor, path: List<Bound>, context: CommandContext<VelocitySource>): Int {
        val source = sourceOf(context.source)
        val values = LinkedHashMap<ArgumentRef<*>, Any?>()
        for ((node, literal) in path.map { it.node to it.literal }) {
            if (literal != null) {
                values[node.handle] = literal
                continue
            }
            val raw = context.getArgument(node.name, Any::class.java)
            val at = context.nodes.firstOrNull { it.node.name == node.name }?.range?.start ?: -1
            values[node.handle] = when (val parsed = parse(node, raw, source)) {
                is SculkResult.Success -> parsed.value

                is SculkFailure.InvalidInput ->
                    return reject(source, CommandResult.InvalidArgument(node.name, parsed.expected, parsed.received, context.input, at))

                is SculkFailure ->
                    return reject(source, CommandResult.InvalidArgument(node.name, node.type.expected, "'$raw'", context.input, at))
            }
        }
        val sculkContext =
            SculkContext.of(source, context.input, context.input.substringBefore(' '), values, text, messages.of(source), runtime.clock)
        runtime.scope.launch {
            val result = executor.run(sculkContext, errors)
            result.message(text, sculkContext.messages)?.let(source.audience::sendMessage)
            if (result is CommandResult.Error) runtime.log.error("/${context.input} failed for ${source.name}.", result.cause)
        }
        return Command.SINGLE_SUCCESS
    }

    /** Values of native types arrive parsed; everything else arrives as text and is parsed here. */
    private fun parse(node: CommandNode.Argument<*>, raw: Any, source: CommandSource): SculkResult<Any> =
        if (node.type.isNative) SculkResult.success(raw) else node.type.parse(raw as String, source)

    private val ArgumentType<*>.isNative: Boolean
        get() = this is BuiltinArgument.BooleanArgument ||
            this is BuiltinArgument.IntegerArgument ||
            this is BuiltinArgument.LongArgument ||
            this is BuiltinArgument.DoubleArgument

    private fun reject(source: CommandSource, result: CommandResult): Int {
        result.message(text, messages.of(source))?.let(source.audience::sendMessage)
        return 0
    }
}

/**
 * A Velocity command sender. Every command on a proxy starts on the plugin's executor, so the
 * context is always [ExecutionContext.Proxy]. Permission checks apply the descriptors registered in
 * [permissions] where Velocity's provider leaves a node undefined.
 */
@SculkStable
public class VelocityCommandSource(
    public val source: VelocitySource,
    public val proxy: ProxyServer,
    permissions: VelocityPermissions? = null,
) : CommandSource {
    private val subject = VelocityPermissionSubject(source, permissions)

    override val name: String get() = (source as? Player)?.username ?: if (source is ConsoleCommandSource) "Console" else source.toString()

    @OptIn(SculkExperimental::class)
    override val kind: SenderKind
        get() = when (source) {
            is Player -> SenderKind.PLAYER
            is ConsoleCommandSource -> SenderKind.CONSOLE
            else -> SenderKind.OTHER
        }

    override val uniqueId: UUID? get() = (source as? Player)?.uniqueId

    override val audience: Audience get() = source

    override val executionContext: ExecutionContext get() = ExecutionContext.Proxy

    override val platformSender: Any get() = source

    override val permissionContext: PermissionContext get() = subject.permissionContext

    override fun hasPermission(permission: String): Boolean = subject.hasPermission(permission)

    override fun hasPermission(permission: Permission): Boolean = subject.hasPermission(permission)

    override fun toString(): String = "VelocityCommandSource($kind $name)"
}

/** An argument resolved against the proxy: its players and servers. */
@SculkStable
public class ProxyArgument<T : Any> internal constructor(
    override val expected: String,
    private val lookup: (ProxyServer, String, CommandSource) -> T?,
    private val names: (ProxyServer, CommandSource) -> Collection<String>,
) : ArgumentType<T> {
    override val shape: ArgumentShape get() = ArgumentShape.WORD

    override fun parse(text: String, source: CommandSource): SculkResult<T> {
        val proxy = (source as? VelocityCommandSource)?.proxy
            ?: return SculkFailure.InvalidInput("argument", "$expected, read on a Velocity proxy", "'$text'")
        return lookup(proxy, text, source)?.let { SculkResult.success(it) } ?: SculkFailure.InvalidInput("argument", expected, "'$text'")
    }

    override fun suggest(suggestions: Suggestions) {
        val proxy = (suggestions.source as? VelocityCommandSource)?.proxy ?: return
        suggestions.addAll(names(proxy, suggestions.source))
    }
}

/** A player connected to this proxy, by name. Every connected player is offered and accepted; see the overload to hide some. */
@SculkStable
public fun CommandBuilder.proxyPlayer(name: String): ArgumentRef<Player> = argument(name, proxyPlayerArgument { _, _ -> true })

/**
 * A player connected to this proxy whom [visible] lets the sender see, by name. A player it hides,
 * such as a vanished one, is neither suggested nor accepted, and naming one reads as naming nobody.
 * [visible] runs on the proxy's command threads for every connected player while suggesting.
 */
@SculkExperimental
public fun CommandBuilder.proxyPlayer(name: String, visible: (sender: CommandSource, player: Player) -> Boolean): ArgumentRef<Player> =
    argument(name, proxyPlayerArgument(visible))

internal fun proxyPlayerArgument(visible: (CommandSource, Player) -> Boolean): ProxyArgument<Player> = ProxyArgument(
    "a player on this proxy",
    { proxy, text, source -> proxy.getPlayer(text).orElse(null)?.takeIf { visible(source, it) } },
    { proxy, source -> proxy.allPlayers.filter { visible(source, it) }.map(Player::getUsername) },
)

/** A backend server registered with this proxy, by name. */
@SculkStable
public fun CommandBuilder.server(name: String): ArgumentRef<RegisteredServer> = argument(
    name,
    ProxyArgument("a server on this proxy", { proxy, text, _ ->
        proxy.getServer(text).orElse(null)
    }, { proxy, _ -> proxy.allServers.map { it.serverInfo.name } }),
)

/** The proxy sender, for code that needs Velocity's own types. */
@SculkStable
public val SculkContext.velocitySource: VelocitySource get() = source.platformSender as VelocitySource

/** The connected player who ran the command; `player { }` runs only for players, so this is never another sender. */
@SculkStable
public val PlayerContext.player: Player
    get() = checkNotNull(velocitySource as? Player) { "/$label reached a player body without a player; this is a Sculk bug." }

/** The player who ran the command, or null for the console and other senders. */
@SculkStable
public val SculkContext.playerOrNull: Player? get() = velocitySource as? Player

/** This runtime's command registry, created on first use. */
@SculkStable
public fun VelocityRuntime.commands(text: Text = Text.DEFAULT, messages: CommandMessages = CommandMessages.DEFAULT): VelocityCommands =
    synchronized(services) {
        services.find<VelocityCommands>()
            ?: services.register(VelocityCommands(this, text, messages)).also { services.register<CommandRegistry>(it) }
    }
