package studio.sculk.codegen

import studio.sculk.annotation.SculkExperimental

/**
 * Registers the function as an immediate handler of the event type of its one parameter, as
 * `events.listen` does: it runs on the thread firing the event and may cancel or change it, so it
 * must not suspend. `sculk-codegen-ksp` writes `sculkListeners(events, handler)` beside the class and
 * `generatedListeners(events, ...)` for the whole compilation.
 */
@SculkExperimental
@MustBeDocumented
@Target(AnnotationTarget.FUNCTION)
@Retention(AnnotationRetention.SOURCE)
public annotation class Listen(val priority: ListenPriority = ListenPriority.NORMAL, val includeCancelled: Boolean = false)

/**
 * Registers the function as an observer of the event type of its one parameter, as `events.observe`
 * does: it may suspend, starts after the event is decided and cannot change it.
 */
@SculkExperimental
@MustBeDocumented
@Target(AnnotationTarget.FUNCTION)
@Retention(AnnotationRetention.SOURCE)
public annotation class Observe(val includeCancelled: Boolean = false)

/** When a [Listen] handler runs relative to others; each constant is the `EventPriority` of the same name. */
@SculkExperimental
public enum class ListenPriority {
    LOWEST,
    LOW,
    NORMAL,
    HIGH,
    HIGHEST,
    MONITOR,
}
