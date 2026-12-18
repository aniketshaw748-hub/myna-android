// SPDX-License-Identifier: GPL-3.0-only
package helium314.keyboard.latin.suggestions

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class MynaEmojiTriggerMemoryTest {
    private val twoMinutes = 120_000L

    @Test fun `words are reused within the same field for two minutes`() {
        val m = MynaEmojiTriggerMemory(twoMinutes)
        m.newField()
        m.remember(listOf("pizza"), learningAllowed = true, now = 1_000)
        assertEquals(listOf("pizza"), m.recent(1_000 + 60_000))
        assertEquals(emptyList(), m.recent(1_000 + twoMinutes))
        assertEquals("pizza", m.lastInField())
    }

    @Test fun `a new field forgets the words of the previous one`() {
        val m = MynaEmojiTriggerMemory(twoMinutes)
        m.newField()
        m.remember(listOf("some", "private query"), learningAllowed = true, now = 1_000)
        m.newField() // e.g. from a browser to a chat app
        assertEquals(emptyList(), m.recent(2_000))
        assertNull(m.lastInField())
    }

    @Test fun `nothing is remembered where learning is not allowed`() {
        val m = MynaEmojiTriggerMemory(twoMinutes)
        m.newField()
        m.remember(listOf("hello"), learningAllowed = true, now = 1_000)
        m.remember(listOf("secret"), learningAllowed = false, now = 2_000) // incognito, no-learning, personalisation off
        assertEquals(emptyList(), m.recent(3_000))
        assertNull(m.lastInField())
    }
}
