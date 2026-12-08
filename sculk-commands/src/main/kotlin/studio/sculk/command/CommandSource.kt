package studio.sculk.command

import net.kyori.adventure.audience.Audience
import net.kyori.adventure.identity.Identity
import studio.sculk.annotation.SculkExperimental
import studio.sculk.annotation.SculkStable
import studio.sculk.execution.ExecutionContext
import studio.sculk.permission.PermissionSubject
import java.util.Locale
import java.util.UUID

/**
 * Who ran a command, as every platform describes it. Platform modules wrap their own sender types;
 * code that needs the platform object reads [platformSender]. Permissions, and the context that
 * contextual permissions read, are the sender's as a [PermissionSubject].
 */
@SculkStable
public interface CommandSource : PermissionSubject {
    /** A player's name, `Console`, or a command block's name. */
    public val name: String

    public val kind: SenderKind

    /** The sender's identity for cooldowns and confirmations; null for the console and blocks, which share one. */
    public val uniqueId: UUID?

    /** Where messages to this sender go. */
    public val audience: Audience

    /**
     * The context the executor starts in: the player's entity, the global region for the console,
     * the proxy executor on Velocity (THREADING.md rule 9).
     */
    public val executionContext: ExecutionContext

    /** The platform's own sender object, such as Paper's `CommandSourceStack`. */
    public val platformSender: Any

    /** The language the sender's client reports, which [CommandMessages.of] answers in; null for the console. */
    public val locale: Locale? get() = audience.get(Identity.LOCALE).orElse(null)
}

/** What kind of sender ran a command. */
@SculkStable
public enum class SenderKind {
    PLAYER,
    CONSOLE,

    /** A non-player entity, through `/execute as`. */
    ENTITY,

    /** A command block. A command block minecart is an entity and runs as [ENTITY]. */
    BLOCK,

    /** A remote console (RCON). */
    REMOTE,

    /**
     * A sender the platform does not describe, such as a plugin's own sender object. Never treat it
     * as the console: grant it nothing a permission check does not.
     */
    @SculkExperimental
    OTHER,
    ;

    public val isPlayer: Boolean get() = this == PLAYER

    /** This kind in plain words, plural, for messages: `players`, `the console`. */
    @OptIn(SculkExperimental::class)
    public fun describe(): String = when (this) {
        PLAYER -> "players"
        CONSOLE -> "the console"
        ENTITY -> "entities"
        BLOCK -> "command blocks"
        REMOTE -> "remote consoles"
        OTHER -> "other senders"
    }
}
