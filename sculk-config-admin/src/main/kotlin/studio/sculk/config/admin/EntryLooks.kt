@file:OptIn(SculkExperimental::class)

package studio.sculk.config.admin

import kotlinx.serialization.KSerializer
import org.bukkit.inventory.ItemStack
import studio.sculk.annotation.SculkExperimental
import studio.sculk.config.ConfigEdit
import studio.sculk.config.ConfigFile
import studio.sculk.config.ConfigPreview
import studio.sculk.getOrNull
import studio.sculk.item.ItemSpec

/**
 * How the chest editor shows one entry of a list or map, or one section: [icon], whose material, model and name it keeps, or the
 * editor's own when null, and up to four lines of [summary], plain text shown as written and never parsed as markup,
 * so values from the entry go in as they are. Throws [IllegalArgumentException] for more than four lines.
 */
@SculkExperimental
public class EntryLook(public val icon: ItemSpec? = null, summary: List<String> = emptyList()) {
    /** The lines shown under the entry's name. */
    public val summary: List<String> = summary.toList()

    init {
        require(this.summary.size <= MAX_SUMMARY) { "an entry's summary has at most $MAX_SUMMARY lines, not ${this.summary.size}" }
    }

    override fun toString(): String = "EntryLook($icon, $summary)"

    private companion object {
        const val MAX_SUMMARY = 4
    }
}

/**
 * The plugin's hooks into a [ConfigAdmin]'s chest menu for the entries of its lists and maps and for its sections, keyed
 * by the serializer of what one holds: a [look] that gives it its icon and summary, and a [fromItem] that builds an entry, or a
 * section such as an item setting, from an item the operator holds.
 *
 * ```kotlin
 * ConfigAdmin(sculk, dialogs, menus, surfaces, entries = EntryLooks {
 *     look(RewardAction.serializer()) { EntryLook(icon = iconOf(it), summary = listOf("${it.type}: ${it.value}")) }
 *     fromItem(MenuItem.serializer()) { stack -> MenuItem.of(stack) }
 * })
 * ```
 *
 * The hooks run on the operator's thread while the menu draws or handles a click. A hook that throws is reported and
 * the editor carries on without it: the entry shows the editor's own look, and the item is refused.
 */
@SculkExperimental
public class EntryLooks(build: Builder.() -> Unit = {}) {
    private val looks: List<Look<*>>
    private val items: List<FromItem<*>>

    init {
        val builder = Builder().apply(build)
        looks = builder.looks.toList()
        items = builder.items.toList()
    }

    /** Collects the hooks of an [EntryLooks]; a serializer given twice keeps the last hook. */
    @SculkExperimental
    public class Builder internal constructor() {
        internal val looks = mutableListOf<Look<*>>()
        internal val items = mutableListOf<FromItem<*>>()

        /**
         * Shows each entry and section that holds what [serializer] reads as [look] says, given what it holds with the
         * unsaved changes. A look in [ConfigAdminMenuConfig.sections] for the same path goes first. What holds a setting
         * the editor's `editable` filter keeps out is never handed to [look]: it shows the editor's own item, summed up by
         * the settings the editor shows.
         */
        public fun <E> look(serializer: KSerializer<E>, look: (E) -> EntryLook) {
            looks.removeAll { it.serializer.descriptor.serialName == serializer.descriptor.serialName }
            looks += Look(serializer, look)
        }

        /**
         * Builds what [serializer] reads from an item, or null when the item cannot stand for one: a new entry added
         * while the operator holds an item starts from it, and an item dropped on a setting of that type fills it in.
         * [read] is handed a copy of the stack to read; the operator keeps their item, and the editor never gives one.
         * An item that would change a setting the editor's `editable` filter keeps out is refused, and a new entry then
         * starts from its defaults.
         */
        public fun <E> fromItem(serializer: KSerializer<E>, read: (ItemStack) -> E?) {
            items.removeAll { it.serializer.descriptor.serialName == serializer.descriptor.serialName }
            items += FromItem(serializer, read)
        }
    }

    internal class Look<E>(val serializer: KSerializer<E>, private val look: (E) -> EntryLook) {
        fun draw(preview: ConfigPreview<*>, path: String): EntryLook? = preview.get(path, serializer).getOrNull()?.let(look)
    }

    internal class FromItem<E>(val serializer: KSerializer<E>, private val read: (ItemStack) -> E?) {
        // Security boundary: the hook reads a copy, so nothing it does can change or take the operator's item.
        fun edit(path: String, stack: ItemStack): ConfigEdit? = read(stack.clone())?.let { ConfigEdit.Replace(path, serializer, it) }
    }

    /** The look hook for what [path] of [file] holds; an entry path such as `rewards[0]` stands for every entry. */
    internal fun lookFor(file: ConfigFile<*>, path: String): Look<*>? = looks.firstOrNull { file.holds(path, it.serializer) }

    /** The item hook for what [path] of [file] holds. */
    internal fun itemFor(file: ConfigFile<*>, path: String): FromItem<*>? = items.firstOrNull { file.holds(path, it.serializer) }
}
