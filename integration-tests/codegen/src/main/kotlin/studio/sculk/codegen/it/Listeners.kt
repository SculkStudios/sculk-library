package studio.sculk.codegen.it

import studio.sculk.codegen.Listen
import studio.sculk.codegen.ListenPriority
import studio.sculk.codegen.Observe
import studio.sculk.event.Cancellable

/** A cancellable event a plugin defines and fires itself. */
class Greeting(val name: String) : Cancellable {
    override var isCancelled: Boolean = false
}

class GreetingListener(private val calls: Calls) {
    @Listen(priority = ListenPriority.HIGH)
    fun refuseStrangers(event: Greeting) {
        calls.seen += "listen ${event.name}"
        if (event.name == "stranger") event.isCancelled = true
    }

    @Listen(priority = ListenPriority.LOW, includeCancelled = true)
    fun first(event: Greeting) {
        calls.seen += "first ${event.name}"
    }

    @Observe
    suspend fun welcome(event: Greeting) {
        calls.seen += "observe ${event.name}"
    }
}
