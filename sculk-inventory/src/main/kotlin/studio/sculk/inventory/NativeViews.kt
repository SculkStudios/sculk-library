@file:OptIn(SculkExperimental::class)

package studio.sculk.inventory

import io.papermc.paper.event.player.PlayerPurchaseEvent
import net.kyori.adventure.text.Component
import org.bukkit.Bukkit
import org.bukkit.Material
import org.bukkit.entity.Player
import org.bukkit.event.EventHandler
import org.bukkit.event.EventPriority
import org.bukkit.event.Listener
import org.bukkit.event.inventory.InventoryClickEvent
import org.bukkit.event.inventory.InventoryCloseEvent
import org.bukkit.event.inventory.InventoryDragEvent
import org.bukkit.event.inventory.PrepareAnvilEvent
import org.bukkit.event.player.PlayerQuitEvent
import org.bukkit.inventory.InventoryView
import org.bukkit.inventory.ItemStack
import org.bukkit.inventory.MenuType
import org.bukkit.inventory.MerchantRecipe
import org.bukkit.inventory.view.AnvilView
import org.bukkit.plugin.Plugin
import studio.sculk.annotation.SculkExperimental
import studio.sculk.annotation.SculkStable
import studio.sculk.item.ItemSpec
import studio.sculk.paper.OwnerTasks
import studio.sculk.task.Answer
import studio.sculk.task.AnswerOnce
import studio.sculk.text.Text
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.logging.Level

/**
 * Asks a player for one line of text in an anvil: they type in its rename field, which starts as
 * [initial], and take the result to answer. What they type is plain text, never markup.
 */
@SculkStable
public class TextPrompt internal constructor(
    public val title: String,
    public val initial: String,
    internal val text: Text,
    internal val check: (String) -> String?,
    internal val answer: ((Player, String) -> Unit)?,
    internal val cancel: ((Player) -> Unit)?,
    internal val values: Map<String, Any?> = emptyMap(),
)

/** Builds a [TextPrompt]; see [textPrompt]. */
@SculkStable
public class TextPromptBuilder internal constructor(private val title: String) {
    /** What the rename field holds when the prompt opens. */
    public var initial: String = ""

    /** Renders the title and any problem [check] reports. */
    public var text: Text = Text.DEFAULT

    /** Placeholders for the title, never parsed as markup. */
    @SculkExperimental
    public var values: Map<String, Any?> = emptyMap()

    private var check: (String) -> String? = { null }
    private var answer: ((Player, String) -> Unit)? = null
    private var cancel: ((Player) -> Unit)? = null

    /**
     * A rule for the text: null accepts it, and a message template is shown under the result while
     * the player cannot answer with what they typed. The template can show the typed text as `<text>`,
     * a placeholder that is never parsed as markup: `"<danger><text> is taken"`.
     */
    public fun check(rule: (text: String) -> String?) {
        check = rule
    }

    /**
     * Runs with the accepted text on the player's thread as they take the result, exactly once, and
     * never together with [onCancel]. The anvil closes on their next tick, so open what comes next
     * through [Menus], which waits for that tick. Required by [Menus.prompt]; [Menus.ask] returns the
     * answer instead.
     */
    public fun onAnswer(action: (player: Player, text: String) -> Unit) {
        answer = action
    }

    /** Runs when the player closes the anvil without answering. */
    public fun onCancel(action: (player: Player) -> Unit) {
        cancel = action
    }

    internal fun build(): TextPrompt = TextPrompt(title, initial, text, check, answer, cancel, values.toMap())
}

/**
 * ```kotlin
 * menus.prompt(player, textPrompt("<primary>Name your shop") {
 *     initial = "My shop"
 *     check { name -> if (name.length in 3..16) null else "<danger>3 to 16 characters" }
 *     onAnswer { player, name -> shops.rename(player, name) }
 * })
 * ```
 */
@SculkStable
public fun textPrompt(title: String, build: TextPromptBuilder.() -> Unit): TextPrompt = TextPromptBuilder(title).apply(build).build()

/**
 * One offer of a [TradeMenu]: [ingredients], one or two, for [result]. [maxUses] counts within one
 * opening of the menu and starts again at every opening, so it never limits a player across openings:
 * keep that count in the plugin's own data and refuse in the trade's check.
 */
@SculkStable
public class Trade internal constructor(
    public val result: ItemSpec,
    ingredients: List<ItemSpec>,
    public val maxUses: Int,
    internal val onTrade: ((Player) -> Boolean)?,
) {
    public val ingredients: List<ItemSpec> = ingredients.toList()

    init {
        require(this.ingredients.size in 1..2) { "a trade takes one or two ingredients, not ${this.ingredients.size}" }
        require(maxUses > 0) { "a trade must be usable at least once" }
    }
}

/** A villager-style trading screen with the plugin's own offers; vanilla moves the items. */
@SculkStable
public class TradeMenu internal constructor(
    public val title: String,
    internal val text: Text,
    trades: List<Trade>,
    internal val onTraded: ((Player, Trade) -> Unit)? = null,
) {
    public val trades: List<Trade> = trades.toList()

    init {
        require(this.trades.isNotEmpty()) { "a trade menu needs at least one trade" }
    }
}

/** Builds a [TradeMenu]; see [tradeMenu]. */
@SculkStable
public class TradeMenuBuilder internal constructor(private val title: String) {
    /** Renders the title and every trade's item names and lore; set it to use a theme. */
    public var text: Text = Text.DEFAULT
    private val trades = mutableListOf<Trade>()
    private var onTraded: ((Player, Trade) -> Unit)? = null

    /**
     * Offers [result] for [ingredients]. [onTrade] runs on the player's thread before the items
     * change hands, each time; returning false refuses that trade. It is a check without side
     * effects: another plugin can still refuse the trade after it returns true, so pay, count or
     * record the trade in [onTraded].
     */
    public fun trade(result: ItemSpec, vararg ingredients: ItemSpec, maxUses: Int = Int.MAX_VALUE, onTrade: ((Player) -> Boolean)? = null) {
        trades += Trade(result, ingredients.toList(), maxUses, onTrade)
    }

    /** Runs on the player's thread after a trade went through, once per trade, with the offer bought. */
    @SculkExperimental
    public fun onTraded(action: (player: Player, trade: Trade) -> Unit) {
        onTraded = action
    }

    internal fun build(): TradeMenu = TradeMenu(title, text, trades, onTraded)
}

/**
 * ```kotlin
 * menus.trade(player, tradeMenu("<primary>Fisherman") {
 *     trade(item(Material.COD) { amount = 4 }, item(Material.EMERALD))
 *     trade(item(Material.FISHING_ROD), item(Material.EMERALD) { amount = 3 }, maxUses = 1) { player -> !player.isSneaking }
 * })
 * ```
 */
@SculkStable
public fun tradeMenu(title: String, build: TradeMenuBuilder.() -> Unit): TradeMenu = TradeMenuBuilder(title).apply(build).build()

/**
 * The anvil prompts and trade menus [Menus] has open, one per player, found by the view the player
 * has open. Every event arrives on the player's thread.
 */
internal class NativeViews(private val plugin: Plugin, private val tasks: OwnerTasks, private val menus: Menus) : Listener {
    sealed class Open(val player: Player, val view: InventoryView) {
        class Prompt(player: Player, view: AnvilView, val prompt: TextPrompt, val asked: AnswerOnce<String>) : Open(player, view)

        // The offers as the server holds them, in the menu's order: a purchase names one of these.
        class Trading(player: Player, view: InventoryView, val menu: TradeMenu, val offers: List<MerchantRecipe>) : Open(player, view) {
            fun tradeOf(offer: MerchantRecipe): Trade? =
                offers.indexOfFirst { it === offer }.takeIf { it >= 0 }?.let(menu.trades::getOrNull)
        }
    }

    private val open = ConcurrentHashMap<UUID, Open>()

    /** Opens [prompt] for [player], answering [asked]; on the player's thread. */
    fun prompt(player: Player, prompt: TextPrompt, asked: AnswerOnce<String>) {
        val view = MenuType.ANVIL.builder().title(prompt.text.render(prompt.title, prompt.values)).build(player)
        // The rename field starts with the left item's name; the item never leaves the anvil.
        view.topInventory.setItem(LEFT, named(prompt.initial))
        show(player, Open.Prompt(player, view, prompt, asked))
    }

    /** Closes [player]'s anvil when it still asks [asked], whose caller gave up; on the player's thread. */
    fun dismiss(player: Player, asked: AnswerOnce<String>) {
        val shown = open[player.uniqueId] as? Open.Prompt ?: return
        if (shown.asked === asked && player.openInventory === shown.view) player.closeInventory()
    }

    fun trade(player: Player, menu: TradeMenu) {
        val merchant = Bukkit.createMerchant()
        merchant.recipes = menu.trades.map { trade ->
            MerchantRecipe(trade.result.create(menu.text), 0, trade.maxUses, false, 0, 0f).apply {
                ingredients = trade.ingredients.map { it.create(menu.text) }
            }
        }
        val view = MenuType.MERCHANT.builder().merchant(merchant).title(menu.text.render(menu.title)).build(player)
        show(player, Open.Trading(player, view, menu, merchant.recipes.toList()))
    }

    internal fun show(player: Player, next: Open) {
        replace(player, next)
        next.view.open()
    }

    /**
     * Registers [next] in place of whatever this player had open. Opening [next] closes the old view,
     * but its close event no longer matches an entry, so the old prompt is emptied and cancelled here:
     * otherwise the anvil would hand its item to the player.
     */
    private fun replace(player: Player, next: Open) {
        val previous = open.put(player.uniqueId, next) as? Open.Prompt ?: return
        previous.view.topInventory.clear()
        cancelUnanswered(player, previous, Answer.Reason.REPLACED)
    }

    /** Closes every view on its player's thread; [reserve] counts each, and [settled] runs once per view when it is done. */
    fun closeAll(reserve: () -> Unit, settled: () -> Unit) {
        open.values.toList().forEach { shown ->
            reserve()
            if (shown is Open.Prompt) cancelUnanswered(shown.player, shown, Answer.Reason.SHUT_DOWN)
            tasks.onEntity(
                shown.player,
                refused = { if (shown is Open.Prompt) shown.view.topInventory.clear() },
                settled = settled,
                action = {
                    // Bukkit skips a disabled plugin's listeners, so onClose may never clear it: the anvil would hand its icon back.
                    if (shown is Open.Prompt) shown.view.topInventory.clear()
                    open.remove(shown.player.uniqueId, shown)
                    if (shown.player.openInventory === shown.view) shown.player.closeInventory()
                },
            )
        }
    }

    private fun of(player: Player, view: InventoryView): Open? = open[player.uniqueId]?.takeIf {
        it.view.topInventory === view.topInventory
    }

    @EventHandler(priority = EventPriority.HIGHEST)
    fun onPrepare(event: PrepareAnvilEvent) {
        val shown = event.viewers.firstOrNull()?.let { open[it.uniqueId] } as? Open.Prompt ?: return
        if (shown.view.topInventory !== event.inventory) return
        val text = (shown.view as AnvilView).renameText ?: shown.prompt.initial
        val problem = shown.prompt.check(text)
        event.result = named(text, problem?.let { shown.prompt.text.render(it, "text" to text) })
        // A cost above zero would show as levels; nothing is paid, the click is taken over below.
        event.view.repairCost = 0
    }

    @EventHandler(priority = EventPriority.LOWEST)
    fun onClick(event: InventoryClickEvent) {
        val player = event.whoClicked as? Player ?: return
        val shown = of(player, event.view) as? Open.Prompt ?: return
        event.isCancelled = true
        if (event.rawSlot != RESULT || shown.asked.isSettled || menus.shutDown) return
        val text = (shown.view as AnvilView).renameText ?: shown.prompt.initial
        if (shown.prompt.check(text) != null || !shown.asked.answer(text)) return
        shown.view.topInventory.clear()
        // Answered here, so a quit before the next tick cannot lose the answer; only the close waits,
        // as closing inside a click is unsafe.
        shown.prompt.answer?.let { answer -> ClickDispatch.during { guarded(player, "prompt answer") { answer(player, text) } } }
        tasks.onEntity(player, delayTicks = 1) { if (player.openInventory === shown.view) player.closeInventory() }
    }

    // A later plugin may set a prompt's click allowed again; it stays refused.
    @EventHandler(priority = EventPriority.HIGHEST)
    fun onClickLate(event: InventoryClickEvent) {
        val player = event.whoClicked as? Player ?: return
        if (of(player, event.view) is Open.Prompt) menus.reassert(event, event.isCancelled) { event.isCancelled = true }
    }

    @EventHandler(priority = EventPriority.MONITOR)
    fun onClickLast(event: InventoryClickEvent) {
        onClickLate(event)
    }

    @EventHandler(priority = EventPriority.LOWEST)
    fun onDrag(event: InventoryDragEvent) {
        val player = event.whoClicked as? Player ?: return
        if (of(player, event.view) is Open.Prompt) event.isCancelled = true
    }

    @EventHandler(priority = EventPriority.HIGHEST)
    fun onDragLate(event: InventoryDragEvent) {
        val player = event.whoClicked as? Player ?: return
        if (of(player, event.view) is Open.Prompt) menus.reassert(event, event.isCancelled) { event.isCancelled = true }
    }

    @EventHandler(priority = EventPriority.MONITOR)
    fun onDragLast(event: InventoryDragEvent) {
        onDragLate(event)
    }

    // Vanilla picks the offer from the items in the input slots, not from the selected entry, so the
    // check is found by the offer being bought; a purchase matching no offer of the menu is refused.
    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    fun onPurchase(event: PlayerPurchaseEvent) {
        val shown = of(event.player, event.player.openInventory) as? Open.Trading ?: return
        val trade = shown.tradeOf(event.trade)
        if (trade == null || menus.shutDown) {
            event.isCancelled = true
            return
        }
        val onTrade = trade.onTrade ?: return
        val allowed = try {
            onTrade(event.player)
        } catch (failure: Exception) {
            plugin.logger.log(Level.SEVERE, "A trade handler failed for ${event.player.name}", failure)
            false
        }
        if (!allowed) event.isCancelled = true
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    fun onPurchased(event: PlayerPurchaseEvent) {
        val shown = of(event.player, event.player.openInventory) as? Open.Trading ?: return
        val traded = shown.menu.onTraded ?: return
        val trade = shown.tradeOf(event.trade) ?: return
        guarded(event.player, "trade completion handler") { traded(event.player, trade) }
    }

    @EventHandler(priority = EventPriority.MONITOR)
    fun onClose(event: InventoryCloseEvent) {
        val player = event.player as? Player ?: return
        val shown = of(player, event.view) ?: return
        open.remove(player.uniqueId, shown)
        if (shown !is Open.Prompt) return
        // Runs before the anvil hands its items back, so the prompt's item is never given away.
        shown.view.topInventory.clear()
        cancelUnanswered(player, shown, event.reason.answer)
    }

    @EventHandler
    fun onQuit(event: PlayerQuitEvent) {
        val shown = open.remove(event.player.uniqueId) as? Open.Prompt ?: return
        shown.view.topInventory.clear()
        cancelUnanswered(event.player, shown, Answer.Reason.LEFT)
    }

    // Paper closes the view of a leaving player before its quit event, with this reason.
    private val InventoryCloseEvent.Reason.answer: Answer.Reason get() = when (this) {
        InventoryCloseEvent.Reason.DISCONNECT -> Answer.Reason.LEFT
        InventoryCloseEvent.Reason.OPEN_NEW -> Answer.Reason.REPLACED
        else -> Answer.Reason.CLOSED
    }

    // Exactly one of answer and cancel runs for a prompt: whichever settles its ask first.
    private fun cancelUnanswered(player: Player, shown: Open.Prompt, reason: Answer.Reason) {
        if (!shown.asked.cancel(reason)) return
        shown.prompt.cancel?.let { cancel -> guarded(player, "prompt cancel") { cancel(player) } }
    }

    private fun named(name: String, problem: Component? = null): ItemStack = ItemStack(Material.PAPER).apply {
        editMeta { meta ->
            meta.displayName(Component.text(name))
            problem?.let { meta.lore(listOf(it)) }
        }
    }

    private fun guarded(player: Player, what: String, action: () -> Unit) {
        try {
            action()
        } catch (failure: Exception) {
            plugin.logger.log(Level.SEVERE, "A $what failed for ${player.name}", failure)
        }
    }

    internal companion object {
        const val LEFT = 0
        const val RESULT = 2
    }
}
