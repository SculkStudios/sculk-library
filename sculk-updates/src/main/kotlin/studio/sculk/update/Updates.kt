package studio.sculk.update

import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.serialization.Serializable
import net.kyori.adventure.audience.Audience
import studio.sculk.SculkFailure
import studio.sculk.SculkHandle
import studio.sculk.SculkResult
import studio.sculk.annotation.SculkExperimental
import studio.sculk.execution.SculkScope
import studio.sculk.execution.withAsync
import studio.sculk.permission.PermissionSubject
import studio.sculk.runtime.SculkLog
import studio.sculk.text.Text
import kotlin.time.Duration
import kotlin.time.Duration.Companion.hours
import kotlin.time.Duration.Companion.seconds

/**
 * What a server owner controls, meant to sit in the plugin's own config file so it can be switched off there.
 * The JVM flag `-Dsculk.updates=false` switches every Sculk plugin's checks off at once.
 */
@SculkExperimental
@Serializable
public class UpdateSettings(
    /** Whether the plugin checks for updates at all. */
    public val enabled: Boolean = true,
    /** Whether permitted players are told when they join. */
    public val notifyOnJoin: Boolean = true,
    /** The time between checks, at least an hour; written as `6h` or `1h 30m` in a config file. */
    @Serializable(with = ReadableDuration::class)
    public val checkEvery: Duration = 6.hours,
) {
    init {
        require(checkEvery >= 1.hours && checkEvery.isFinite()) { "checkEvery is at least an hour and finite, not $checkEvery." }
    }

    override fun toString(): String = "UpdateSettings(enabled=$enabled, notifyOnJoin=$notifyOnJoin, checkEvery=$checkEvery)"

    /** Holds the serializer, so the settings can sit in a plugin's own config class. */
    @SculkExperimental
    public companion object
}

/**
 * Update checks a plugin has opted into ([Updates.open]): the log hears once per new version, and a player
 * who joins with [permission] hears through [template] while an update is available. Owned by the scope it was
 * opened in; [close] stops the checks earlier.
 */
@SculkExperimental
public class UpdateNotices internal constructor(
    private val plugin: String,
    private val checker: UpdateChecker?,
    private val settings: UpdateSettings,
    private val permission: String,
    private val text: Text,
    private val template: String,
    internal val job: Job?,
) : SculkHandle {
    /** Whether checks run: the plugin opted in, the owner left them on and the server allows them. */
    public val enabled: Boolean get() = checker != null

    /** The last answer, or null before the first check or when checks are off. */
    public val status: UpdateStatus? get() = checker?.last

    /** Why the last check failed, or null when it succeeded, none ran yet or checks are off. */
    public val lastFailure: SculkFailure? get() = checker?.lastFailure

    /**
     * Tells [audience] about an available update if [subject] holds the permission. Call it from the platform's
     * join event; it reads only the cached answer and never waits for the network.
     */
    public fun greet(audience: Audience, subject: PermissionSubject) {
        val available = status as? UpdateStatus.Available ?: return
        if (!settings.notifyOnJoin || !subject.hasPermission(permission)) return
        audience.sendMessage(
            text.render(
                template,
                "plugin" to plugin,
                "current" to available.current,
                "latest" to available.latest,
                "url" to available.page,
            ),
        )
    }

    /** Stops checking; checks also stop when the scope they were opened in closes. */
    override fun close() {
        job?.cancel()
    }
}

/** Opens opt-in update checks. Nothing is checked unless a plugin calls [open]. */
@SculkExperimental
public object Updates {
    /** The template players see; `<plugin>`, `<current>`, `<latest>` and `<url>` are inserted as plain text. */
    public const val DEFAULT_TEMPLATE: String =
        "<yellow><plugin> <latest> is available; this server runs <current>.</yellow> <gray><url></gray>"

    /** The JVM flag that switches every Sculk plugin's update checks off. */
    public const val DISABLE_PROPERTY: String = "sculk.updates"

    /**
     * Checks [checker] in [scope] after [firstCheckAfter] and then every [UpdateSettings.checkEvery], off the
     * server thread and never during startup, telling [log] once per new version. [plugin] names the plugin in what
     * players and the log see. The notices are owned by [scope]: checks stop when it closes, or earlier with
     * [UpdateNotices.close]. Returns notices that do nothing when the owner or the JVM flag switched checks off.
     * Throws [IllegalStateException] when [scope] is already closed.
     */
    public fun open(
        scope: SculkScope,
        settings: UpdateSettings,
        checker: UpdateChecker,
        log: SculkLog,
        plugin: String = scope.name,
        permission: String = "${plugin.lowercase()}.updates",
        text: Text = Text.DEFAULT,
        template: String = DEFAULT_TEMPLATE,
        firstCheckAfter: Duration = 5.seconds,
    ): UpdateNotices {
        check(!scope.isClosed) { "Scope '${scope.name}' is closed; checks opened in it would never stop." }
        if (!settings.enabled || System.getProperty(DISABLE_PROPERTY) == "false") {
            return UpdateNotices(plugin, null, settings, permission, text, template, null)
        }
        val interval = settings.checkEvery
        val job = scope.launch {
            delay(firstCheckAfter)
            var announced: String? = null
            var warned = false
            while (true) {
                when (val result = withAsync { checker.check() }) {
                    is SculkResult.Success -> {
                        warned = false
                        val status = result.value
                        if (status is UpdateStatus.Available && status.latest != announced) {
                            announced = status.latest
                            log.info("$plugin ${status.latest} is available; this server runs ${status.current}: ${status.page}")
                        }
                    }

                    // One line per outage, not one per attempt.
                    is SculkFailure -> if (!warned) {
                        warned = true
                        log.warn(result.describe())
                    }
                }
                delay(interval)
            }
        }
        return scope.resources.own(UpdateNotices(plugin, checker, settings, permission, text, template, job))
    }
}
