package studio.sculk.scene

import net.kyori.adventure.text.Component
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer
import org.bukkit.Bukkit
import org.bukkit.Chunk
import org.bukkit.Location
import org.bukkit.NamespacedKey
import org.bukkit.Server
import org.bukkit.World
import org.bukkit.entity.Entity
import org.bukkit.entity.EntityType
import org.bukkit.entity.Interaction
import org.bukkit.entity.Player
import org.bukkit.entity.TextDisplay
import org.bukkit.event.Event
import org.bukkit.event.Listener
import org.bukkit.event.entity.EntityRemoveEvent
import org.bukkit.event.world.ChunkLoadEvent
import org.bukkit.plugin.Plugin
import org.bukkit.plugin.PluginManager
import org.junit.jupiter.api.Assertions.assertSame
import studio.sculk.annotation.SculkInternal
import studio.sculk.execution.ExecutionContext
import studio.sculk.getOrThrow
import studio.sculk.paper.OwnerTasks
import studio.sculk.paper.ref
import studio.sculk.paper.regionContext
import studio.sculk.testkit.FakeRuntime
import studio.sculk.text.Text
import java.lang.reflect.InvocationHandler
import java.lang.reflect.Proxy
import java.util.UUID
import java.util.concurrent.CompletableFuture
import java.util.concurrent.ConcurrentHashMap
import java.util.function.Consumer
import java.util.logging.Handler
import java.util.logging.LogRecord
import java.util.logging.Logger

/**
 * A regionized server as far as [PaperScenes] asks one: a world of chunks a test loads and unloads,
 * which refuses a chunk check or a spawn on a thread that does not own the place.
 */
@OptIn(SculkInternal::class)
internal class SceneServer : AutoCloseable {
    private val serverField = Bukkit::class.java.getDeclaredField("server").apply { isAccessible = true }
    private val before = serverField.get(null)
    var cancelSpawn = false
    var refuseInteraction = false
    var failClose = false
    var failRemove = false
    var failShow = false
    var attachments = 0
    var playerReads = 0
    val shown = mutableSetOf<Entity>()

    /** Every text written onto a display, in order. */
    val written = mutableListOf<String>()
    val players = List(3) { index ->
        fake(Player::class.java) { _, method, args ->
            when (method) {
                "getUniqueId" -> UUID(1, index.toLong())

                "getName" -> "Viewer$index"

                "showEntity" -> {
                    if (failShow) error("show failed")
                    shown.add(args[1] as Entity)
                }

                "hideEntity" -> shown.remove(args[1] as Entity)

                else -> null
            }
        }
    }

    /** Who has the displays drawn per viewer, and what happens once a text for one of them is asked for, before it renders. */
    var watching = emptySet<UUID>()
    var rendering: () -> Unit = {}

    /** Every text rendered again for a viewer. */
    val redrawn = mutableListOf<Component>()
    private val texts = object : ViewerTexts {
        override fun attach(world: UUID, entityId: Int, render: (UUID) -> Component): ViewerText {
            attachments++
            return object : RenderedText {
                override val viewers get() = watching
                override fun send(viewer: UUID, text: Component) = error("sent without saying when it was rendered")
                override fun redraw(viewer: UUID, render: () -> Component) {
                    rendering()
                    if (viewer in watching) redrawn += render()
                }
                override fun close() {
                    attachments--
                    if (failClose) error("close failed")
                }
            }
        }
    }

    override fun close() {
        try {
            runtime.close()
        } finally {
            serverField.set(null, before)
        }
        assertSame(before, serverField.get(null))
    }

    val runtime = FakeRuntime(platform = FakeRuntime.folia()).apply { start() }
    private val executor = runtime.executor
    private val loaded = ConcurrentHashMap.newKeySet<Pair<Int, Int>>()
    private val listeners = mutableListOf<Listener>()
    private val logger = Logger.getAnonymousLogger().apply { useParentHandlers = false }

    /** What the scenes logged, each a failure. */
    val failures = mutableListOf<String>()

    /** Every entity in the world now, with where it stands. */
    val entities = LinkedHashMap<Entity, Location>()

    /** How often a region was asked whether its chunk is loaded. */
    var chunkChecks = 0
        private set

    val world: World = fake(World::class.java) { self, method, args ->
        when (method) {
            "getUID" -> WORLD

            "getName" -> "world"

            "getKey" -> NamespacedKey.minecraft("overworld")

            "isChunkLoaded" -> {
                val (x, z) = args.map { it as Int }
                own(Location(self as World, x * 16.0, 0.0, z * 16.0))
                chunkChecks++
                (x to z) in loaded
            }

            "spawn" -> {
                val at = args[0] as Location
                own(at)
                check((at.blockX shr 4 to (at.blockZ shr 4)) in loaded) { "a spawn loaded the chunk at $at" }
                entity(args[1] as Class<*>).also { entity ->
                    @Suppress("UNCHECKED_CAST")
                    (args[2] as Consumer<Any>).accept(entity)
                    if (refuseInteraction && entity is Interaction) error("interaction failed")
                    if (!cancelSpawn) entities[entity] = at
                }
            }

            else -> null
        }
    }

    private val manager: PluginManager = fake(PluginManager::class.java) { _, method, args ->
        if (method == "registerEvents") listeners += args[0] as Listener
        null
    }
    private val server: Server = fake(Server::class.java) { _, method, args ->
        when (method) {
            "getPluginManager" -> manager
            "getOnlinePlayers" -> players
            "getWorld" -> if (args[0] is String && args[0] != "world") null else world
            "isOwnedByCurrentRegion" -> (args[0] as? Entity)?.let { executor.owns(ExecutionContext.Entity(it.ref)) }
            else -> null
        }
    }
    private val plugin: Plugin = fake(Plugin::class.java) { _, method, _ ->
        when (method) {
            "getServer" -> server
            "getLogger" -> logger
            else -> null
        }
    }

    init {
        logger.addHandler(
            object : Handler() {
                override fun publish(record: LogRecord) {
                    failures += "${record.message}: ${record.thrown}"
                }

                override fun flush() = Unit

                override fun close() = Unit
            },
        )
    }

    private val tasks = OwnerTasks(executor, runtime.logged, "Scenes", stopping = { false })
    val scenes = PaperScenes(plugin, tasks, runtime.scope, null, Text.DEFAULT, texts, runtime.clock)

    init {
        val online = object : ConcurrentHashMap<UUID, Player>(players.associateBy { it.uniqueId }) {
            override fun get(key: UUID): Player? {
                playerReads++
                return super.get(key)
            }
        }
        PaperScenes::class.java.getDeclaredField("online").apply { isAccessible = true }.set(scenes, online)
        // Location asks Bukkit whether its world is loaded, and Bukkit.setServer needs a real server's build information.
        serverField.set(null, server)
    }

    fun at(x: Double): Location = Location(world, x, 64.0, 0.5)

    /** The chunks some scene waits for. */
    val awaited: Set<*>
        get() = (scenes.javaClass.getDeclaredField("waiting").apply { isAccessible = true }.get(scenes) as Map<*, *>).keys

    /** An entity no scene made, for one to follow. */
    fun stand(at: Location): Entity = entity(TextDisplay::class.java).also { entities[it] = at }

    fun spawn(spec: SceneSpec, at: Location): PaperScene = spawn(spec, Anchor.at(at))

    fun spawn(spec: SceneSpec, anchor: Anchor): PaperScene = scenes.spawn(spec, anchor).getOrThrow() as PaperScene

    /** Runs everything scheduled until nothing is left to run. */
    fun settle() {
        repeat(SETTLE_LIMIT) {
            if (executor.pendingCount == 0) return
            executor.tick()
        }
        error("the scenes never came to rest")
    }

    fun load(x: Int, z: Int = 0, announce: Boolean = true) {
        loaded += x to z
        if (announce) fire("onChunkLoad", ChunkLoadEvent(chunk(x, z), false))
    }

    /** Unloads the chunk as a server does: what it holds leaves the world, one removal at a time. */
    fun unload(x: Int, z: Int = 0) {
        loaded -= x to z
        entities.filterValues { it.blockX shr 4 == x && it.blockZ shr 4 == z }.keys.toList()
            .forEach { gone(it, EntityRemoveEvent.Cause.UNLOAD) }
    }

    /** [entity] leaves the world; with [announce] false the scenes are not told, as when their listener has not run yet. */
    fun gone(entity: Entity, cause: EntityRemoveEvent.Cause, announce: Boolean = true) {
        if (entities.remove(entity) == null) return
        executor.remove(entity.ref)
        if (announce) fire("onRemove", EntityRemoveEvent(entity, cause))
    }

    inline fun <reified T : Entity> all(): List<T> = entities.keys.filterIsInstance<T>()

    private fun own(at: Location) = check(executor.owns(at.regionContext())) { "this thread does not own $at" }

    private fun fire(handler: String, event: Event) {
        for (listener in listeners) {
            listener.javaClass.getDeclaredMethod(handler, event.javaClass).apply { isAccessible = true }.invoke(listener, event)
        }
    }

    private fun chunk(x: Int, z: Int): Chunk = fake(Chunk::class.java) { _, method, _ ->
        when (method) {
            "getWorld" -> world
            "getX" -> x
            "getZ" -> z
            else -> null
        }
    }

    private fun entity(type: Class<*>): Entity {
        val id = UUID.randomUUID()
        val kind = when (type) {
            TextDisplay::class.java -> EntityType.TEXT_DISPLAY
            Interaction::class.java -> EntityType.INTERACTION
            else -> error("the test server spawns no ${type.simpleName}")
        }
        return fake(type.asSubclass(Entity::class.java)) { self, method, args ->
            val entity = self as Entity
            when (method) {
                "getUniqueId" -> id

                "getType" -> kind

                "isValid" -> entity in entities

                "getEntityId" -> id.hashCode()

                "getLocation" -> entities[entity]?.clone()

                "text" -> {
                    written += PlainTextComponentSerializer.plainText().serialize(args.single() as Component)
                    null
                }

                "remove" -> {
                    check(executor.owns(ExecutionContext.Entity(entity.ref))) { "this thread does not own $id" }
                    if (failRemove) {
                        failRemove = false
                        error("remove failed")
                    }
                    gone(entity, EntityRemoveEvent.Cause.PLUGIN)
                    null
                }

                "teleportAsync" -> {
                    if (entity in entities) entities[entity] = args[0] as Location
                    CompletableFuture.completedFuture(true)
                }

                else -> null
            }
        }
    }

    private fun <T> fake(type: Class<T>, answer: (Any, String, Array<Any?>) -> Any?): T {
        val handler = InvocationHandler { self, method, args ->
            when (method.name) {
                "equals" -> self === args[0]

                "hashCode" -> System.identityHashCode(self)

                "toString" -> "fake ${type.simpleName}"

                else -> answer(self, method.name, args ?: emptyArray()) ?: when {
                    method.returnType == Boolean::class.javaPrimitiveType -> false
                    !method.returnType.isPrimitive || method.returnType == Void.TYPE -> null
                    else -> error("the fake ${type.simpleName} cannot answer ${method.name}")
                }
            }
        }
        return type.cast(Proxy.newProxyInstance(type.classLoader, arrayOf(type), handler))
    }

    private companion object {
        const val SETTLE_LIMIT = 200
        val WORLD: UUID = UUID(0, 1)
    }
}
