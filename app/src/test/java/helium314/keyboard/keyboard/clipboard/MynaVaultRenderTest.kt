// SPDX-License-Identifier: GPL-3.0-only
package helium314.keyboard.keyboard.clipboard

import android.app.Activity
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.os.Looper
import android.view.View
import android.widget.FrameLayout
import androidx.core.graphics.ColorUtils
import com.aniket.voicebubble.Brand
import com.aniket.voicebubble.VaultIndex
import com.aniket.voicebubble.VaultIndex.Kind
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File
import kotlin.test.Test
import kotlin.test.assertTrue

/**
 * Myna vault: the real B2 Vault page views drawn off-device (Robolectric's native graphics) in the three Myna looks,
 * to `app/build/vault-renders/`, for comparing with the design renders (`design/.../vault-redesign/png/B2-*.png`).
 * Also checks the looks' text colours against their grounds (4.5:1).
 */
@RunWith(RobolectricTestRunner::class)
@Config(qualifiers = "w411dp-h891dp-xxhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class MynaVaultRenderTest {
    private val activity: Activity = Robolectric.buildActivity(Activity::class.java).setup().get()

    // the keyboard themes' colours (KeyboardTheme: myna, myna_night, myna_melon)
    private val looks = mapOf(
        "myna" to listOf(Color.rgb(238, 232, 220), Color.parseColor("#FFFEFB"), Color.parseColor("#E0D7C6"), Brand.INK),
        "myna_night" to listOf(Color.parseColor("#1E1A17"), Color.parseColor("#3A322D"), Color.parseColor("#4A403A"), Brand.OAT),
        "myna_melon" to listOf(Brand.MELON, Brand.OAT, Color.parseColor("#F5B8A4"), Brand.INK),
    )

    private fun item(id: String, kind: Kind, label: String, user: String = "", size: Long = 0, mime: String = "") =
        VaultIndex.Item(id, kind, label, user, mime, size)

    private val full = listOf(
        item("aa01", Kind.TEXT, "UPI id"), item("aa02", Kind.TEXT, "Home address"), item("aa03", Kind.TEXT, "Email sign-off"),
        item("bb01", Kind.IMAGE, "Aadhaar card"), item("bb02", Kind.IMAGE, "UPI QR"), item("bb03", Kind.IMAGE, "PAN card"),
        item("bb04", Kind.IMAGE, "Monday meme"),
        item("cc01", Kind.FILE, "Resume.pdf", size = 212 * 1024, mime = "application/pdf"),
        item("cc02", Kind.FILE, "Fee receipt.pdf", size = 88 * 1024, mime = "application/pdf"),
        item("dd01", Kind.SECRET, "College ERP", "21ABC007"), item("dd02", Kind.SECRET, "Gmail", "rohan.mehta@example.com"),
        item("dd03", Kind.SECRET, "HDFC NetBanking", "4021 7788"), item("dd04", Kind.SECRET, "Wi-Fi home"),
    )
    private val texts = mapOf("aa01" to "kabir@okbank", "aa02" to "Flat no. 3B, Sunrise Apartments, 14 Station Road, Pune 411001",
        "aa03" to "Thanks and regards, Rohan Mehta")

    private fun render(name: String, look: String, items: List<VaultIndex.Item>, passwordBox: Boolean, asking: String? = null, top: Int = -1) {
        val (fill, key, fn, ink) = looks.getValue(look)
        val d = activity.resources.displayMetrics.density
        val w = (411 * d).toInt(); val h = (242 * d).toInt()
        val host = FrameLayout(activity)
        activity.setContentView(host)
        val page = MynaVaultPage(activity)
        host.addView(page, FrameLayout.LayoutParams(w, h))
        page.attach(MynaVaultAdapter({ _, _ -> }, { _, _ -> }, { _, _ -> }, { _, _ -> }, { _, _, _ -> }))
        page.setPalette(MynaVaultPage.Palette.of(fill, key, fn, ink, passwordBox))
        page.show(items, texts, asking)
        repeat(3) {
            page.measure(View.MeasureSpec.makeMeasureSpec(w, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(h, View.MeasureSpec.EXACTLY))
            page.layout(0, 0, w, h)
            shadowOf(Looper.getMainLooper()).idle()
            if (it == 0 && top >= 0) page.scrollTo(top)
        }
        val bitmap = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)
        canvas.drawColor(fill)
        page.draw(canvas)
        val dir = File("build/vault-renders").apply { mkdirs() }
        File(dir, "$name-$look.png").outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }

    @Test fun drawTheStates() {
        for (look in looks.keys) {
            render("a-chat", look, full, passwordBox = false)
            render("b-password", look, full, passwordBox = true)
            render("c-empty", look, emptyList(), passwordBox = false)
            val e = MynaVaultSections.build(full, false, "dd02")
            render("d-question", look, full, passwordBox = false, asking = "dd02",
                top = e.indexOfFirst { it is MynaVaultSections.Entry.Header && it.kind == Kind.SECRET })
            render("g-one", look, full.take(1), passwordBox = false)
        }
        assertTrue(File("build/vault-renders/a-chat-myna.png").length() > 1000)
    }

    private fun contrast(a: Int, b: Int) = ColorUtils.calculateContrast(a, b)

    @Test fun textColoursReadOnTheirGroundsInEveryLook() {
        for ((look, c) in looks) {
            val p = MynaVaultPage.Palette.of(c[0], c[1], c[2], c[3], false)
            assertTrue(contrast(p.ink, p.bg) >= 4.5, "$look: headers ${contrast(p.ink, p.bg)}")
            assertTrue(contrast(p.ink, p.card) >= 4.5, "$look: rows")
            assertTrue(contrast(p.muted, p.card) >= 4.5, "$look: quiet labels ${contrast(p.muted, p.card)}")
            assertTrue(contrast(p.ink, p.fn) >= 4.5, "$look: User / Password ${contrast(p.ink, p.fn)}")
            assertTrue(contrast(p.card, p.ink) >= 4.5, "$look: badges, the strong Password")
            assertTrue(contrast(p.onPrimary, p.primary) >= 4.5, "$look: Add to vault ${contrast(p.onPrimary, p.primary)}")
        }
    }
}
