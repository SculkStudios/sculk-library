package studio.sculk.update

import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.serialization.Serializable
import net.kyori.adventure.audience.Audience
import net.kyori.adventure.identity.Identity
import studio.sculk.SculkFailure
import studio.sculk.SculkHandle
import studio.sculk.SculkResult
import studio.sculk.annotation.SculkExperimental
import studio.sculk.execution.SculkExecutor
import studio.sculk.execution.SculkScope
import studio.sculk.execution.delayTicks
import studio.sculk.execution.withAsync
import studio.sculk.permission.PermissionSubject
import studio.sculk.runtime.SculkLog
import studio.sculk.text.Text
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import kotlin.time.Duration
import kotlin.time.Duration.Companion.hours
import kotlin.time.Duration.Companion.minutes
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
 * who joins with [permission] hears through [template] once per version while an update is available. Owned by the
 * scope it was opened in; [close] stops the checks earlier. Thread-safe.
 */
@SculkExperimental
public class UpdateNotices internal constructor(
    private val plugin: String,
    private val checker: UpdateChecker?,
    private val settings: () -> UpdateSettings,
    private val permission: String,
    private val text: Text,
    private val template: () -> String,
    internal val job: Job?,
) : SculkHandle {
    /** Whether checks run: the plugin opted in, the owner left them on and the server allows them. */
    public val enabled: Boolean get() = checker != null && settings().enabled

    // Reserve before calling plugin code so concurrent joins cannot send the same greeting twice.
    private val greeted = ConcurrentHashMap<UUID, String>()

    /** The last answer, or null before the first check or when checks are off. */
    public val status: UpdateStatus? get() = if (enabled) checker?.last else null

    /** Why the last check failed, or null when it succeeded, none ran yet or checks are off. */
    public val lastFailure: SculkFailure? get() = if (enabled) checker?.lastFailure else null

    /**
     * Tells [audience] about an available update if [subject] holds the permission and [UpdateSettings.notifyOnJoin] is
     * on, once per player and version: an audience with a UUID ([Identity.UUID]) that already heard of this version
     * hears nothing, one without a UUID, such as the console, hears it every time. Call it from the platform's join
     * event, or use `greetOnJoin` from `sculk-updates-paper`; it reads only the cached answer and never waits for the
     * network. If building or sending the greeting throws, the exception propagates and the next join can retry.
     */
    public fun greet(audience: Audience, subject: PermissionSubject) {
        val available = status as? UpdateStatus.Available ?: return
        if (!settings().notifyOnJoin || !subject.hasPermission(permission)) return
        val player = audience.get(Identity.UUID).orElse(null)
        if (player != null && greeted.put(player, available.latest) == available.latest) return
        try {
            audience.sendMessage(
                text.render(
                    template(),
                    "plugin" to plugin,
                    "current" to available.current,
                    "latest" to available.latest,
                    "url" to available.page,
                ),
            )
        } catch (failure: Throwable) {
            if (player != null) greeted.remove(player, available.latest)
            throw failure
        }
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
     * Throws [IllegalStateException] when [scope] is already closed. For settings a reload can change, pass them as a
     * function to the other [open].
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
    ): UpdateNotices = open(scope, settings, checker, log, plugin, permission, text, { template }, firstCheckAfter)

    /** As [open] with fixed settings, reading [template] on the joining player's thread for each new greeting. */
    public fun open(
        scope: SculkScope,
        settings: UpdateSettings,
        checker: UpdateChecker,
        log: SculkLog,
        plugin: String = scope.name,
        permission: String = "${plugin.lowercase()}.updates",
        text: Text = Text.DEFAULT,
        template: () -> String,
        firstCheckAfter: Duration = 5.seconds,
    ): UpdateNotices {
        check(!scope.isClosed) { "Scope '${scope.name}' is closed; checks opened in it would never stop." }
        if (!settings.enabled) return UpdateNotices(plugin, null, { settings }, permission, text, template, null)
        return open(scope, { settings }, checker, log, plugin, permission, text, template, firstCheckAfter)
    }

    /**
     * [open] with settings read again as they are needed, such as from the plugin's config file after a reload:
     * before each check, and by [UpdateNotices.greet] and [UpdateNotices.enabled]. An owner who switches checks
     * off stops them before the next one, one who switches them back on gets a check within [SETTINGS_POLL], and a
     * new [UpdateSettings.checkEvery] counts from the last check. [settings] is called on the async context and on
     * join threads, so it must be quick and thread-safe, such as reading a config file's current value.
     */
    public fun open(
        scope: SculkScope,
        settings: () -> UpdateSettings,
        checker: UpdateChecker,
        log: SculkLog,
        plugin: String = scope.name,
        permission: String = "${plugin.lowercase()}.updates",
        text: Text = Text.DEFAULT,
        template: String = DEFAULT_TEMPLATE,
        firstCheckAfter: Duration = 5.seconds,
    ): UpdateNotices = open(scope, settings, checker, log, plugin, permission, text, { template }, firstCheckAfter)

    /**
     * Reads both [settings] and the trusted [template] after a reload. The template runs on the joining player's
     * thread only for a greeting the player will receive. It must be quick and thread-safe. Values stay unparsed.
     */
    public fun open(
        scope: SculkScope,
        settings: () -> UpdateSettings,
        checker: UpdateChecker,
        log: SculkLog,
        plugin: String = scope.name,
        permission: String = "${plugin.lowercase()}.updates",
        text: Text = Text.DEFAULT,
        template: () -> String,
        firstCheckAfter: Duration = 5.seconds,
    ): UpdateNotices {
        check(!scope.isClosed) { "Scope '${scope.name}' is closed; checks opened in it would never stop." }
        if (System.getProperty(DISABLE_PROPERTY) == "false") {
            return UpdateNotices(plugin, null, settings, permission, text, template, null)
        }
        val job = scope.launch {
            delay(firstCheckAfter)
            var announced: String? = null
            var warned = false
            // Time since the last check, or null when none ran while checks were on.
            var sinceCheck: Duration? = null
            while (true) {
                val current = settings()
                val since = sinceCheck
                if (!current.enabled) {
                    sinceCheck = null
                } else if (since == null || since >= current.checkEvery) {
                    sinceCheck = Duration.ZERO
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
                }
                // In ticks, so a lagging server polls less often and a test drives the wait with its fake executor.
                delayTicks((SETTINGS_POLL.inWholeMilliseconds / SculkExecutor.MILLIS_PER_TICK).toInt())
                sinceCheck = sinceCheck?.plus(SETTINGS_POLL)
            }
        }
        return scope.resources.own(UpdateNotices(plugin, checker, settings, permission, text, template, job))
    }

    /** How often [open] with a settings function reads them while it waits for the next check. */
    public val SETTINGS_POLL: Duration = 1.minutes
}
