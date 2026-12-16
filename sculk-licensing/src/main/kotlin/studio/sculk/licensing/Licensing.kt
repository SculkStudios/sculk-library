package studio.sculk.licensing

import kotlinx.coroutines.CoroutineDispatcher
import studio.sculk.SculkHandle
import studio.sculk.SculkResult
import studio.sculk.annotation.SculkExperimental
import studio.sculk.execution.ExecutionContext
import studio.sculk.execution.SculkScope
import studio.sculk.failureOrNull
import studio.sculk.getOrElse
import studio.sculk.runtime.PlatformInfo
import studio.sculk.runtime.SculkLog
import studio.sculk.time.SculkClock
import java.nio.file.Path

/** Opens a licence for one plugin installation. */
@SculkExperimental
public object Licensing {
    /**
     * Suspends startup while resolving the key, reading local files and checking the licence. Network attempts share
     * a 15 second budget. Local disk access and dispatcher scheduling are additional. All work runs in the async
     * context. Call from a coroutine and never block a server or region thread waiting for the result.
     *
     * On success the handle belongs to [scope]. Only this startup decision can prevent the plugin from starting.
     * This method logs startup guidance and a support reference on failure.
     * Supply [platform] for server and game version diagnostics. No files are created until a key resolves.
     */
    public suspend fun open(
        scope: SculkScope,
        product: LicenseProduct,
        keys: KeySource,
        dataFolder: Path,
        version: String,
        log: SculkLog,
        provider: LicenseProvider = SculkLicensingProvider(),
        clock: SculkClock = SculkClock.SYSTEM,
        platform: PlatformInfo? = null,
    ): SculkResult<License> = start(scope, product, keys, LeaseStore(dataFolder), version, log, provider, clock, platform)

    internal suspend fun start(
        scope: SculkScope,
        product: LicenseProduct,
        keys: KeySource,
        store: LeaseStore,
        version: String,
        log: SculkLog,
        provider: LicenseProvider,
        clock: SculkClock,
        platform: PlatformInfo?,
        dispatcher: CoroutineDispatcher = scope.execution.dispatcher(ExecutionContext.Async),
        checkRuntime: () -> SculkResult<Unit> = Ed25519::checkRuntime,
    ): SculkResult<License> {
        val owner = scope.child("${product.id}-license")
        var retained = false
        try {
            val result: SculkResult<License> = owner.onWorker(dispatcher) {
                val console = LicenseConsole(product, version, log, clock)
                val resolved = keys.resolve().getOrElse { return@onWorker console.failed(it, sources = keys) }
                val runtime = checkRuntime().failureOrNull()
                val now = clock.now()
                val install = store.begin(now.toEpochMilli(), product)
                    ?: if (now >= product.checksEnd) {
                        newId()
                    } else {
                        val problem = if (store.readFailed) {
                            LicenseBroken(store.readProblem, null)
                        } else {
                            LicenseBroken(
                                store.writeProblem ?: "Could not save license.install. Check access to the plugin folder.",
                                null,
                            )
                        }
                        return@onWorker console.failed(problem, resolved.primary, cause = "storage")
                    }
                val exchange = LicenseExchange(product, store, clock, install, resolved, version, platform, provider)
                val session = LicenseSession(owner, dispatcher, exchange, console)
                session.boot(runtime).getOrElse {
                    return@onWorker console.failed(
                        it,
                        session.key,
                        install,
                        exchange.lastRequestId,
                        download = exchange.downloadRefusal,
                        cause = if (it is LicenseBroken) "local" else exchange.supportCause,
                    )
                }
                session.startRefresh()
                SculkResult.success(License(session))
            }
            retained = result is SculkResult.Success
            return result
        } finally {
            if (!retained) owner.close()
        }
    }
}

internal suspend fun <T> SculkScope.onWorker(dispatcher: CoroutineDispatcher, action: suspend () -> T): T {
    val work = async(dispatcher) { action() }
    return try {
        work.await()
    } finally {
        work.cancel()
    }
}

/** A scope-owned renewal task. Closing this handle stops renewal without giving up the installation. */
@SculkExperimental
public class License internal constructor(private val session: LicenseSession) : SculkHandle {
    /** Short reference safe to quote to support. */
    public val fingerprint: String get() = session.key.key.fingerprint

    /** Where the current key came from. */
    public val origin: LicenseSource get() = session.key.origin

    /** Other locations containing the same key at startup. */
    public val alsoHeldBy: Set<LicenseSource> get() = session.key.alsoHeldBy

    /** Requests a fresh check. The result describes completion of this operation, never permission to keep running. */
    public suspend fun recheck(): SculkResult<Unit> = session.manual(false)

    /** Releases this installation. After success renewal stays off until the next startup. */
    public suspend fun deactivate(): SculkResult<Unit> = session.manual(true)

    /** Captures owner-facing information for [LicenseDoctor]. */
    public fun facts(): LicenseFacts = session.facts()

    override fun close(): Unit = session.close()
}
