// SPDX-License-Identifier: GPL-3.0-only
package helium314.keyboard.keyboard.clipboard

import android.app.Activity
import android.graphics.Bitmap
import android.graphics.drawable.BitmapDrawable
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import androidx.recyclerview.widget.RecyclerView
import com.aniket.voicebubble.Vault
import com.aniket.voicebubble.VaultIndex
import com.aniket.voicebubble.VaultKeys
import com.aniket.voicebubble.VaultSession
import org.junit.After
import org.junit.Before
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.GraphicsMode
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.concurrent.TimeUnit
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * REVIEW-4 M4: the keyboard never shows a gated item's thumbnail (nor keeps it in its cache), however recently the
 * vault was unlocked. Before the fix one unlocked view put the Aadhaar picture in the cache, and every later view of
 * the keyboard in any app showed it without an unlock.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class MynaVaultGatedThumbTest {
    private val activity: Activity = Robolectric.buildActivity(Activity::class.java).setup().get()

    private class Keys : VaultKeys {
        var key: SecretKey? = null
        override fun fileKey(create: Boolean): SecretKey = key ?: KeyGenerator.getInstance("AES").apply { init(256) }.generateKey().also { key = it }
        override fun exists() = key != null
        override fun setAside(into: File) { key = null }
        override fun dropSetAside(from: File) {}
    }

    @Before fun setUp() {
        Vault.keysForTests = Keys(); Vault.resetForTests()
        File(activity.noBackupFilesDir, "vault").deleteRecursively()
    }

    @After fun tearDown() { VaultSession.lock(); Vault.keysForTests = null; Vault.resetForTests() }

    private fun picture(label: String, ask: Boolean): VaultIndex.Item {
        val v = Vault.get(activity)
        val id = VaultIndex.newId()
        val jpeg = ByteArrayOutputStream().also { Bitmap.createBitmap(40, 30, Bitmap.Config.ARGB_8888).compress(Bitmap.CompressFormat.JPEG, 80, it) }.toByteArray()
        val page = v.store.sealBytes(v.store.pageFile(id, 0), jpeg)
        v.store.sealBytes(v.store.thumbFile(id), jpeg)
        val item = VaultIndex.Item(id, VaultIndex.Kind.IMAGE, label, mime = "image/jpeg", size = page.size, pinned = true,
            pages = listOf(VaultIndex.Page("image/jpeg", page.size, page.hash)), askPaste = ask, enc = 1)
        assertTrue(v.index.putAll(listOf(item)))
        return item
    }

    private fun bind(item: VaultIndex.Item): ImageView {
        val adapter = MynaVaultAdapter({ _, _ -> }, { _, _ -> }, { _, _ -> }, { _, _ -> }, { _, _, _ -> })
        adapter.setEntries(listOf(MynaVaultSections.Entry.Item(item, first = true, last = true)), emptyMap(), null)
        val parent = RecyclerView(activity)
        val holder = adapter.onCreateViewHolder(parent, adapter.getItemViewType(0))
        // attached, as in the keyboard: View.post only runs for an attached view
        activity.setContentView(android.widget.FrameLayout(activity).apply { addView(holder.itemView) })
        adapter.onBindViewHolder(holder, 0)
        ClipboardLook.worker.submit {}.get(5, TimeUnit.SECONDS)     // the decrypt, if any
        shadowOf(Looper.getMainLooper()).idle()
        return find(holder.itemView)!!
    }

    private fun find(v: View): ImageView? {
        if (v is ImageView) return v
        if (v is ViewGroup) for (i in 0 until v.childCount) find(v.getChildAt(i))?.let { return it }
        return null
    }

    @Test fun aGatedPictureShowsItsIconOnlyEvenRightAfterAnUnlock() {
        val aadhaar = picture("Aadhaar card", ask = true)
        val meme = picture("Monday meme", ask = false)
        VaultSession.open()                                    // the Vault tab open: before the fix this alone let it through
        val gated = bind(aadhaar)
        assertFalse((gated.drawable as? BitmapDrawable)?.bitmap?.width == 40, "the Aadhaar picture showed in the keyboard")
        assertFalse(MynaVaultAdapter.cachedThumb(aadhaar.id), "the Aadhaar picture is in the keyboard's cache")
        val open = bind(meme)
        assertTrue(MynaVaultAdapter.cachedThumb(meme.id), "an ordinary picture lost its thumbnail")
        assertTrue(open.drawable != null)
    }
}
