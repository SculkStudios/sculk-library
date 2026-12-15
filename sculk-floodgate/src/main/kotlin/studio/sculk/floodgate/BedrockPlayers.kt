package studio.sculk.floodgate

import studio.sculk.SculkResult
import studio.sculk.annotation.SculkExperimental
import studio.sculk.integration.IntegrationLoader
import java.util.UUID

/**
 * Which connected players joined from Minecraft: Bedrock Edition through Geyser and Floodgate, and
 * what they play on: enough to give a touch-screen player bigger buttons or skip a chest
 * menu Bedrock renders poorly. Get one with [bedrockPlayers].
 *
 * Thread-safe and non-blocking: Floodgate keeps its players in memory. A player is known from the
 * moment Floodgate accepts the connection until they leave.
 */
@SculkExperimental
public interface BedrockPlayers {
    /** Whether [player] is connected from Bedrock. */
    public fun isBedrock(player: UUID): Boolean

    /** [player]'s Bedrock details, or null for a Java player or someone not connected. */
    public fun bedrock(player: UUID): BedrockPlayer?

    /** Every Bedrock player connected now. */
    public val online: List<BedrockPlayer>

    /**
     * The prefix Floodgate puts before the name of a Bedrock player whose account is not linked, such
     * as `.`, as Floodgate's API reports it; empty when Floodgate is set to add none.
     */
    public val usernamePrefix: String

    /**
     * Whether [name] starts with [usernamePrefix], as an unlinked Bedrock player's name does; always
     * false when the prefix is empty. A hint, not proof: a Java name can start with the same
     * characters when the prefix is one Java names allow, such as `_`.
     */
    public fun isBedrockName(name: String): Boolean = usernamePrefix.isNotEmpty() && name.startsWith(usernamePrefix)

    /**
     * [name] without [usernamePrefix] when [isBedrockName], otherwise [name] unchanged. What remains is
     * the gamertag as the server knows it: Floodgate cuts the whole name to 16 characters and, by
     * default, turns the gamertag's spaces into underscores.
     */
    public fun stripPrefix(name: String): String = if (isBedrockName(name)) name.substring(usernamePrefix.length) else name
}

/** A connected Bedrock player, as Floodgate reported them when they joined. Immutable. */
@SculkExperimental
public class BedrockPlayer(
    /** The UUID the server knows them by: their linked Java account's, or Floodgate's own. */
    public val uniqueId: UUID,
    /** Their Xbox gamertag. */
    public val gamertag: String,
    /** The name the server knows them by, with Floodgate's prefix unless linked. */
    public val javaUsername: String,
    public val xuid: String,
    /** The Bedrock client version, such as `1.21.120`. */
    public val version: String,
    public val languageCode: String,
    public val device: BedrockDevice,
    public val input: BedrockInput,
    public val ui: BedrockUi,
    /** True when the Bedrock account is linked to a Java account. */
    public val linked: Boolean,
) {
    override fun equals(other: Any?): Boolean = other is BedrockPlayer && other.uniqueId == uniqueId && other.xuid == xuid

    override fun hashCode(): Int = 31 * uniqueId.hashCode() + xuid.hashCode()

    override fun toString(): String = "BedrockPlayer($gamertag on $device, $input)"
}

/** The platform a Bedrock client runs on; [UNKNOWN] for one Floodgate does not name. */
@SculkExperimental
public enum class BedrockDevice {
    UNKNOWN,
    ANDROID,
    IOS,
    MACOS,
    FIRE_OS,
    GEAR_VR,
    HOLOLENS,
    WINDOWS,
    WINDOWS_32,
    DEDICATED,
    TV_OS,
    PLAYSTATION,
    SWITCH,
    XBOX,
    WINDOWS_PHONE,
    ;

    /** True for phones and tablets, whose players aim and click by touch. */
    public val isMobile: Boolean get() = this == ANDROID || this == IOS || this == FIRE_OS || this == WINDOWS_PHONE

    /** True for consoles, whose players use a controller. */
    public val isConsole: Boolean get() = this == PLAYSTATION || this == SWITCH || this == XBOX
}

/** How a Bedrock player controls the game. */
@SculkExperimental
public enum class BedrockInput { UNKNOWN, KEYBOARD_MOUSE, TOUCH, CONTROLLER, VR }

/** The Bedrock UI profile: [POCKET] has larger, simpler screens. */
@SculkExperimental
public enum class BedrockUi { CLASSIC, POCKET }

/**
 * Floodgate's players, when Floodgate is installed on this server or proxy; otherwise a
 * `SculkFailure.MissingIntegration`. Declare floodgate as a soft dependency and shade this module,
 * as the guide explains. Nothing is cached: a failure before Floodgate enables is not a failure later, so keep a
 * success and look up again after a failure rather than holding on to the first result.
 */
@SculkExperimental
public fun bedrockPlayers(): SculkResult<BedrockPlayers> = IntegrationLoader.load(
    integration = "Floodgate",
    probe = "org.geysermc.floodgate.api.FloodgateApi",
    anchor = BedrockPlayers::class.java,
    adapter = "FloodgateAdapter",
    type = BedrockPlayers::class.java,
)

/** Floodgate's device names mapped to [BedrockDevice]; a name it adds later reads as [BedrockDevice.UNKNOWN]. */
internal fun bedrockDevice(name: String): BedrockDevice = when (name) {
    "GOOGLE" -> BedrockDevice.ANDROID
    "IOS" -> BedrockDevice.IOS
    "OSX" -> BedrockDevice.MACOS
    "AMAZON" -> BedrockDevice.FIRE_OS
    "GEARVR" -> BedrockDevice.GEAR_VR
    "HOLOLENS" -> BedrockDevice.HOLOLENS
    "UWP" -> BedrockDevice.WINDOWS
    "WIN32" -> BedrockDevice.WINDOWS_32
    "DEDICATED" -> BedrockDevice.DEDICATED
    "TVOS" -> BedrockDevice.TV_OS
    "PS4" -> BedrockDevice.PLAYSTATION
    "NX" -> BedrockDevice.SWITCH
    "XBOX" -> BedrockDevice.XBOX
    "WINDOWS_PHONE" -> BedrockDevice.WINDOWS_PHONE
    else -> BedrockDevice.UNKNOWN
}

internal fun bedrockInput(name: String): BedrockInput = BedrockInput.entries.firstOrNull { it.name == name } ?: BedrockInput.UNKNOWN

internal fun bedrockUi(name: String): BedrockUi = if (name == "POCKET") BedrockUi.POCKET else BedrockUi.CLASSIC
