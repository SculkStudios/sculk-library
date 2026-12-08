package studio.sculk.discord

import studio.sculk.SculkFailure
import studio.sculk.annotation.SculkExperimental
import kotlin.time.Duration

/**
 * Why a Discord operation failed. Messages and hints never contain a token or a webhook URL:
 * Discord's own error text is repeated, and it carries neither.
 */
@SculkExperimental
public sealed class DiscordFailure : SculkFailure() {
    /** A message, modal or command Discord would reject, with every [problems] found, not only the first. */
    @SculkExperimental
    public class Invalid(public val what: String, problems: List<String>) : DiscordFailure() {
        public val problems: List<String> = problems.toList()
        override val message: String get() = "The $what breaks Discord's limits: ${problems.joinToString("; ")}."
        override val hint: String get() = "Shorten or split the content; DiscordLimits lists every limit."
    }

    /** A webhook URL that is not `https://discord.com/api/webhooks/<id>/<token>`. */
    @SculkExperimental
    public class InvalidWebhookUrl : DiscordFailure() {
        override val message: String get() = "The webhook URL is not a Discord webhook URL."
        override val hint: String get() = "Copy it again from the channel's Integrations > Webhooks settings."
    }

    /** The webhook was deleted, or its token reset. Discord asks clients to stop using it. */
    @SculkExperimental
    public class WebhookGone : DiscordFailure() {
        override val message: String get() = "The Discord webhook no longer exists."
        override val hint: String get() = "Create a new webhook and put its URL in the config."
    }

    /** Discord kept refusing for rate limits after the allowed retries, or asked for a wait longer than allowed. */
    @SculkExperimental
    public class RateLimited(public val retryAfter: Duration, public val global: Boolean) : DiscordFailure() {
        override val message: String get() = "Discord is rate limiting ${if (global) "every request" else "this route"} for $retryAfter."
        override val hint: String get() = "Send less often, or batch updates into one message."
    }

    /**
     * The webhook already held [queued] sends waiting their turn, so this one was refused, or was
     * dropped for a newer one under [WebhookOverflow.DROP_OLDEST]. Nothing was sent.
     */
    @SculkExperimental
    public class Busy(public val queued: Int) : DiscordFailure() {
        override val message: String get() = "The Discord webhook already has $queued sends waiting, so this one was not sent."
        override val hint: String get() = "Send less often, batch updates into one message, or raise WebhookSettings.maxQueued."
    }

    /** Discord answered [status] with error [code] and [discordMessage]. */
    @SculkExperimental
    public class Rejected(public val status: Int, public val code: Int?, public val discordMessage: String) : DiscordFailure() {
        override val message: String get() = "Discord refused the request ($status${code?.let { ", code $it" } ?: ""}): $discordMessage."
        override val hint: String?
            get() = when (status) {
                401 -> "The token is wrong or was reset."
                403 -> "The bot lacks a permission in that channel."
                else -> null
            }
    }

    /** Discord could not be reached, or answered with something that is not Discord's API. */
    @SculkExperimental
    public class Unreachable(public val reason: String, override val cause: Throwable? = null) : DiscordFailure() {
        override val message: String get() = "Could not reach Discord: $reason."
        override val hint: String get() = "Check the server's internet connection and https://discordstatus.com."
    }

    /** No channel [id] the bot can send to: it does not exist, or the bot cannot see it. */
    @SculkExperimental
    public class NoSuchChannel(public val id: Snowflake) : DiscordFailure() {
        override val message: String get() = "The bot cannot see a text channel with id $id."
        override val hint: String get() = "Check the id, and give the bot View Channel and Send Messages there."
    }

    /** An interaction that was already answered, or that has expired (3 seconds to answer, 15 minutes to follow up). */
    @SculkExperimental
    public class InteractionExpired(public val reason: String) : DiscordFailure() {
        override val message: String get() = "The interaction can no longer be answered: $reason."
        override val hint: String get() = "Answer or defer within 3 seconds; follow-ups work for 15 minutes."
    }
}
