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

    @Test fun `three kept uses learn a word, across a keyboard restart`() {
        assertEquals(null, MynaLearnedWords.countKeptUse("Pelicona"))
        assertEquals(null, MynaLearnedWords.countKeptUse("Pelicona"))
        MynaLearnedWords.init(context) // the keyboard process was killed in between
        assertEquals("Pelicona", MynaLearnedWords.countKeptUse("pelicona", spellingKnown = false))
    }

    @Test fun `a learned count is kept until the word is saved`() {
        MynaLearnedWords.countKeptUse("nhi")
        MynaLearnedWords.countKeptUse("nhi")
        assertEquals("nhi", MynaLearnedWords.countKeptUse("nhi"))
        MynaLearnedWords.init(context) // killed before the word was saved: the next use learns it again
        assertEquals("nhi", MynaLearnedWords.countKeptUse("nhi"))
        MynaLearnedWords.doneCounting("nhi")
        assertEquals(null, MynaLearnedWords.countKeptUse("nhi"))
    }

    @Test fun `clearing what was learned from typing clears protection and counts, not personal words`() {
        MynaLearnedWords.protect("nhi")
        MynaLearnedWords.countKeptUse("Pelicona")
        MynaLearnedWords.addToFallbackPersonalDictionary(listOf("Kubernetes"))
        MynaLearnedWords.clearLearning()
        MynaLearnedWords.init(context)
        assertFalse(MynaLearnedWords.isProtectedFromAutoCorrection("nhi"))
        assertEquals(null, MynaLearnedWords.countKeptUse("Pelicona")) // counting starts again
        assertEquals(listOf("Kubernetes"), MynaLearnedWords.fallbackPersonalWords())
    }

    @Test fun `imported words are remembered across a restart`() {
        MynaLearnedWords.noteImported(listOf("Kubernetes", "teh"))
        MynaLearnedWords.init(context)
        assertTrue(MynaLearnedWords.wasImported("teh")) // the typo clean-up keeps it
        assertTrue(MynaLearnedWords.wasImported("kubernetes"))
        assertFalse(MynaLearnedWords.wasImported("pelicona"))
    }

    @Test fun `clearing what was learned also removes the emoji picks and the clean-up's copies`() {
        val d = File(context.filesDir, "myna").apply { mkdirs() }
        val picks = File(d, "emoji_picks.txt").apply { writeText("pizza\t🍕\t3\t1\n") }
        val bak = File(d, "protected_words.txt.bak-before-cleanup").apply { writeText("teh\n") }
        val removed = File(d, MynaTypoCleanup.REMOVED_FILE).apply { writeText("teh\n") }
        MynaLearnedWords.clearLearning()
        assertFalse(bak.exists())
        assertFalse(removed.exists())
        val until = System.currentTimeMillis() + 5000 // the picks file goes on the emoji thread
        while (picks.exists() && System.currentTimeMillis() < until) Thread.sleep(20)
        assertFalse(picks.exists())
    }

    @Test fun `a learned word goes only to Myna's store, and removing it never touches Android's dictionary`() {
        Robolectric.setupContentProvider(WorkingUserDictionary::class.java, UserDictionary.AUTHORITY)
        assertTrue(MynaLearnedWords.addLearnedWord("Kubernetes"))
        assertEquals(emptyList(), WorkingUserDictionary.inserted) // the user's own rows and shortcuts live there
        MynaLearnedWords.init(context)
        assertEquals(listOf("Kubernetes"), MynaLearnedWords.fallbackPersonalWords())
        MynaLearnedWords.forget("kubernetes")
        assertEquals(emptyList(), MynaLearnedWords.fallbackPersonalWords())
        assertEquals(emptyList(), WorkingUserDictionary.deleted)
    }

    @Test fun `a learned word queued before its removal is not saved`() {
        val before = MynaLearnedWords.ticket()
        MynaLearnedWords.forget("Pelicona")
        assertFalse(MynaLearnedWords.addLearnedWord("Pelicona", before))
        assertEquals(emptyList(), MynaLearnedWords.fallbackPersonalWords())
    }

    @Test fun `learning queued before a removal or an opt-out is dropped at its write`() {
        val before = MynaLearnedWords.ticket()
        MynaLearnedWords.forget("Pelicona")
        assertFalse(MynaLearnedWords.protect("pelicona", before))
        assertEquals(null, MynaLearnedWords.countKeptUse("pelicona", t = before))
        assertTrue(MynaLearnedWords.stillValid(before, "nhi")) // other words are not affected
        val fresh = MynaLearnedWords.ticket()
        assertTrue(MynaLearnedWords.protect("pelicona", fresh)) // typed again after the removal: learned again
        MynaLearnedWords.clearLearning()
        assertFalse(MynaLearnedWords.stillValid(fresh, "nhi"))
        assertFalse(MynaLearnedWords.isProtectedFromAutoCorrection("pelicona"))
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
        assertEquals(2, MynaLearnedWords.addToFallbackPersonalDictionary(listOf("Kubernetes", "Pelicona")))
        assertEquals(0, MynaLearnedWords.addToFallbackPersonalDictionary(listOf("Kubernetes")))
        MynaLearnedWords.init(context)
        assertEquals(listOf("Kubernetes", "Pelicona"), MynaLearnedWords.fallbackPersonalWords())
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
