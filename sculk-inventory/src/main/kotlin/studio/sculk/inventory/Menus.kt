@file:OptIn(SculkExperimental::class, SculkInternal::class)

package studio.sculk.inventory

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import net.kyori.adventure.text.Component
import net.kyori.adventure.text.minimessage.tag.resolver.TagResolver
import org.bukkit.Bukkit
import org.bukkit.entity.Player
import org.bukkit.event.Event
import org.bukkit.event.EventHandler
import org.bukkit.event.EventPriority
import org.bukkit.event.HandlerList
import org.bukkit.event.Listener
import org.bukkit.event.entity.PlayerDeathEvent
import org.bukkit.event.inventory.ClickType
import org.bukkit.event.inventory.DragType
import org.bukkit.event.inventory.InventoryClickEvent
import org.bukkit.event.inventory.InventoryCloseEvent
import org.bukkit.event.inventory.InventoryDragEvent
import org.bukkit.event.inventory.InventoryType
import org.bukkit.event.player.PlayerQuitEvent
import org.bukkit.inventory.Inventory
import org.bukkit.inventory.InventoryHolder
import org.bukkit.inventory.ItemStack
import org.bukkit.plugin.Plugin
import studio.sculk.SculkFailure
import studio.sculk.SculkHandle
import studio.sculk.SculkResult
import studio.sculk.annotation.SculkExperimental
import studio.sculk.annotation.SculkInternal
import studio.sculk.annotation.SculkStable
import studio.sculk.execution.ExecutionContext
import studio.sculk.execution.SculkScope
import studio.sculk.execution.WrongContextException
import studio.sculk.item.ItemSpec
import studio.sculk.lifecycle.LifecyclePhase
import studio.sculk.paper.OwnerTasks
import studio.sculk.paper.PaperRuntime
import studio.sculk.paper.ref
import studio.sculk.paper.service
import studio.sculk.placeholder.PlaceholderChange
import studio.sculk.placeholder.PlaceholderRegistry
import studio.sculk.task.Answer
import studio.sculk.task.AnswerOnce
import studio.sculk.text.RecordingResolver
import studio.sculk.text.Text
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.logging.Level

// Built icons a Menus keeps: a few kilobytes each, enough for every distinct icon of a busy plugin's menus.
private const val ICONS = 512

// The least time, in ticks, between two windows opened only because a placeholder in the title reads differently.
private const val TITLE_REST = 20

/**
 * The [Menus] of [runtime]'s plugin: made on the first call, the same instance on every later one,
 * and closed with the runtime, which closes every menu it opened. The menus close first, as the runtime enters
 * [LifecyclePhase.STOPPING], so what their handlers settle still reaches everything the plugin made.
 */
@SculkStable
public fun Menus(runtime: PaperRuntime): Menus = runtime.service(Menus::class) {
    Menus(runtime.plugin, runtime.ownerTasks, runtime.scope, runtime.developmentMode)
        .also { menus -> runtime.lifecycle.whenReached(LifecyclePhase.STOPPING, menus::stop) }
}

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
    private val scope: SculkScope,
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

    // One stack may fill many players' slots: Inventory.setItem copies it, and nothing here ever changes it.
    internal val icons = IconCache(ICONS) { item, text, resolver -> icon(item, text, resolver) }

    private val warnedUncancel = AtomicBoolean()

    init {
        plugin.server.pluginManager.registerEvents(listener, plugin)
        plugin.server.pluginManager.registerEvents(views, plugin)
        signs?.let {
            plugin.server.pluginManager.registerEvents(it, plugin)
            plugin.server.pluginManager.registerEvents(it.edits, plugin)
        }
        scope.resources.onClose(::closeAll)
    }

    // Coroutines click handlers launch, per player: they outlive a menu that closes, so one can ask
    // through a prompt and reopen the menu, and end when the player leaves or the runtime closes.
    private val players = ConcurrentHashMap<UUID, SculkScope>()

    /**
     * Starts [block] on [player]'s thread in their coroutine scope of this `Menus`; see [MenuClick.launch].
     * Throws [IllegalStateException] once the runtime closes.
     */
    internal fun launch(player: Player, block: suspend CoroutineScope.() -> Unit, start: CoroutineStart = CoroutineStart.DEFAULT): Job {
        // Accepted while the runtime stops, it would be cancelled before it got anywhere.
        check(!shutDown) { "The runtime is closing: settle a menu in its handler or in the plugin scope's onClose, not in launched work." }
        val owner = players.computeIfAbsent(player.uniqueId) { scope.child("menus-${player.name}") }
        return owner.launch(owner.execution.dispatcher(ExecutionContext.Entity(player.ref)), start, block)
    }

    private val exclusive = ExclusiveJobs()

    /** Starts [block] as [launch] does unless [player]'s work under [key] still runs; see [MenuClick.launchExclusive]. */
    internal fun launchExclusive(player: Player, key: Any, block: suspend CoroutineScope.() -> Unit): Job? =
        exclusive.start(player.uniqueId, key) { start -> launch(player, block, start) }

    private fun left(player: Player) {
        players.remove(player.uniqueId)?.close()
    }

    /** Ends the open menus while everything their handlers may settle in is still open; from here on none opens. */
    internal fun stop() {
        shutDown = true
        // An ask waits for closeAll, after the scope cancelled its caller: one that asks again would never end here.
        sessions.filter { it.onEnd == null }.forEach { it.closeAtShutdown {} }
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
     * The sessions open for the player [player] now, usually one or none: to find a menu built from configuration
     * that was just reloaded, by its [MenuSession.spec], and show it again. Any thread; a snapshot.
     */
    @SculkExperimental
    public fun sessions(player: UUID): List<MenuSession<*>> = sessions.filter { it.player.uniqueId == player }

    /**
     * Opens [prompt] in an anvil for [player] on their next tick, from any thread, in place of what they have open. Safe to
     * call from a menu click handler: the open never happens inside the click event. Throws
     * [IllegalArgumentException] when [prompt] has no `onAnswer`; [ask] returns the answer instead.
     */
    public fun prompt(player: Player, prompt: TextPrompt) {
        requireNotNull(prompt.answer) { "a prompt opened with prompt() needs onAnswer; ask() returns the answer instead" }
        nextTick(player) { views.prompt(player, prompt, AnswerOnce()) }
    }

    /**
     * Opens [prompt] on a sign only [player] sees, on their next tick, from any thread, in place of a sign prompt they had,
     * which is cancelled. The real block under the sign is shown again once the prompt ends. Fails with
     * [SculkFailure.UnsupportedCapability] on Paper 1.21.4, which has no client-only sign editor. Throws
     * [IllegalArgumentException] when [prompt] has no `onAnswer`; [ask] returns the lines instead.
     */
    @SculkExperimental
    public fun sign(player: Player, prompt: SignPrompt): SculkResult<Unit> {
        requireNotNull(prompt.answer) { "a sign prompt opened with sign() needs onAnswer; ask() returns the answer instead" }
        val prompts = signs ?: return SculkFailure.UnsupportedCapability("Sign prompts", "Paper 1.21.4 has no client-only sign editor")
        nextTick(player) { prompts.show(player, prompt, AnswerOnce()) }
        return SculkResult.ok()
    }

    /**
     * Asks [player] for one line of text in an anvil, as [prompt] does, from a coroutine on any thread, and
     * returns what they answered. The anvil opens on their next tick. The ask ends with
     * [Answer.Cancelled] when they close it ([Answer.Reason.CLOSED]), another prompt or view replaces it
     * ([Answer.Reason.REPLACED]), they leave ([Answer.Reason.LEFT]) or the runtime closes
     * ([Answer.Reason.SHUT_DOWN]). Cancelling the caller closes the anvil. [TextPromptBuilder.onAnswer]
     * and [TextPromptBuilder.onCancel], when given, still run as for [prompt].
     */
    @SculkExperimental
    public suspend fun ask(player: Player, prompt: TextPrompt): Answer<String> {
        val asked = AnswerOnce<String>()
        whenOpened(player, asked) { views.prompt(player, prompt, asked) }
        return asked.await { tasks.onEntity(player) { views.dismiss(player, asked) } }
    }

    /**
     * Asks [player] for the lines of a sign, as [sign] does, from a coroutine on any thread, and returns
     * the four cleaned lines. Ends with [Answer.Cancelled] as the anvil [ask] does, and at once with
     * [Answer.Reason.UNSUPPORTED] on Paper 1.21.4, which has no client-only sign editor.
     */
    @SculkExperimental
    public suspend fun ask(player: Player, prompt: SignPrompt): Answer<List<String>> {
        val prompts = signs ?: return Answer.Cancelled(Answer.Reason.UNSUPPORTED)
        val asked = AnswerOnce<List<String>>()
        whenOpened(player, asked) { prompts.show(player, prompt, asked) }
        return asked.await { tasks.onEntity(player) { prompts.dismiss(player, asked) } }
    }

    // Opens on the player's next tick, as every view does; the ask ends at once when it never opens.
    private fun whenOpened(player: Player, asked: AnswerOnce<*>, open: () -> Unit) {
        // Written and read on the player's thread: settled runs after the work, or instead of it once the player left.
        var opened = false
        tasks.onEntity(
            player,
            delayTicks = 1,
            refused = { asked.cancel(Answer.Reason.SHUT_DOWN) },
            settled = { if (!opened) asked.cancel(Answer.Reason.LEFT) },
        ) {
            if (shutDown) {
                asked.cancel(Answer.Reason.SHUT_DOWN)
            } else {
                open()
                opened = true
            }
        }
    }

    /** Opens [menu]'s trading screen for [player] on their next tick, from any thread, in place of what they have open. */
    public fun trade(player: Player, menu: TradeMenu) {
        nextTick(player) { views.trade(player, menu) }
    }

    // Paper forbids changing a player's open inventory inside an inventory event, so these always wait a
    // tick; once the scope has closed nothing opens, as the listeners that lock the view are gone.
    internal fun nextTick(player: Player, action: () -> Unit) {
        tasks.onEntity(player, delayTicks = 1) { if (!shutDown) action() }
    }

    /**
     * Shows [menu] at [state] to [player], from any thread; it opens on the player's next tick at the latest.
     * Called from a menu click handler, it waits for that tick, as an inventory never opens inside a click.
     */
    public fun <S : Any> show(player: Player, menu: MenuSpec<S>, state: S): MenuSession<S> = show(player, menu, state, MenuHistory.NONE)

    internal fun <S : Any> show(player: Player, menu: MenuSpec<S>, state: S, history: MenuHistory): MenuSession<S> {
        val session = MenuSession(this, player, menu, state, history)
        session.open(later = ClickDispatch.active)
        return session
    }

    /** Shows the stateless [menu] to [player], as [show] with a state does. */
    @SculkExperimental
    public fun show(player: Player, menu: MenuSpec<Unit>): MenuSession<Unit> = show(player, menu, Unit)

    // The open sessions that watch each registry; it is listened to only while one does. Joined and left inside the map's
    // compute, so a session opening on one region thread never joins a watch another thread is closing.
    private val watches = ConcurrentHashMap<PlaceholderRegistry, Watch>()

    private inner class Watch(registry: PlaceholderRegistry) {
        // By player, so a value that changed for one of them looks at their menus alone.
        private val watching = ConcurrentHashMap<UUID, MutableSet<MenuSession<*>>>()

        val isEmpty: Boolean get() = watching.isEmpty()

        val handle: SculkHandle = registry.onChange { change ->
            val tag = change.key.tag
            val only = when (change) {
                is PlaceholderChange.Everyone -> null
                is PlaceholderChange.Audience -> change.uniqueId
                is PlaceholderChange.Relation -> change.target
            }
            if (only == null) watching.values.forEach { tell(it, tag) } else watching[only]?.let { tell(it, tag) }
        }

        private fun tell(sessions: Set<MenuSession<*>>, tag: String) = sessions.forEach { if (tag in it.showing) it.changed(tag) }

        fun add(session: MenuSession<*>) {
            watching.computeIfAbsent(session.player.uniqueId) { ConcurrentHashMap.newKeySet() } += session
        }

        fun remove(session: MenuSession<*>) {
            watching.computeIfPresent(session.player.uniqueId) { _, own -> own.apply { remove(session) }.takeIf { it.isNotEmpty() } }
        }
    }

    /** Has [session] hear the placeholders it shows change, from before it reads one until it [ended]. */
    internal fun watch(session: MenuSession<*>) {
        val registry = session.watching ?: return
        watches.compute(registry) { _, watch -> (watch ?: Watch(registry)).also { it.add(session) } }
    }

    /** Registers [session]; false once the scope has closed, when the menu must not stay open. */
    internal fun opened(session: MenuSession<*>): Boolean {
        sessions += session
        return !shutDown
    }

    internal fun ended(session: MenuSession<*>) {
        sessions -= session
        val registry = session.watching ?: return
        watches.computeIfPresent(registry) { _, watch ->
            watch.remove(session)
            if (!watch.isEmpty) return@computeIfPresent watch
            watch.handle.close()
            null
        }
    }

    /** How many registries the open menus listen to. */
    internal val watchedRegistries: Int get() = watches.size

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
            if (!session.allows(event)) event.isCancelled = true
        }

        @EventHandler(priority = EventPriority.HIGHEST)
        fun onDragLate(event: InventoryDragEvent) {
            val session = event.view.topInventory.session() ?: return
            if (!session.allows(event)) reassert(event, event.isCancelled) { event.isCancelled = true }
        }

        // Vanilla writes a drag's items after this, exactly as checked: an input drag still going ahead is kept.
        @EventHandler(priority = EventPriority.MONITOR)
        fun onDragLast(event: InventoryDragEvent) {
            onDragLate(event)
            val session = event.view.topInventory.session() ?: return
            if (!event.isCancelled && session.verdict(event) == Verdict.INPUT) session.dragged(event)
        }

        @EventHandler(priority = EventPriority.MONITOR)
        fun onClose(event: InventoryCloseEvent) {
            val session = event.inventory.session() ?: return
            // A second viewer closing their own view, such as staff watching the player, leaves the player's menu open.
            if (event.player === session.player) session.closed(event.inventory, event.reason)
        }

        // Fires before the menu closes, and the close before the inventory is emptied: see Session.closed. A second
        // viewer's death says nothing about the player whose menu they look at.
        @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
        fun onDeath(event: PlayerDeathEvent) {
            val session = event.player.openInventory.topInventory.session() ?: return
            if (event.player === session.player) session.keepsInventory = event.keepInventory
        }

        @EventHandler(priority = EventPriority.MONITOR)
        fun onQuit(event: PlayerQuitEvent) {
            left(event.player)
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
    private val history: MenuHistory = MenuHistory.NONE,
) {
    // Runs once when the session ends, with why: the presets settle their answer from it.
    internal var onEnd: ((Answer.Reason) -> Unit)? = null

    private val navigation = object : MenuNavigation {
        override fun <T : Any> openNext(next: MenuSpec<T>, state: T, history: MenuHistory) = this@MenuSession.openNext(next, state, history)
    }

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

        override fun <T : Any> show(menu: MenuSpec<T>, state: T) = openNext(menu, state)

        override fun launch(block: suspend CoroutineScope.() -> Unit): Job = menus.launch(player, block)

        override fun launchExclusive(key: Any, block: suspend CoroutineScope.() -> Unit): Job? = menus.launchExclusive(player, key, block)

        override fun items(input: MenuInput): List<ItemStack> = this@MenuSession.items(input)

        override fun take(input: MenuInput): List<ItemStack> = this@MenuSession.take(input)

        override fun <T : Any> push(menu: MenuSpec<T>, state: T) = openNext(menu, state, history.pushed(here()))

        override fun back(): Boolean {
            val previous = history.back.lastOrNull() ?: return false
            previous.reopen(navigation, history.wentBack(here()))
            return true
        }

        override fun forward(): Boolean {
            val next = history.forward.lastOrNull() ?: return false
            next.reopen(navigation, history.wentForward(here()))
            return true
        }

        override val canGoBack: Boolean get() = history.back.isNotEmpty()

        override val canGoForward: Boolean get() = history.forward.isNotEmpty()
    }

    private fun here(): Visit<S> = Visit(menu, current)

    // Player thread only: what each input slot holds. The inventory only displays it; every move is Sculk's.
    private val held = HashMap<Int, ItemStack>()

    private val stacks = object : PlayerStacks {
        override fun get(index: Int): ItemStack? = player.inventory.getItem(index)

        override fun set(index: Int, item: ItemStack?) = player.inventory.setItem(index, item)
    }

    // Set the moment a close or a next menu is asked for: the view stays up until the next tick, and a
    // second click in that tick must not run a handler again (a purchase twice, a reward twice).
    @Volatile private var leaving = false

    // Whether the player keeps their inventory through the death that is closing this menu.
    internal var keepsInventory = false

    public val state: S get() = current

    /** The menu this session shows; a menu another plugin opened in its place has its own session. */
    @SculkExperimental
    public val spec: MenuSpec<S> get() = menu

    // Player thread only: the layout the open window has, which a menu whose layout follows its state changes.
    private var layout: MenuLayout = menu.layout

    // Runs the end of the session once, however many of the close paths reach it.
    private val ended = AtomicBoolean()

    // Player thread only: draws so far, so a tick knows whether its hook already drew.
    private var draws = 0L

    // Player thread only: whether a draw was skipped because the window had another layout. What changed for it is not
    // remembered, so the next draw in the same window builds every item.
    private var skipped = false

    internal val size: Int get() = layout.size
    internal val allowsPlayerInventory: Boolean get() = menu.allowPlayerInventory

    /** Replaces the state with [transform] of it and redraws what changed, on the player's thread. */
    public fun update(transform: (S) -> S) {
        onPlayer(later = false) {
            if (!isOpen) return@onPlayer
            current = transform(current)
            repaint()
        }
    }

    /** Rebuilds every item on the player's thread, called from any thread, for placeholders whose values changed while the state did not. */
    public fun refresh() {
        onPlayer(later = false) {
            if (isOpen) repaint(rebuild = true) else missed = true
        }
    }

    /** Draws the current state again after the placeholder [tag] changed, rebuilding only the items and the title that show it. */
    internal fun changed(tag: String) {
        onPlayer(later = false) {
            if (isOpen) repaint(tag = tag) else missed = true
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

    /**
     * Copies of what [input]'s slots hold, in slot order, on the player's thread; empty once the menu has
     * closed, as the items went back to the player.
     */
    @SculkExperimental
    public fun items(input: MenuInput): List<ItemStack> = input.slots.mapNotNull { held[it]?.clone() }

    /**
     * Empties [input]'s slots on the player's thread and returns what they held, now the plugin's; see
     * [MenuClick.take]. Returns nothing once the menu has closed.
     */
    @SculkExperimental
    public fun take(input: MenuInput): List<ItemStack> {
        menus.requireOwner(player, "Taking a menu's input")
        val taken = input.slots.mapNotNull { slot -> held.remove(slot)?.also { holder?.contents?.setItem(slot, null) } }
        return taken
    }

    /** Closes the menu on the player's next tick, called from any thread. */
    public fun close() {
        leaving = true
        onPlayer(later = true) { if (isOpen) player.closeInventory() }
    }

    internal fun <T : Any> openNext(next: MenuSpec<T>, state: T, history: MenuHistory = MenuHistory.NONE) {
        leaving = true
        onPlayer(later = true) {
            val opened = menus.show(player, next, state, history)
            // Refused by another plugin: this menu is still on screen and must keep working.
            if (!opened.isOpen && isOpen) leaving = false
        }
    }

    // The first show. A session that never opens still ends, so onLeave runs once: SHUT_DOWN when the platform refuses the
    // hop, LEFT when the player left before it ran, CLOSED when it ran and did not open.
    internal fun open(later: Boolean) {
        // Written on the player's thread; settled reads it there after the work, or on the retiring thread instead of it.
        var ran = false
        menus.tasks.onEntity(
            player,
            delayTicks = if (later) 1 else 0,
            refused = { finish(MenuLeaveReason.SHUT_DOWN, closeHandler = false) },
            settled = { if (!isOpen) finish(if (ran) MenuLeaveReason.CLOSED else MenuLeaveReason.LEFT, closeHandler = false) },
        ) {
            ran = true
            try {
                show()
            } catch (failure: Exception) {
                failedToOpen()
                throw failure
            }
        }
    }

    // show() threw part way: the session is dropped, and a window it may already have put up is closed.
    private fun failedToOpen() {
        isOpen = false
        menus.ended(this)
        if (onScreen()?.session === this) player.closeInventory()
    }

    private fun onScreen(): MenuHolder? = player.openInventory.topInventory.getHolder(false) as? MenuHolder

    @OptIn(SculkExperimental::class)
    internal fun show() {
        menus.requireOwner(player, "Opening a menu")
        val first = !isOpen
        if (first && menus.shutDown) return finish(MenuLeaveReason.SHUT_DOWN, closeHandler = false)
        val replaced = this.holder
        // Before any value is read, so one that changes while the window is being made is not missed.
        if (first) menus.watch(this)
        val resolver = resolver()
        val newTitle = menu.title(current)
        val newLayout = menu.layoutFor(current)
        // Drawn before anything is replaced: a render that throws leaves the window on screen as it was.
        val render = menu.draw(current, player, history, ticks)
        val holder = MenuHolder(this)
        val shownTags = HashSet<String>()
        val component = renderTitle(newTitle, resolver, shownTags)
        holder.contents = when (newLayout.kind) {
            MenuLayout.Kind.CHEST -> Bukkit.createInventory(holder, newLayout.size, component)
            MenuLayout.Kind.HOPPER -> Bukkit.createInventory(holder, InventoryType.HOPPER, component)
            MenuLayout.Kind.DISPENSER -> Bukkit.createInventory(holder, InventoryType.DISPENSER, component)
        }
        // The plugin's own code ran above, and may have closed the window this one replaces: the menu has ended then.
        if (!first && (!isOpen || this.holder !== replaced)) return
        // The window being replaced keeps no copy of what the inputs hold.
        replaced?.contents?.let { old -> menu.inputSlots.keys.forEach { old.setItem(it, null) } }
        this.holder = holder
        layout = newLayout
        title = newTitle
        titleShown = component
        titleTags = shownTags
        slotTags.clear()
        skipped = false
        rendered = emptyMap()
        // A new window: a click the client sent to the old one never reaches this one, so nothing here is fresh.
        keys = emptyMap()
        draw(render, resolver)
        held.forEach { (slot, item) -> holder.contents.setItem(slot, item.clone()) }
        fresh.clear()
        // An icon's code closed the old window just now: what it opened instead stays, and this menu ends.
        if (!first && onScreen() !== replaced) return endReopen()
        // Registered before the window opens: the client can see it before this returns, and a scope
        // closing from another thread in that moment must find the session.
        isOpen = true
        scheduleTicks()
        val live = !first || menus.opened(this)
        // The replaced view's close event names the old inventory, which closed() ignores from here on.
        val view = player.openInventory(holder.contents)
        when {
            view == null && first -> {
                isOpen = false
                menus.ended(this)
                finish(MenuLeaveReason.CLOSED, closeHandler = false)
            }

            // Another plugin refused the reopen: the session ends, and the old window, which no longer
            // has a live session behind it, is closed rather than left on screen.
            view == null -> endReopen()

            // The scope's listener may already be gone, so the close is ended here as well; closed() runs once.
            !live -> {
                player.closeInventory()
                closed(holder.contents)
            }

            missed -> {
                missed = false
                refresh()
            }
        }
    }

    // Player thread only: whether a placeholder changed while the first window was being made.
    private var missed = false

    internal val watching: PlaceholderRegistry? get() = menu.watching

    /** The placeholder tags the title and items on screen show; a change to one rebuilds them. Written on the player's thread. */
    @Volatile internal var showing: Set<String> = emptySet()
        private set

    // Player thread only: the tags each drawn slot and the title show, and the title as it was rendered.
    private val slotTags = HashMap<Int, Set<String>>()
    private var titleTags: Set<String> = emptySet()
    private var titleShown: Component? = null

    // Listed before the value is read, so a change that lands during the draw is never missed; the draw ends by dropping
    // the tags nothing shows any more.
    private fun recording(resolver: TagResolver, used: MutableSet<String>) =
        RecordingResolver(resolver, used) { tag -> if (tag !in showing) showing = showing + tag }

    private fun renderTitle(title: MenuTitle, resolver: TagResolver, used: MutableSet<String>): Component = menu.text.render(
        title.template,
        TagResolver.resolver(menu.text.placeholders(title.values), recording(resolver, used)),
    )

    // Player thread only: a title that placeholders changed swapped the window less than TITLE_REST ago, and whether one
    // may have changed since. A value that loads anew each time it is read would otherwise swap it without end.
    private var resting = false
    private var restless = false

    /** Whether the placeholders in the title, which is otherwise the same, now read differently. */
    private fun titleValuesChanged(): Boolean {
        val shown = title ?: return false
        if (titleTags.isEmpty()) return false
        if (resting) {
            restless = true
            return false
        }
        return renderTitle(shown, resolver(), HashSet()) != titleShown
    }

    private fun restTitle() {
        resting = true
        menus.tasks.onEntity(player, delayTicks = TITLE_REST) {
            resting = false
            if (!restless) return@onEntity
            restless = false
            if (isOpen) reopenIfChanged(values = true)
        }
    }

    // Player thread only: the ticks ticked through since the menu opened, the interval the running loop keeps, and
    // that loop's generation; a loop whose generation is stale stops, so one loop runs per session at a time.
    private var ticks = 0L
    private var tickInterval = 0
    private var tickGeneration = 0

    // Asked after every draw: an interval the state changed starts a new loop counting from now.
    private fun scheduleTicks() {
        if (!isOpen) return
        val interval = menu.intervalFor(current)
        if (interval == tickInterval) return
        tickInterval = interval
        val generation = ++tickGeneration
        if (interval > 0) tickLater(generation, interval)
    }

    private fun tickLater(generation: Int, interval: Int) {
        menus.tasks.onEntity(player, delayTicks = interval) {
            if (!isOpen || generation != tickGeneration) return@onEntity
            ticks += interval
            tick()
            if (generation == tickGeneration) tickLater(generation, interval)
        }
    }

    // The hook runs once per tick, never from a render; an update it makes is the tick's draw.
    private fun tick() {
        val hook = menu.onTick
        if (hook != null) {
            val before = draws
            try {
                MenuTick(player, current, ticks, control).hook()
            } catch (failure: Exception) {
                menus.plugin.logger.log(Level.SEVERE, "A menu tick handler failed for ${player.name}", failure)
            }
            if (!isOpen || draws != before) return
        }
        repaint()
    }

    // Draws at once, so a second click in this tick finds the new render's handlers; Paper cannot
    // retitle or resize an open inventory, so a new title or layout reopens the view after this tick's click.
    // With [rebuild] every item is built again, with [tag] those that showed this placeholder.
    private fun repaint(rebuild: Boolean = false, tag: String? = null) {
        draws++
        val render = menu.draw(current, player, history, ticks)
        if (render.layout == layout) {
            val again = when {
                rebuild || skipped -> render.icons
                tag != null -> render.icons.filterKeys { slot -> slotTags[slot]?.contains(tag) == true }
                else -> emptyMap()
            }
            draw(render, resolver(), again)
            skipped = false
        } else {
            // The window cannot show the new layout's slots: until it reopens, no click acts on a state it does not show.
            handlers = emptyMap()
            skipped = true
        }
        scheduleTicks()
        reopenIfChanged(values = rebuild || (tag != null && tag in titleTags))
    }

    // With [values], the title is also rendered again, as the placeholders in it may read differently now.
    private fun reopenIfChanged(values: Boolean) {
        // Also when the layout is back already: what was skipped for the other one still has to be drawn.
        if (retitling || !(skipped || windowChanged() || (values && titleValuesChanged()))) return
        retitling = true
        onPlayer(later = true) {
            retitling = false
            if (!isOpen) return@onPlayer
            // A later update in the same tick may have restored the title and layout.
            if (windowChanged()) return@onPlayer reopen()
            // This window stays after all, without what was skipped while it was about to go.
            if (skipped) repaint()
            if (!titleValuesChanged()) return@onPlayer
            reopen()
            if (isOpen) restTitle()
        }
    }

    private fun windowChanged(): Boolean = menu.title(current) != title || menu.layoutFor(current) != layout

    private fun reopen() {
        val shown = holder
        try {
            show()
        } catch (failure: Exception) {
            // Past that point the window on screen no longer shows this session, and what its inputs hold must go back.
            if (holder !== shown) endReopen()
            throw failure
        }
    }

    private fun endReopen() {
        holder?.contents?.let(::closed)
        if (onScreen()?.session === this) player.closeInventory()
    }

    // Writes the slots whose item changed, empties those the new render no longer draws, and builds the items of [again] anew.
    private fun draw(render: MenuRender<S>, resolver: TagResolver, again: Map<Int, ItemSpec> = emptyMap()) {
        val inventory = holder?.contents ?: return
        menus.requireOwner(player, "Drawing a menu")
        val writes = diff(rendered, render.icons) + again
        val used = HashSet<String>()
        val recording = recording(resolver, used)
        writes.forEach { (slot, item) ->
            inventory.setItem(slot, item?.let { menus.icons.icon(it, menu.text, recording) })
            if (used.isEmpty()) slotTags.remove(slot) else slotTags[slot] = used.toSet()
            used.clear()
        }
        if (showing.isNotEmpty()) showing = slotTags.values.flatMapTo(HashSet(titleTags)) { it }
        // Kept without a copy: a drawn render refuses further slots, so these maps never change again.
        render.drawn = true
        rendered = render.icons
        handlers = render.handlers
        // Most menus key no slot; then a redraw every tick allocates nothing here.
        val changed = if (keys.isEmpty() && render.keys.isEmpty()) {
            emptyList()
        } else {
            (keys.keys + render.keys.keys).filter { keys[it] != render.keys[it] }
        }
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

        else -> InteractionPolicy.click(event.rawSlot, size, event.action, event.click, menu.allowPlayerInventory, menu.inputSlots.keys)
    }

    internal fun verdict(event: InventoryDragEvent): Verdict = when {
        event.whoClicked !== player || menus.shutDown || !isOpen -> Verdict.CANCEL
        else -> InteractionPolicy.drag(event.rawSlots, size, allowsPlayerInventory, menu.inputSlots.keys)
    }

    /** Whether [event] may go ahead: a drag in the player's own inventory, or one over input slots that take what it leaves. */
    internal fun allows(event: InventoryDragEvent): Boolean = when (verdict(event)) {
        Verdict.ALLOW -> true
        Verdict.INPUT -> !leaving && moves(event.oldCursor).allows(event.newItems.filterKeys { it < size })
        else -> false
    }

    /** Keeps what a checked drag leaves in the input slots, which vanilla writes once every listener has run. */
    internal fun dragged(event: InventoryDragEvent) {
        val reached = event.newItems.filterKeys { it < size }
        reached.forEach { (slot, item) -> held[slot] = item.clone() }
        // Vanilla writes the same items next; the display is set from the session again a tick later all the same.
        onPlayer(later = true) { if (isOpen) display(reached.keys) }
        changed(reached.keys, if (event.type == DragType.SINGLE) ClickType.RIGHT else ClickType.LEFT)
    }

    private fun moves(cursor: ItemStack? = player.itemOnCursor): InputMoves = InputMoves(menu.inputSlots, held, stacks, cursor, ::accepts)

    // An author's predicate sees a copy, and one that throws refuses the item.
    private fun accepts(input: MenuInput, item: ItemStack): Boolean = try {
        input.accepts(item.clone())
    } catch (failure: Exception) {
        menus.plugin.logger.log(Level.SEVERE, "A menu input's accepts check failed for ${player.name}", failure)
        false
    }

    // The click stays cancelled: the client's own idea of the move never happens, and Sculk makes it here.
    private fun input(event: InventoryClickEvent) {
        if (leaving) return
        val moves = moves()
        if (event.rawSlot < size) {
            moves.click(event.rawSlot, event.click, event.hotbarButton)
        } else {
            val index = playerIndex(event.rawSlot)
            if (index >= 0) moves.fromPlayer(index)
        }
        if (moves.changed.isEmpty() && moves.touched.isEmpty()) return
        player.setItemOnCursor(moves.cursor)
        display(moves.changed)
        changed(moves.changed, event.click)
    }

    // Raw slots below the menu are the player's 27 storage slots, then the hotbar.
    private fun playerIndex(rawSlot: Int): Int = when (val offset = rawSlot - size) {
        in 0 until 27 -> offset + 9
        in 27 until 36 -> offset - 27
        else -> -1
    }

    private fun display(slots: Collection<Int>) {
        val inventory = holder?.contents ?: return
        slots.forEach { inventory.setItem(it, held[it]?.clone()) }
    }

    // Runs each changed input's onChange once, as a click on its first changed slot.
    private fun changed(slots: Collection<Int>, click: ClickType) {
        slots.mapNotNull { slot -> menu.inputSlots[slot]?.let { it to slot } }.distinctBy { it.first }.forEach { (input, slot) ->
            val handler = menu.inputChanges[input] ?: return@forEach
            try {
                MenuClick(player, current, slot, click, control).handler()
            } catch (failure: Exception) {
                menus.plugin.logger.log(Level.SEVERE, "A menu input handler for slot $slot failed for ${player.name}", failure)
            }
        }
    }

    // What the inputs hold goes back to the player, and what does not fit drops at their feet. The display
    // is emptied first, so no copy stays in a window a listener no longer guards.
    private fun giveBack(display: Inventory?, dying: Boolean = false) {
        // Claimed once: a close the platform refused to hop for may meet the player's own on another thread.
        val claimed = synchronized(held) { held.toSortedMap().also { held.clear() } }
        if (claimed.isEmpty()) return
        val items = claimed.values.toList()
        claimed.keys.forEach { display?.setItem(it, null) }
        // The server has counted a dying player's drops already and empties their inventory next.
        if (dying && !keepsInventory) return items.forEach(::drop)
        val moves = InputMoves(emptyMap(), HashMap(), stacks, null)
        items.forEach { item ->
            val left = moves.give(item)
            if (left > 0) drop(item.copy(left))
        }
    }

    private fun drop(item: ItemStack) {
        try {
            player.world.dropItem(player.location, item)
        } catch (failure: Exception) {
            menus.plugin.logger.log(Level.SEVERE, "Could not drop $item for ${player.name} from a menu's input", failure)
        }
    }

    internal fun click(event: InventoryClickEvent) {
        val verdict = verdict(event)
        if (verdict != Verdict.ALLOW) event.isCancelled = true
        if (verdict == Verdict.INPUT) return input(event)
        if (verdict != Verdict.BUTTON || leaving || event.rawSlot in fresh) return
        val handler = handlers[event.rawSlot] ?: return
        try {
            MenuClick(player, current, event.rawSlot, event.click, control).handler()
        } catch (failure: Exception) {
            menus.plugin.logger.log(Level.SEVERE, "A menu handler for slot ${event.rawSlot} failed for ${player.name}", failure)
        }
    }

    internal fun closed(inventory: Inventory, reason: InventoryCloseEvent.Reason = InventoryCloseEvent.Reason.PLUGIN) {
        if (inventory !== holder?.contents || !isOpen) return
        isOpen = false
        menus.ended(this)
        giveBack(inventory, dying = reason == InventoryCloseEvent.Reason.DEATH)
        val left = when {
            menus.shutDown -> MenuLeaveReason.SHUT_DOWN
            reason == InventoryCloseEvent.Reason.DISCONNECT -> MenuLeaveReason.LEFT
            reason == InventoryCloseEvent.Reason.OPEN_NEW -> MenuLeaveReason.REPLACED
            else -> MenuLeaveReason.CLOSED
        }
        finish(left, closeHandler = true)
    }

    // Every way a session ends comes here; the first one ends it, and the hooks run once.
    private fun finish(reason: MenuLeaveReason, closeHandler: Boolean) {
        if (!ended.compareAndSet(false, true)) return
        onEnd?.invoke(reason.toAnswer())
        if (closeHandler) {
            try {
                menu.onClose?.invoke(current, player)
            } catch (failure: Exception) {
                menus.plugin.logger.log(Level.SEVERE, "A menu close handler failed for ${player.name}", failure)
            }
        }
        try {
            menu.onLeave?.invoke(current, player, reason)
        } catch (failure: Exception) {
            menus.plugin.logger.log(Level.SEVERE, "A menu leave handler failed for ${player.name}", failure)
        }
    }

    // At server shutdown every ownership check passes and nothing scheduled runs (THREADING.md rule 8), so
    // this closes inline; a scope closed while the server runs may be on another thread and hops instead.
    // When the platform refuses the hop the view stays up without a listener, so its icons are emptied.
    internal fun closeAtShutdown(settled: () -> Unit) {
        leaving = true
        menus.tasks.onEntity(
            player,
            refused = {
                isOpen = false
                holder?.contents?.clear()
                giveBack(null)
                menus.ended(this)
                finish(MenuLeaveReason.SHUT_DOWN, closeHandler = false)
            },
            settled = settled,
            action = {
                val contents = holder?.contents
                if (isOpen) player.closeInventory()
                // Bukkit skips a disabled plugin's listeners, so a close during onDisable is never heard: end the session here.
                if (contents != null) closed(contents)
            },
        )
    }

    private fun resolver(): TagResolver = menu.placeholders?.invoke(player) ?: TagResolver.empty()

    /** Runs [action] on the player's thread: now when already there and not [later], else on its next tick. */
    internal fun onPlayer(later: Boolean, action: () -> Unit) {
        menus.tasks.onEntity(player, delayTicks = if (later) 1 else 0, action = action)
    }

    override fun toString(): String = "MenuSession(${player.name}, $current)"
}
