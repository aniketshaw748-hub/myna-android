// SPDX-License-Identifier: GPL-3.0-only
package helium314.keyboard.keyboard.emoji

import android.text.InputType

/**
 * Myna: the one place that decides whether the GIF feature may show and whether a network request may be made.
 * Pure Kotlin, unit tested ([MynaGifGateTest]); every request in [MynaGifClient] passes through [mayRequest].
 *
 * The privacy design (binding, see `design/gboard-parity/research/gif-services.md`):
 * - the whole feature is off by default ("GIFs and memes (uses the internet)");
 * - nothing typed into an app is ever sent: the only text that reaches the GIF service is what the user types into
 *   the GIF search field and submits, or the one keyword on a GIF chip the user taps;
 * - no request is made until the user opens the GIF tab, submits a GIF search, taps a GIF chip or a category, scrolls
 *   for more, or picks a GIF ([Cause]); typing, suggestion updates and anything in the background are never a cause;
 * - never in incognito, password, email, URL, number, phone or date fields.
 */
object MynaGifGate {
    /**
     * Why a request would be made. Only the user's own taps in the GIF page are causes that allow one. Every cause the
     * code uses today is a tap ([byUser] true), so this check refuses nothing by itself: the real protection is that
     * the Meme Finder ([MynaMemeFinderView]) exists only after a tap; the one non-tap cause, LIVE_SUGGESTION, needs its own switch. It stays as a guard for future callers.
     */
    enum class Cause(val byUser: Boolean) {
        OPENED_GIF_TAB(true),
        SUBMITTED_SEARCH(true),
        TAPPED_GIF_CHIP(true),
        TAPPED_CATEGORY(true),
        SCROLLED_FOR_MORE(true),
        PICKED_GIF(true),
        /** Preview pictures for results the user's tap brought up. */
        SHOWING_RESULTS(true),
        /**
         * Myna (2.6.0): the strip's LIVE meme suggestion ("Suggest new memes while I type", off by default): not a tap,
         * so it is allowed only with that switch on ([mayRequest]'s liveOn), once a sentence after a pause, and only
         * with the derived search words (MynaMemeStrip).
         */
        LIVE_SUGGESTION(false),
        TYPING(false),
        SUGGESTION_UPDATE(false),
        BACKGROUND(false),
    }

    /** A text field where GIFs may be offered: plain text, not incognito, not a password, email, URL or number. */
    fun fieldAllows(inputType: Int, isPasswordField: Boolean, incognito: Boolean): Boolean {
        if (incognito || isPasswordField) return false
        if ((inputType and InputType.TYPE_MASK_CLASS) != InputType.TYPE_CLASS_TEXT) return false
        return when (inputType and InputType.TYPE_MASK_VARIATION) {
            InputType.TYPE_TEXT_VARIATION_EMAIL_ADDRESS, InputType.TYPE_TEXT_VARIATION_WEB_EMAIL_ADDRESS,
            InputType.TYPE_TEXT_VARIATION_URI, InputType.TYPE_TEXT_VARIATION_PASSWORD,
            InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD, InputType.TYPE_TEXT_VARIATION_WEB_PASSWORD -> false
            else -> true
        }
    }

    /** The GIF tab (and the Emoji | GIFs switch) shows: the feature is on and the field allows it. */
    fun showTab(enabled: Boolean, fieldAllowed: Boolean) = enabled && fieldAllowed

    /**
     * A network request may be made: the feature is on, a key is built in, the field allows it, and the user caused
     * it ([Cause.byUser]). Without a key the page explains instead of asking anything.
     */
    @JvmOverloads
    fun mayRequest(enabled: Boolean, hasKey: Boolean, fieldAllowed: Boolean, cause: Cause, liveOn: Boolean = false): Boolean =
        enabled && hasKey && fieldAllowed && (cause.byUser || (cause == Cause.LIVE_SUGGESTION && liveOn))

    /**
     * The GIF chip may show in the strip (no request is made by showing it): not without a key (its tap would only
     * open "needs a key"). It is computed with the emoji suggestion, so it shows only with "Emoji suggestions" on.
     */
    fun mayOfferChip(enabled: Boolean, hasKey: Boolean, fieldAllowed: Boolean, keyword: String?): Boolean =
        enabled && hasKey && fieldAllowed && !keyword.isNullOrBlank()
}
