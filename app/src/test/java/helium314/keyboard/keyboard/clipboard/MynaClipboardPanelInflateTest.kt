// SPDX-License-Identifier: GPL-3.0-only
package helium314.keyboard.keyboard.clipboard

import android.os.Looper
import android.view.ContextThemeWrapper
import android.view.LayoutInflater
import android.view.View
import com.aniket.voicebubble.VaultIndex
import com.aniket.voicebubble.VaultIndex.Kind
import helium314.keyboard.ShadowInputMethodManager2
import helium314.keyboard.ShadowInputMethodService
import helium314.keyboard.ShadowLocaleManagerCompat
import helium314.keyboard.latin.LatinIME
import helium314.keyboard.latin.R
import helium314.keyboard.latin.ShadowFacilitator2
import helium314.keyboard.latin.ShadowHandler
import helium314.keyboard.latin.ShadowKeyboardSwitcher
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import kotlin.test.Test
import kotlin.test.assertTrue
import kotlin.test.fail

/**
 * Myna vault: the real clipboard panel layout (clipboard_history_view.xml) inflated in the keyboard's own theme, with
 * the keyboard's settings loaded (as InputLogicTest sets the keyboard up): the Vault page is a [MynaVaultPage] in the
 * pager, and filled from a fake index it lays out inside the page's area.
 */
@RunWith(RobolectricTestRunner::class)
@Config(qualifiers = "w411dp-h891dp-mdpi", shadows = [
    ShadowLocaleManagerCompat::class,
    ShadowInputMethodManager2::class,
    ShadowInputMethodService::class,
    ShadowKeyboardSwitcher::class,
    ShadowHandler::class,
    ShadowFacilitator2::class,
])
class MynaClipboardPanelInflateTest {
    private val latinIME = Robolectric.setupService(LatinIME::class.java)

    @Test fun panelInflatesWithTheVaultPage() {
        val panel = try {
            LayoutInflater.from(ContextThemeWrapper(latinIME, R.style.KeyboardTheme_LXX_Base))
                .inflate(R.layout.clipboard_history_view, null)
        } catch (e: Throwable) {
            var root: Throwable = e
            while (root.cause != null && root.cause !== root) root = root.cause!!
            fail("clipboard_history_view.xml does not inflate here: $root at ${root.stackTrace.take(6).joinToString(" < ")}")
        }
        val page = panel.findViewById<View>(R.id.clipboard_vault_page)
        assertTrue(page is MynaVaultPage, "the Vault page is ${page?.javaClass}")
        page.attach(MynaVaultAdapter({ _, _ -> }, { _, _ -> }, { _, _ -> }, { _, _ -> }, { _, _, _ -> }))
        page.show(listOf(VaultIndex.Item("aa01", Kind.TEXT, "UPI id"), VaultIndex.Item("dd01", Kind.SECRET, "Gmail", "a@b.c")),
            mapOf("aa01" to "kabir@okbank"), null)
        page.measure(View.MeasureSpec.makeMeasureSpec(411, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(242, View.MeasureSpec.EXACTLY))
        page.layout(0, 0, 411, 242)
        shadowOf(Looper.getMainLooper()).idle()
        page.layout(0, 0, 411, 242)
        assertTrue(page.list.childCount >= 4, "rows laid out: ${page.list.childCount}") // 2 headers, 2 rows, the hint
        for (i in 0 until page.list.childCount) {
            val c = page.list.getChildAt(i)
            assertTrue(c.right <= page.list.width && c.left >= 0, "row $i sticks out: ${c.left}..${c.right} of ${page.list.width}")
        }
    }
}
