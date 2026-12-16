package studio.sculk.licensing

import studio.sculk.SculkFailure
import studio.sculk.annotation.SculkExperimental

/** Stable support references. Each comes with a local explanation and a next step. */
@SculkExperimental
public enum class LicenseCode(internal val advice: String) {
    LK_01("This download has no key. Download it again or supply a licence key."),
    LK_02("This copy needs a key. Use a fresh download or supply your licence key."),
    LK_03("No licence key is configured. Enter your key and restart the server."),
    LK_04("The licence key could not be read. Check the setting and copy the complete key again."),
    LK_05("This server has no saved licence. Restore the connection, then restart the server."),
    LK_06("The saved licence has expired. Restore the connection and restart the server."),
    LK_07("The saved licence belongs to another setup. Connect to the licence service and retry."),
    LK_08("The saved licence could not be used. Check the server clock and reconnect."),
    LK_10("The licence key was not recognised. Check your purchase or contact support."),
    LK_11("This licence is suspended. Contact support with this code."),
    LK_12("This key was replaced or revoked. Use your current key or contact support."),
    LK_13("This licence has expired. Renew it or contact support."),
    LK_14("This key belongs to another product. Use the key for this plugin."),
    LK_15("This version is outside your licence. Install a covered version or contact support."),
    LK_16("The server or network limit was reached. Review your installs in the licence portal or contact support."),
    LK_17("New servers are currently restricted. Contact support with this code."),
    LK_18("Access was blocked. Contact support with this code."),
    LK_19("New servers cannot be added from this network. Contact support with this code."),
    LK_20("The licence service is unreachable. Check outbound HTTPS access."),
    LK_21("The licence service could not be reached directly. Check the proxy and firewall."),
    LK_22("The service is busy. Please allow time before retrying."),
    LK_23("The licence service is unavailable. Please try again later."),
    LK_24("The service could not read the request. Update the plugin or contact support."),
    LK_30("The reply could not be read. Check the proxy or contact support."),
    LK_31("The reply could not be confirmed. Check the connection or contact support."),
    LK_32("The reply is no longer usable. Update the plugin or contact support."),
    LK_33("The reply could not be confirmed. Check the connection or contact support."),
    LK_34("The service returned an unrelated reply. Check the proxy or contact support."),
    LK_35("The reply could not be used. Contact support with this code."),
    LK_36("The server clock differs by over five minutes. Enable time synchronisation."),
    LK_37("The server clock differs by over twelve hours. Enable time synchronisation."),
    LK_38("The service returned an unexpected lease. Contact support with this code."),
    LK_40("This install was removed. Start with a connection to request a new place within your licence limits."),
    UNKNOWN_REFUSAL("The licence service refused this request. Contact support with this code."),
    ;

    internal val lk: String = name.replace('_', '-')

    internal companion object {
        fun refusal(lk: String, unknown: Boolean): LicenseCode {
            if (unknown) return UNKNOWN_REFUSAL
            return entries.firstOrNull { it.lk == lk && (it == LK_40 || it in LK_10..LK_19) } ?: UNKNOWN_REFUSAL
        }

        fun from(lk: String): LicenseCode = entries.firstOrNull { it.lk == lk } ?: LK_30
    }
}

/** Local guidance when the service has no verified message for this case. */
internal object LicenseMessages {
    /** A single line suitable for the server console. */
    fun message(code: LicenseCode, lk: String = code.lk): String = "[$lk] ${code.advice}"
}

/** Startup could not proceed, or a requested operation could not complete. */
@SculkExperimental
public class LicenseFailure internal constructor(
    public val code: LicenseCode,
    hint: String? = null,
    /** The original support reference, including codes introduced by a newer service. */
    public val lk: String = code.lk,
    private val sentence: String? = null,
    private val help: String = "",
    internal val showYaml: Boolean = false,
) : SculkFailure() {
    override val hint: String? = hint?.plus(help)
    override val message: String = "[$lk] ${sentence ?: code.advice}" + if (hint == null) help else ""

    internal fun withHelp(product: LicenseProduct): LicenseFailure = LicenseFailure(code, hint, lk, sentence, product.help(lk), showYaml)
}

/** The local runtime cannot verify licences or this installation cannot keep its first receipt. */
@SculkExperimental
public class LicenseBroken internal constructor(override val message: String, override val cause: Throwable?) : SculkFailure()
