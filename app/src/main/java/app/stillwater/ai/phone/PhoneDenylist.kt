package app.stillwater.ai.phone

/**
 * #86/#88: apps phone control never reads (and #87 never acts in): banking and payment apps and wallets, password
 * managers and authenticator apps (policy review, `docs/developer/phone-control-policy.md` §5.11). Matched by package
 * name, exactly or as a prefix ending in `.`; best effort, it can't be complete. #87 adds the "read but don't act"
 * set (system Settings, permission controller, package installer, Play Store) on top; Wave Pool itself is refused
 * separately in [PhoneReadScreenAction].
 */
object PhoneDenylist {
    /** Why an app is on the list, as the refusal names it. */
    enum class Category(val label: String) {
        FINANCE("a banking, payment or wallet app"),
        PASSWORDS("a password manager"),
        AUTHENTICATOR("an authenticator app"),
    }

    /** Package names (exact) or prefixes (ending in `.`), by category. Kept short and documented in the user guide. */
    val PACKAGES: Map<String, Category> = buildMap {
        listOf(
            // Wallets and payments
            "com.google.android.apps.walletnfcrel", "com.google.android.apps.nbu.paisa.user", "com.paypal.", "com.venmo",
            "com.squareup.cash", "com.samsung.android.spay", "com.samsung.android.samsungpay.", "com.revolut.",
            "com.transferwise.", "com.wise.", "com.coinbase.", "com.binance.", "com.klarna.", "net.one97.paytm",
            "com.phonepe.app",
            // Banks (a few large ones; the owner's bank may need adding by package)
            "com.chase.", "com.wellsfargo.", "com.infonow.bofa", "com.bankofamerica.", "com.citi.", "com.usaa.",
            "com.capitalone.", "com.americanexpress.", "com.barclays.", "uk.co.hsbc.", "com.hsbc.", "com.monzo.", "com.starlingbank.",
            "de.number26.", "com.n26.", "nl.ing.", "de.dkb.", "de.comdirect.", "com.bunq.",
        ).forEach { put(it, Category.FINANCE) }
        listOf(
            "com.x8bit.bitwarden", "com.onepassword.", "com.agilebits.", "com.lastpass.", "com.dashlane",
            "com.keepassdroid", "com.kunzisoft.keepass.", "keepass2android.", "com.callpod.android_apps.keeper",
            "io.enpass.", "proton.android.pass",
        ).forEach { put(it, Category.PASSWORDS) }
        listOf(
            "com.google.android.apps.authenticator2", "com.azure.authenticator", "com.authy.authy", "com.twilio.authy",
            "org.fedorahosted.freeotp", "org.liberty.android.freeotpplus", "com.beemdevelopment.aegis", "com.yubico.yubioath",
            "com.duosecurity.duomobile", "com.okta.android.auth", "com.lastpass.authenticator",
        ).forEach { put(it, Category.AUTHENTICATOR) }
    }

    /** The category [packageName] is denied under, or null when phone control may read it. */
    fun categoryOf(packageName: String): Category? {
        PACKAGES[packageName]?.let { return it }
        return PACKAGES.entries.firstOrNull { (key, _) -> key.endsWith('.') && packageName.startsWith(key) }?.value
    }

    /**
     * #87: apps phone control may read but never act in (policy review §5.11): system Settings, the permission
     * controller, the package installer, app stores and the system UI (notification shade, quick settings). Exact
     * names or prefixes ending in `.`.
     */
    val READ_ONLY: Set<String> = setOf(
        "com.android.settings", "com.samsung.android.settings.", "com.google.android.permissioncontroller",
        "com.android.permissioncontroller", "com.google.android.packageinstaller", "com.android.packageinstaller",
        "com.android.vending", "com.sec.android.app.samsungapps", "com.amazon.venezia", "org.fdroid.fdroid",
        "com.android.systemui", "com.android.settings.intelligence", "com.google.android.gms",
    )

    /** Whether phone control may act (tap, type, scroll, Back) in [packageName]: not denied and not [READ_ONLY]. */
    fun actRefusal(packageName: String): String? {
        categoryOf(packageName)?.let { return it.label }
        val readOnly = packageName in READ_ONLY || READ_ONLY.any { it.endsWith('.') && packageName.startsWith(it) }
        return if (readOnly) "a system app (Settings, permissions, app installs or the notification shade)" else null
    }
}
