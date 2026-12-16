package studio.sculk.inventory

import io.papermc.paper.threadedregions.scheduler.EntityScheduler
import io.papermc.paper.threadedregions.scheduler.RegionScheduler
import io.papermc.paper.threadedregions.scheduler.ScheduledTask
import net.kyori.adventure.text.Component
import org.bukkit.Bukkit
import org.bukkit.Location
import org.bukkit.NamespacedKey
import org.bukkit.Server
import org.bukkit.World
import org.bukkit.entity.Player
import org.bukkit.event.Event
import org.bukkit.event.EventHandler
import org.bukkit.event.HandlerList
import org.bukkit.event.Listener
import org.bukkit.event.inventory.ClickType
import org.bukkit.event.inventory.InventoryAction
import org.bukkit.event.inventory.InventoryClickEvent
import org.bukkit.event.inventory.InventoryCloseEvent
import org.bukkit.event.inventory.InventoryDragEvent
import org.bukkit.event.inventory.InventoryType.SlotType
import org.bukkit.event.player.PlayerQuitEvent
import org.bukkit.inventory.Inventory
import org.bukkit.inventory.InventoryHolder
import org.bukkit.inventory.InventoryView
import org.bukkit.inventory.ItemStack
import org.bukkit.inventory.PlayerInventory
import org.bukkit.plugin.EventExecutor
import org.bukkit.plugin.IllegalPluginAccessException
import org.bukkit.plugin.Plugin
import org.bukkit.plugin.PluginManager
import org.bukkit.plugin.RegisteredListener
import studio.sculk.execution.SculkScope
import studio.sculk.paper.OwnerTasks
import studio.sculk.paper.PaperExecutor
import studio.sculk.runtime.SculkLog
import java.lang.reflect.InvocationHandler
import java.lang.reflect.InvocationTargetException
import java.lang.reflect.Method
import java.lang.reflect.Proxy
import java.util.UUID
import java.util.logging.Handler
import java.util.logging.LogRecord
import java.util.logging.Logger

/**
 * A server small enough to open menus without one: players with views and a scheduler whose tasks run
 * when the test calls [tick], inventories that hold slots, and an event bus that runs the real
 * [RegisteredListener]s in priority order. One per test; [close] unregisters its listeners.
 */
internal class FakeServer : AutoCloseable {
    /** Whether the calling thread owns every player, as the main thread does on Paper. */
    @Volatile var owned = true

    /** Whether the plugin is disabling, when Folia refuses its tasks. */
    @Volatile var refusing = false

    /** Whether the server fails to create an inventory, as a title it cannot show makes it. */
    var uncreatable = false

    val logged = mutableListOf<String>()

    /** Items dropped into the world, in order. */
    val dropped = mutableListOf<ItemStack>()

    /** The one world, owned like every player by the calling thread while [owned]. */
    val world: World = fake(World::class.java) { method, args ->
        when (method.name) {
            "getKey" -> NamespacedKey.minecraft("overworld")

            "getName" -> "world"

            "dropItem" -> {
                dropped += args[1] as ItemStack
                null
            }

            else -> null
        }
    }

    /** Every inventory the server created, in order, to count what a menu wrote. */
    val inventories = mutableListOf<FakeInventory>()
    private val pendingTasks = ArrayList<Task>()

    val plugin: Plugin = fake(Plugin::class.java) { method, _ ->
        when (method.name) {
            "getServer" -> server
            "getName" -> "MenusTest"
            "getLogger" -> logger
            "isEnabled" -> !refusing
            else -> null
        }
    }

    private val logger = Logger.getAnonymousLogger().apply {
        useParentHandlers = false
        addHandler(
            object : Handler() {
                override fun publish(record: LogRecord) {
                    synchronized(logged) { logged += "${record.level}: ${record.message}" }
                }

                override fun flush() {}

                override fun close() {}
            },
        )
    }

    private val pluginManager: PluginManager = fake(PluginManager::class.java) { method, args ->
        when (method.name) {
            "registerEvents" -> register(args[0] as Listener)
            else -> null
        }
    }

    init {
        current = this
    }

    /** A real executor over this server's schedulers, as Sculk's runtime would have. */
    val executor = PaperExecutor(plugin, "Fake", 4)

    /** The hops Sculk's runtime would give the menus: through [executor]. */
    val tasks: OwnerTasks = OwnerTasks(
        executor,
        object : SculkLog {
            override fun info(message: String) = logger.info(message)

            override fun warn(message: String, cause: Throwable?) = logger.warning(message)

            override fun error(message: String, cause: Throwable?) = logger.severe(message)
        },
        "MenusTest",
    )

    private val regions: RegionScheduler = fake(RegionScheduler::class.java) { method, args ->
        when (method.name) {
            "runDelayed" -> {
                if (refusing) throw IllegalPluginAccessException("Plugin attempted to register task while disabled")
                // The argument order of Paper's RegionScheduler.runDelayed.
                @Suppress("UNCHECKED_CAST")
                val task = args[4] as java.util.function.Consumer<Any?>
                synchronized(pendingTasks) { pendingTasks += Task(null, { task.accept(null) }, null) }
                fake(ScheduledTask::class.java) { _, _ -> null }
            }

            else -> null
        }
    }

    /** Runs every task scheduled so far, and those they schedule, as the next ticks would. */
    fun tick() {
        repeat(MAX_TICKS) {
            val due = synchronized(pendingTasks) { pendingTasks.toList().also { pendingTasks.clear() } }
            if (due.isEmpty()) return
            due.forEach { it.run() }
        }
        error("tasks kept scheduling tasks")
    }

    /** Runs the tasks scheduled so far, once: one tick, for menus that keep scheduling their next tick. */
    fun tickOnce() {
        val due = synchronized(pendingTasks) { pendingTasks.toList().also { pendingTasks.clear() } }
        due.forEach { it.run() }
    }

    val pending: Int get() = synchronized(pendingTasks) { pendingTasks.size }

    /** Set while the plugin disables: Bukkit then skips its listeners, as it skips every disabled plugin's. */
    @Volatile var disabling = false

    fun fire(event: Event): Event {
        event.handlers.registeredListeners.filterNot { disabling && it.plugin === plugin }.forEach { it.callEvent(event) }
        return event
    }

    fun player(name: String = "Steve"): FakePlayer = FakePlayer(name)

    /** A plugin scope over [executor]; a coroutine that fails in it is logged as the runtime would. */
    fun scope(name: String): SculkScope = SculkScope.root(name, executor) { failure ->
        synchronized(logged) { logged += "SEVERE: $failure" }
    }

    override fun close() {
        HandlerList.unregisterAll(plugin)
    }

    /** Registers [listener] as another plugin's would be, until [close]. */
    fun listen(listener: Listener) = register(listener)

    val listeners = mutableListOf<Listener>()

    inline fun <reified T : Listener> listenersOf(): T = listeners.filterIsInstance<T>().single()

    private fun register(listener: Listener) {
        listeners += listener
        listener.javaClass.declaredMethods.filter { it.isAnnotationPresent(EventHandler::class.java) }.forEach { method ->
            val handler = method.getAnnotation(EventHandler::class.java)
            method.isAccessible = true
            val type = method.parameterTypes.single()
            val executor = EventExecutor { target, event ->
                if (!type.isInstance(event)) return@EventExecutor
                try {
                    method.invoke(target, event)
                } catch (failure: InvocationTargetException) {
                    throw failure.targetException
                }
            }
            val handlers = type.getMethod("getHandlerList").invoke(null) as HandlerList
            handlers.register(RegisteredListener(listener, executor, handler.priority, plugin, handler.ignoreCancelled))
        }
    }

    /** A player and what they have open. Their own inventory is a plain one of 36 slots. */
    inner class FakePlayer(val name: String) {
        val id: UUID = UUID.nameUUIDFromBytes(name.toByteArray())

        // Storage 0 to 35, armour 36 to 39 and the offhand at 40, as a PlayerInventory indexes them.
        val own = FakeInventory(null, 41, PlayerInventory::class.java)
        var cursor: ItemStack? = null
        private val crafting = FakeInventory(null, 5)
        var openRefused = false
        val permissions = mutableSetOf<String>()
        var online = true
            private set

        val player: Player = fake(Player::class.java) { method, args ->
            when (method.name) {
                "getUniqueId" -> id

                "getName" -> name

                "hasPermission" -> args[0] in permissions

                "getScheduler" -> scheduler

                "isValid", "isOnline" -> online

                "getOpenInventory" -> view

                "getInventory" -> own.inventory

                "getItemOnCursor" -> cursor

                "setItemOnCursor" -> {
                    cursor = args[0] as ItemStack?
                    Unit
                }

                "getWorld" -> world

                "getLocation" -> Location(world, 0.0, 64.0, 0.0)

                "openInventory" -> open(args[0] as Inventory)

                "closeInventory" -> closeView(InventoryCloseEvent.Reason.PLUGIN)

                else -> null
            }
        }

        var view: InventoryView = view(crafting.inventory)
            private set

        private val scheduler: EntityScheduler = fake(EntityScheduler::class.java) { method, args ->
            when (method.name) {
                "run", "runDelayed" -> {
                    if (refusing) throw IllegalPluginAccessException("Plugin attempted to register task while disabled")
                    if (!online) return@fake null
                    // The argument order of Paper's EntityScheduler.run and runDelayed.
                    @Suppress("UNCHECKED_CAST")
                    val task = args[1] as java.util.function.Consumer<Any?>
                    synchronized(pendingTasks) { pendingTasks += Task(this, { task.accept(null) }, args[2] as Runnable?) }
                    fake(ScheduledTask::class.java) { _, _ -> null }
                }

                else -> null
            }
        }

        fun view(top: Inventory): InventoryView = view(InventoryView::class.java, top)

        /** A view of [type] showing [top]; opening it makes it this player's view. [answers] adds what the type reads. */
        fun <V : InventoryView> view(type: Class<V>, top: Inventory, answers: Map<String, Any?> = emptyMap()): V {
            lateinit var self: V
            self = fake(type) { method, args ->
                when (method.name) {
                    in answers -> answers[method.name]
                    "getTopInventory" -> top
                    "getBottomInventory" -> own.inventory
                    "getPlayer" -> player
                    "convertSlot" -> args[0]
                    "open" -> show(self)
                    else -> null
                }
            }
            return self
        }

        private fun open(inventory: Inventory): InventoryView? {
            if (openRefused) return null
            return show(view(inventory))
        }

        private fun show(next: InventoryView): InventoryView {
            closeView(InventoryCloseEvent.Reason.OPEN_NEW)
            view = next
            return next
        }

        private fun closeView(reason: InventoryCloseEvent.Reason) {
            val closing = view
            if (closing.topInventory === crafting.inventory) return
            view = view(crafting.inventory)
            fire(InventoryCloseEvent(closing, reason))
        }

        /** The top inventory's holder, when a menu is open. */
        val menu: MenuHolder? get() = view.topInventory.getHolder(false) as? MenuHolder

        /** Leaves as Paper has a player leave: the open view closes, then the quit event, then their tasks retire. */
        fun quit() {
            closeView(InventoryCloseEvent.Reason.DISCONNECT)
            fire(PlayerQuitEvent(player, null as Component?, PlayerQuitEvent.QuitReason.DISCONNECTED))
            online = false
            val retired = synchronized(pendingTasks) { pendingTasks.filter { it.owner === this }.also { pendingTasks.removeAll(it) } }
            retired.forEach { it.retired?.run() }
        }

        fun click(
            slot: Int,
            click: ClickType = ClickType.LEFT,
            action: InventoryAction = InventoryAction.PICKUP_ALL,
            by: FakePlayer = this,
            hotbar: Int = -1,
        ): InventoryClickEvent {
            val seen = by.view(view.topInventory).takeIf { by !== this } ?: view
            val event = if (hotbar >= 0) {
                InventoryClickEvent(seen, SlotType.CONTAINER, slot, click, action, hotbar)
            } else {
                InventoryClickEvent(seen, SlotType.CONTAINER, slot, click, action)
            }
            return fire(event) as InventoryClickEvent
        }

        /** A drag that would leave [after] in those raw slots, as vanilla computes it, from [oldCursor] to [newCursor]. */
        fun drag(after: Map<Int, ItemStack>, oldCursor: ItemStack, newCursor: ItemStack?, right: Boolean = false): InventoryDragEvent =
            fire(InventoryDragEvent(view, newCursor, oldCursor, right, after)) as InventoryDragEvent
    }

    private class Task(val owner: FakePlayer?, val run: () -> Unit, val retired: Runnable?)

    /** An inventory that holds its slots; [holder] is what a menu reads back. Paper's InventoryType cannot load here, so it has none. */
    class FakeInventory(
        var holder: InventoryHolder?,
        val size: Int,
        kind: Class<out Inventory> = Inventory::class.java,
        val title: Component? = null,
    ) {
        val slots = HashMap<Int, ItemStack?>()
        var writes = 0

        val inventory: Inventory = fake(kind) { method, args ->
            when (method.name) {
                "getHolder" -> holder

                "getSize" -> size

                "setItem" -> {
                    writes++
                    slots[args[0] as Int] = args[1] as ItemStack?
                    Unit
                }

                "getItem" -> slots[args[0] as Int]

                "clear" -> {
                    slots.clear()
                    Unit
                }

                else -> null
            }
        }
    }

    companion object {
        private const val MAX_TICKS = 100

        @Volatile private var current: FakeServer? = null

        private fun now(): FakeServer = checkNotNull(current) { "no FakeServer is running" }

        private val server: Server by lazy {
            fake(Server::class.java) { method, args ->
                when (method.name) {
                    "getLogger" -> Logger.getLogger("FakeServer")

                    "getName", "getVersion", "getBukkitVersion" -> "test"

                    "getPluginManager" -> now().pluginManager

                    "isOwnedByCurrentRegion" -> now().owned

                    "getWorld" -> now().world

                    "getRegionScheduler" -> now().regions

                    "createInventory" -> {
                        check(!now().uncreatable) { "the inventory cannot be created" }
                        val holder = args[0] as InventoryHolder?
                        // Paper's InventoryType needs the server's registries, so only chest menus are modelled.
                        val created = FakeInventory(holder, args[1] as Int, title = args.getOrNull(2) as? Component)
                        now().inventories += created
                        created.inventory
                    }

                    else -> null
                }
            }.also { fake ->
                // Bukkit.setServer asks for build information only a real server provides.
                Bukkit::class.java.getDeclaredField("server").apply { isAccessible = true }.set(null, fake)
            }
        }

        fun start(): FakeServer {
            server
            return FakeServer()
        }

        /** Object's methods answer by identity; [answer] answers the rest, and a null answer for a method that returns a value fails. */
        fun <T> fake(type: Class<T>, answer: (Method, Array<Any?>) -> Any?): T {
            val handler = InvocationHandler { self, method, args ->
                when (method.name) {
                    "equals" -> self === args?.get(0)

                    "hashCode" -> System.identityHashCode(self)

                    "toString" -> "fake ${type.simpleName}"

                    else -> answer(method, args ?: emptyArray()) ?: when {
                        method.returnType == Void.TYPE -> null
                        method.returnType == java.lang.Boolean.TYPE -> false
                        !method.returnType.isPrimitive -> null
                        else -> error("the fake ${type.simpleName} cannot answer ${method.name}")
                    }
                }
            }
            return type.cast(Proxy.newProxyInstance(type.classLoader, arrayOf(type), handler))
        }
    }
}
