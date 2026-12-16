package studio.sculk.command.paper

import com.mojang.brigadier.Command
import com.mojang.brigadier.context.CommandContext
import com.mojang.brigadier.exceptions.CommandSyntaxException
import com.mojang.brigadier.exceptions.SimpleCommandExceptionType
import com.mojang.brigadier.tree.LiteralCommandNode
import io.papermc.paper.command.brigadier.CommandSourceStack
import io.papermc.paper.command.brigadier.MessageComponentSerializer
import io.papermc.paper.plugin.lifecycle.event.types.LifecycleEvents
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.withContext
import net.kyori.adventure.text.Component
import org.bukkit.Bukkit
import org.bukkit.command.PluginIdentifiableCommand
import org.bukkit.event.command.UnknownCommandEvent
import org.bukkit.event.server.ServerLoadEvent
import org.bukkit.help.IndexHelpTopic
import studio.sculk.SculkFailure
import studio.sculk.SculkHandle
import studio.sculk.SculkResult
import studio.sculk.annotation.SculkExperimental
import studio.sculk.annotation.SculkStable
import studio.sculk.command.ArgumentRef
import studio.sculk.command.CommandErrors
import studio.sculk.command.CommandExecutor
import studio.sculk.command.CommandMessages
import studio.sculk.command.CommandNode
import studio.sculk.command.CommandRegistry
import studio.sculk.command.CommandResult
import studio.sculk.command.CommandSpec
import studio.sculk.command.LabelCase
import studio.sculk.command.SuggestionRunner
import studio.sculk.command.UnresolvedArgument
import studio.sculk.command.closestWord
import studio.sculk.command.didYouMean
import studio.sculk.command.waitsForGate
import studio.sculk.event.EventPriority
import studio.sculk.event.listen
import studio.sculk.execution.ExecutionContext
import studio.sculk.execution.SculkScope
import studio.sculk.paper.PaperRuntime
import studio.sculk.service.find
import studio.sculk.service.register
import studio.sculk.text.Text
import java.util.concurrent.ConcurrentHashMap
import studio.sculk.command.CommandContext as SculkContext

/**
 * Registers command specs with Paper through `LifecycleEvents.COMMANDS`, compiling each into
 * Paper's own Brigadier tree: built-in arguments become native types the client validates, others
 * travel as strings the server converts with the same rules as [studio.sculk.command.CommandDispatcher].
 *
 * Executors start in the sender's context (THREADING.md rule 9) inside the plugin scope, so a
 * command still running when the plugin disables is cancelled with it.
 */
@SculkStable
public class PaperCommands internal constructor(
    private val runtime: PaperRuntime,
    public val text: Text,
    public val messages: CommandMessages,
) : CommandRegistry {
    private val registrations = CommandRegistrations(
        runtime.scope.execution.dispatcher(ExecutionContext.Global),
        ::reloadTree,
        rebuildLater = {
            // A disabling plugin's commands go with Paper's own tree, and a closed scope could not run the reload.
            val live = runtime.plugin.isEnabled && !runtime.scope.isClosed && !Bukkit.getServer().isStopping
            try {
                if (live) runtime.scope.launch(runtime.scope.execution.dispatcher(ExecutionContext.Global)) { reloadTree() }
            } catch (closed: IllegalStateException) {
                // The scope may close between the check and the launch, which is the case the check is for.
                if (!runtime.scope.isClosed) throw closed
            }
        },
    )

    override val commands: List<CommandSpec> get() = registrations.specs

    /** Handlers for exceptions no command handles itself, such as a storage outage every command may meet. */
    public val errors: CommandErrors = CommandErrors()

    /**
     * How `Server.dispatchCommand` matches a command's name on this server; give it to a
     * [studio.sculk.command.CommandDispatcher] that should agree with this server.
     */
    // Paper 1.21's CraftServer.dispatchCommand tries the Bukkit command map, which lowercases the label, before
    // Brigadier; Paper 26's goes to Brigadier alone. Observed on 1.21.4 and 26.3.
    public val labelCase: LabelCase =
        if ((runtime.platform.minecraft?.major ?: 0) <= 1) LabelCase.IGNORE_CASE else LabelCase.EXACT
    private val labels: MutableSet<String> = ConcurrentHashMap.newKeySet()

    init {
        listenForTree()
        runtime.scope.resources.own(SculkHandle.once(::unregister))
        // Paper builds the help map after plugins enable, from each registration's description alone.
        runtime.events.listen<ServerLoadEvent>(EventPriority.MONITOR) { replaceHelpTopics() }
        runtime.events.listen<UnknownCommandEvent>(EventPriority.HIGH, handler = ::suggestLabel)
    }

    private fun listenForTree() {
        try {
            // Paper fires the event once at startup and again on every datapack reload; each time
            // the tree is rebuilt from the registered specs.
            runtime.plugin.lifecycleManager.registerEventHandler(LifecycleEvents.COMMANDS) { event ->
                registrations.published = true
                val registrar = event.registrar()
                commands.forEach { spec -> labels += registrar.register(compile(spec), spec.description, spec.aliases) }
            }
        } catch (refused: IllegalStateException) {
            // Paper takes the handler only until onEnable returns, which is when start() first suspends.
            throw IllegalStateException(
                "${runtime.plugin.name} asked for commands() after it had enabled, and Paper takes commands only until then; " +
                    "call commands() and register in start() before it first suspends, gated() if the commands need what it builds later.",
                refused,
            )
        }
    }

    /** Adds "did you mean" under the unknown-command message when the label is one typo away from one of these commands. */
    private fun suggestLabel(event: UnknownCommandEvent) {
        val message = event.message() ?: return
        val reader = HelpReader(event.sender)
        val input = event.commandLine.removePrefix("/")
        val label = input.substringBefore(' ').lowercase()
        val visible = commands.filter { it.root.requirement.test(reader) }.flatMap { listOf(it.name) + it.aliases }
        val closest = closestWord(label, visible) ?: return
        event.message(message.append(Component.newline()).append(didYouMean(input.replaceFirst(label, closest), text, messages.of(reader))))
    }

    private fun replaceHelpTopics() {
        val help = Bukkit.getServer().helpMap
        val own = commands.associateBy { "/${it.name}" }
        help.helpTopics.removeIf { it.name in own && it !is CommandHelpTopic }
        own.values.forEach { help.addTopic(CommandHelpTopic(it, text, messages)) }
    }

    /**
     * Paper drops a disabled plugin's lifecycle handlers but keeps the command nodes they registered
     * until the next datapack reload, and each node's executor holds the plugin's classes. Removing
     * them through the command map is the public way to take them out of the dispatcher.
     */
    private fun unregister() {
        val server = Bukkit.getServer()
        if (labels.isEmpty() || server.isStopping) return
        val known = server.commandMap.knownCommands
        // A label another plugin has registered since stays: only this plugin's own nodes go.
        val own = labels.filter { (known[it] as? PluginIdentifiableCommand)?.plugin === runtime.plugin }
        own.forEach(known::remove)
        labels.clear()
        // The help map is built once at startup and keeps each command, and so the plugin, in its topics.
        val topics = own.mapTo(HashSet()) { "/$it" }
        server.helpMap.helpTopics.removeIf { it.name in topics || (it is IndexHelpTopic && it.name == runtime.plugin.name) }
        // Trees already sent are not resent, as PaperPermissions resends nothing while stopping: on Java 21 the
        // first send starts Paper's command-builder thread, which would keep this plugin's protection domain.
    }

    /**
     * Adds [spec]. Commands must be registered while the plugin enables, before the server builds
     * its command tree: in `start()` before its first suspension. Registering later is a wiring bug
     * and throws. A command that needs what `start()` builds after it suspends is registered as
     * [CommandSpec.gated] and answers that the plugin is starting until its gate opens. A requirement
     * that reads the sender's world or game mode resends a player's tree when it changes.
     */
    public fun register(spec: CommandSpec) {
        enrol(listOf(spec))
    }

    private fun enrol(specs: List<CommandSpec>): SculkHandle {
        check(!registrations.published) {
            "/${specs.first().name} was registered after the server built its command tree; register commands in start() before it " +
                "first suspends, gated() if they need what it builds later, or add() them later."
        }
        specs.forEach { followContext(it.root) }
        return registrations.add(specs)
    }

    /**
     * Adds [added] at run time, for commands read from a config. Paper takes commands only while it
     * builds its command tree, so once the tree is built Sculk has it rebuilt by reloading the
     * server's data packs, as `/minecraft:reload` does: every data pack, recipe, tag and advancement
     * reloads and each player is sent the new tree, a pause a large server notices. Batch changes
     * into one call. Before the tree is built this registers as [register] does, without a reload.
     *
     * Suspends until the reload has finished on the global thread. Closing the handle removes the
     * commands, with another reload, except while the plugin disables or the server stops. Fails with
     * [SculkFailure.UnsupportedCapability] where the server refuses to reload data packs, and the
     * commands are not added; nor are they for a caller cancelled while it waits.
     */
    @SculkExperimental
    public suspend fun add(vararg added: CommandSpec): SculkResult<SculkHandle> {
        val batch = added.toList()
        batch.forEach { followContext(it.root) }
        return if (registrations.published) registrations.addLive(batch) else SculkResult.success(registrations.add(batch))
    }

    private fun reloadTree(): SculkResult<Unit> = try {
        Bukkit.reloadData()
        SculkResult.success(Unit)
    } catch (refused: UnsupportedOperationException) {
        SculkFailure.UnsupportedCapability("reloading data packs", refused.message ?: "this server does not reload data packs")
    }

    @OptIn(SculkExperimental::class)
    private fun followContext(node: CommandNode) {
        node.requirement.checks.filter { it.contextKeys.isNotEmpty() }.forEach(runtime.permissions::follow)
        node.children.forEach(::followContext)
    }

    /** Adds every spec in [specs] as [register] adds one: only while the plugin enables, and a later call throws. */
    public fun register(vararg specs: CommandSpec) {
        specs.forEach(::register)
    }

    /**
     * Adds [spec] as [register] does, owned by [scope]. Closing the handle, or the scope, removes the
     * command; once the server has built its command tree that reloads the data packs, as closing
     * [add]'s handle does, except while the plugin disables or the server stops, when Paper's own
     * tree is dropped anyway.
     */
    @SculkExperimental
    public fun register(spec: CommandSpec, scope: SculkScope): SculkHandle = register(listOf(spec), scope)

    /** Adds every spec in [specs] as [register] adds one, owned by [scope]; closing the handle removes them all. */
    @SculkExperimental
    public fun register(specs: List<CommandSpec>, scope: SculkScope = runtime.scope): SculkHandle {
        if (specs.isEmpty()) return SculkHandle.once {}
        return scope.resources.ownedHandle(enrol(specs.toList())::close)
    }

    private val suggestionRunner = SuggestionRunner(
        runtime.scope,
        runtime.scope.execution.dispatcher(ExecutionContext.Async),
        onFailure = { error -> runtime.log.warn("A command suggestion provider failed.", error) },
    )

    private val compiler = PaperTreeCompiler(text, messages, provide = suggestionRunner::run, execute = ::execute)

    internal fun compile(spec: CommandSpec): LiteralCommandNode<CommandSourceStack> = compiler.compile(spec)

    private fun execute(executor: CommandExecutor, bound: List<Bound>, context: CommandContext<CommandSourceStack>): Int {
        val source = PaperCommandSource(context.source)
        val fixed = bound.filter { it.literal != null }.associate { it.node.handle to it.literal }
        val path = bound.filter { it.literal == null }.map { it.node }
        val (later, now) = path.partition { node -> resolvesOffThread(node, context) }
        val values = fixed + now.associate<CommandNode.Argument<*>, ArgumentRef<*>, Any?> { node -> node.handle to value(node, context) }
        val label = context.input.substringBefore(' ')
        val scope = runtime.scope
        scope.launch(scope.execution.dispatcher(source.executionContext)) {
            val resolved = try {
                when {
                    later.isEmpty() -> emptyMap()

                    // A plugin's player lookup may read what a closed gate waits for, and the gate answers without the value.
                    executor.waitsForGate -> later.associate { it.handle to UnresolvedArgument }

                    else -> withContext(scope.execution.dispatcher(ExecutionContext.Async)) {
                        later.associate { it.handle to valueLater(it, context) }
                    }
                }
            } catch (invalid: CommandSyntaxException) {
                source.audience.sendMessage(MessageComponentSerializer.message().deserialize(invalid.rawMessage))
                return@launch
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: Exception) {
                source.audience.sendMessage(text.render(messages.of(source).internalError))
                runtime.log.error("/${context.input} could not resolve its arguments for ${source.name}.", failure)
                return@launch
            }
            val all = values + resolved
            val result = executor.run(SculkContext.of(source, context.input, label, all, text, messages.of(source), runtime.clock), errors)
            result.message(text, messages.of(source))?.let(source.audience::sendMessage)
            if (result is CommandResult.Error) runtime.log.error("/${context.input} failed for ${source.name}.", result.cause)
        }
        return Command.SINGLE_SUCCESS
    }

    @OptIn(SculkExperimental::class)
    private fun value(node: CommandNode.Argument<*>, context: CommandContext<CommandSourceStack>): Any {
        val raw = context.getArgument(node.name, Any::class.java)
        return when (val type = node.type) {
            is PaperArgument<*, *> -> type.resolveRaw(raw, context.source)
            is OfflinePlayerArgument -> type.resolveNow(raw as String) ?: throw unknownPlayer(node, type, raw, context)
            else -> raw
        }
    }

    @OptIn(SculkExperimental::class)
    private suspend fun valueLater(node: CommandNode.Argument<*>, context: CommandContext<CommandSourceStack>): Any {
        val type = node.type as? OfflinePlayerArgument ?: return value(node, context)
        val written = context.getArgument(node.name, String::class.java)
        return type.resolve(written) ?: throw unknownPlayer(node, type, written, context)
    }

    private fun unknownPlayer(
        node: CommandNode.Argument<*>,
        type: OfflinePlayerArgument,
        written: String,
        context: CommandContext<CommandSourceStack>,
    ): CommandSyntaxException {
        val refusal = CommandResult.InvalidArgument(node.name, type.expected, "'$written'")
            .message(text, messages.of(PaperCommandSource(context.source)))
        return SimpleCommandExceptionType(MessageComponentSerializer.message().serialize(refusal)).create()
    }
}

/**
 * This runtime's command registry, created on first use. Call it while the plugin enables, so
 * its handler is in place before Paper builds the command tree.
 */
@SculkStable
public fun PaperRuntime.commands(text: Text = Text.DEFAULT, messages: CommandMessages = CommandMessages.DEFAULT): PaperCommands =
    synchronized(services) {
        services.find<PaperCommands>()
            ?: services.register(PaperCommands(this, text, messages)).also { services.register<CommandRegistry>(it) }
    }

// A player spamming uncached names would stall their region for a network lookup each, so a written name resolves off it.
@OptIn(SculkExperimental::class)
internal fun resolvesOffThread(node: CommandNode.Argument<*>, context: CommandContext<CommandSourceStack>): Boolean {
    val type = node.type
    // Only a name neither online nor cached waits for the plugin's lookup, which may do I/O.
    if (type is OfflinePlayerArgument) {
        return type.lookup != null && type.resolveNow(context.getArgument(node.name, String::class.java)) == null
    }
    if ((type as? PaperArgument<*, *>)?.blocksUnlessSelector != true) return false
    val written = context.nodes.firstOrNull { it.node.name == node.name }?.range?.get(context.input).orEmpty()
    return !written.startsWith("@")
}
