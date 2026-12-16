@file:OptIn(SculkExperimental::class)

package studio.sculk.config.admin

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.serialization.Serializable
import net.kyori.adventure.text.ComponentLike
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer
import org.bukkit.Material
import org.bukkit.entity.Player
import org.bukkit.inventory.ItemStack
import studio.sculk.SculkResult
import studio.sculk.annotation.SculkExperimental
import studio.sculk.config.Comment
import studio.sculk.config.ConfigField
import studio.sculk.config.ConfigFile
import studio.sculk.config.DecimalRange
import studio.sculk.config.NotBlank
import studio.sculk.config.Range
import studio.sculk.getOrThrow
import studio.sculk.inventory.MenuClick
import studio.sculk.inventory.MenuLeaveReason
import studio.sculk.inventory.MenuSpec
import studio.sculk.inventory.testing.FakeMenu
import studio.sculk.item.ItemSpec
import studio.sculk.item.item
import studio.sculk.permission.PermissionCheck
import studio.sculk.prompt.TextQuestion
import studio.sculk.prompt.testing.FakePrompts
import studio.sculk.task.Answer
import studio.sculk.text.Text
import java.lang.reflect.Proxy
import java.util.UUID
import java.util.concurrent.CopyOnWriteArrayList

@Serializable
enum class Difficulty { EASY, NORMAL, HARD }

@Serializable
data class StorageSettings(val host: String = "localhost", @Range(min = 1, max = 65535) val port: Int = 3306)

@Serializable
data class ShopSettings(
    @Comment("Whether players can buy.")
    val open: Boolean = true,
    @Range(min = 1, max = 54)
    val slots: Int = 27,
    @NotBlank
    val title: String = "Shop",
    @DecimalRange(min = 0.0, max = 1.0)
    val tax: Double = 0.1,
    val difficulty: Difficulty = Difficulty.NORMAL,
    val storage: StorageSettings = StorageSettings(),
)

/**
 * The chest editor over a real configuration file, without a server: [FakeMenu] for the menu, [FakePrompts] for
 * typing, saves run on the test's thread, and questions run in [scope].
 */
internal class EditorHarness<T : Any>(
    val config: ConfigFile<T>,
    private val scope: CoroutineScope,
    look: ConfigAdminMenuConfig = ConfigAdminMenuConfig(),
    editable: (ConfigField) -> Boolean = { true },
    hooks: EntryLooks = EntryLooks(),
    chat: ConfigAdminMessages = ConfigAdminMessages(),
    registry: EditorSessions? = null,
    name: String = "Daisy",
    id: UUID = ID,
) {
    val prompts = FakePrompts()
    val messages: MutableList<String> = CopyOnWriteArrayList()
    val saved: MutableList<ConfigAdminEdit> = CopyOnWriteArrayList()
    val reopened: MutableList<EditorState> = CopyOnWriteArrayList()
    var granted = true

    // What the player holds; the editor only reads them, and the player below refuses any call that would change them.
    var cursor: ItemStack? = null
    var hand: ItemStack? = null

    // The editor's clock in milliseconds, moved by the test.
    var now = 0L
    val reported: MutableList<String> = CopyOnWriteArrayList()

    // Answers only what the editor asks of a player; anything else is a test bug.
    val player: Player = Proxy.newProxyInstance(Player::class.java.classLoader, arrayOf(Player::class.java)) { proxy, method, args ->
        when (method.name) {
            "getName", "toString" -> name

            "getUniqueId" -> id

            "hashCode" -> id.hashCode()

            "equals" -> proxy === args?.first()

            "hasPermission", "isPermissionSet" -> granted && args?.first() == NODE

            "isOp" -> false

            "sendMessage" -> {
                messages += PlainTextComponentSerializer.plainText().serialize((args?.first() as ComponentLike).asComponent())
                null
            }

            else -> error("the editor must not call Player.${method.name}")
        }
    } as Player

    // While set, a save waits in [held] until the test runs it, as a slow write would.
    var holdSaves = false
    val held: MutableList<() -> Unit> = CopyOnWriteArrayList()

    val saves = Saves(
        Text.DEFAULT,
        { mayEdit(it, PermissionCheck.node(NODE)) },
        { saved += it },
        { work, _ -> if (holdSaves) held += work else work() },
        "Shop",
        chat,
        editable,
        look.words,
    )

    // While set, no question starts, as when the plugin is disabling; the last one that did is [asked].
    var refusing = false
    var asked: Job? = null

    private val host = object : EditorHost {
        override val textCapacity: Int = TextQuestion.MAX_LENGTH

        override suspend fun ask(player: Player, question: TextQuestion): Answer<String> = prompts.text(player, question)

        override fun launch(click: MenuClick<EditorState>, block: suspend () -> Unit): Job {
            check(!refusing) { "the plugin is shutting down" }
            return scope.launch { block() }.also { asked = it }
        }

        override fun reopen(player: Player, spec: MenuSpec<EditorState>, state: EditorState) {
            reopened += state
            // A window the question left open closes as the next one opens; [menu] stands for either.
            if (!menu.isOpen) return
            FakeMenu(spec, state, player).leave(MenuLeaveReason.REPLACED)
            menu.tick(REDRAW)
        }

        override fun cursor(player: Player): ItemStack? = cursor

        override fun hand(player: Player): ItemStack? = hand

        override fun now(): Long = now

        override fun report(message: String, failure: Exception) {
            reported += message
        }

        override fun ended(editor: ChestEditor) {
            sessions.ended(editor)
        }
    }

    val sessions = registry ?: EditorSessions(Text.DEFAULT, chat, { message, _ -> reported += message })

    val editor = ChestEditor(config, config.path.fileName.toString(), lenient(look), Text.DEFAULT, editable, saves, host, hooks, chat)

    val menu: FakeMenu<EditorState> = FakeMenu(editor.spec, EditorState(), player)

    /** The editor's session, as [ConfigAdmin.openSessions] lists it; a redraw it asks for counts in [redraws]. */
    val session = ConfigAdminSession(player, config, editor).also {
        sessions.opened(it)
        it.shown { redraws += 1 }
    }

    @Volatile var redraws = 0

    /** The slot showing the setting or section at [path] on the page shown. */
    fun slotOf(path: String): Int = menu.items.entries.first { it.value.values["path"] == path }.key

    /** The item at [path], its lore rendered as plain text. */
    fun lore(path: String): List<String> = render(menu.items.getValue(slotOf(path)))

    /** What the item at [path] says it holds now, after `Current: `, with ` (unsaved)` when it differs from the file. */
    fun current(path: String): String = lore(path).first { it.startsWith("Current: ") }.removePrefix("Current: ")

    /** The paths of the items the page shows, in slot order. */
    fun shown(): List<String> = menu.items.toSortedMap().values.mapNotNull { it.values["path"] }

    companion object {
        private const val REDRAW = 20
        const val NODE = "shop.admin.config"
        val ID: UUID = UUID.randomUUID()

        fun render(item: ItemSpec): List<String> =
            item.lore.map { PlainTextComponentSerializer.plainText().serialize(Text.DEFAULT.render(it, item.values)) }

        // Unit tests have no registries, so every material counts as an item.
        fun lenient(look: ConfigAdminMenuConfig): EditorLook = look.resolve { config ->
            val material = checkNotNull(Material.matchMaterial(config.material)) { "no material ${config.material}" }
            SculkResult.success(
                item(material) {
                    name = config.name
                    lore(config.lore)
                    hideTooltip = config.hideTooltip
                },
            )
        }.getOrThrow()
    }
}
