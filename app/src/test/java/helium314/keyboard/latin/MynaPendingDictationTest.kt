// SPDX-License-Identifier: GPL-3.0-only
package helium314.keyboard.latin

import java.io.File
import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Myna: where a finished dictation goes, and the store of kept ones (MynaPendingDictation.kt). Plain JVM, no Android. */
class MynaPendingDictationTest {
    private fun dir(): File = Files.createTempDirectory("pending").toFile().also { it.deleteOnExit() }

    // ---- route ----

    @Test fun sameBoxKeysUpTypes() =
        assertEquals(MynaVoiceRoute.Way.TYPE, MynaVoiceRoute.decide("hi", "1/app/2/1", "1/app/2/1", true, true, true))

    @Test fun sameBoxKeysHiddenTypesStraight() =
        assertEquals(MynaVoiceRoute.Way.TYPE_HIDDEN, MynaVoiceRoute.decide("hi", "1/app/2/1", "1/app/2/1", true, true, false))

    @Test fun otherBoxPends() =
        assertEquals(MynaVoiceRoute.Way.PEND, MynaVoiceRoute.decide("hi", "1/app/2/1", "2/app/2/1", true, true, true))

    @Test fun noConnectionPends() =
        assertEquals(MynaVoiceRoute.Way.PEND, MynaVoiceRoute.decide("hi", "1/app/2/1", "1/app/2/1", false, true, false))

    @Test fun finishedInputPends() =
        assertEquals(MynaVoiceRoute.Way.PEND, MynaVoiceRoute.decide("hi", "1/app/2/1", "1/app/2/1", true, false, false))

    @Test fun unknownBoxPends() {
        assertEquals(MynaVoiceRoute.Way.PEND, MynaVoiceRoute.decide("hi", null, null, true, true, true))
        assertEquals(MynaVoiceRoute.Way.PEND, MynaVoiceRoute.decide("hi", "1/app/2/1", null, true, true, true))
    }

    @Test fun nothingHeardDoesNothing() {
        assertEquals(MynaVoiceRoute.Way.NOTHING, MynaVoiceRoute.decide("", "a", "a", true, true, true))
        assertEquals(MynaVoiceRoute.Way.NOTHING, MynaVoiceRoute.decide("  ", "a", "b", false, false, false))
    }

    @Test fun spacing() {
        assertEquals(" hello", MynaVoiceRoute.spaced("word", "hello"))
        assertEquals("hello", MynaVoiceRoute.spaced("word ", "hello"))
        assertEquals("hello", MynaVoiceRoute.spaced("", "hello"))
        assertEquals("hello", MynaVoiceRoute.spaced(null, "hello"))
        assertEquals("hello", MynaVoiceRoute.spaced("(", "hello"))
        assertEquals("hello", MynaVoiceRoute.spaced("a\n", "hello"))
        assertEquals(" hello", MynaVoiceRoute.spaced("end.", "hello"))
    }

    @Test fun preview() {
        assertEquals("Short one", MynaVoiceRoute.preview("  Short   one "))
        val p = MynaVoiceRoute.preview("This is a fairly long dictation that keeps going on and on")
        assertTrue(p.endsWith("…"))
        assertTrue(p.length <= 29)
        assertFalse(p.dropLast(1).endsWith(" "))
    }

    // ---- store ----

    @Test fun savesAndLoadsAcrossRestart() {
        val f = File(dir(), "p.txt")
        var t = 1_000L
        MynaPendingStore(f) { t }.add("Hello there,\nsecond line\twith tab \\ slash", keep = true)
        t = 2_000L
        val again = MynaPendingStore(f) { t }                 // a new process
        val item = again.first()!!
        assertEquals("Hello there,\nsecond line\twith tab \\ slash", item.text)
        assertEquals(1_000L, item.at)
        assertTrue(item.keep)
    }

    @Test fun incognitoNeverOnDisk() {
        val d = dir()
        val f = File(d, "p.txt")
        val s = MynaPendingStore(f) { 5L }
        s.add("secret words", keep = false)
        assertEquals("secret words", s.first()!!.text)
        assertFalse(s.first()!!.keep)
        assertFalse(f.exists())
        assertTrue(d.listFiles()!!.none { it.readText().contains("secret") })
        assertNull(MynaPendingStore(f) { 5L }.first())      // gone after a restart, as it should be
    }

    @Test fun expiresAfterADay() {
        val f = File(dir(), "p.txt")
        var t = 0L
        val s = MynaPendingStore(f) { t }
        s.add("old", keep = true)
        s.add("old private", keep = false)
        t = MynaPendingStore.MAX_AGE_MS - 1
        assertEquals("old", s.first()!!.text)
        t = MynaPendingStore.MAX_AGE_MS + 1
        assertNull(s.first())
        assertFalse(f.exists())                              // pruned from disk too
        assertNull(MynaPendingStore(f) { t }.first())
    }

    @Test fun expiredOnesLeaveTheDiskAtStartAndOnEveryWrite() {
        val f = File(dir(), "p.txt")
        var t = 0L
        MynaPendingStore(f) { t }.add("old", keep = true)
        t = MynaPendingStore.MAX_AGE_MS + 1
        MynaPendingStore(f) { t }.prune()                    // keyboard start, no box ever asked
        assertFalse(f.exists())
        t = 0L
        MynaPendingStore(f) { t }.add("old", keep = true)
        t = MynaPendingStore.MAX_AGE_MS + 1
        MynaPendingStore(f) { t }.add("new", keep = true)    // a write drops the expired one
        assertFalse(f.readText().contains("old"))
    }

    @Test fun oldestFirstAndRemove() {
        val f = File(dir(), "p.txt")
        var t = 10L
        val s = MynaPendingStore(f) { t }
        s.add("first", keep = true); t = 20L
        s.add("second", keep = false); t = 30L
        s.add("third", keep = true)
        assertEquals(listOf("first", "second", "third"), s.all().map { it.text })
        s.remove(s.first()!!)
        assertEquals("second", s.first()!!.text)
        s.remove(s.first()!!)
        assertEquals("third", s.first()!!.text)
        assertEquals(listOf("third"), MynaPendingStore(f) { t }.all().map { it.text })
        s.remove(s.first()!!)
        assertNull(s.first())
        assertFalse(f.exists())
    }

    @Test fun removeOnlyOnce() {
        val s = MynaPendingStore(File(dir(), "p.txt")) { 1L }
        s.add("saved", keep = true)
        s.add("private", keep = false)
        val saved = s.all()[0]; val private = s.all()[1]
        assertTrue(s.remove(saved)); assertFalse(s.remove(saved))       // a second tap on the old chip types nothing
        assertTrue(s.remove(private)); assertFalse(s.remove(private))
    }

    @Test fun blankIsNotKept() {
        val s = MynaPendingStore(File(dir(), "p.txt")) { 1L }
        s.add("   ", keep = true)
        assertNull(s.first())
    }

    @Test fun keepsAtMostTen() {
        var t = 0L
        val s = MynaPendingStore(File(dir(), "p.txt")) { t }
        repeat(12) { t = it.toLong(); s.add("n$it", keep = true) }
        assertEquals(MynaPendingStore.MAX_ITEMS, s.all().size)
        assertEquals("n2", s.first()!!.text)
    }

    @Test fun brokenFileIsIgnored() {
        val f = File(dir(), "p.txt")
        f.writeText("garbage\nnot-a-number\tx\n42\tgood\n")
        assertEquals(listOf("good"), MynaPendingStore(f) { 43L }.all().map { it.text })
    }

    @Test fun escapeRoundTrip() {
        val s = "a\\nb\n\t\r\\\\ end\\"
        assertEquals(s, MynaPendingStore.unescape(MynaPendingStore.escape(s)))
        assertFalse(MynaPendingStore.escape(s).contains('\n'))
    }

    @Test fun aDictationStaysInItsAppForTwoMinutesAndHidesItsWordsElsewhere() {
        var t = 1_000_000L
        val f = File(dir(), "p.txt")
        val store = MynaPendingStore(f) { t }
        store.add("meet at five", true, "com.whatsapp")
        // in the app it was made in: offered, with its words
        val there = store.firstFor("com.whatsapp")!!
        assertTrue(store.showsWords(there, "com.whatsapp"))
        // another app, within two minutes: not offered
        assertNull(store.firstFor("com.google.android.gm"))
        t += MynaPendingStore.APP_ONLY_MS
        // later: offered anywhere, but without the words outside its app
        val elsewhere = store.firstFor("com.google.android.gm")!!
        assertFalse(store.showsWords(elsewhere, "com.google.android.gm"))
        // the app is kept on disk
        val reread = MynaPendingStore(f) { t }.firstFor("com.whatsapp")!!
        assertEquals("com.whatsapp", reread.pkg)
        assertEquals("meet at five", reread.text)
        // a line written by the older version (no app) is offered anywhere, with its words
        f.writeText("$t\t" + MynaPendingStore.escape("old\tline") + "\n")
        val old = MynaPendingStore(f) { t }.firstFor("any.app")!!
        assertEquals(null, old.pkg)
        assertEquals("old\tline", old.text)
        assertTrue(MynaPendingStore(f) { t }.showsWords(old, "any.app"))
    }
}
