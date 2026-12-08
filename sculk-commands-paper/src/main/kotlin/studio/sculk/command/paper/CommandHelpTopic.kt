package studio.sculk.command.paper

import net.kyori.adventure.audience.Audience
import net.kyori.adventure.text.serializer.legacy.LegacyComponentSerializer
import org.bukkit.command.CommandSender
import org.bukkit.entity.Entity
import org.bukkit.help.HelpTopic
import studio.sculk.command.CommandHelp
import studio.sculk.command.CommandMessages
import studio.sculk.command.CommandSource
import studio.sculk.command.CommandSpec
import studio.sculk.command.SenderKind
import studio.sculk.execution.ExecutionContext
import studio.sculk.paper.PaperPermissionSubject
import studio.sculk.paper.ref
import studio.sculk.permission.Permission
import studio.sculk.permission.PermissionContext
import studio.sculk.text.Text
import java.util.UUID

/**
 * `/help <command>` for a Sculk command: the forms the reader may use with their descriptions, in
 * place of the one-line topic Paper builds from the registration. Hidden from readers who fail
 * the command's own requirement.
 */
internal class CommandHelpTopic(private val spec: CommandSpec, private val text: Text, private val messages: CommandMessages) :
    HelpTopic() {
    init {
        name = "/${spec.name}"
        shortText = legacy.serialize(text.render(spec.description ?: "/${spec.name}"))
    }

    override fun canSee(sender: CommandSender): Boolean = readable(sender)

    override fun getFullText(forWho: CommandSender): String {
        val reader = HelpReader(forWho)
        val lines = spec.help(reader).map { legacy.serialize(CommandHelp.entry(it, text, messages.of(reader))) }
        return (listOfNotNull(spec.description?.let { legacy.serialize(text.render(it)) }) + lines).joinToString("\n")
    }

    // A requires { } condition may expect a command source stack, which Paper's help map cannot give;
    // a reader it refuses, or that it cannot judge, does not see the topic.
    private fun readable(sender: CommandSender): Boolean =
        runCatching { spec.root.requirement.test(HelpReader(sender)) }.getOrDefault(false)

    private companion object {
        val legacy: LegacyComponentSerializer = LegacyComponentSerializer.legacySection()
    }
}

/** A help reader as a command source; [platformSender] is the Bukkit sender, not a command source stack. */
internal class HelpReader(private val sender: CommandSender) : CommandSource {
    private val subject = PaperPermissionSubject(sender)

    override val name: String get() = sender.name
    override val kind: SenderKind get() = senderKind(sender, sender as? Entity)
    override val uniqueId: UUID? get() = (sender as? Entity)?.uniqueId
    override val audience: Audience get() = sender
    override val executionContext: ExecutionContext get() = (sender as? Entity)?.let { ExecutionContext.Entity(it.ref) }
        ?: ExecutionContext.Global
    override val platformSender: Any get() = sender
    override val permissionContext: PermissionContext get() = subject.permissionContext

    override fun hasPermission(permission: String): Boolean = subject.hasPermission(permission)

    override fun hasPermission(permission: Permission): Boolean = subject.hasPermission(permission)
}
