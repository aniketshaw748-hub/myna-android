// SPDX-License-Identifier: GPL-3.0-only
package com.aniket.voicebubble

/**
 * UPI and banking apps refuse to work while any accessibility service is on. When one of them
 * opens, Myna switches itself off (if the setting is on); the volume-key shortcut turns it back on.
 */
object PaymentApps {
    private val KNOWN = setOf(
        "money.super.payments",                       // super.money
        "com.phonepe.app",
        "com.google.android.apps.nbu.paisa.user",     // Google Pay
        "net.one97.paytm",
        "in.org.npci.upiapp",                         // BHIM
        "com.dreamplug.androidapp",                   // CRED
        "com.mobikwik_new",
        "com.freecharge.android",
        "com.sbi.lotusintouch",                       // YONO SBI
        "com.snapwork.hdfc",
        "com.csam.icici.bank.imobile",
        "com.axis.mobile",
        "com.msf.kbank.mobile",                       // Kotak
        "com.fss.pnbpsp",
        "com.bankofbaroda.mconnect",
    )

    /** True when Android's volume-key accessibility shortcut is set to Myna (so it can be turned back on in a second). */
    fun shortcutReady(c: android.content.Context): Boolean {
        val target = android.provider.Settings.Secure.getString(c.contentResolver, "accessibility_shortcut_target_service") ?: return false
        return target.contains(c.packageName)
    }

    /** Opens Myna's own page in Accessibility settings (where the shortcut is switched on), or the list if this phone lacks it. */
    fun openShortcutSettings(c: android.content.Context) {
        val component = android.content.ComponentName(c, BubbleService::class.java).flattenToString()
        val details = android.content.Intent("android.settings.ACCESSIBILITY_DETAILS_SETTINGS")
            .putExtra(android.content.Intent.EXTRA_COMPONENT_NAME, component)
            .addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK)
        runCatching { c.startActivity(details) }.onFailure {
            c.startActivity(android.content.Intent(android.provider.Settings.ACTION_ACCESSIBILITY_SETTINGS).addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK))
        }
    }

    fun isPaymentApp(pkg: String?): Boolean {
        if (pkg.isNullOrEmpty()) return false
        return pkg in KNOWN || pkg.contains("upi", ignoreCase = true)
    }
}
