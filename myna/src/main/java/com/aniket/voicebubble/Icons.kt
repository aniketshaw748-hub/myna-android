// SPDX-License-Identifier: GPL-3.0-only
package com.aniket.voicebubble

import android.content.Context
import android.graphics.Color
import android.graphics.drawable.Drawable
import android.view.ContextThemeWrapper

/**
 * Myna's own icons (`res/drawable/ic_myna_*`, direction A "Ink and melon": solid ink glyphs with one melon detail,
 * the vault kinds too: a key with a melon bow, a photo with a melon sun, a page with a melon corner, lines with a melon
 * cursor). Their colours come from theme attributes, one overlay per look (`values/themes_myna_icons.xml`; every pair
 * checked: ink 4.5:1, the detail 3:1 on each surface, `design/gboard-parity/icons/picked/CONTRAST.md`).
 * Never tint them: a colour filter paints both parts one colour and the melon detail is lost.
 */
object Icons {
    enum class Look(val style: Int) {
        OAT(R.style.ThemeOverlay_Myna_Icons_Oat), NIGHT(R.style.ThemeOverlay_Myna_Icons_Night),
        MELON(R.style.ThemeOverlay_Myna_Icons_Melon), APP_LIGHT(R.style.ThemeOverlay_Myna_Icons_AppLight),
        APP_DARK(R.style.ThemeOverlay_Myna_Icons_AppDark)
    }

    /** The app's own screens, in the look they are in. */
    fun app() = if (Brand.dark) Look.APP_DARK else Look.APP_LIGHT

    /** A keyboard theme's look from its ground: dark grounds the night set, a melon ground the melon set, else oat. */
    fun forGround(ground: Int): Look = when {
        Color.alpha(ground) == 255 && Math.abs(Color.luminance(ground) - Color.luminance(Brand.MELON)) < 0.06f &&
            Color.red(ground) > Color.blue(ground) + 60 -> Look.MELON
        Color.luminance(ground) < 0.3f -> Look.NIGHT
        else -> Look.OAT
    }

    /** Icon [res] coloured for [look]. A new drawable each call (safe to set bounds on). */
    fun get(c: Context, res: Int, look: Look = app()): Drawable =
        ContextThemeWrapper(c, look.style).getDrawable(res)!!.mutate()

    /** The vault kinds' tiled icons. */
    fun kind(k: VaultIndex.Kind) = when (k) {
        VaultIndex.Kind.SECRET -> R.drawable.ic_myna_key
        VaultIndex.Kind.IMAGE -> R.drawable.ic_myna_picture
        VaultIndex.Kind.FILE -> R.drawable.ic_myna_file
        VaultIndex.Kind.TEXT -> R.drawable.ic_myna_text
    }

    /** A category's glyph. */
    fun category(c: VaultCategory) = when (c) {
        VaultCategory.IDS -> R.drawable.ic_myna_id_card
        VaultCategory.EDUCATION -> R.drawable.ic_myna_education
        VaultCategory.MONEY -> R.drawable.ic_myna_money
        VaultCategory.HEALTH -> R.drawable.ic_myna_health
        VaultCategory.VEHICLE -> R.drawable.ic_myna_vehicle
        VaultCategory.WORK -> R.drawable.ic_myna_work
        VaultCategory.OTHER -> R.drawable.ic_myna_other
    }

    /** A file type's glyph for a document row without a picture. */
    fun fileType(mime: String) = when {
        mime == "application/pdf" -> R.drawable.ic_myna_file_pdf
        mime.startsWith("image/") -> R.drawable.ic_myna_file_image
        mime == "text/plain" -> R.drawable.ic_myna_text
        else -> R.drawable.ic_myna_file_doc
    }
}
