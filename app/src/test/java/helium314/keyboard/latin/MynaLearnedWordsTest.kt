// SPDX-License-Identifier: GPL-3.0-only
package helium314.keyboard.latin

import android.content.ContentProvider
import android.content.ContentValues
import android.content.Context
import android.database.Cursor
import android.net.Uri
import android.provider.UserDictionary
import androidx.test.core.app.ApplicationProvider
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import java.io.File
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** Myna: the learned-word store (protection, kept-use counts, fallback personal dictionary) with real app storage. */
@RunWith(RobolectricTestRunner::class)
class MynaLearnedWordsTest {
    private val context: Context = ApplicationProvider.getApplicationContext()

    @BeforeTest fun fresh() {
        File(context.filesDir, "myna").deleteRecursively()
        MynaLearnedWords.init(context)
    }

    @AfterTest fun cleanUp() {
        File(context.filesDir, "myna").deleteRecursively()
        MynaLearnedWords.init(context)
    }

    @Test fun `two kept uses learn a word, across a keyboard restart`() {
        assertEquals(null, MynaLearnedWords.countKeptUse("Taratala"))
        MynaLearnedWords.init(context) // the keyboard process was killed in between
        assertEquals("Taratala", MynaLearnedWords.countKeptUse("taratala", spellingKnown = false))
    }

    @Test fun `a learned count is kept until the word is saved`() {
        MynaLearnedWords.countKeptUse("nhi")
        assertEquals("nhi", MynaLearnedWords.countKeptUse("nhi"))
        MynaLearnedWords.init(context) // killed before the word was saved: the next use learns it again
        assertEquals("nhi", MynaLearnedWords.countKeptUse("nhi"))
        MynaLearnedWords.doneCounting("nhi")
        assertEquals(null, MynaLearnedWords.countKeptUse("nhi"))
    }

    @Test fun `clearing what was learned from typing clears protection and counts, not personal words`() {
        MynaLearnedWords.protect("nhi")
        MynaLearnedWords.countKeptUse("Taratala")
        MynaLearnedWords.addToFallbackPersonalDictionary(listOf("Higgsfield"))
        MynaLearnedWords.clearLearning()
        MynaLearnedWords.init(context)
        assertFalse(MynaLearnedWords.isProtectedFromAutoCorrection("nhi"))
        assertEquals(null, MynaLearnedWords.countKeptUse("Taratala")) // counting starts again
        assertEquals(listOf("Higgsfield"), MynaLearnedWords.fallbackPersonalWords())
    }

    @Test fun `removing a word deletes only the row Myna inserted while learning`() {
        Robolectric.setupContentProvider(WorkingUserDictionary::class.java, UserDictionary.AUTHORITY)
        MynaLearnedWords.forget("Higgsfield") // never learned: a row the user added by hand, or a shortcut, stays
        assertEquals(emptyList(), WorkingUserDictionary.deleted)
        assertTrue(MynaLearnedWords.addToPersonalDictionary(context, "Higgsfield"))
        MynaLearnedWords.init(context) // the row is remembered across a restart
        MynaLearnedWords.forget("higgsfield")
        assertEquals(listOf("Higgsfield"), WorkingUserDictionary.deleted)
        MynaLearnedWords.forget("Higgsfield") // and deleted once
        assertEquals(listOf("Higgsfield"), WorkingUserDictionary.deleted)
    }

    @Test fun `learning queued before a removal or an opt-out is dropped at its write`() {
        val before = MynaLearnedWords.ticket()
        MynaLearnedWords.forget("Taratala")
        assertFalse(MynaLearnedWords.protect("taratala", before))
        assertEquals(null, MynaLearnedWords.countKeptUse("taratala", t = before))
        assertTrue(MynaLearnedWords.stillValid(before, "nhi")) // other words are not affected
        val fresh = MynaLearnedWords.ticket()
        assertTrue(MynaLearnedWords.protect("taratala", fresh)) // typed again after the removal: learned again
        MynaLearnedWords.clearLearning()
        assertFalse(MynaLearnedWords.stillValid(fresh, "nhi"))
        assertFalse(MynaLearnedWords.isProtectedFromAutoCorrection("taratala"))
    }

    @Test fun `opting out stops protection at once`() {
        MynaLearnedWords.protect("nhi")
        assertTrue(MynaLearnedWords.isProtectedFromAutoCorrection("NHI"))
        val clearing = MynaLearnedWords.onPersonalizationOff()
        assertFalse(MynaLearnedWords.isProtectedFromAutoCorrection("nhi")) // before the files are even cleared
        clearing.join()
        MynaLearnedWords.init(context)
        assertFalse(MynaLearnedWords.isProtectedFromAutoCorrection("nhi"))
    }

    @Test fun `protected words are protected in any capitalization, until removed`() {
        assertFalse(MynaLearnedWords.isProtectedFromAutoCorrection("nhi"))
        MynaLearnedWords.protect("nhi")
        assertTrue(MynaLearnedWords.isProtectedFromAutoCorrection("Nhi"))
        MynaLearnedWords.init(context)
        assertTrue(MynaLearnedWords.isProtectedFromAutoCorrection("nhi"))
        MynaLearnedWords.forget("NHI")
        assertFalse(MynaLearnedWords.isProtectedFromAutoCorrection("nhi"))
    }

    @Test fun `fallback personal dictionary keeps new words once`() {
        assertEquals(2, MynaLearnedWords.addToFallbackPersonalDictionary(listOf("Higgsfield", "Taratala")))
        assertEquals(0, MynaLearnedWords.addToFallbackPersonalDictionary(listOf("Higgsfield")))
        MynaLearnedWords.init(context)
        assertEquals(listOf("Higgsfield", "Taratala"), MynaLearnedWords.fallbackPersonalWords())
    }

    @Test fun `phone without a personal dictionary keeps the word in the fallback`() {
        // like the phones that throw "Unknown URL content://user_dictionary/words": the word must not be lost
        Robolectric.setupContentProvider(NoUserDictionary::class.java, UserDictionary.AUTHORITY)
        MynaLearnedWords.addToPersonalDictionary(context, "Higgsfield")
        assertTrue("Higgsfield" in MynaLearnedWords.fallbackPersonalWords())
    }

    @Test fun `phone with a personal dictionary gets the word there, not in the fallback`() {
        Robolectric.setupContentProvider(WorkingUserDictionary::class.java, UserDictionary.AUTHORITY)
        MynaLearnedWords.addToPersonalDictionary(context, "Higgsfield")
        assertEquals(listOf("Higgsfield"), WorkingUserDictionary.inserted)
        assertFalse("Higgsfield" in MynaLearnedWords.fallbackPersonalWords())
    }
}

class NoUserDictionary : ContentProvider() {
    override fun onCreate() = true
    override fun insert(uri: Uri, values: ContentValues?): Uri = throw IllegalArgumentException("Unknown URL $uri")
    override fun query(u: Uri, p: Array<out String>?, s: String?, a: Array<out String>?, o: String?): Cursor? = null
    override fun getType(uri: Uri): String? = null
    override fun delete(uri: Uri, s: String?, a: Array<out String>?) = 0
    override fun update(uri: Uri, v: ContentValues?, s: String?, a: Array<out String>?) = 0
}

class WorkingUserDictionary : ContentProvider() {
    companion object { val inserted = mutableListOf<String>(); val deleted = mutableListOf<String>() }
    override fun onCreate() = true.also { inserted.clear(); deleted.clear() }
    override fun insert(uri: Uri, values: ContentValues?): Uri {
        inserted.add(values!!.getAsString(UserDictionary.Words.WORD))
        return Uri.withAppendedPath(uri, inserted.size.toString())
    }
    override fun query(u: Uri, p: Array<out String>?, s: String?, a: Array<out String>?, o: String?): Cursor? = null
    override fun getType(uri: Uri): String? = null
    override fun delete(uri: Uri, s: String?, a: Array<out String>?): Int {
        // only a single row by its own uri counts; a delete by word (selection) would also hit manual rows and shortcuts
        if (s != null || uri.lastPathSegment == "words") return 0
        deleted.add(inserted[uri.lastPathSegment!!.toInt() - 1])
        return 1
    }
    override fun update(uri: Uri, v: ContentValues?, s: String?, a: Array<out String>?) = 0
}
