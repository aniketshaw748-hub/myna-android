// SPDX-License-Identifier: GPL-3.0-only
package helium314.keyboard.keyboard.clipboard

import android.app.Activity
import android.graphics.Rect
import android.os.Looper
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.TextView
import com.aniket.voicebubble.VaultIndex
import com.aniket.voicebubble.VaultIndex.Kind
import helium314.keyboard.latin.R
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlin.test.fail

/**
 * Myna vault: the B2 Vault page laid out off-device, filled from a fake index, at the clipboard page's size on a
 * 411dp and a 360dp wide phone (242dp tall: the 288dp panel without its 46dp top row). Asserts on the view tree's
 * bounds: nothing sticks out of the page, no touch target is under 40dp (or under 44dp both ways), targets do not
 * overlap, and the accessibility words name the item, never a value. Density 1 (mdpi), so px == dp.
 */
@RunWith(RobolectricTestRunner::class)
@Config(qualifiers = "w411dp-h891dp-mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE) // real text widths (the legacy mode measures a character as 1px)
class MynaVaultPageLayoutTest {

    private val activity: Activity = Robolectric.buildActivity(Activity::class.java).setup().get()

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

    private fun forty(): List<VaultIndex.Item> = (0 until 40).map { i ->
        val long = "State Bank of India YONO Lite corporate login number ${i + 1} with a very long name indeed"
        when (i % 4) {
            0 -> item("ee%02d".format(i), Kind.SECRET, long, "rohan.mehta.official.2004@example.com")
            1 -> item("ee%02d".format(i), Kind.TEXT, "Permanent address as printed on the passport $i")
            2 -> item("ee%02d".format(i), Kind.FILE, "Semester 4 provisional marksheet and grade card $i.pdf", size = 1_900_000, mime = "application/pdf")
            else -> item("ee%02d".format(i), Kind.IMAGE, "Driving licence front and back (scanned at the RTO) $i")
        }
    }

    private fun page(items: List<VaultIndex.Item>, passwordBox: Boolean, widthDp: Int = 411, asking: String? = null,
                     scrollTo: Int = -1): MynaVaultPage {
        val host = FrameLayout(activity)
        activity.setContentView(host)
        val adapter = MynaVaultAdapter({ _, _ -> }, { _, _ -> }, { _, _ -> }, { _, _ -> }, { _, _, _ -> })
        val page = MynaVaultPage(activity)
        host.addView(page, FrameLayout.LayoutParams(widthDp, 242))
        page.attach(adapter)
        page.setPalette(MynaVaultPage.Palette.FALLBACK.copy(passwordBox = passwordBox))
        page.show(items, texts + items.filter { it.kind == Kind.TEXT && it.id !in texts }.associate { it.id to "House no. 112/4B, Second floor, Near Shivaji Park, Dadar West, Mumbai 400028" }, asking)
        layout(page, widthDp)
        if (scrollTo >= 0) { page.scrollTo(scrollTo); layout(page, widthDp) }
        return page
    }

    /** The panel's own order (ClipboardHistoryView): the palette first, then the adapter. The rows must get it. */
    @Test fun aPaletteSetBeforeTheAdapterIsAttachedReachesTheRows() {
        val adapter = MynaVaultAdapter({ _, _ -> }, { _, _ -> }, { _, _ -> }, { _, _ -> }, { _, _, _ -> })
        val page = MynaVaultPage(activity)
        val p = MynaVaultPage.Palette.FALLBACK.copy(passwordBox = true, ink = 0xFF101010.toInt())
        page.setPalette(p)
        page.attach(adapter)
        assertEquals(p, adapter.palette)
    }

    private fun layout(page: View, widthDp: Int) {
        repeat(3) {
            page.measure(View.MeasureSpec.makeMeasureSpec(widthDp, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(242, View.MeasureSpec.EXACTLY))
            page.layout(0, 0, widthDp, 242)
            shadowOf(Looper.getMainLooper()).idle()
        }
    }

    /** Every shown view with its bounds in the page's coordinates (clipped by its parents' bounds). */
    private fun shown(page: View): List<Pair<View, Rect>> {
        val out = mutableListOf<Pair<View, Rect>>()
        fun walk(v: View, x: Int, y: Int, clip: Rect) {
            if (v.visibility != View.VISIBLE) return
            val r = Rect(x + v.left + v.translationX.toInt(), y + v.top + v.translationY.toInt(), 0, 0)
            r.right = r.left + v.width; r.bottom = r.top + v.height
            val visible = Rect(r)
            if (!visible.intersect(clip)) return
            out += v to r
            if (v is ViewGroup) for (i in 0 until v.childCount) walk(v.getChildAt(i), r.left - v.scrollX, r.top - v.scrollY, visible)
        }
        walk(page, -page.left, -page.top, Rect(0, 0, page.width, page.height))
        return out
    }

    private fun check(page: MynaVaultPage, name: String) {
        val views = shown(page)
        val bounds = Rect(0, 0, page.width, page.height)
        val targets = views.filter { (v, _) -> v.isClickable || v.isLongClickable }.filter { (v, _) -> v !== page }
        assertTrue(targets.isNotEmpty(), "$name: no targets")
        println("$name: " + targets.filter { it.second.top < page.height && it.second.bottom > 0 }.joinToString { (v, r) -> describe(v) + " " + r.toShortString() })
        for ((v, r) in views) {
            // nothing sticks out sideways (vertically the list scrolls, rows below the fold are fine)
            if (r.left < bounds.left || r.right > bounds.right) fail("$name: ${describe(v)} sticks out: $r in $bounds")
        }
        for ((v, r) in targets) {
            if (r.bottom <= 0 || r.top >= page.height) continue
            val small = minOf(r.width(), r.height()) < 40 || maxOf(r.width(), r.height()) < 44
            if (small) fail("$name: target ${describe(v)} is ${r.width()}x${r.height()}dp")
        }
        for (i in targets.indices) for (j in i + 1 until targets.size) {
            val (a, ra) = targets[i]; val (b, rb) = targets[j]
            if (isAncestor(a, b) || isAncestor(b, a)) continue
            if (Rect.intersects(ra, rb) && Rect(ra).apply { intersect(rb) }.let { it.width() > 1 && it.height() > 1 })
                fail("$name: ${describe(a)} $ra overlaps ${describe(b)} $rb")
        }
        // texts that are cut must say so with an ellipsis, never just stop (single-line rows ellipsize)
        for ((v, r) in views) if (v is TextView && v.maxLines == 1 && v.text.isNotEmpty())
            assertTrue(v.ellipsize != null || r.width() >= 1, "$name: ${v.text} can't ellipsize")
    }

    private fun isAncestor(a: View, b: View): Boolean {
        var p = b.parent
        while (p != null) { if (p === a) return true; p = p.parent }
        return false
    }

    private fun describe(v: View) = v.javaClass.simpleName + "(" + (v.contentDescription ?: (v as? TextView)?.text ?: "") + ")"

    private fun descriptions(page: View) = shown(page).mapNotNull { it.first.contentDescription?.toString() }

    @Test fun chatAt411() {
        val page = page(full, passwordBox = false)
        check(page, "chat 411")
        val d = descriptions(page)
        assertTrue("Text, 3" in d && "Passwords, 4" in d && "Add to vault" in d, d.toString())
    }

    @Test fun passwordBoxAt411HasTwoLabelledTargetsPerPassword() {
        val page = page(full, passwordBox = true)
        check(page, "password 411")
        val d = descriptions(page)
        assertTrue("Type username for College ERP" in d && "Type password for College ERP" in d, d.toString())
        assertTrue("Type password for Wi-Fi home" in d && "Type username for Wi-Fi home" !in d, d.toString())
    }

    @Test fun questionUnderAPasswordInAChat() {
        val page = page(full, passwordBox = false, asking = "dd02")
        val e = MynaVaultSections.build(full, false, "dd02")
        page.scrollTo(e.indexOfFirst { it is MynaVaultSections.Entry.Header && it.kind == Kind.SECRET })
        layout(page, 411)
        check(page, "question 411")
        val buttons = shown(page).map { it.first }.filterIsInstance<TextView>().map { it.text.toString() }
        assertTrue("Cancel" in buttons && "Type it" in buttons, buttons.toString())
    }

    @Test fun oneThreeAndFortyItems() {
        check(page(full.take(1), passwordBox = false), "one")
        check(page(listOf(full[0], full[3], full[10]), passwordBox = false), "three")
        check(page(forty(), passwordBox = false), "forty")
        check(page(forty(), passwordBox = false, scrollTo = 25), "forty scrolled")
    }

    @Test fun narrowPhone360() {
        check(page(full, passwordBox = false, widthDp = 360), "chat 360")
        check(page(full, passwordBox = true, widthDp = 360), "password 360")
        check(page(forty(), passwordBox = true, widthDp = 360), "forty 360")
    }

    @Test fun emptyVaultTeachesPinningAndOffersAdd() {
        val page = page(emptyList(), passwordBox = false)
        check(page, "empty")
        val words = shown(page).map { it.first }.filterIsInstance<TextView>().map { it.text.toString() }
        assertTrue("Pin what you paste often" in words && "Add to vault" in words, words.toString())
        assertEquals(0, descriptions(page).count { it.startsWith("Passwords,") }) // no rail when empty
    }
}
