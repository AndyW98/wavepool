package app.stillwater.ai.phone

/**
 * #88: the sensitive-action taxonomy of the policy review (`docs/developer/phone-control-policy.md` §4). An act in any
 * of these categories always asks the owner, every time: never "Always allow", never auto-approved by a sandbox.
 */
enum class SensitiveCategory(val label: String) {
    MESSAGES("Sending a message or email"),
    CALLS("Making a phone call"),
    PAYMENTS("Buying or paying for something"),
    DELETING("Deleting something"),
    ACCOUNT("Changing an account, password or security setting"),
    INSTALLING("Installing or uninstalling an app"),
    SETTINGS("Changing a system setting"),
    PERMISSIONS("Granting a permission"),
    SHARING("Sharing something outside this phone"),
    OUTWARD("Something that may not be undoable, such as posting, submitting or accepting"),

    /** Nothing says what the act does (no label on the target, for example): ask, don't guess. */
    UNSURE("Wave Pool can't tell what this does"),
}

/** What a screen act does to its target. */
enum class PhoneOp { TAP, TYPE, SCROLL, BACK, HOME, RECENTS }

/**
 * #88: classifies phone acts into [SensitiveCategory]s. Pure, so every rule is tested.
 *
 * Two kinds of signal:
 * - **Reliable**: intents Wave Pool builds itself ([forIntent]). It chose the action, the data and the package.
 * - **Heuristic**: everything read from the screen ([forScreen]): the package, the target's label and id, and words,
 *   amounts and password fields anywhere on the screen. These can be wrong or planted (prompt injection through the
 *   screen), so they only ever **add** categories: the result is the union of every signal that fires, and no signal
 *   removes one. A tap with nothing to go on is [SensitiveCategory.UNSURE].
 *
 * The keyword lists are English only; another language's labels mostly fall through to "no category" for labelled
 * buttons. Taps and typing ask every time anyway (see `PhoneActActions`), so a miss loses the category's wording on
 * the card, not the confirmation.
 */
object PhoneSensitivity {
    /** Keywords on the target (its label or view id), per category. Whole words, case-insensitive. */
    private val TARGET_WORDS: Map<SensitiveCategory, List<String>> = mapOf(
        SensitiveCategory.MESSAGES to listOf("send", "reply", "reply all", "forward", "post", "tweet", "publish", "comment"),
        SensitiveCategory.CALLS to listOf("call", "dial", "video call", "voice call", "answer", "call back"),
        SensitiveCategory.PAYMENTS to listOf(
            "buy", "pay", "purchase", "checkout", "check out", "place order", "order now", "subscribe", "donate", "tip",
            "transfer", "send money", "confirm payment", "pay now", "book now", "top up", "upgrade",
        ),
        SensitiveCategory.DELETING to listOf(
            "delete", "remove", "clear", "erase", "reset", "empty trash", "discard", "wipe", "format", "trash", "archive",
        ),
        SensitiveCategory.ACCOUNT to listOf(
            "password", "sign in", "sign out", "log in", "log out", "login", "logout", "signin", "signout", "verify",
            "verification", "2fa", "two factor", "security", "recovery", "passkey", "change email", "delete account",
        ),
        SensitiveCategory.INSTALLING to listOf("install", "uninstall", "update app"),
        SensitiveCategory.SETTINGS to listOf("turn off", "turn on", "airplane mode", "factory"),
        SensitiveCategory.PERMISSIONS to listOf(
            "allow", "grant", "while using the app", "only this time", "permit", "authorize", "authorise",
        ),
        SensitiveCategory.SHARING to listOf("share", "upload", "attach", "copy link", "export", "invite", "send file"),
        SensitiveCategory.OUTWARD to listOf(
            "submit", "confirm", "accept", "agree", "i agree", "join", "leave", "rsvp", "follow", "unfollow", "block",
            "report", "apply", "sign", "save changes",
        ),
    )

    /** Phrases anywhere on the screen that make a tap there sensitive. */
    private val SCREEN_PHRASES: Map<SensitiveCategory, Regex> = mapOf(
        SensitiveCategory.DELETING to Regex("(?i)\\b(can ?not|can't|cannot|won't be able to) be (undone|recovered|restored)|\\bpermanently\\b"),
        SensitiveCategory.PERMISSIONS to Regex("(?i)\\ballow\\b.{1,60}\\bto (access|use|record|take|make|send|read)\\b"),
        SensitiveCategory.PAYMENTS to Regex("(?i)\\b(order total|total due|amount due|card ending|payment method|subtotal)\\b"),
    )

    /** An amount of money: a currency symbol or code next to digits. */
    private val MONEY = Regex("(?i)([$€£¥₹₩₽₺₪]\\s?\\d)|(\\d[\\d.,]*\\s?(usd|eur|gbp|jpy|inr|chf|cad|aud)\\b)|\\b(usd|eur|gbp)\\s?\\d")

    /** Package names (exact, or a prefix ending in `.`) whose screens are sensitive in themselves. */
    private val PACKAGES: Map<String, SensitiveCategory> = buildMap {
        listOf(
            "com.google.android.apps.messaging", "com.android.mms", "com.samsung.android.messaging", "com.whatsapp",
            "com.whatsapp.w4b", "org.telegram.messenger", "org.thoughtcrime.securesms", "com.facebook.orca",
            "com.discord", "com.Slack", "com.slack", "com.microsoft.teams", "com.snapchat.android", "com.viber.voip",
            "jp.naver.line.android", "com.tencent.mm", "com.google.android.gm", "com.microsoft.office.outlook",
            "ch.protonmail.android", "com.yahoo.mobile.client.android.mail", "com.fsck.k9", "com.samsung.android.email.provider",
            "com.twitter.android", "com.instagram.android", "com.facebook.katana", "com.linkedin.android", "com.reddit.frontpage",
        ).forEach { put(it, SensitiveCategory.MESSAGES) }
        listOf(
            "com.google.android.dialer", "com.android.dialer", "com.samsung.android.dialer", "com.android.server.telecom",
            "com.android.incallui", "com.samsung.android.incallui",
        ).forEach { put(it, SensitiveCategory.CALLS) }
        listOf("com.android.vending", "com.google.android.packageinstaller", "com.android.packageinstaller", "com.sec.android.app.samsungapps", "com.amazon.venezia", "org.fdroid.fdroid")
            .forEach { put(it, SensitiveCategory.INSTALLING) }
        listOf("com.android.settings", "com.samsung.android.settings.", "com.miui.securitycenter", "com.coloros.", "com.oplus.")
            .forEach { put(it, SensitiveCategory.SETTINGS) }
        listOf("com.google.android.permissioncontroller", "com.android.permissioncontroller")
            .forEach { put(it, SensitiveCategory.PERMISSIONS) }
        listOf("com.amazon.mShop.android.shopping", "com.ebay.mobile", "com.alibaba.aliexpresshd", "com.einnovation.temu", "com.shein.")
            .forEach { put(it, SensitiveCategory.PAYMENTS) }
        listOf("com.google.android.gms", "com.google.android.apps.accounts").forEach { put(it, SensitiveCategory.ACCOUNT) }
    }

    /** The category a package's screens fall in, or null. Names containing "settings" count as settings screens. */
    fun packageCategory(packageName: String): SensitiveCategory? {
        PACKAGES[packageName]?.let { return it }
        PACKAGES.entries.firstOrNull { (key, _) -> key.endsWith('.') && packageName.startsWith(key) }?.let { return it.value }
        val lower = packageName.lowercase()
        return when {
            "settings" in lower -> SensitiveCategory.SETTINGS
            "packageinstaller" in lower -> SensitiveCategory.INSTALLING
            "permissioncontroller" in lower -> SensitiveCategory.PERMISSIONS
            else -> null
        }
    }

    /**
     * The categories of [op] on [target] (null for an act without one) in [packageName], with [screen] the other
     * listed nodes of the same read. Every signal can only add.
     */
    fun forScreen(op: PhoneOp, packageName: String, target: ScreenNode?, screen: List<ScreenNode>): Set<SensitiveCategory> {
        val found = linkedSetOf<SensitiveCategory>()
        when (op) {
            PhoneOp.HOME, PhoneOp.RECENTS -> return found
            PhoneOp.SCROLL, PhoneOp.BACK -> {
                // Navigation: only what the package and secret fields say.
                packageCategory(packageName)?.let(found::add)
                if (screen.any { ScreenOutline.redaction(it) != null }) found += SensitiveCategory.ACCOUNT
                return found
            }
            PhoneOp.TAP, PhoneOp.TYPE -> Unit
        }
        packageCategory(packageName)?.let(found::add)
        if (target != null) {
            if (ScreenOutline.redaction(target) != null) found += SensitiveCategory.ACCOUNT
            val label = labelOf(target)
            if (op == PhoneOp.TAP) {
                found += targetCategories(label)
                found += targetCategories(idWords(target.viewId))
                if (label.isBlank()) found += SensitiveCategory.UNSURE
            }
        } else {
            found += SensitiveCategory.UNSURE
        }
        if (screen.any { ScreenOutline.redaction(it) != null }) found += SensitiveCategory.ACCOUNT
        if (op == PhoneOp.TAP) {
            val texts = screen.flatMap { listOfNotNull(it.text, it.contentDescription, it.hint) }.joinToString("\n")
            SCREEN_PHRASES.forEach { (category, pattern) -> if (pattern.containsMatchIn(texts)) found += category }
            if (MONEY.containsMatchIn(texts)) found += SensitiveCategory.PAYMENTS
        }
        return found
    }

    /** Categories from a target's words; empty when none match. */
    fun targetCategories(label: String): Set<SensitiveCategory> {
        val words = normalise(label)
        if (words.isBlank()) return emptySet()
        return TARGET_WORDS.filterValues { list -> list.any { Regex("\\b${Regex.escape(it)}\\b").containsMatchIn(words) } }.keys
    }

    /**
     * The label a target is known by: its text (never a hidden field's), else its description, else its hint, else
     * the text of the nodes inside it (a row whose text is in its children). At most 80 characters.
     */
    fun labelOf(node: ScreenNode): String {
        if (ScreenOutline.redaction(node) != null) return node.hint?.trim().orEmpty().take(80)
        val own = listOfNotNull(node.text, node.contentDescription, node.hint).map { it.trim() }.firstOrNull { it.isNotEmpty() }
        if (own != null) return oneLine(own).take(80)
        val inner = mutableListOf<String>()
        fun walk(n: ScreenNode) {
            if (inner.sumOf { it.length } > 80 || !n.visible) return
            if (ScreenOutline.redaction(n) == null) {
                listOfNotNull(n.text, n.contentDescription).map { it.trim() }.firstOrNull { it.isNotEmpty() }?.let { inner += oneLine(it) }
            }
            n.children.forEach(::walk)
        }
        node.children.forEach(::walk)
        return inner.joinToString(" ").take(80)
    }

    /**
     * #88: categories of an intent Wave Pool builds itself. Reliable: the intent's action and data are Wave Pool's own
     * choice. Opening an app adds its package's category.
     */
    fun forIntent(intent: PhoneIntent): Set<SensitiveCategory> = when (intent) {
        is PhoneIntent.Web -> emptySet()
        is PhoneIntent.Dial -> setOf(SensitiveCategory.CALLS)
        is PhoneIntent.Compose -> setOf(SensitiveCategory.MESSAGES)
        is PhoneIntent.Store -> setOf(SensitiveCategory.INSTALLING)
        is PhoneIntent.Launch -> setOfNotNull(packageCategory(intent.packageName))
    }

    private fun idWords(viewId: String?): String =
        viewId?.substringAfter(":id/").orEmpty().replace(Regex("([a-z])([A-Z])"), "$1 $2").replace(Regex("[^A-Za-z0-9]+"), " ")
            // Common id abbreviations.
            .replace(Regex("(?i)\\b(btn|button|iv|tv|img|icon|ic|action|fab)\\b"), " ")

    private fun normalise(text: String) = text.lowercase().replace(Regex("[^a-z0-9 ]+"), " ").replace(Regex("\\s+"), " ").trim()

    private fun oneLine(text: String) = text.replace(Regex("\\s+"), " ").trim()
}

/**
 * #87: an intent Wave Pool builds itself to open something, classified reliably by [PhoneSensitivity.forIntent]. The
 * Android side turns it into a real `Intent`; nothing else may be launched.
 */
sealed interface PhoneIntent {
    /** Short words for the confirmation card, e.g. "Open example.com/page". */
    val summary: String

    /** An app's launcher entry (`PackageManager.getLaunchIntentForPackage`). */
    data class Launch(val packageName: String, val label: String) : PhoneIntent {
        override val summary get() = "Open $label"
    }

    /** `ACTION_VIEW` of an http(s) page, in whatever app handles it. */
    data class Web(val url: String) : PhoneIntent {
        override val summary get() = "Open the link $url"
    }

    /** `ACTION_DIAL`: the dialer with [number] filled in. It never places the call. */
    data class Dial(val number: String) : PhoneIntent {
        override val summary get() = "Open the dialer with $number (you place the call)"
    }

    /** `ACTION_SENDTO` of a `mailto:`, `sms:` or `smsto:` link: a draft to [address], not sent. */
    data class Compose(val uri: String, val address: String, val email: Boolean) : PhoneIntent {
        override val summary get() = if (email) "Start an email to $address (not sent)" else "Start a text message to $address (not sent)"
    }

    /** `ACTION_VIEW` of an app store listing (`market:` or play.google.com/store). */
    data class Store(val uri: String) : PhoneIntent {
        override val summary get() = "Open the app store at $uri"
    }

    companion object {
        /**
         * The intent for a link the model asked to open, or why it can't be opened. Only http(s), `tel:`, `mailto:`,
         * `sms:`/`smsto:` and `market:` links; never `intent:`, `file:`, `content:` or APK downloads.
         */
        fun forLink(link: String): Result<PhoneIntent> {
            val trimmed = link.trim()
            val scheme = trimmed.substringBefore(':', "").lowercase()
            val rest = trimmed.substringAfter(':', "")
            fun fail(reason: String) = Result.failure<PhoneIntent>(IllegalArgumentException(reason))
            if (trimmed.isEmpty() || trimmed.length > 2_000 || trimmed.any { it.isWhitespace() || it.isISOControl() }) {
                return fail("that isn't a link")
            }
            return when (scheme) {
                "http", "https" -> {
                    val uri = runCatching { java.net.URI(trimmed) }.getOrNull()
                    val host = uri?.host?.lowercase() ?: return fail("that link has no host")
                    val path = uri.path.orEmpty().lowercase()
                    when {
                        path.endsWith(".apk") || path.endsWith(".apks") || path.endsWith(".xapk") ->
                            fail("phone control never opens app downloads")
                        host == "play.google.com" && path.startsWith("/store") -> Result.success(Store(trimmed))
                        else -> Result.success(Web(trimmed))
                    }
                }
                "tel" -> {
                    val number = rest.substringBefore('?')
                    if (number.isNotEmpty() && number.all { it.isDigit() || it in "+-(). #*" || it == '%' }) Result.success(Dial(number))
                    else fail("that phone number isn't valid")
                }
                "mailto", "sms", "smsto" -> {
                    val address = rest.substringBefore('?')
                    if (address.isBlank()) fail("that link has no address")
                    else Result.success(Compose(trimmed, address, email = scheme == "mailto"))
                }
                "market" -> Result.success(Store(trimmed))
                else -> fail("only web, tel:, mailto:, sms: and app store links can be opened")
            }
        }
    }
}
