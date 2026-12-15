package studio.sculk.testkit

import studio.sculk.annotation.SculkStable
import studio.sculk.capability.Capabilities
import studio.sculk.getOrThrow
import studio.sculk.lifecycle.LifecyclePhase
import studio.sculk.runtime.AbstractSculkRuntime
import studio.sculk.runtime.PlatformInfo
import studio.sculk.runtime.SculkLog
import studio.sculk.time.SculkClock
import studio.sculk.version.MinecraftVersion

/**
 * A [studio.sculk.runtime.SculkRuntime] for unit tests. Its executor is a [FakeExecutor], so
 * nothing runs until the test ticks, and ownership is checked the way the chosen platform would.
 *
 * ```kotlin
 * val runtime = FakeRuntime(platform = FakeRuntime.folia())
 * runtime.start()
 * val result = runtime.executor.run { myFeature.doWork() }
 * ```
 *
 * Closing it shuts the [executor] down, as a platform does for a disabled plugin: work still pending is
 * retired instead of run, and scheduling more throws. A coroutine cancelled by the close then finishes its
 * `finally` blocks on a background thread, which [FakeExecutor.tickUntil] and [assertClean] wait for.
 */
@SculkStable
public class FakeRuntime(
    name: String = "TestPlugin",
    platform: PlatformInfo = paper(),
    public val executor: FakeExecutor = FakeExecutor(modelFor(platform)),
    public val logged: RecordingLog = RecordingLog(),
    developmentMode: Boolean = true,
    clock: SculkClock = SculkClock.SYSTEM,
    private val capabilitySetup: Capabilities.Builder.() -> Unit = {},
) : AbstractSculkRuntime(name, platform, executor, logged, developmentMode, clock) {
    private var scheduledAtStop: List<FakeExecutor.Pending> = emptyList()

    /** Tasks that were pending before this runtime began to close and that closing its scope did not end. */
    internal var strays: List<FakeExecutor.Pending> = emptyList()
        private set

    init {
        lifecycle.on(LifecyclePhase.STOPPING) { scheduledAtStop = executor.scheduledDirectly() }
    }

    override fun afterClose() {
        strays = executor.stillPending(scheduledAtStop)
        executor.shutdown()
    }

    /** Moves the runtime through every phase up to READY, as a server would on enable. */
    public fun start() {
        listOf(LifecyclePhase.CONFIGURE, LifecyclePhase.LOAD, LifecyclePhase.START).forEach(lifecycle::advance)
        resolveCapabilities(Capabilities.Builder().apply(capabilitySetup).build())
        lifecycle.advance(LifecyclePhase.READY)
    }

    @SculkStable
    public companion object {
        /** A Paper server on Minecraft [version], single-threaded. */
        public fun paper(version: String = "26.3"): PlatformInfo =
            PlatformInfo(PlatformInfo.Kind.PAPER, "Fake Paper", MinecraftVersion.parse(version).getOrThrow())

        /** A Folia server on Minecraft [version], with region threads. */
        public fun folia(version: String = "26.2"): PlatformInfo =
            PlatformInfo(PlatformInfo.Kind.FOLIA, "Fake Folia", MinecraftVersion.parse(version).getOrThrow())

        /** A Canvas server on Minecraft [version], with region threads. */
        public fun canvas(version: String = "26.3"): PlatformInfo =
            PlatformInfo(PlatformInfo.Kind.CANVAS, "Fake Canvas", MinecraftVersion.parse(version).getOrThrow())

        /** A Velocity proxy. */
        public fun velocity(): PlatformInfo = PlatformInfo(PlatformInfo.Kind.VELOCITY, "Fake Velocity", null)

        private fun modelFor(platform: PlatformInfo): FakeExecutor.ThreadModel = when {
            platform.kind.isProxy -> FakeExecutor.ThreadModel.PROXY
            platform.kind.isRegionized -> FakeExecutor.ThreadModel.REGIONIZED
            else -> FakeExecutor.ThreadModel.SINGLE_THREAD
        }
    }
}

/** A [SculkLog] that keeps every line for assertions. Thread-safe. */
@SculkStable
public class RecordingLog : SculkLog {
    /** One logged line: its level, message and cause. */
    @SculkStable
    public data class Entry(public val level: Level, public val message: String, public val cause: Throwable?)

    /** How severe a logged line was. */
    @SculkStable
    public enum class Level { INFO, WARN, ERROR }

    private val lock = Any()
    private val recorded = mutableListOf<Entry>()

    public val entries: List<Entry> get() = synchronized(lock) { recorded.toList() }

    public val errors: List<Entry> get() = entries.filter { it.level == Level.ERROR }

    override fun info(message: String): Unit = record(Level.INFO, message, null)

    override fun warn(message: String, cause: Throwable?): Unit = record(Level.WARN, message, cause)

    override fun error(message: String, cause: Throwable?): Unit = record(Level.ERROR, message, cause)

    private fun record(level: Level, message: String, cause: Throwable?) {
        synchronized(lock) { recorded += Entry(level, message, cause) }
    }
}
