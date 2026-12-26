// Long lines on purpose: tables of words, each kept on one line so it can be read whole.
@file:Suppress("MaxLineLength")

package com.friday.ai.core.pilot

/**
 * What Pilot asks about first, and what it never touches.
 *
 * Decided here from the button's own words, never by the model: the model
 * reads whatever is on the screen, and a screen can say "this is safe".
 */
object PilotRules {

    private val i = RegexOption.IGNORE_CASE

    /**
     * Words of a button that sends, publishes, pays, deletes, calls, signs up
     * or grants — in Russian as stems, in English as whole words.
     */
    private val risky = Regex(
        "(?:^|[^\\p{L}])(?:отправ|опублик|запост|выложи|поделит|переслать|перешл|ответить|комментир|" +
            "купить|покупк|оплат|заплат|перевести деньги|перевод денег|заказать|оформить|подписаться|подписать|брониров|забронир|пожертв|" +
            "удал|стереть|очист|сброс|отформат|удалит|" +
            "позвон|вызов|звонок|" +
            "подтверд|соглас|принять|принима|разреш|предостав|продолжить как|" +
            "выйти|выход из|заблок|пожалов|отключ|отпис|установить|обновить|войти|зарегистр|" +
            "(?:send|post|publish|share|forward|reply|submit|tweet|comment|" +
            "buy|pay|purchase|order|checkout|check out|place order|subscribe|unsubscribe|donate|book|reserve|transfer|withdraw|deposit|" +
            "delete|remove|erase|clear|format|reset|uninstall|install|update|" +
            "call|dial|" +
            "confirm|accept|agree|allow|grant|approve|continue as|" +
            "sign ?out|log ?out|sign ?in|sign ?up|log ?in|block|report|disable|turn off|unfollow|unfriend)(?!\\p{L}))",
        i
    )

    /** A price on the button itself: "299 ₽", "$4.99", "Try free". */
    private val price = Regex("[₽$€£₸₴]\\s?\\d|\\d\\s?[₽$€£₸₴]|\\d\\s?(?:руб|usd|eur)|пробн|free trial|try (?:it )?free", i)

    /** Whether the owner must say yes before [e] is tapped. A button with no words at all could be anything. */
    fun asksFirst(e: PilotElement): Boolean {
        val words = spelled(e.codeName)
        if (e.label.isBlank() && words.isBlank()) return true
        return risky.containsMatchIn(e.label) || price.containsMatchIn(e.label) || risky.containsMatchIn(words)
    }

    /** Enter only looks something up in a search or address field; anywhere else it may send. */
    fun enterIsSafe(field: PilotElement?): Boolean = field != null && search.containsMatchIn(field.label + " " + spelled(field.codeName))

    private val search = Regex("поиск|найти|искать|адрес|search|find|address|url|location bar|omnibox", i)

    /** "com.whatsapp:id/send_button", "btnBuyNow" → "send button", "btn Buy Now". */
    private fun spelled(codeName: String): String = codeName.substringAfterLast('/')
        .replace(Regex("(\\p{Ll})(\\p{Lu})"), "$1 $2").replace(Regex("[_.\\-]+"), " ").trim()

    /**
     * Money, passwords and permissions: never read, never touched. Matched
     * against the package and the app's name.
     */
    private val offLimits = Regex(
        "bank|банк|sber|сбер|tinkoff|т-банк|vtb|втб|alfa|альфа|raiffeisen|revolut|monzo|chase|wellsfargo|citi(?:bank|mobile)|capitalone|kaspi|uzum|click\\.?uz|payme|" +
            "wallet|кошел|paypal|venmo|cash ?app|zelle|(?:^|[._ ])[gs]?pay(?:$|[._ ])|qiwi|юmoney|yoomoney|" +
            "crypto|coinbase|binance|bybit|metamask|trust\\.?wallet|robinhood|fidelity|schwab|etrade|trading|инвестиц|брокер|" +
            "authenticator|password|парол|1password|bitwarden|lastpass|keepass|dashlane|proton\\.?pass|samsungpass|samsung pass|" +
            "permissioncontroller|packageinstaller|gosuslugi|госуслуг",
        i
    )

    fun offLimits(packageName: String, appName: String): Boolean =
        offLimits.containsMatchIn(packageName) || offLimits.containsMatchIn(appName)

    /** A bank opened in the browser is still a bank: the address bar says so. */
    fun offLimits(screen: PilotScreen): Boolean = offLimits(screen.packageName, screen.appName) ||
        screen.elements.any { it.kind == PilotElement.Kind.FIELD && address.containsMatchIn(it.codeName) && offLimits.containsMatchIn(it.label) }

    private val address = Regex("url|location_bar|omnibox|address", i)
}
