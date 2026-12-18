// SPDX-License-Identifier: GPL-3.0-only
package helium314.keyboard.latin

import java.nio.ByteBuffer
import java.nio.CharBuffer
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Arrays

/**
 * Myna: a vault password was typed into a box that is not a password field (after the user confirmed it). For as
 * long as that box keeps the input nothing is learned: [InputAttributes] then reads as a no-learning field, so
 * `SettingsValues.mIncognitoModeEnabled` is on and every learning path that honours incognito stops (user history and
 * its next-word context, careful-autocorrect protection, phrases, emoji picks, dictation-fix watching, aim and the
 * letter model). The same box coming back keeps it, restarting or not (an app switch or the screen going off brings
 * the box back with `restarting == false`, REVIEW-2 N-M2); only another box ends it ([onStartInput]).
 *
 * Two more guards, for after the session too:
 * - [isSecretWord]: a word equal to any password the vault typed in this process is never learned or resumed as a
 *   suggestion, in any box. Only a salted SHA-256 of each password (and of its pieces) is kept, never the value; the
 *   salt is random per process, so nothing survives the process.
 * - [blocksWordAt]: in the box the password went into, a word touching the place it was typed (after backspacing into
 *   it, a fragment) is never resumed into the suggestion strip.
 *
 * Memory only. Pure Kotlin (tested in `MynaSecretSessionTest`).
 */
object MynaSecretSession {
    @Volatile private var active = false
    private var pkg: String? = null
    private var fieldId = 0
    private var inputType = 0
    /** Where passwords were typed in the session's box: [start, end) as text offsets at the time. */
    private val ranges = ArrayList<IntArray>()

    // made on the first password remembered, not at class load (the first committed word of the process asks isSecretWord)
    private val salt by lazy { ByteArray(16).also { SecureRandom().nextBytes(it) } }
    private val hashes = HashSet<ByteBuffer>()

    @JvmStatic
    fun isActive(): Boolean = active

    /**
     * A secret was just typed into this box at text offset [start] ([length] characters long). Learning stays off in
     * it ([isActive]) and the place is remembered for [blocksWordAt].
     */
    @JvmStatic
    @JvmOverloads
    fun start(packageName: String?, fieldId: Int, inputType: Int, start: Int = -1, length: Int = 0) {
        synchronized(this) {
            if (!active || packageName != pkg || fieldId != this.fieldId || inputType != this.inputType) ranges.clear()
            pkg = packageName
            this.fieldId = fieldId
            this.inputType = inputType
            if (start >= 0 && length > 0) ranges.add(intArrayOf(start, start + length))
            active = true
        }
    }

    /**
     * LatinIME.onStartInput: the session ends when another box starts (the same box keeps it, restarting or not).
     * Returns true when it ended now (the settings must be read again so the box learns as usual).
     */
    @JvmStatic
    fun onStartInput(packageName: String?, fieldId: Int, inputType: Int, @Suppress("UNUSED_PARAMETER") restarting: Boolean): Boolean = synchronized(this) {
        if (!active) return false
        if (packageName == pkg && fieldId == this.fieldId && inputType == this.inputType) return false
        active = false
        pkg = null
        ranges.clear()
        true
    }

    /**
     * Remembers [secret] (a password the vault types now, in any box) as a salted hash, whole and by its pieces
     * (split where a word would end, pieces of 4 or more characters), case aside. [secret] is not changed or kept.
     */
    @JvmStatic
    fun rememberSecret(secret: CharArray) {
        val lower = CharArray(secret.size) { Character.toLowerCase(secret[it]) }
        try {
            synchronized(this) {
                addHash(lower, 0, lower.size)
                trimmed(lower, 0, lower.size)?.let { (s, e) -> addHash(lower, s, e) }
                var i = 0
                while (i < lower.size) {
                    while (i < lower.size && !isWordChar(lower[i])) i++
                    val s = i
                    while (i < lower.size && isWordChar(lower[i])) i++
                    if (i - s >= 4) addHash(lower, s, i)
                }
            }
        } finally {
            Arrays.fill(lower, '\u0000')
        }
    }

    /** True when [word] (case and surrounding punctuation aside) is a password the vault typed, or a piece of one. */
    @JvmStatic
    fun isSecretWord(word: CharSequence?): Boolean {
        if (word.isNullOrEmpty()) return false
        synchronized(this) { if (hashes.isEmpty()) return false } // no password typed in this process: nothing to copy
        val lower = CharArray(word.length) { Character.toLowerCase(word[it]) }
        try {
            synchronized(this) {
                if (hashes.isEmpty()) return false
                if (hashes.contains(hash(lower, 0, lower.size))) return true
                val (s, e) = trimmed(lower, 0, lower.size) ?: return false
                return hashes.contains(hash(lower, s, e))
            }
        } finally {
            Arrays.fill(lower, '\u0000')
        }
    }

    /**
     * True when the word at text offsets [wordStart, wordEnd) of this box must not be resumed into the strip: it is a
     * password ([isSecretWord]), or the box is the one a password was typed into and the word touches that place.
     */
    @JvmStatic
    fun blocksWordAt(packageName: String?, fieldId: Int, inputType: Int, wordStart: Int, wordEnd: Int, word: CharSequence?): Boolean {
        if (isSecretWord(word)) return true
        synchronized(this) {
            if (!active || packageName != pkg || fieldId != this.fieldId || inputType != this.inputType) return false
            return ranges.any { r -> wordStart <= r[1] && wordEnd >= r[0] }
        }
    }

    /** Tests only: forget every hash. */
    internal fun forgetAllForTests() = synchronized(this) { hashes.clear() }

    private fun isWordChar(c: Char) = Character.isLetterOrDigit(c) || c == '\'' || c == '-' || c == '’'

    /** [s, e) without leading and trailing characters that are not letters or digits; null if that changes nothing or leaves nothing. */
    private fun trimmed(c: CharArray, from: Int, to: Int): Pair<Int, Int>? {
        var s = from; var e = to
        while (s < e && !Character.isLetterOrDigit(c[s])) s++
        while (e > s && !Character.isLetterOrDigit(c[e - 1])) e--
        return if (e <= s || (s == from && e == to)) null else s to e
    }

    private fun addHash(c: CharArray, s: Int, e: Int) { if (e > s) hashes.add(hash(c, s, e)) }

    private fun hash(c: CharArray, s: Int, e: Int): ByteBuffer {
        val bytes = Charsets.UTF_8.encode(CharBuffer.wrap(c, s, e - s))
        val md = MessageDigest.getInstance("SHA-256")
        md.update(salt)
        val raw = ByteArray(bytes.remaining()).also { bytes.get(it) }
        md.update(raw)
        Arrays.fill(raw, 0)
        if (bytes.hasArray()) Arrays.fill(bytes.array(), 0)
        return ByteBuffer.wrap(md.digest())
    }
}
