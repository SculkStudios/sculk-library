package studio.sculk.codegen.ksp

import com.google.devtools.ksp.getAllSuperTypes
import com.google.devtools.ksp.symbol.ClassKind
import com.google.devtools.ksp.symbol.KSClassDeclaration
import com.google.devtools.ksp.symbol.KSFunctionDeclaration
import com.google.devtools.ksp.symbol.Modifier

internal class ListenerHandler(
    val function: KSFunctionDeclaration,
    val event: String,
    val observe: Boolean,
    val priority: String,
    val includeCancelled: Boolean,
)

internal class ListenerModel(val declaration: KSClassDeclaration, val handlers: List<ListenerHandler>) {
    val isObject: Boolean get() = declaration.classKind == ClassKind.OBJECT
}

// Events whose cancellation a handler decides before the firer continues, on each platform and in Sculk.
private val CANCELLABLE =
    setOf("org.bukkit.event.Cancellable", "studio.sculk.event.Cancellable", "com.velocitypowered.api.event.ResultedEvent")

/** Reads one `@Listen` or `@Observe` function; the class it belongs to is checked by the caller. */
internal fun readListener(function: KSFunctionDeclaration): ListenerHandler {
    val where = function.where()
    val listen = function.annotation(Names.LISTEN)
    val observe = function.annotation(Names.OBSERVE)
    if (listen != null && observe != null) fail(function, "$where: use @Listen or @Observe, not both.")
    if (function.reachableVisibility() ==
        null
    ) {
        fail(function, "$where: the handler must be public or internal so generated code can call it.")
    }
    if (function.typeParameters.isNotEmpty()) fail(function, "$where: an event handler cannot have type parameters.")
    if (function.extensionReceiver !=
        null
    ) {
        fail(function, "$where: an event handler cannot be an extension; take the event as its parameter.")
    }
    val parameter = function.parameters.singleOrNull()
        ?: fail(function, "$where: an event handler takes exactly one parameter, the event, but has ${function.parameters.size}.")
    val type = parameter.type.resolve()
    if (type.isError) fail(parameter, "$where: the event type cannot be resolved.")
    if (type.isMarkedNullable) fail(parameter, "$where: the event parameter cannot be nullable.")
    val event = type.declaration as? KSClassDeclaration
        ?: fail(parameter, "$where: the event must be a class, not a type parameter or alias.")
    if (event.typeParameters.isNotEmpty()) {
        fail(
            parameter,
            "$where: the event type ${event.qualified()} is generic; handlers are registered by class.",
        )
    }
    if (listen != null && Modifier.SUSPEND in function.modifiers) {
        val cancellable = event.getAllSuperTypes().any { it.declaration.qualified() in CANCELLABLE }
        fail(
            function,
            if (cancellable) {
                "$where: @Listen cannot suspend: ${event.simpleName.asString()} is cancellable, and cancelling after the first " +
                    "suspension point would do nothing. Decide it without suspending, or use @Observe to react after it is decided."
            } else {
                "$where: @Listen runs on the thread firing the event and cannot suspend; use @Observe for suspending work."
            },
        )
    }
    return if (listen != null) {
        ListenerHandler(
            function,
            event.qualified(),
            observe = false,
            listen.enumName("priority", "NORMAL"),
            listen.boolean("includeCancelled"),
        )
    } else {
        ListenerHandler(function, event.qualified(), observe = true, "MONITOR", checkNotNull(observe).boolean("includeCancelled"))
    }
}

internal fun writeListeners(model: ListenerModel): String = buildString {
    val type = model.declaration.qualified()
    append("/** Registers the event handlers [$type] declares with [events], as `events.listen` and `events.observe` would. */\n")
    append("internal fun sculkListeners(events: studio.sculk.event.SculkEvents, handler: $type): List<studio.sculk.SculkHandle> =\n")
    append("    listOf(\n")
    model.handlers.forEach { handler ->
        val call = "handler.${escape(handler.function.simpleName.asString())}(event)"
        if (handler.observe) {
            append("        events.observe(${handler.event}::class, ${handler.includeCancelled}) { event -> $call },\n")
        } else {
            append(
                "        events.listen(${handler.event}::class, studio.sculk.event.EventPriority.${handler.priority}, " +
                    "${handler.includeCancelled}) { event -> $call },\n",
            )
        }
    }
    append("    )\n")
}
