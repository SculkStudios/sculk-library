package studio.sculk.web

import studio.sculk.SculkFailure
import studio.sculk.annotation.SculkExperimental

/** Why a web server did not start. */
@SculkExperimental
public sealed class WebFailure : SculkFailure() {
    /** Another program, or another server of this one, already listens on [host]:[port]. */
    @SculkExperimental
    public class PortInUse(public val host: String, public val port: Int, override val cause: Throwable? = null) : WebFailure() {
        override val message: String get() = "Port $port on $host is already in use."
        override val hint: String
            get() = "Choose a free port in the config, or stop whatever listens on $port (`ss -ltnp` on Linux, `netstat -ano` on Windows)."
    }

    /** [host]:[port] cannot be bound for a reason other than its use, such as an address not on this machine or a port below 1024. */
    @SculkExperimental
    public class CannotBind(public val host: String, public val port: Int, override val cause: Throwable) : WebFailure() {
        override val message: String get() = "Could not listen on $host:$port: ${cause.message ?: cause::class.simpleName}."
        override val hint: String
            get() = "Bind 127.0.0.1 for this machine only, or 0.0.0.0 for every interface; ports below 1024 need privileges."
    }
}
