package studio.sculk.text

import net.kyori.adventure.audience.Audience
import net.kyori.adventure.identity.Identity
import net.kyori.adventure.text.Component
import studio.sculk.annotation.SculkExperimental
import java.util.Locale

/**
 * Renders this MiniMessage template with the default theme: `"<primary>Balance: <balance>".mm("balance" to balance)`.
 *
 * Values are placeholders and are never parsed, so `<red>` in a player's name is printed, not obeyed.
 * Pass every value that way: a Kotlin string template such as `"Hi $name".mm()` puts the value into
 * the template and lets it inject tags. Plugins with their own theme render through their [Text].
 */
@SculkExperimental
public fun String.mm(vararg values: Pair<String, Any?>): Component = Text.DEFAULT.render(this, *values)

/**
 * Sends [template] rendered with the default theme and [values] as unparsed placeholders:
 * `player.send("<primary>Welcome back, visit <visits>.", "visits" to visits)`.
 *
 * Named `send` rather than `sendMessage` because Bukkit's `CommandSender.sendMessage(String)` is a
 * member and would always win over an extension, sending the template as legacy text.
 */
@SculkExperimental
public fun Audience.send(template: String, vararg values: Pair<String, Any?>) {
    sendMessage(Text.DEFAULT.render(template, *values))
}

/**
 * Sends [key] rendered in each recipient's own locale, with [values] as unparsed placeholders:
 * `player.sendKey(messages, "shop.bought", "item" to name)`.
 *
 * A forwarding audience, such as the server or a team, is rendered per member, so each player reads
 * their own language; a member without a locale, such as the console, gets [Translations.defaultLocale].
 * A key no bundle has is sent as its own name, as [Translations.render] does.
 */
@SculkExperimental
public fun Audience.sendKey(translations: Translations, key: String, vararg values: Pair<String, Any?>) {
    sendPerLocale(translations) { locale -> translations.render(key, locale, *values) }
}

/**
 * Sends the form of [key] that [count] takes in each recipient's own locale, as [Translations.plural]
 * renders it: `player.sendPlural(messages, "shop.coins", coins)` picks `shop.coins.one` or
 * `shop.coins.other` and passes `<count>`. Recipients are resolved as [sendKey] does.
 */
@SculkExperimental
public fun Audience.sendPlural(translations: Translations, key: String, count: Long, vararg values: Pair<String, Any?>) {
    sendPerLocale(translations) { locale -> translations.plural(key, count, locale, *values) }
}

private inline fun Audience.sendPerLocale(translations: Translations, crossinline render: (Locale) -> Component) {
    // One render per distinct locale, however many members share it.
    val rendered = HashMap<Locale, Component>()
    forEachAudience { member ->
        val locale = member.get(Identity.LOCALE).orElse(translations.defaultLocale)
        member.sendMessage(rendered.getOrPut(locale) { render(locale) })
    }
}
