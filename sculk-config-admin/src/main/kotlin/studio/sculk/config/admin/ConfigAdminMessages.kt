@file:OptIn(SculkExperimental::class)

package studio.sculk.config.admin

import kotlinx.serialization.Serializable
import org.bukkit.entity.Player
import studio.sculk.annotation.SculkExperimental
import studio.sculk.text.Text

/**
 * What a [ConfigAdmin] says in chat, as trusted templates rendered with its `Text`, so a plugin rewords or translates
 * every reply, usually from its own messages file. The values enter only as placeholders, never parsed as markup. An
 * empty template sends nothing. The last five are titles of questions instead, where an empty one shows no title.
 *
 * ```yaml
 * config-editor:
 *   saved: "<success>Gespeichert: <count> Änderung(en)."
 *   changed-on-disk: ""
 * ```
 */
@SculkExperimental
@Serializable
public data class ConfigAdminMessages(
    /** Save pressed with nothing to save. */
    val nothingChanged: String = "<muted>Nothing changed.",
    /** A save that wrote the file; `<count>` is how many settings and entries it changed. */
    val saved: String = "<success>Saved <count> change(s).",
    /** A save the file refused; `<reason>` is why, such as the setting, line and value a load would refuse. */
    val notSaved: String = "<danger>Not saved: <reason>",
    /** A save by a player who lost the editor's permission while it was open. */
    val noPermission: String = "<danger>Not saved: you may no longer edit this configuration.",
    /** A save while the plugin, `<plugin>`, is disabling. */
    val shuttingDown: String = "<danger>Not saved: <plugin> is shutting down.",
    /** A change refused as it was made, in the chest menu; `<reason>` is why. */
    val notChanged: String = "<danger>Not changed: <reason>",
    /** An empty key typed for an entry of a map. */
    val emptyKey: String = "<danger>Not changed: a key must not be empty.",
    /** A key the map `<setting>` already has, `<key>`. */
    val takenKey: String = "<danger>Not changed: <setting> already has '<key>'.",
    /** A key that is not one of the map's `<choices>`. */
    val keyNotChoice: String = "<danger>Not changed: a key must be one of <choices>.",
    /** A key that is not a whole number, for a map whose keys are. */
    val keyNotWhole: String = "<danger>Not changed: a key must be a whole number.",
    /** A number, `<setting>`, already at its least, `<limit>`, nudged lower. */
    val atLeast: String = "<danger><setting> is at least <limit>.",
    /** A number, `<setting>`, already at its most, `<limit>`, nudged higher. */
    val atMost: String = "<danger><setting> is at most <limit>.",
    /** A click while a save is being written. */
    val saving: String = "<muted>Saving; try again in a moment.",
    /** The chest menu closed with `<count>` unsaved changes, which are dropped. */
    val closedUnsaved: String = "<warning>Closed without saving: <count> change(s) discarded.",
    /** Discard pressed; `<count>` changes were dropped. */
    val discarded: String = "<muted>Discarded <count> change(s).",
    /** An item that cannot fill the section or entry `<setting>`. */
    val itemRefused: String = "<danger>That item cannot fill <setting>.",
    /** A click on `<setting>`, which the file reads from the environment. */
    val fromEnvironment: String = "<muted><setting>: Set from the environment; edit it in the file.",
    /** A click on `<setting>`, whose text is longer than the server lets a player type. */
    val tooLong: String = "<muted><setting>: Too long to edit here; edit it in the file.",
    /** A question about `<setting>` this server cannot ask. */
    val editInFile: String = "<muted><setting>: edit it in the file.",
    /** The file, `<file>`, changed on disk, or was saved by the plugin, while the chest menu was open on it. */
    val changedOnDisk: String = "<warning><file> changed; the editor shows it as it is now.",
    /** `<player>` saved the file, `<file>`, through another editor while this one was open on it. */
    val savedByOther: String = "<warning><player> saved <file>; the editor shows it as it is now.",
    /** The title of a question for the value of `<setting>`, as are the four below. */
    val askValue: String = "<primary>Set <setting>",
    /** A new entry of the list `<setting>`. */
    val askEntry: String = "<primary>Add to <setting>",
    /** The key of a new entry of the map `<setting>`. */
    val askKey: String = "<primary>Key of the new entry in <setting>",
    /** Another key for the entry `<setting>` of a map. */
    val askRename: String = "<primary>Rename <setting>",
    /** The key of a copy of the entry `<setting>` of a map. */
    val askCopy: String = "<primary>Copy <setting> as",
) {
    @SculkExperimental
    public companion object
}

/** Sends [template] rendered with [values] to [player], unless the template is empty. */
internal fun Text.tell(player: Player, template: String, vararg values: Pair<String, Any?>) {
    if (template.isNotEmpty()) player.sendMessage(render(template, *values))
}
