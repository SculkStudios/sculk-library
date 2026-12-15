@file:OptIn(SculkExperimental::class)

package studio.sculk.config.admin

import net.kyori.adventure.text.minimessage.MiniMessage
import org.bukkit.entity.Player
import org.bukkit.inventory.ItemStack
import studio.sculk.SculkFailure
import studio.sculk.SculkResult
import studio.sculk.annotation.SculkExperimental
import studio.sculk.annotation.SculkStable
import studio.sculk.config.ConfigField
import studio.sculk.config.ConfigFile
import studio.sculk.dialog.DialogInput
import studio.sculk.dialog.DialogResponse
import studio.sculk.dialog.Dialogs
import studio.sculk.dialog.dialog
import studio.sculk.inventory.MenuClick
import studio.sculk.inventory.MenuItemConfig
import studio.sculk.inventory.MenuSpec
import studio.sculk.inventory.Menus
import studio.sculk.inventory.textPrompt
import studio.sculk.paper.PaperRuntime
import studio.sculk.paper.hasPermission
import studio.sculk.permission.PermissionCheck
import studio.sculk.prompt.PromptSurface
import studio.sculk.prompt.Prompts
import studio.sculk.prompt.TextQuestion
import studio.sculk.task.Answer
import studio.sculk.text.Text
import java.util.logging.Level

/** Where a [ConfigAdmin] shows its editor; it takes the first, in the order given, that the server has. */
@SculkExperimental
public enum class ConfigAdminSurface {
    /**
     * A chest menu of pages on every version: an item per setting, sections that open, and Save and Discard buttons.
     * Operators restyle it with a [ConfigAdminMenuConfig].
     */
    MENU,

    /** One dialog form with every setting, on Paper 1.21.7 and later; a server without dialogs goes on to the next surface. */
    DIALOG,
}

/** One save made through a [ConfigAdmin]: who saved, which file, and the paths of the settings changed, for an audit log. */
@SculkExperimental
public class ConfigAdminEdit internal constructor(public val player: Player, public val file: ConfigFile<*>, paths: List<String>) {
    /**
     * The settings changed, and the entries of lists and maps added, copied, moved, renamed or removed, by path, such
     * as `wheel-rewards[2].weight`. A secret is named here, never its value.
     */
    public val paths: List<String> = paths.toList()

    override fun toString(): String = "ConfigAdminEdit(${player.name}, ${file.path.fileName}, $paths)"
}

/**
 * An in-game editor for a [ConfigFile], built from its schema ([ConfigFile.fields]), on the first of its surfaces the
 * server has: a chest menu, or a dialog where the server has dialogs. Every change goes through [ConfigFile.update],
 * so it is checked as a load would check it and keeps the file's comments; the chest menu also checks each change as
 * it is made, through [ConfigFile.check], and keeps the old value when it is refused.
 *
 * Both save the same way: Save writes every change at once, off the player's thread and never once the plugin is
 * disabling, the operator is told the outcome in chat, and the file's `onChange` listeners run as for any update.
 *
 * Editing a plugin's configuration gives the power of a server operator: a setting may name a database, a URL or a
 * command. Build the editor with a permission, which [open] checks and every save checks again on the player's
 * thread, so staff who lose it while the editor is open save nothing; without one, who may open it is the caller's
 * decision. An `editable` filter keeps settings out of the editor altogether.
 */
@SculkStable
public class ConfigAdmin private constructor(
    private val runtime: PaperRuntime,
    private val dialogs: Dialogs,
    private val menus: Menus,
    private val text: Text,
    private val permission: PermissionCheck?,
    private val editable: (ConfigField) -> Boolean,
    private val surfaces: List<ConfigAdminSurface>,
    private val prompts: Prompts?,
    private val look: ConfigAdminMenuConfig,
    private val entries: EntryLooks,
    private val messages: ConfigAdminMessages,
    onSaved: ((ConfigAdminEdit) -> Unit)?,
) {
    /** An editor that checks no permission: call [show] only for players allowed to edit [runtime]'s plugin's configuration. */
    public constructor(runtime: PaperRuntime, dialogs: Dialogs, menus: Menus, text: Text = Text.DEFAULT) :
        this(runtime, dialogs, menus, text, null, { true }, DIALOG_FIRST, null, DEFAULT_LOOK, EntryLooks(), DEFAULT_MESSAGES, null)

    /**
     * An editor for players who pass [permission], checked when it opens and again on every save; it
     * shows only the settings [editable] accepts and saves no other.
     */
    @SculkExperimental
    public constructor(
        runtime: PaperRuntime,
        dialogs: Dialogs,
        menus: Menus,
        permission: PermissionCheck,
        text: Text = Text.DEFAULT,
        editable: (ConfigField) -> Boolean = { true },
    ) : this(runtime, dialogs, menus, text, permission, editable, DIALOG_FIRST, null, DEFAULT_LOOK, EntryLooks(), DEFAULT_MESSAGES, null)

    /**
     * An editor shown on the first of [surfaces], in order, the server has: `listOf(ConfigAdminSurface.MENU)` always
     * edits in a chest menu, and `listOf(DIALOG, MENU)`, what the other constructors use, shows a dialog where the
     * server has dialogs and the menu elsewhere.
     *
     * The menu asks for text, and for a typed number, through [prompts] on the surfaces it was made with; without
     * one, in an anvil, which holds 50 characters. [menu] is the menu's look, usually read from the plugin's own
     * configuration so operators can restyle it; it is checked when the editor is shown. [permission] and [editable]
     * work as in the other constructors. [entries] gives the entries of lists and maps their icons and summaries and
     * builds them from items; see [EntryLooks]. [messages] are the chat replies, to restyle or translate. [onSaved] runs
     * after every successful save from either surface, off the player's thread: first the file's `onChange` listeners
     * run, inside the save, then the player is told, then [onSaved]. Throws [IllegalArgumentException] for no surfaces
     * or one named twice.
     */
    @SculkExperimental
    public constructor(
        runtime: PaperRuntime,
        dialogs: Dialogs,
        menus: Menus,
        surfaces: List<ConfigAdminSurface>,
        permission: PermissionCheck? = null,
        prompts: Prompts? = null,
        menu: ConfigAdminMenuConfig = ConfigAdminMenuConfig(),
        text: Text = Text.DEFAULT,
        editable: (ConfigField) -> Boolean = { true },
        entries: EntryLooks = EntryLooks(),
        messages: ConfigAdminMessages = ConfigAdminMessages(),
        onSaved: ((ConfigAdminEdit) -> Unit)? = null,
    ) : this(runtime, dialogs, menus, text, permission, editable, surfaces.toList(), prompts, menu, entries, messages, onSaved)

    init {
        require(surfaces.isNotEmpty() && surfaces.distinct().size == surfaces.size) { "name each editor surface once, not $surfaces" }
    }

    private val saves = Saves(text, ::allowed, onSaved, { work, refused ->
        runtime.ownerTasks.onAsync(refused) {
            // The plugin's lifetime bounds every save: a task that starts once it is disabling writes nothing.
            if (runtime.plugin.isEnabled) work()
        }
    }, runtime.plugin.name, messages)

    private val sessions =
        EditorSessions(text, messages, { message, failure -> runtime.plugin.logger.log(Level.SEVERE, message, failure) }) {
            it.player.isOnline
        }

    /**
     * Shows the editor for [file] to [player], from any thread. [title] is a trusted MiniMessage
     * template, as every dialog and menu title is; by default the file's name, shown as written.
     * Fails when the editor has a permission the player lacks, nothing to edit, a menu look an
     * operator must fix, or none of its surfaces on this server.
     */
    @SculkExperimental
    public fun show(
        player: Player,
        file: ConfigFile<*>,
        title: String = MiniMessage.miniMessage().escapeTags(file.path.fileName.toString()),
    ): SculkResult<Unit> {
        if (!allowed(player)) return SculkFailure.InvalidInput("config editor", "a player with ${permission?.node}", player.name)
        val fields = editableFields(file)
        if (fields.isEmpty()) return SculkFailure.InvalidInput(file.path.toString(), "a configuration with editable settings", "none")
        for (surface in surfaces) {
            when (surface) {
                ConfigAdminSurface.DIALOG -> if (dialogs.isAvailable) return dialogs.show(player, form(file, fields, title))
                ConfigAdminSurface.MENU -> return showMenu(player, file, title)
            }
        }
        return SculkFailure.UnsupportedCapability(
            "Config editor dialogs",
            "added in Paper 1.21.7",
            "add ConfigAdminSurface.MENU after DIALOG",
        )
    }

    /**
     * The chest editors open on [file] now, one per player, from any thread; a dialog is not tracked, as it holds
     * nothing once sent. Each editor is told and redrawn when the file changes, and a session ends when its player
     * closes the editor or leaves.
     */
    @SculkExperimental
    public fun openSessions(file: ConfigFile<*>): List<ConfigAdminSession> = sessions.of(file)

    /** Same as [show]. */
    public fun open(
        player: Player,
        file: ConfigFile<*>,
        title: String = MiniMessage.miniMessage().escapeTags(file.path.fileName.toString()),
    ): SculkResult<Unit> = show(player, file, title)

    private fun showMenu(player: Player, file: ConfigFile<*>, title: String): SculkResult<Unit> {
        val resolved = when (val made = look.resolve(MenuItemConfig::toSpec)) {
            is SculkResult.Success -> made.value
            is SculkFailure -> return made
        }
        val editor = ChestEditor(file, title, resolved, text, editable, saves, host, entries, messages)
        val session = ConfigAdminSession(player, file, editor)
        sessions.opened(session)
        session.shown(menus.show(player, editor.spec, EditorState())::refresh)
        return SculkResult.ok()
    }

    private val host = object : EditorHost {
        override val textCapacity: Int = if (prompts != null) TextQuestion.MAX_LENGTH else PromptSurface.ANVIL_MAX_LENGTH

        override suspend fun ask(player: Player, question: TextQuestion): Answer<String> {
            prompts?.let { return it.text(player, question) }
            if (question.maxLength > PromptSurface.ANVIL_MAX_LENGTH) return Answer.Cancelled(Answer.Reason.UNSUPPORTED)
            val anvil = textPrompt(question.title) {
                initial = question.initial
                values = question.values
                text = this@ConfigAdmin.text
                check { question.problem(it) }
            }
            return menus.ask(player, anvil)
        }

        override fun launch(click: MenuClick<EditorState>, block: suspend () -> Unit) {
            click.launch { block() }
        }

        override fun reopen(player: Player, spec: MenuSpec<EditorState>, state: EditorState) {
            val shown = menus.show(player, spec, state)
            sessions.showing(spec)?.shown(shown::refresh)
        }

        override fun ended(editor: ChestEditor) {
            sessions.ended(editor)
        }

        override fun cursor(player: Player): ItemStack? = player.itemOnCursor

        override fun hand(player: Player): ItemStack? = player.inventory.itemInMainHand

        override fun now(): Long = System.nanoTime() / NANOS_PER_MILLI

        override fun report(message: String, failure: Exception) {
            runtime.plugin.logger.log(Level.SEVERE, message, failure)
        }
    }

    // A setting read from the environment is left to the file: editing it here would replace the placeholder.
    private fun form(file: ConfigFile<*>, fields: List<ConfigField>, title: String) = dialog("<primary>$title") {
        val fromEnvironment = fields.filter { it.fromEnvironment }.joinToString { it.path }
        if (fromEnvironment.isNotEmpty()) body("<muted>Set from the environment, edit in the file: $fromEnvironment")
        val tooLong = fields.filter { !it.fromEnvironment && !inDialog(it) }.joinToString { it.path }
        if (tooLong.isNotEmpty()) body("<muted>Too long to edit here, edit in the file: $tooLong")
        fields.forEachIndexed { index, field -> if (inDialog(field)) input(input(field, key(index))) }
        button("Save") { answer -> saves.save(answer.player, file, changes(fields, answer)) }
        button("Cancel")
    }

    private fun input(field: ConfigField, key: String): DialogInput {
        val label = field.path + if (field.secret) " (leave empty to keep)" else ""
        return when (field.kind) {
            ConfigField.Kind.TOGGLE -> DialogInput.Toggle(key, label, field.current == "true")

            ConfigField.Kind.CHOICE -> {
                val initial = field.current.takeIf { it in field.choices }
                DialogInput.Choice(key, label, field.choices.map { it to it }, initial)
            }

            ConfigField.Kind.WHOLE, ConfigField.Kind.DECIMAL -> {
                val range = sliderRange(field)
                if (range != null) {
                    val whole = field.kind == ConfigField.Kind.WHOLE
                    val bounds = range.start.toFloat()..range.endInclusive.toFloat()
                    DialogInput.Number(
                        key,
                        label,
                        bounds,
                        step = if (whole) 1f else ((range.endInclusive - range.start) / DECIMAL_STEPS).toFloat(),
                        initial = field.current.toFloatOrNull()?.coerceIn(bounds.start, bounds.endInclusive),
                    )
                } else {
                    textInput(key, label, field.current)
                }
            }

            ConfigField.Kind.TEXT -> textInput(key, label, if (field.secret) "" else field.current)
        }
    }

    private fun textInput(key: String, label: String, initial: String): DialogInput =
        DialogInput.Text(key, label, initial, maxLength = checkNotNull(textLimit(initial)) { "$key is too long for a dialog." })

    /** Whether the dialog edits [field]; one it cannot hold is left to the file rather than refused. */
    private fun inDialog(field: ConfigField): Boolean = !field.fromEnvironment && textLimit(field.current) != null

    /** Only what differs from the file, so an untouched secret or slider never rewrites a value. */
    private fun changes(fields: List<ConfigField>, answer: DialogResponse): Map<String, String> = buildMap {
        fields.forEachIndexed { index, field ->
            if (!inDialog(field)) return@forEachIndexed
            val key = key(index)
            val value = when (field.kind) {
                ConfigField.Kind.TOGGLE -> answer.toggle(key)?.toString()
                ConfigField.Kind.CHOICE -> answer.choice(key)
                ConfigField.Kind.WHOLE, ConfigField.Kind.DECIMAL -> numberAnswer(field, answer, key)
                ConfigField.Kind.TEXT -> answer.text(key)?.takeUnless { field.secret && it.isEmpty() }
            } ?: return@forEachIndexed
            if (value != field.current || field.secret) put(field.path, value)
        }
    }

    private fun numberAnswer(field: ConfigField, answer: DialogResponse, key: String): String? {
        if (sliderRange(field) == null) return answer.text(key)
        return answer.number(key)?.let { editedNumber(field.kind, field.current, it) }
    }

    /** The field's bounds when a slider can edit it exactly, otherwise null and it is edited as text. */
    private fun sliderRange(field: ConfigField): ClosedFloatingPointRange<Double>? = field.range?.takeIf { slides(field.kind, it) }

    private fun allowed(player: Player): Boolean = mayEdit(player, permission)

    private fun editableFields(file: ConfigFile<*>): List<ConfigField> = file.fields().filter(editable)

    private fun key(index: Int): String = "f$index"

    private companion object {
        val DIALOG_FIRST = listOf(ConfigAdminSurface.DIALOG, ConfigAdminSurface.MENU)
        val DEFAULT_MESSAGES = ConfigAdminMessages()
        val DEFAULT_LOOK = ConfigAdminMenuConfig()
        const val NANOS_PER_MILLI = 1_000_000L
    }
}

/**
 * Whether a slider edits a [kind] setting bounded by [range] exactly: the range is not empty, and a
 * whole number never leaves the integers a Float holds exactly.
 */
internal fun slides(kind: ConfigField.Kind, range: ClosedFloatingPointRange<Double>): Boolean {
    if (range.start >= range.endInclusive) return false
    val limit = if (kind == ConfigField.Kind.WHOLE) EXACT_FLOAT_INTEGERS else Float.MAX_VALUE.toDouble()
    return range.start >= -limit && range.endInclusive <= limit
}

/** The text to save for a slider at [edited], or null when it equals [current] as a number, so an untouched slider saves nothing. */
internal fun editedNumber(kind: ConfigField.Kind, current: String, edited: Float): String? = if (kind == ConfigField.Kind.WHOLE) {
    Math.round(edited).toLong().takeUnless { it == current.toLongOrNull() }?.toString()
} else {
    edited.takeUnless { it == current.toFloatOrNull() }?.toString()
}

/** Whether [player] may open or save the editor now: no [permission] leaves it to the caller. Asked afresh every time. */
internal fun mayEdit(player: Player, permission: PermissionCheck?): Boolean = permission?.let { player.hasPermission(it) } ?: true

/**
 * The longest text a dialog input for a setting now [current] accepts: room to grow by [TEXT_ROOM]
 * characters, within the client's limit; null when [current] alone exceeds that limit.
 */
internal fun textLimit(current: String): Int? =
    if (current.length > DIALOG_TEXT_MAX) null else minOf(DIALOG_TEXT_MAX, maxOf(TEXT_ROOM, current.length + TEXT_ROOM))

private const val TEXT_ROOM = 256

// The client's own cap on a dialog text input.
private const val DIALOG_TEXT_MAX = 32_767

// 2^24: above it a Float skips integers, so a slider would round a whole setting to a neighbour.
private const val EXACT_FLOAT_INTEGERS = 16_777_216.0
