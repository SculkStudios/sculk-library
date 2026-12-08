package studio.sculk.command.paper

import com.mojang.brigadier.Command
import com.mojang.brigadier.context.CommandContext
import com.mojang.brigadier.tree.LiteralCommandNode
import io.papermc.paper.command.brigadier.CommandSourceStack
import io.papermc.paper.plugin.lifecycle.event.types.LifecycleEvents
import studio.sculk.annotation.SculkExperimental
import studio.sculk.annotation.SculkStable
import studio.sculk.command.ArgumentHandle
import studio.sculk.command.CommandExecutor
import studio.sculk.command.CommandMessages
import studio.sculk.command.CommandNode
import studio.sculk.command.CommandResult
import studio.sculk.command.CommandSpec
import studio.sculk.paper.PaperRuntime
import studio.sculk.service.find
import studio.sculk.service.register
import studio.sculk.text.Text
import java.util.concurrent.CopyOnWriteArrayList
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
) {
    private val specs = CopyOnWriteArrayList<CommandSpec>()

    @Volatile
    private var published = false

    init {
        // Paper fires the event once at startup and again on every datapack reload; each time
        // the tree is rebuilt from the registered specs.
        runtime.plugin.lifecycleManager.registerEventHandler(LifecycleEvents.COMMANDS) { event ->
            published = true
            val registrar = event.registrar()
            specs.forEach { spec -> registrar.register(compile(spec), spec.description, spec.aliases) }
        }
    }

    /**
     * Adds [spec]. Commands must be registered while the plugin enables, before the server builds
     * its command tree; registering later is a wiring bug and throws. A requirement that reads the
     * sender's world or game mode resends a player's tree when it changes.
     */
    public fun register(spec: CommandSpec) {
        check(!published) { "/${spec.name} was registered after the server built its command tree; register commands in start()." }
        specs += spec
        followContext(spec.root)
    }

    @OptIn(SculkExperimental::class)
    private fun followContext(node: CommandNode) {
        node.requirement.checks.filter { it.contextKeys.isNotEmpty() }.forEach(runtime.permissions::follow)
        node.children.forEach(::followContext)
    }

    public fun register(vararg specs: CommandSpec) {
        specs.forEach(::register)
    }

    private val compiler = PaperTreeCompiler(::execute)

    internal fun compile(spec: CommandSpec): LiteralCommandNode<CommandSourceStack> = compiler.compile(spec)

    private fun execute(executor: CommandExecutor, path: List<CommandNode.Argument<*>>, context: CommandContext<CommandSourceStack>): Int {
        val source = PaperCommandSource(context.source)
        val values = path.associate<CommandNode.Argument<*>, ArgumentHandle<*>, Any?> { node -> node.handle to value(node, context) }
        val label = context.input.substringBefore(' ')
        val sculkContext = SculkContext.of(source, context.input, label, values, text)
        val scope = runtime.scope
        scope.launch(scope.execution.dispatcher(source.executionContext)) {
            val result = executor.run(sculkContext)
            result.message(text, messages)?.let(source.audience::sendMessage)
            if (result is CommandResult.Error) runtime.log.error("/${context.input} failed for ${source.name}.", result.cause)
        }
        return Command.SINGLE_SUCCESS
    }

    private fun value(node: CommandNode.Argument<*>, context: CommandContext<CommandSourceStack>): Any {
        val raw = context.getArgument(node.name, Any::class.java)
        return when (val type = node.type) {
            is PaperArgument<*, *> -> type.resolveRaw(raw, context.source)
            else -> raw
        }
    }
}

/**
 * This runtime's command registry, created on first use. Call it while the plugin enables, so
 * its handler is in place before Paper builds the command tree.
 */
@SculkStable
public fun PaperRuntime.commands(text: Text = Text(), messages: CommandMessages = CommandMessages.DEFAULT): PaperCommands =
    synchronized(services) { services.find<PaperCommands>() ?: services.register(PaperCommands(this, text, messages)) }
