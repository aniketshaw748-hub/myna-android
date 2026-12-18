// SPDX-License-Identifier: GPL-3.0-only
package helium314.keyboard.latin

import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class MynaSecretSessionTest {
    @AfterTest fun end() {
        MynaSecretSession.onStartInput(null, -1, -1, restarting = false)
        MynaSecretSession.forgetAllForTests()
    }

    @Test fun `learning stays off while the same box restarts and comes back in another box`() {
        MynaSecretSession.start("chat.app", 7, 0x20001)
        assertTrue(MynaSecretSession.isActive())
        assertFalse(MynaSecretSession.onStartInput("chat.app", 7, 0x20001, restarting = true)) // same box, e.g. after send
        assertTrue(MynaSecretSession.isActive())
        assertTrue(MynaSecretSession.onStartInput("other.app", 3, 0x20001, restarting = false))
        assertFalse(MynaSecretSession.isActive())
    }

    /** REVIEW-2 N-M2: an app switch or the screen going off brings the same box back with restarting == false. */
    @Test fun `the same box coming back fresh keeps it`() {
        MynaSecretSession.start("chat.app", 7, 0x20001)
        assertFalse(MynaSecretSession.onStartInput("chat.app", 7, 0x20001, restarting = false))
        assertTrue(MynaSecretSession.isActive())
        assertTrue(MynaSecretSession.onStartInput("chat.app", 8, 0x20001, restarting = false))  // another field
        assertFalse(MynaSecretSession.isActive())
        assertFalse(MynaSecretSession.onStartInput("chat.app", 7, 0x20001, restarting = false)) // nothing to end
    }

    @Test fun `a typed password is recognised as a word anywhere without keeping it`() {
        val secret = "Tr0ub4dor-test".toCharArray()
        MynaSecretSession.rememberSecret(secret)
        assertContentEquals("Tr0ub4dor-test".toCharArray(), secret)   // the caller's array is left as it was
        assertTrue(MynaSecretSession.isSecretWord("Tr0ub4dor-test"))
        assertTrue(MynaSecretSession.isSecretWord("tr0ub4dor-test"))        // case aside (auto-capitals)
        assertTrue(MynaSecretSession.isSecretWord("\"Tr0ub4dor-test!"))    // punctuation around it aside
        assertFalse(MynaSecretSession.isSecretWord("Tr0ub4dor"))
        assertFalse(MynaSecretSession.isSecretWord("hello"))
        assertFalse(MynaSecretSession.isSecretWord(""))
        // a passphrase: each longer piece counts too
        MynaSecretSession.rememberSecret("correct horse!battery".toCharArray())
        assertTrue(MynaSecretSession.isSecretWord("horse"))
        assertTrue(MynaSecretSession.isSecretWord("Battery"))
        assertFalse(MynaSecretSession.isSecretWord("correct horse"))
    }

    @Test fun `nothing in a fresh process is a secret`() {
        assertFalse(MynaSecretSession.isSecretWord("Tr0ub4dor-test"))
        assertFalse(MynaSecretSession.blocksWordAt("chat.app", 7, 1, 0, 5, "hello"))
    }

    @Test fun `a word touching where the password went is never resumed in that box`() {
        MynaSecretSession.rememberSecret("Tr0ub4dor-test".toCharArray())
        MynaSecretSession.start("chat.app", 7, 0x20001, 6, 14)             // "Hello Tr0ub4dor-test"
        // backspaced two characters: "Tr0ub4dor-te" at 6..18
        assertTrue(MynaSecretSession.blocksWordAt("chat.app", 7, 0x20001, 6, 18, "Tr0ub4dor-te"))
        assertTrue(MynaSecretSession.blocksWordAt("chat.app", 7, 0x20001, 20, 23, "abc"))   // touching its end
        assertFalse(MynaSecretSession.blocksWordAt("chat.app", 7, 0x20001, 0, 5, "Hello"))  // the word before it
        assertFalse(MynaSecretSession.blocksWordAt("chat.app", 7, 0x20001, 21, 26, "there"))
        // another box: only the whole password is blocked
        assertFalse(MynaSecretSession.blocksWordAt("other.app", 1, 0x20001, 6, 18, "Tr0ub4dor-te"))
        assertTrue(MynaSecretSession.blocksWordAt("other.app", 1, 0x20001, 0, 14, "Tr0ub4dor-test"))
        // the box came back fresh: still blocked
        MynaSecretSession.onStartInput("chat.app", 7, 0x20001, restarting = false)
        assertTrue(MynaSecretSession.blocksWordAt("chat.app", 7, 0x20001, 6, 18, "Tr0ub4dor-te"))
        // another box ended the session: the place is forgotten
        MynaSecretSession.onStartInput("other.app", 1, 0x20001, restarting = false)
        assertFalse(MynaSecretSession.blocksWordAt("chat.app", 7, 0x20001, 6, 18, "Tr0ub4dor-te"))
    }
}
