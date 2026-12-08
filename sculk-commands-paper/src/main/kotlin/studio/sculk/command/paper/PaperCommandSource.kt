package studio.sculk.command.paper

import io.papermc.paper.command.brigadier.CommandSourceStack
import net.kyori.adventure.audience.Audience
import org.bukkit.command.BlockCommandSender
import org.bukkit.command.CommandSender
import org.bukkit.command.ConsoleCommandSender
import org.bukkit.command.RemoteConsoleCommandSender
import org.bukkit.entity.Entity
import org.bukkit.entity.Player
import studio.sculk.annotation.SculkExperimental
import studio.sculk.annotation.SculkStable
import studio.sculk.command.CommandContext
import studio.sculk.command.CommandSource
import studio.sculk.command.EntityContext
import studio.sculk.command.PlayerContext
import studio.sculk.command.SenderKind
import studio.sculk.execution.ExecutionContext
import studio.sculk.execution.WorldKey
import studio.sculk.paper.PaperPermissionSubject
import studio.sculk.paper.ref
import studio.sculk.permission.Permission
import studio.sculk.permission.PermissionContext
import java.util.UUID

/**
 * A Paper command sender. Under `/execute as`, the executing entity decides the kind, name,
 * execution context and permission context, while permissions stay the original sender's, as
 * vanilla commands do.
 */
@SculkStable
public class PaperCommandSource(public val stack: CommandSourceStack) : CommandSource {
    private val entity: Entity? = stack.executor

    override val name: String get() = entity?.name ?: stack.sender.name

    override val kind: SenderKind get() = senderKind(stack.sender, entity)

    override val uniqueId: UUID? get() = entity?.uniqueId

    override val audience: Audience get() = entity ?: stack.sender

    override val executionContext: ExecutionContext
        get() {
            entity?.let { return ExecutionContext.Entity(it.ref) }
            val sender = stack.sender
            if (sender is BlockCommandSender) {
                val block = sender.block
                return ExecutionContext.Region.ofBlock(WorldKey(block.world.key.asString()), block.x, block.z)
            }
            return ExecutionContext.Global
        }

    override val platformSender: Any get() = stack

    private val subject = PaperPermissionSubject(stack.sender, entity)

    override val permissionContext: PermissionContext get() = subject.permissionContext

    override fun hasPermission(permission: String): Boolean = subject.hasPermission(permission)

    override fun hasPermission(permission: Permission): Boolean = subject.hasPermission(permission)

    override fun toString(): String = "PaperCommandSource($kind $name)"
}

@OptIn(SculkExperimental::class)
internal fun senderKind(sender: CommandSender, entity: Entity?): SenderKind = when {
    entity is Player -> SenderKind.PLAYER
    entity != null -> SenderKind.ENTITY
    sender is ConsoleCommandSender -> SenderKind.CONSOLE
    sender is RemoteConsoleCommandSender -> SenderKind.REMOTE
    sender is BlockCommandSender -> SenderKind.BLOCK
    else -> SenderKind.OTHER
}

/** The Paper sender, for code that needs Paper's own types. */
@SculkStable
public val CommandContext.stack: CommandSourceStack get() = source.platformSender as CommandSourceStack

/** The player who ran the command; `player { }` runs only for players, so this is never another sender. */
@SculkStable
public val PlayerContext.player: Player
    get() = checkNotNull(stack.executor as? Player) { "/$label reached a player body without a player; this is a Sculk bug." }

/** The entity that ran the command, as `/execute as` names it; `entity { }` runs only for entities other than players. */
@SculkStable
public val EntityContext.entity: Entity
    get() = checkNotNull(stack.executor) { "/$label reached an entity body without an entity; this is a Sculk bug." }

/** The player who ran the command, or null for any other sender: for an `executes { }` body that treats players specially. */
@SculkStable
public val CommandContext.playerOrNull: Player? get() = stack.executor as? Player
