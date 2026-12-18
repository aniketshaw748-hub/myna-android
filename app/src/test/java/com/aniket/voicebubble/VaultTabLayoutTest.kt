// SPDX-License-Identifier: GPL-3.0-only
package com.aniket.voicebubble

import android.app.Activity
import android.app.Dialog
import android.app.KeyguardManager
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Rect
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.TextView
import org.junit.After
import org.junit.Before
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowDialog
import java.io.File
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import kotlin.test.Test
import kotlin.test.assertTrue
import kotlin.test.fail

/**
 * The app's Vault tab laid out off-device (Robolectric, native graphics) at 411dp and 360dp, in the light and dark
 * looks: nothing sticks out sideways, every touch target is at least 40dp, and the main screens are drawn to
 * `app/build/vault-renders/app-*.png` to compare with the design (`design/gboard-parity/documents/png/`).
 * Density 1 for the checks (px == dp); the renders are drawn at xxhdpi by [render].
 */
@RunWith(RobolectricTestRunner::class)
@Config(qualifiers = "w411dp-h891dp-mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class VaultTabLayoutTest {
    private lateinit var activity: Activity

    private class Keys : VaultKeys {
        var key: SecretKey? = null
        var gone = false
        override fun fileKey(create: Boolean): SecretKey {
            if (gone) throw VaultCrypto.KeyGone()
            check()
            return key ?: KeyGenerator.getInstance("AES").apply { init(256) }.generateKey().also { key = it }
        }
        override fun exists() = key != null
        var busy = false
        override fun setAside(into: File) { key = null; gone = false }
        override fun dropSetAside(from: File) {}
        fun check() { if (busy) throw VaultIndex.Unavailable() }
    }
    private val keys = Keys()

    @Before fun setUp() {
        Vault.keysForTests = keys
        Vault.resetForTests()
        activity = Robolectric.buildActivity(Activity::class.java).setup().get()
        File(activity.noBackupFilesDir, "vault").deleteRecursively()
        shadowOf(activity.getSystemService(KeyguardManager::class.java)).setIsDeviceSecure(true)
        Brand.dark = false
    }

    @After fun tearDown() { VaultSession.lock(); Vault.keysForTests = null; Vault.resetForTests() }

    private fun vault() = Vault.get(activity)

    private fun doc(label: String, cat: VaultCategory, pinned: Boolean = false, pages: Int = 1, mime: String = "image/jpeg",
                    details: List<VaultIndex.Detail> = emptyList()): VaultIndex.Item {
        val id = VaultIndex.newId()
        val item = VaultIndex.Item(id, if (mime.startsWith("image/")) VaultIndex.Kind.IMAGE else VaultIndex.Kind.FILE, label, mime = mime,
            size = 412_000L * pages, created = System.currentTimeMillis(), category = cat.code, pinned = pinned,
            pages = (0 until pages).map { VaultIndex.Page(mime, 412_000, "%064x".format(it + label.hashCode())) },
            details = details, askPaste = cat == VaultCategory.IDS, enc = 1)
        assertTrue(vault().index.putAll(listOf(item)))
        return item
    }

    private fun twelve(): List<VaultIndex.Item> = listOf(
        doc("Aadhaar card", VaultCategory.IDS, pinned = true, details = listOf(VaultIndex.Detail("Number", "1234 5678 9012"))),
        doc("PAN card", VaultCategory.IDS, pinned = true),
        doc("Driving licence", VaultCategory.IDS, pinned = true, pages = 2,
            details = listOf(VaultIndex.Detail("DL number", "WB01 2016 1234567"), VaultIndex.Detail("Valid till", "14 Aug 2036"))),
        doc("Passport", VaultCategory.IDS), doc("Voter ID", VaultCategory.IDS),
        doc("Class 12 marksheet", VaultCategory.EDUCATION, mime = "application/pdf"),
        doc("Sem 5 admit card", VaultCategory.EDUCATION, mime = "application/pdf"),
        doc("Fee receipt Dec", VaultCategory.EDUCATION, mime = "application/pdf"),
        doc("SBI statement Nov", VaultCategory.MONEY, mime = "application/pdf"),
        doc("Blood test report", VaultCategory.HEALTH, mime = "application/pdf"),
        doc("RC book", VaultCategory.VEHICLE), doc("Offer letter", VaultCategory.WORK, mime = "application/pdf"),
    )

    private fun tab(): Pair<VaultTab, FrameLayout> {
        val host = FrameLayout(activity)
        activity.setContentView(host)
        val t = VaultTab(Ui(activity), object : VaultTab.Host {
            override fun startForResult(i: android.content.Intent, code: Int) = true
            override fun showTabs(visible: Boolean) {}
        })
        host.addView(t.view(), FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        t.start()
        return t to host
    }

    private fun layout(v: View, w: Int, h: Int = 820) {
        repeat(3) {
            v.measure(View.MeasureSpec.makeMeasureSpec(w, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(h, View.MeasureSpec.EXACTLY))
            v.layout(0, 0, w, h)
            shadowOf(Looper.getMainLooper()).idle()
        }
    }

    private fun shown(root: View): List<Pair<View, Rect>> {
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
        walk(root, -root.left, -root.top, Rect(0, 0, root.width, root.height))
        return out
    }

    private fun describe(v: View) = v.javaClass.simpleName + "(" + (v.contentDescription ?: (v as? TextView)?.text ?: "") + ")"

    /** Nothing out sideways (the horizontal chip row scrolls: its children are exempt); targets at least 40dp. */
    private fun check(root: View, name: String) {
        val views = shown(root)
        val hscroll = views.map { it.first }.filterIsInstance<android.widget.HorizontalScrollView>()
        fun inHScroll(v: View): Boolean { var p = v.parent; while (p != null) { if (p in hscroll) return true; p = p.parent }; return false }
        for ((v, r) in views) {
            if (inHScroll(v)) continue
            if (r.left < 0 || r.right > root.width) fail("$name: ${describe(v)} sticks out: $r in ${root.width}")
        }
        val targets = views.filter { (v, _) -> (v.isClickable || v.isLongClickable) && v !== root && v.hasOnClickListeners() }
        for ((v, r) in targets) {
            if (r.bottom <= 0 || r.top >= root.height) continue
            val vis = Rect(r).apply { intersect(0, 0, root.width, root.height) }
            if (vis.height() < r.height()) continue          // cut by the edge of the screen: not judged here
            if (minOf(r.width(), r.height()) < 40) fail("$name: target ${describe(v)} is ${r.width()}x${r.height()}dp")
        }
        for ((v, _) in views) if (v is TextView && v.maxLines == 1 && v.text.isNotEmpty() && v.layout != null && v.layout.getEllipsisCount(0) > 0)
            assertTrue(v.ellipsize != null, "$name: ${v.text} cut without an ellipsis")
    }

    private fun both(name: String, setup: (VaultTab) -> Unit) {
        for (w in listOf(411, 360)) {
            val (t, host) = tab()
            setup(t)
            layout(host, w)
            check(host, "$name $w")
            t.stop()
        }
    }

    @Test fun homeWithTwelve() {
        twelve(); VaultSession.open()
        both("home") { it.render() }
    }

    @Test fun oneAndTwoHundred() {
        doc("Aadhaar card", VaultCategory.IDS); VaultSession.open()
        both("one") { it.render() }
        for (i in 0 until 199) doc("Savings account statement for the quarter ending March with a very long name $i", VaultCategory.MONEY, pinned = i % 3 == 0)
        both("two hundred") { it.render() }
    }

    @Test fun statesBeforeTheList() {
        both("empty") { VaultSession.open(); it.render() }
        doc("Passport", VaultCategory.IDS)
        both("locked") { VaultSession.lock(); it.render() }
        shadowOf(activity.getSystemService(KeyguardManager::class.java)).setIsDeviceSecure(false)
        both("no screen lock") { it.render() }
        shadowOf(activity.getSystemService(KeyguardManager::class.java)).setIsDeviceSecure(true)
        keys.gone = true
        both("key lost") { it.render() }
        keys.gone = false
        keys.busy = true
        both("key busy") { it.render() }
        keys.busy = false
    }

    /** Minor 16: no field of the Vault offers suggestions or lets a keyboard learn what is typed in it. */
    @Test fun noVaultFieldTeachesTheKeyboard() {
        val items = twelve(); VaultSession.open()
        val f = File(activity.cacheDir, "eAadhaar_1234.pdf").apply { writeText("%PDF-1.4 test") }
        val pages = listOf<Pair<String, (VaultTab) -> Unit>>(
            "home" to { it.render() }, "add text" to { it.go(VaultTab.Page.AddText) }, "add password" to { it.go(VaultTab.Page.AddPassword) },
            "rename" to { it.go(VaultTab.Page.Rename(items[2].id)) }, "backup" to { it.go(VaultTab.Page.Backup) },
            "detail" to { it.addingDetailFor = items[2].id; it.go(VaultTab.Page.Doc(items[2].id)) },
            "save" to { it.go(VaultTab.Page.Save(listOf(vault().describe(f, "eAadhaar_1234.pdf", "application/pdf")), null)) })
        for ((name, open) in pages) {
            val (t, host) = tab()
            open(t); layout(host, 411, 2400)
            val fields = mutableListOf<android.widget.EditText>()
            fun walk(v: View) { if (v is android.widget.EditText) fields += v; if (v is ViewGroup) for (i in 0 until v.childCount) walk(v.getChildAt(i)) }
            walk(host)
            assertTrue(fields.isNotEmpty() || name == "home", "$name: no fields found")
            for (e in fields) {
                assertTrue(e.imeOptions and android.view.inputmethod.EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING != 0, "$name: '${e.hint}' learns")
                assertTrue(e.inputType and android.text.InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS != 0, "$name: '${e.hint}' suggests")
                // QA-device-2: every name or label field asks the same thing: one line starting with a capital
                val h = e.hint?.toString() ?: ""
                if (h.startsWith("Name") || h.startsWith("Label"))
                    kotlin.test.assertEquals(android.text.InputType.TYPE_CLASS_TEXT or android.text.InputType.TYPE_TEXT_FLAG_CAP_SENTENCES or
                        android.text.InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS, e.inputType, "$name: '$h' inputType")
            }
            t.stop()
        }
    }

    /** B1: a Keystore that is only busy shows "try again" with no way to delete or reset anything; a key that is
     *  gone offers Restore and Start empty, and neither deletes a byte. */
    @Test fun aBusyKeystoreOffersOnlyTryAgain() {
        doc("Passport", VaultCategory.IDS)
        keys.busy = true
        val (t, host) = tab()
        t.render(); layout(host, 411)
        val words = shown(host).mapNotNull { (it.first as? TextView)?.text?.toString() }
        assertTrue(words.any { it.contains("can't open the Vault's key right now") }, "$words")
        assertTrue(words.contains("Try again"), "$words")
        for (bad in listOf("Restore a backup", "Start with an empty Vault", "Start empty")) assertTrue(bad !in words, "$bad offered while busy")
        t.stop()
        keys.busy = false
        keys.gone = true
        val (t2, host2) = tab()
        t2.render(); layout(host2, 411)
        val gone = shown(host2).mapNotNull { (it.first as? TextView)?.text?.toString() }
        assertTrue(gone.any { it.contains("Nothing has been deleted") }, "$gone")
        assertTrue(gone.none { it.contains("screen lock") }, "a cause the code can't know: $gone")
        t2.stop()
        keys.gone = false
    }

    @Test fun documentPageAndForms() {
        val items = twelve(); VaultSession.open()
        both("document") { it.go(VaultTab.Page.Doc(items[2].id)) }
        both("aadhaar") { it.go(VaultTab.Page.Doc(items[0].id)) }
        both("backup") { it.go(VaultTab.Page.Backup) }
        both("restore") { it.go(VaultTab.Page.Restore) }
        both("add password") { it.go(VaultTab.Page.AddPassword) }
    }

    /** The sheets (Add, Safety and backup, How this is kept safe) at both widths. */
    @Test fun sheets() {
        twelve(); VaultSession.open()
        for ((name, open) in listOf<Pair<String, (VaultTab) -> Unit>>("add" to { it.addSheet() }, "safety" to { it.backup.safetyMenu() },
            "safe" to { it.backup.safeSheet() })) for (w in listOf(411, 360)) {
            val (t, _) = tab()
            t.render(); open(t)
            val s = (ShadowDialog.getLatestDialog() as Dialog).window!!.decorView
            s.measure(View.MeasureSpec.makeMeasureSpec(w, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(820, View.MeasureSpec.AT_MOST))
            s.layout(0, 0, w, s.measuredHeight)
            shadowOf(Looper.getMainLooper()).idle()
            check(s, "$name sheet $w")
            (ShadowDialog.getLatestDialog() as Dialog).dismiss()
            t.stop()
        }
    }

    @Test fun saveSheet() {
        VaultSession.open()
        val f = File(activity.cacheDir, "eAadhaar_1234.pdf").apply { writeText("%PDF-1.4 test") }
        both("save") { it.go(VaultTab.Page.Save(listOf(vault().describe(f, "eAadhaar_1234.pdf", "application/pdf")), null)) }
        val big = Vault.Incoming(null, f, "Passport_all_pages_scan.pdf", 31L * 1024 * 1024, "application/pdf")
        both("too large") { it.go(VaultTab.Page.Save(listOf(big), null)) }
        val photos = (1..2).map { Vault.Incoming(null, f, "IMG_2026121$it.jpg", 180_000, "image/jpeg") }
        both("two photos") { it.go(VaultTab.Page.Save(photos, null)) }
    }

    // ---- renders -----------------------------------------------------------------------------

    private fun render(name: String, dark: Boolean, setup: (VaultTab) -> Unit, sheet: Boolean = false) {
        Brand.dark = dark
        val (t, host) = tab()
        setup(t)
        val d = activity.resources.displayMetrics.density
        val w = (411 * d).toInt(); val h = (820 * d).toInt()
        layout(host, w, h)
        val bitmap = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        val c = Canvas(bitmap)
        c.drawColor(Brand.ground)
        host.draw(c)
        if (sheet) (ShadowDialog.getLatestDialog() as? Dialog)?.window?.decorView?.let { s ->
            c.drawColor(android.graphics.Color.argb(115, 0, 0, 0))
            s.measure(View.MeasureSpec.makeMeasureSpec(w, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(h, View.MeasureSpec.AT_MOST))
            s.layout(0, 0, w, s.measuredHeight)
            c.save(); c.translate(0f, (h - s.measuredHeight).toFloat()); s.draw(c); c.restore()
        }
        val dir = File("build/vault-renders").apply { mkdirs() }
        File(dir, "app-$name-${if (dark) "dark" else "light"}.png").outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
        t.stop()
        Brand.dark = false
    }

    @Config(qualifiers = "w411dp-h891dp-xxhdpi")
    @Test fun drawTheMainScreens() {
        val items = twelve()
        for (dark in listOf(false, true)) {
            VaultSession.open()
            render("01-home", dark, { it.render() })
            render("05-document", dark, { it.go(VaultTab.Page.Doc(items[2].id)) })
            render("03-add", dark, { it.render(); it.addSheet() }, sheet = true)
            render("12-safety", dark, { it.render(); it.backup.safetyMenu() }, sheet = true)
            render("09-safe", dark, { it.render(); it.backup.safeSheet() }, sheet = true)
            render("07-backup", dark, { it.go(VaultTab.Page.Backup) })
            render("08-restore", dark, { it.go(VaultTab.Page.Restore) })
            val f = File(activity.cacheDir, "eAadhaar_1234.pdf").apply { writeText("%PDF-1.4 test") }
            render("04-save", dark, { it.go(VaultTab.Page.Save(listOf(vault().describe(f, "eAadhaar_1234.pdf", "application/pdf")), null)) })
            VaultSession.lock()
            render("06-locked", dark, { it.render() })
        }
        assertTrue(File("build/vault-renders/app-01-home-light.png").length() > 1000)
    }
}
