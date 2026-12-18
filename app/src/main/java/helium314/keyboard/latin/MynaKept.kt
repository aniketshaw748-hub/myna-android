// SPDX-License-Identifier: GPL-3.0-only
package helium314.keyboard.latin

/**
 * Myna: words the user kept, as a chain, for what learns from typed text besides aim offsets: the personal letter
 * model of "Bigger likely keys" ([MynaKeyTargets]) and whole-phrase suggestions ([MynaPhrases]).
 *
 * The same rule as aim offsets ([MynaAim], which forwards its events here): a committed word is held back until the
 * next word is committed in the same input session, and only then counts as kept. It is dropped if it is backspaced
 * into, reverted, left by moving the cursor or a swipe-delete ([forget]), when the editor is left or a private session
 * starts ([forget]), and when either commit was not allowed to teach ([commit]'s mayLearn: incognito, password and
 * no-learning fields, "Personalized suggestions" off, an autocorrection that replaced other text).
 *
 * Punctuation or a line break typed after a word ends the chain ([breakChain]): the next word has no previous word.
 */
class MynaKeptChain(private val window: Int = 5) {
    fun interface Listener {
        /** [word] was kept; [before] are the kept words right before it in the chain, oldest first (at most window - 1). */
        fun onKept(word: String, before: List<String>, batch: Boolean)
    }

    private var held: String? = null
    private var heldBatch = false
    private var heldMayLearn = false
    private var heldSession = -1
    private var heldBreak = false
    private val chain = ArrayList<String>()

    /** The word just committed, if nothing broke the chain after it (the previous word for the next one), else null. */
    val lastWord: String? get() = if (heldBreak) null else held

    /** Words now in the chain (tests). */
    val chainSize: Int get() = chain.size

    /** A word (or several, separated by spaces, e.g. a picked phrase) was committed in input session [session]. */
    fun commit(text: String, mayLearn: Boolean, batch: Boolean, session: Int, listener: Listener) {
        val words = text.split(' ').filter { it.isNotEmpty() }
        if (words.isEmpty()) return
        for (w in words) commitOne(w, mayLearn, batch, session, listener)
    }

    private fun commitOne(word: String, mayLearn: Boolean, batch: Boolean, session: Int, listener: Listener) {
        val h = held
        if (h != null) {
            if (heldMayLearn && mayLearn && heldSession == session) {
                listener.onKept(h, chain.toList(), heldBatch)
                chain.add(h)
                while (chain.size > window - 1) chain.removeAt(0)
            } else chain.clear()
            if (heldBreak) chain.clear()
        }
        held = word
        heldBatch = batch
        heldMayLearn = mayLearn
        heldSession = session
        heldBreak = false
    }

    /** Punctuation, a digit or a line break followed the last word: the chain ends there (the word is still held). */
    fun breakChain() {
        if (held != null) heldBreak = true else chain.clear()
    }

    /** The held word was not kept as is, or nothing typed so far may teach: drop it and the chain. */
    fun forget() {
        held = null
        heldBreak = false
        chain.clear()
    }
}

/**
 * Myna: the keyboard's one [MynaKeptChain] (UI thread). Fed by [MynaAim]'s hooks (InputLogic, LatinIME and the main
 * keyboard view already call those), it passes each kept word on.
 */
object MynaKept {
    private val chain = MynaKeptChain()
    private var session = 0

    private val listener = MynaKeptChain.Listener { word, before, batch ->
        MynaKeyTargets.onKept(word, before.lastOrNull(), batch)
        MynaPhrases.onKept(word, before)
    }

    /** The last word committed, when nothing ended the chain after it (UI thread). */
    @JvmStatic val lastWord: String? get() = chain.lastWord

    /** From MynaAim.onWordCommitted: [committed] went in; [typed] is what the taps spelled. */
    fun onWordCommitted(committed: CharSequence, typed: CharSequence, isBatchMode: Boolean, mayLearn: Boolean) {
        chain.commit(committed.toString(), mayLearn, isBatchMode, session, listener)
        MynaKeyTargets.onWordCommitted(committed, typed, mayLearn)
    }

    /** From MynaAim.onTap: [code] typed text. Anything but a letter, an apostrophe or a space ends the chain. */
    fun onText(code: Int) {
        if (code == ' '.code || code == '\''.code || code == '’'.code || Character.isLetter(code)) return
        chain.breakChain()
    }

    fun onStartInput(isPrivate: Boolean) {
        session++
        if (isPrivate) forget()
    }

    fun forget() {
        chain.forget()
        MynaKeyTargets.forgetHeld()
    }
}
