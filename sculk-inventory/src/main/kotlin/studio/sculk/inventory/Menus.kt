package studio.sculk.inventory

import net.kyori.adventure.text.minimessage.tag.resolver.TagResolver
import org.bukkit.Bukkit
import org.bukkit.entity.Player
import org.bukkit.event.Event
import org.bukkit.event.EventHandler
import org.bukkit.event.EventPriority
import org.bukkit.event.HandlerList
import org.bukkit.event.Listener
import org.bukkit.event.inventory.InventoryClickEvent
import org.bukkit.event.inventory.InventoryCloseEvent
import org.bukkit.event.inventory.InventoryDragEvent
import org.bukkit.event.inventory.InventoryType
import org.bukkit.inventory.Inventory
import org.bukkit.inventory.InventoryHolder
import org.bukkit.inventory.ItemStack
import org.bukkit.plugin.Plugin
import studio.sculk.ResourceScope
import studio.sculk.SculkFailure
import studio.sculk.SculkResult
import studio.sculk.annotation.SculkExperimental
import studio.sculk.annotation.SculkStable
import studio.sculk.execution.WrongContextException
import studio.sculk.item.ItemSpec
import studio.sculk.paper.OwnerTasks
import studio.sculk.paper.PaperRuntime
import studio.sculk.paper.service
import studio.sculk.text.Text
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.logging.Level

/**
 * The [Menus] of [runtime]'s plugin: made on the first call, the same instance on every later one,
 * and closed with the runtime, which closes every menu it opened.
 */
@SculkStable
public fun Menus(runtime: PaperRuntime): Menus =
    runtime.service(Menus::class) { Menus(runtime.plugin, runtime.ownerTasks, runtime.scope.resources, runtime.developmentMode) }

/**
 * Opens [MenuSpec]s for players and enforces their interaction policy. One per plugin, from
 * `Menus(runtime)`; everything it opened closes with the runtime.
 *
 * Thread-safe. A session belongs to its player: on Folia and Canvas it draws, takes clicks and runs
 * handlers on the player's region thread, and calls from any other thread hop there.
 */
@SculkStable
public class Menus internal constructor(
    internal val plugin: Plugin,
    internal val tasks: OwnerTasks,
    scope: ResourceScope,
    private val development: Boolean = false,
) {
    /**
     * THREADING rule 11: Paper does not check that a view is opened, closed or changed on its player's
     * thread, so development mode does, before Sculk touches one.
     */
    internal fun requireOwner(player: Player, operation: String) {
        if (development && !Bukkit.isOwnedByCurrentRegion(player)) throw WrongContextException(operation, "${player.name}'s own thread")
    }

    private val sessions = ConcurrentHashMap.newKeySet<MenuSession<*>>()
    private val listener = MenuListener()

    // Volatile with the concurrent set: a session registering while the scope closes either is seen by
    // the close or sees shutDown itself, so no menu outlives its scope.
    @Volatile
    internal var shutDown = false
        private set

    private val views = NativeViews(plugin, tasks, this)

    private val signs = SignAdapters.adapter?.let { SignPrompts(plugin, tasks, it) }

    // Builds a slot's item; tests without a server swap it, as items need the server's registries.
    internal var icon: (ItemSpec, Text, TagResolver) -> ItemStack? = { item, text, resolver -> item.create(text, resolver) }

    private val warnedUncancel = AtomicBoolean()

    init {
        plugin.server.pluginManager.registerEvents(listener, plugin)
        plugin.server.pluginManager.registerEvents(views, plugin)
        signs?.let {
            plugin.server.pluginManager.registerEvents(it, plugin)
            plugin.server.pluginManager.registerEvents(it.edits, plugin)
        }
        scope.onClose(::closeAll)
    }

    // The listeners cancel every click on a view this instance opened, so they stay registered until each
    // scheduled close has run: unregistered earlier, a menu still on screen for a tick would let items out.
    private fun closeAll() {
        shutDown = true
        val pending = AtomicInteger(1)
        val settled = {
            if (pending.decrementAndGet() == 0) {
                HandlerList.unregisterAll(listener)
                HandlerList.unregisterAll(views)
                signs?.let {
                    HandlerList.unregisterAll(it)
                    HandlerList.unregisterAll(it.edits)
                }
            }
        }
        sessions.toList().forEach { session ->
            pending.incrementAndGet()
            session.closeAtShutdown(settled)
        }
        views.closeAll(reserve = { pending.incrementAndGet() }, settled = settled)
        signs?.closeAll(reserve = { pending.incrementAndGet() }, settled = settled)
        settled()
    }

    /** The open sessions, for diagnostics. */
    public val open: Collection<MenuSession<*>> get() = sessions.toList()

    /**
     * Opens [prompt] in an anvil for [player] on their next tick, in place of what they have open. Safe to
     * call from a menu click handler: the open never happens inside the click event.
     */
    public fun prompt(player: Player, prompt: TextPrompt) {
        nextTick(player) { views.prompt(player, prompt) }
    }

    /**
     * Opens [prompt] on a sign only [player] sees, on their next tick, in place of a sign prompt they had,
     * which is cancelled. The real block under the sign is shown again once the prompt ends. Fails with
     * [SculkFailure.UnsupportedCapability] on Paper 1.21.4, which has no client-only sign editor.
     */
    @SculkExperimental
    public fun sign(player: Player, prompt: SignPrompt): SculkResult<Unit> {
        val prompts = signs ?: return SculkFailure.UnsupportedCapability("Sign prompts", "Paper 1.21.4 has no client-only sign editor")
        nextTick(player) { prompts.show(player, prompt) }
        return SculkResult.ok()
    }

    /** Opens [menu]'s trading screen for [player] on their next tick, in place of what they have open. */
    public fun trade(player: Player, menu: TradeMenu) {
        nextTick(player) { views.trade(player, menu) }
    }

    // Paper forbids changing a player's open inventory inside an inventory event, so these always wait a
    // tick; once the scope has closed nothing opens, as the listeners that lock the view are gone.
    private fun nextTick(player: Player, action: () -> Unit) {
        tasks.onEntity(player, delayTicks = 1) { if (!shutDown) action() }
    }

    /**
     * Opens [menu] at [state] for [player], from any thread; it shows on the player's next tick at the latest.
     * Called from a menu click handler, it waits for that tick, as an inventory never opens inside a click.
     */
    public fun <S : Any> open(player: Player, menu: MenuSpec<S>, state: S): MenuSession<S> {
        val session = MenuSession(this, player, menu, state)
        session.onPlayer(later = ClickDispatch.active) { session.show() }
        return session
    }

    /** Registers [session]; false once the scope has closed, when the menu must not stay open. */
    internal fun opened(session: MenuSession<*>): Boolean {
        sessions += session
        return !shutDown
    }

    internal fun ended(session: MenuSession<*>) {
        sessions -= session
    }

    /** Re-cancels [event] when another plugin allowed what the menu's policy refused, and says so once. */
    internal fun reassert(event: Event, cancelled: Boolean, cancel: () -> Unit) {
        if (cancelled) return
        cancel()
        if (warnedUncancel.compareAndSet(false, true)) {
            plugin.logger.warning("Another plugin un-cancelled a ${event.eventName} on a ${plugin.name} menu; Sculk cancelled it again.")
        }
    }

    private fun Inventory.session(): MenuSession<*>? = (getHolder(false) as? MenuHolder)?.session?.takeIf { it.menus === this@Menus }

    private inner class MenuListener : Listener {
        @EventHandler(priority = EventPriority.LOWEST)
        fun onClick(event: InventoryClickEvent) {
            val session = event.view.topInventory.session() ?: return
            ClickDispatch.during { session.click(event) }
        }

        // A later plugin may set the click allowed again; what the policy refused stays refused.
        @EventHandler(priority = EventPriority.HIGHEST)
        fun onClickLate(event: InventoryClickEvent) {
            val session = event.view.topInventory.session() ?: return
            if (session.verdict(event) != Verdict.ALLOW) reassert(event, event.isCancelled) { event.isCancelled = true }
        }

        @EventHandler(priority = EventPriority.MONITOR)
        fun onClickLast(event: InventoryClickEvent) {
            onClickLate(event)
        }

        @EventHandler(priority = EventPriority.LOWEST)
        fun onDrag(event: InventoryDragEvent) {
            val session = event.view.topInventory.session() ?: return
            if (session.verdict(event) == Verdict.CANCEL) event.isCancelled = true
        }

        @EventHandler(priority = EventPriority.HIGHEST)
        fun onDragLate(event: InventoryDragEvent) {
            val session = event.view.topInventory.session() ?: return
            if (session.verdict(event) == Verdict.CANCEL) reassert(event, event.isCancelled) { event.isCancelled = true }
        }

        @EventHandler(priority = EventPriority.MONITOR)
        fun onDragLast(event: InventoryDragEvent) {
            onDragLate(event)
        }

        @EventHandler(priority = EventPriority.MONITOR)
        fun onClose(event: InventoryCloseEvent) {
            event.inventory.session()?.closed(event.inventory)
        }
    }
}

/** Whether this thread is inside a click Sculk dispatches, where no inventory may open or close. */
internal object ClickDispatch {
    private val depth = ThreadLocal.withInitial { 0 }

    val active: Boolean get() = depth.get() > 0

    fun during(action: () -> Unit) {
        depth.set(depth.get() + 1)
        try {
            action()
        } finally {
            depth.set(depth.get() - 1)
        }
    }
}

internal class MenuHolder(val session: MenuSession<*>) : InventoryHolder {
    lateinit var contents: Inventory

    override fun getInventory(): Inventory = contents
}

/**
 * One player's view of a menu. [state] is current as of the last redraw; read and change it on the
 * player's thread, or through [update] from anywhere.
 */
@SculkStable
public class MenuSession<S : Any> internal constructor(
    internal val menus: Menus,
    public val player: Player,
    private val menu: MenuSpec<S>,
    initial: S,
) {
    @Volatile private var current: S = initial

    @Volatile public var isOpen: Boolean = false
        private set

    private var holder: MenuHolder? = null
    private var rendered: Map<Int, ItemSpec> = emptyMap()

    // What each slot shows as of the last draw, for tests.
    internal val shown: Map<Int, ItemSpec> get() = rendered
    private var handlers: Map<Int, MenuClick<S>.() -> Unit> = emptyMap()
    private var keys: Map<Int, Any> = emptyMap()
    private var title: MenuTitle? = null

    // Player thread only: one reopen is pending however many updates in a tick change the title.
    private var retitling = false

    // Player thread only: keyed slots a redraw changed this tick. The client sent any click on them that
    // arrives before the next tick while it still showed the old entry, so such a click runs nothing.
    private val fresh = HashSet<Int>()
    private var settling = false

    internal val control: MenuControl<S> = object : MenuControl<S> {
        override fun update(transform: (S) -> S) = this@MenuSession.update(transform)

        override fun refresh() = this@MenuSession.refresh()

        @OptIn(SculkExperimental::class)
        override fun redraw() = this@MenuSession.redraw()

        override fun close() = this@MenuSession.close()

        override fun <T : Any> open(menu: MenuSpec<T>, state: T) = openNext(menu, state)
    }

    // Set the moment a close or a next menu is asked for: the view stays up until the next tick, and a
    // second click in that tick must not run a handler again (a purchase twice, a reward twice).
    @Volatile private var leaving = false

    public val state: S get() = current

    internal val size: Int get() = menu.layout.size
    internal val allowsPlayerInventory: Boolean get() = menu.allowPlayerInventory

    /** Replaces the state with [transform] of it and redraws what changed, on the player's thread. */
    public fun update(transform: (S) -> S) {
        onPlayer(later = false) {
            if (!isOpen) return@onPlayer
            current = transform(current)
            repaint()
        }
    }

    /** Rebuilds every item, for placeholders whose values changed while the state did not. */
    public fun refresh() {
        onPlayer(later = false) {
            if (!isOpen) return@onPlayer
            repaint(rebuild = true)
        }
    }

    /**
     * Draws the current state again on the player's thread, writing only slots whose item changed: for a
     * render that reads a list outside the state, such as a [MenuRender.scroll] source, after the list changed.
     */
    @SculkExperimental
    public fun redraw() {
        onPlayer(later = false) {
            if (isOpen) repaint()
        }
    }

    /** Closes the menu on the player's next tick. */
    public fun close() {
        leaving = true
        onPlayer(later = true) { if (isOpen) player.closeInventory() }
    }

    internal fun <T : Any> openNext(next: MenuSpec<T>, state: T) {
        leaving = true
        onPlayer(later = true) {
            val opened = menus.open(player, next, state)
            // Refused by another plugin: this menu is still on screen and must keep working.
            if (!opened.isOpen && isOpen) leaving = false
        }
    }

    @OptIn(SculkExperimental::class)
    internal fun show() {
        menus.requireOwner(player, "Opening a menu")
        val resolver = resolver()
        val newTitle = menu.title(current)
        val holder = MenuHolder(this)
        val component = menu.text.render(newTitle.template, TagResolver.resolver(menu.text.placeholders(newTitle.values), resolver))
        holder.contents = when (menu.layout.kind) {
            MenuLayout.Kind.CHEST -> Bukkit.createInventory(holder, menu.layout.size, component)
            MenuLayout.Kind.HOPPER -> Bukkit.createInventory(holder, InventoryType.HOPPER, component)
            MenuLayout.Kind.DISPENSER -> Bukkit.createInventory(holder, InventoryType.DISPENSER, component)
        }
        this.holder = holder
        title = newTitle
        rendered = emptyMap()
        // A new window: a click the client sent to the old one never reaches this one, so nothing here is fresh.
        keys = emptyMap()
        draw(menu.draw(current, player), resolver)
        fresh.clear()
        // Registered before the window opens: the client can see it before this returns, and a scope
        // closing from another thread in that moment must find the session.
        val first = !isOpen
        isOpen = true
        val live = !first || menus.opened(this)
        // The replaced view's close event names the old inventory, which closed() ignores from here on.
        val view = player.openInventory(holder.contents)
        when {
            view == null && first -> {
                isOpen = false
                menus.ended(this)
            }

            // Another plugin refused the reopen: the session ends, and the old window, which no longer
            // has a live session behind it, is closed rather than left on screen.
            view == null -> {
                closed(holder.contents)
                if ((player.openInventory.topInventory.getHolder(false) as? MenuHolder)?.session === this) player.closeInventory()
            }

            // The scope's listener may already be gone, so the close is ended here as well; closed() runs once.
            !live -> {
                player.closeInventory()
                closed(holder.contents)
            }
        }
    }

    // Draws at once, so a second click in this tick finds the new render's handlers; Paper cannot
    // retitle an open inventory, so a new title reopens the view after this tick's click.
    private fun repaint(rebuild: Boolean = false) {
        draw(menu.draw(current, player), resolver(), rebuild)
        if (menu.title(current) == title || retitling) return
        retitling = true
        onPlayer(later = true) {
            retitling = false
            // A later update in the same tick may have restored the title.
            if (isOpen && menu.title(current) != title) show()
        }
    }

    // A rebuild writes every drawn slot again, and still empties the slots the new render no longer draws.
    private fun draw(render: MenuRender<S>, resolver: TagResolver, rebuild: Boolean = false) {
        val inventory = holder?.contents ?: return
        menus.requireOwner(player, "Drawing a menu")
        val writes = if (rebuild) diff(rendered, render.icons) + render.icons else diff(rendered, render.icons)
        writes.forEach { (slot, item) -> inventory.setItem(slot, item?.let { menus.icon(it, menu.text, resolver) }) }
        // Kept without a copy: a drawn render refuses further slots, so these maps never change again.
        render.drawn = true
        rendered = render.icons
        handlers = render.handlers
        val changed = (keys.keys + render.keys.keys).filter { keys[it] != render.keys[it] }
        keys = render.keys
        if (changed.isEmpty()) return
        fresh += changed
        if (settling) return
        settling = true
        onPlayer(later = true) {
            settling = false
            fresh.clear()
        }
    }

    internal fun verdict(event: InventoryClickEvent): Verdict = when {
        // A second viewer, such as staff spectating the player, never acts through the player's menu.
        event.whoClicked !== player || menus.shutDown || !isOpen -> Verdict.CANCEL

        else -> InteractionPolicy.click(event.rawSlot, size, event.action, event.click, menu.allowPlayerInventory)
    }

    internal fun verdict(event: InventoryDragEvent): Verdict = when {
        event.whoClicked !== player || menus.shutDown || !isOpen -> Verdict.CANCEL
        else -> InteractionPolicy.drag(event.rawSlots, size, allowsPlayerInventory)
    }

    internal fun click(event: InventoryClickEvent) {
        val verdict = verdict(event)
        if (verdict != Verdict.ALLOW) event.isCancelled = true
        if (verdict != Verdict.BUTTON || leaving || event.rawSlot in fresh) return
        val handler = handlers[event.rawSlot] ?: return
        try {
            MenuClick(player, current, event.rawSlot, event.click, control).handler()
        } catch (failure: Exception) {
            menus.plugin.logger.log(Level.SEVERE, "A menu handler for slot ${event.rawSlot} failed for ${player.name}", failure)
        }
    }

    internal fun closed(inventory: Inventory) {
        if (inventory !== holder?.contents || !isOpen) return
        isOpen = false
        menus.ended(this)
        try {
            menu.onClose?.invoke(current, player)
        } catch (failure: Exception) {
            menus.plugin.logger.log(Level.SEVERE, "A menu close handler failed for ${player.name}", failure)
        }
    }

    // At server shutdown every ownership check passes and nothing scheduled runs (THREADING.md rule 8), so
    // this closes inline; a scope closed while the server runs may be on another thread and hops instead.
    // When the platform refuses the hop the view stays up without a listener, so its icons are emptied.
    internal fun closeAtShutdown(settled: () -> Unit) {
        leaving = true
        menus.tasks.onEntity(
            player,
            refused = { holder?.contents?.clear() },
            settled = settled,
            action = { if (isOpen) player.closeInventory() },
        )
    }

    private fun resolver(): TagResolver = menu.placeholders?.invoke(player) ?: TagResolver.empty()

    /** Runs [action] on the player's thread: now when already there and not [later], else on its next tick. */
    internal fun onPlayer(later: Boolean, action: () -> Unit) {
        menus.tasks.onEntity(player, delayTicks = if (later) 1 else 0, action = action)
    }

    override fun toString(): String = "MenuSession(${player.name}, $current)"
}
