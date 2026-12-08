package studio.sculk.discord

import studio.sculk.SculkResult
import studio.sculk.annotation.SculkExperimental
import studio.sculk.discord.DiscordLimits as L

/** Discord permission bits, combined with [and]. A command's default permissions use them. */
@SculkExperimental
@JvmInline
public value class DiscordPermissions(public val bits: Long) {
    /** Both these permissions and [other]. */
    public infix fun and(other: DiscordPermissions): DiscordPermissions = DiscordPermissions(bits or other.bits)

    @SculkExperimental
    public companion object {
        /** No permission: only administrators see a command restricted to it. */
        public val ADMINISTRATORS_ONLY: DiscordPermissions = DiscordPermissions(0)
        public val KICK_MEMBERS: DiscordPermissions = DiscordPermissions(1L shl 1)
        public val BAN_MEMBERS: DiscordPermissions = DiscordPermissions(1L shl 2)
        public val ADMINISTRATOR: DiscordPermissions = DiscordPermissions(1L shl 3)
        public val MANAGE_CHANNELS: DiscordPermissions = DiscordPermissions(1L shl 4)
        public val MANAGE_GUILD: DiscordPermissions = DiscordPermissions(1L shl 5)
        public val VIEW_AUDIT_LOG: DiscordPermissions = DiscordPermissions(1L shl 7)
        public val VIEW_CHANNEL: DiscordPermissions = DiscordPermissions(1L shl 10)
        public val SEND_MESSAGES: DiscordPermissions = DiscordPermissions(1L shl 11)
        public val MANAGE_MESSAGES: DiscordPermissions = DiscordPermissions(1L shl 13)
        public val MENTION_EVERYONE: DiscordPermissions = DiscordPermissions(1L shl 17)
        public val MANAGE_ROLES: DiscordPermissions = DiscordPermissions(1L shl 28)
        public val MANAGE_WEBHOOKS: DiscordPermissions = DiscordPermissions(1L shl 29)
        public val MODERATE_MEMBERS: DiscordPermissions = DiscordPermissions(1L shl 40)
    }
}

/** Where a command may be used. */
@SculkExperimental
public enum class InteractionContext(internal val wire: Int) {
    GUILD(0),
    BOT_DM(1),
    PRIVATE_CHANNEL(2),
}

/** How an app is installed for a command to be available. */
@SculkExperimental
public enum class InstallType(internal val wire: Int) {
    GUILD_INSTALL(0),
    USER_INSTALL(1),
}

/** A command a bot registers: a [SlashCommand] or a [ContextMenuCommand]. */
@SculkExperimental
public sealed interface DiscordCommandSpec {
    public val name: String

    /** Who sees the command by default; null for everyone. Server admins can change it. */
    public val defaultPermissions: DiscordPermissions?
    public val contexts: Set<InteractionContext>
    public val installTypes: Set<InstallType>
    public val nsfw: Boolean
}

/**
 * A slash command. [name] and option names are 1 to 32 lower-case letters, digits, `-` or `_`
 * (any script). Options are either plain [options] or subcommands, never both at one level.
 */
@SculkExperimental
public class SlashCommand(
    override val name: String,
    public val description: String,
    options: List<CommandOption> = emptyList(),
    override val defaultPermissions: DiscordPermissions? = null,
    contexts: Set<InteractionContext> = setOf(InteractionContext.GUILD),
    installTypes: Set<InstallType> = setOf(InstallType.GUILD_INSTALL),
    override val nsfw: Boolean = false,
    /** Names by Discord locale, such as `de` or `pt-BR`. */
    nameLocalizations: Map<String, String> = emptyMap(),
    descriptionLocalizations: Map<String, String> = emptyMap(),
) : DiscordCommandSpec {
    public val options: List<CommandOption> = options.toList()
    override val contexts: Set<InteractionContext> = contexts.toSet()
    override val installTypes: Set<InstallType> = installTypes.toSet()
    public val nameLocalizations: Map<String, String> = nameLocalizations.toMap()
    public val descriptionLocalizations: Map<String, String> = descriptionLocalizations.toMap()
}

/** Right-click (or long-press) commands on a user or a message. [name] may hold capitals and spaces. */
@SculkExperimental
public class ContextMenuCommand(
    public val target: Target,
    override val name: String,
    override val defaultPermissions: DiscordPermissions? = null,
    contexts: Set<InteractionContext> = setOf(InteractionContext.GUILD),
    installTypes: Set<InstallType> = setOf(InstallType.GUILD_INSTALL),
    override val nsfw: Boolean = false,
) : DiscordCommandSpec {
    override val contexts: Set<InteractionContext> = contexts.toSet()
    override val installTypes: Set<InstallType> = installTypes.toSet()

    /** What the command is shown on when right-clicked. */
    @SculkExperimental
    public enum class Target {
        USER,
        MESSAGE,
    }
}

/** One option of a slash command or subcommand. */
@SculkExperimental
public sealed class CommandOption(public val name: String, public val description: String, public val required: Boolean) {
    /** Text; with [choices] the user must pick one, with [autocomplete] the bot suggests as they type. */
    @SculkExperimental
    public class Text(
        name: String,
        description: String,
        required: Boolean = false,
        choices: List<Choice<String>> = emptyList(),
        public val minLength: Int? = null,
        public val maxLength: Int? = null,
        public val autocomplete: Boolean = false,
    ) : CommandOption(name, description, required) {
        public val choices: List<Choice<String>> = choices.toList()
    }

    /** A whole number between ±(2^53 − 1). */
    @SculkExperimental
    public class Integer(
        name: String,
        description: String,
        required: Boolean = false,
        choices: List<Choice<Long>> = emptyList(),
        public val min: Long? = null,
        public val max: Long? = null,
        public val autocomplete: Boolean = false,
    ) : CommandOption(name, description, required) {
        public val choices: List<Choice<Long>> = choices.toList()
    }

    /** A decimal number between [min] and [max], when set. */
    @SculkExperimental
    public class Number(
        name: String,
        description: String,
        required: Boolean = false,
        choices: List<Choice<Double>> = emptyList(),
        public val min: Double? = null,
        public val max: Double? = null,
        public val autocomplete: Boolean = false,
    ) : CommandOption(name, description, required) {
        public val choices: List<Choice<Double>> = choices.toList()
    }

    /** `true` or `false`. */
    @SculkExperimental
    public class Bool(name: String, description: String, required: Boolean = false) : CommandOption(name, description, required)

    /** A user of the guild, or any user in a direct message. */
    @SculkExperimental
    public class User(name: String, description: String, required: Boolean = false) : CommandOption(name, description, required)

    /** A role of the guild. */
    @SculkExperimental
    public class Role(name: String, description: String, required: Boolean = false) : CommandOption(name, description, required)

    /** A user or a role. */
    @SculkExperimental
    public class Mentionable(name: String, description: String, required: Boolean = false) : CommandOption(name, description, required)

    /** A channel, of the [channelTypes] given by Discord's numbers, or any when empty. */
    @SculkExperimental
    public class Channel(name: String, description: String, required: Boolean = false, channelTypes: Set<Int> = emptySet()) :
        CommandOption(name, description, required) {
        public val channelTypes: Set<Int> = channelTypes.toSet()
    }

    /** An uploaded file. */
    @SculkExperimental
    public class Attachment(name: String, description: String, required: Boolean = false) : CommandOption(name, description, required)

    /** `/command [subcommand]`, with its own options. */
    @SculkExperimental
    public class Subcommand(name: String, description: String, options: List<CommandOption> = emptyList()) :
        CommandOption(name, description, false) {
        public val options: List<CommandOption> = options.toList()
    }

    /** `/command [group] [subcommand]`. Holds subcommands only. */
    @SculkExperimental
    public class SubcommandGroup(name: String, description: String, subcommands: List<Subcommand>) :
        CommandOption(name, description, false) {
        public val subcommands: List<Subcommand> = subcommands.toList()
    }
}

/** A fixed answer to an option: [name] is shown, [value] is sent. */
@SculkExperimental
public class Choice<out T : Any>(public val name: String, public val value: T)

/** Every command a bot registers in one place (globally, or in one guild), checked together. */
@SculkExperimental
public class CommandSet(commands: List<DiscordCommandSpec>) {
    public val commands: List<DiscordCommandSpec> = commands.toList()

    /** Every problem Discord would reject these commands for, or the set itself when there is none. */
    public fun validate(): SculkResult<CommandSet> {
        val problems = mutableListOf<String>()
        val slash = commands.filterIsInstance<SlashCommand>()
        val menus = commands.filterIsInstance<ContextMenuCommand>()
        if (slash.size > L.SLASH_COMMANDS_MAX) problems += "${slash.size} slash commands, at most ${L.SLASH_COMMANDS_MAX}"
        ContextMenuCommand.Target.entries.forEach { target ->
            val count = menus.count { it.target == target }
            if (count > L.CONTEXT_COMMANDS_MAX) problems += "$count ${target.name.lowercase()} commands, at most ${L.CONTEXT_COMMANDS_MAX}"
        }
        commands.groupBy { (if (it is ContextMenuCommand) it.target.name else "SLASH") to it.name }
            .filterValues { it.size > 1 }
            .keys.forEach { (_, name) -> problems += "command '$name' is registered twice" }
        slash.forEach { CommandValidator(problems).slash(it) }
        menus.forEach { menu ->
            if (menu.name.isEmpty() ||
                menu.name.length > L.COMMAND_NAME_MAX
            ) {
                problems += "command '${menu.name}' name is not 1 to 32 characters"
            }
        }
        commands.forEach { command ->
            if (command.contexts.isEmpty()) problems += "command '${command.name}' is usable nowhere"
            if (command.installTypes.isEmpty()) problems += "command '${command.name}' has no install type"
        }
        return if (problems.isEmpty()) SculkResult.success(this) else DiscordFailure.Invalid("command set", problems)
    }
}

private class CommandValidator(private val problems: MutableList<String>) {
    private var total = 0

    fun slash(command: SlashCommand) {
        val path = "/${command.name}"
        name(path, command.name)
        description(path, command.description)
        command.nameLocalizations.forEach { (locale, name) -> name("$path name ($locale)", name) }
        command.descriptionLocalizations.forEach { (locale, text) -> description("$path description ($locale)", text) }
        options(path, command.options, depth = 0)
        if (total >
            L.COMMAND_TOTAL_MAX
        ) {
            problems +=
                "$path holds $total characters of names, descriptions and values, at most ${L.COMMAND_TOTAL_MAX}"
        }
    }

    private fun name(path: String, name: String) {
        total += name.length
        if (!NAME.matches(name)) problems += "$path name '$name' is not 1 to 32 letters, digits, '-' or '_'"
        if (name != name.lowercase()) problems += "$path name '$name' has capitals"
    }

    private fun description(path: String, description: String) {
        total += description.length
        if (description.isEmpty() ||
            description.length > L.COMMAND_DESCRIPTION_MAX
        ) {
            problems += "$path description is not 1 to 100 characters"
        }
    }

    private fun options(path: String, options: List<CommandOption>, depth: Int) {
        if (options.size > L.COMMAND_OPTIONS_MAX) problems += "$path has ${options.size} options, at most ${L.COMMAND_OPTIONS_MAX}"
        val nested = options.count { it is CommandOption.Subcommand || it is CommandOption.SubcommandGroup }
        if (nested in 1 until options.size) problems += "$path mixes subcommands with plain options"
        if (options.map { it.name }.toSet().size != options.size) problems += "$path has two options with one name"
        val firstOptional = options.indexOfFirst { !it.required }
        if (firstOptional >= 0 &&
            options.drop(firstOptional).any { it.required }
        ) {
            problems += "$path lists a required option after an optional one"
        }
        options.forEach { option ->
            val at = "$path ${option.name}"
            name(at, option.name)
            description(at, option.description)
            when (option) {
                is CommandOption.Subcommand -> {
                    if (depth > 1) problems += "$at nests deeper than a group's subcommand"
                    if (option.options.any { it is CommandOption.Subcommand || it is CommandOption.SubcommandGroup }) {
                        problems += "$at holds subcommands; only a group may"
                    }
                    options(at, option.options, depth + 1)
                }

                is CommandOption.SubcommandGroup -> {
                    if (depth > 0) problems += "$at is a group inside a subcommand or group"
                    options(at, option.subcommands, depth + 1)
                }

                is CommandOption.Text -> {
                    choices(at, option.choices, option.autocomplete) { it.length }
                    option.choices.forEach {
                        if (it.value.length >
                            L.COMMAND_CHOICE_MAX
                        ) {
                            problems += "$at choice value is over 100 characters"
                        }
                    }
                    option.minLength?.let {
                        if (it !in
                            0..L.COMMAND_STRING_LENGTH_MAX
                        ) {
                            problems += "$at minimum length is outside 0 to 6000"
                        }
                    }
                    option.maxLength?.let {
                        if (it !in
                            1..L.COMMAND_STRING_LENGTH_MAX
                        ) {
                            problems += "$at maximum length is outside 1 to 6000"
                        }
                    }
                }

                is CommandOption.Integer -> {
                    choices(at, option.choices, option.autocomplete) { it.toString().length }
                    listOfNotNull(option.min, option.max).forEach {
                        if (it !in -L.COMMAND_INTEGER_MAX..L.COMMAND_INTEGER_MAX) problems += "$at bound $it is outside ±(2^53 − 1)"
                    }
                }

                is CommandOption.Number -> choices(at, option.choices, option.autocomplete) { it.toString().length }

                else -> Unit
            }
        }
    }

    private fun <T : Any> choices(path: String, choices: List<Choice<T>>, autocomplete: Boolean, length: (T) -> Int) {
        if (choices.size > L.COMMAND_CHOICES_MAX) problems += "$path has ${choices.size} choices, at most ${L.COMMAND_CHOICES_MAX}"
        if (autocomplete && choices.isNotEmpty()) problems += "$path has both choices and autocomplete"
        choices.forEach { choice ->
            if (choice.name.isEmpty() ||
                choice.name.length > L.COMMAND_CHOICE_MAX
            ) {
                problems += "$path choice '${choice.name}' name is not 1 to 100 characters"
            }
            total += choice.name.length + length(choice.value)
        }
    }

    private companion object {
        // Discord's own pattern, from the Application Commands documentation.
        val NAME = Regex("^[-_\\u02BC\\p{L}\\p{N}\\p{IsDevanagari}\\p{IsThai}]{1,32}$")
    }
}
