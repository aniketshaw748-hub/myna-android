// SPDX-License-Identifier: GPL-3.0-only
package helium314.keyboard.keyboard.clipboard

import com.aniket.voicebubble.VaultIndex
import com.aniket.voicebubble.VaultIndex.Kind
import helium314.keyboard.keyboard.clipboard.MynaVaultSections.Entry
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class MynaVaultSectionsTest {
    private fun item(id: String, kind: Kind, label: String = id) = VaultIndex.Item(id, kind, label)

    private val mixed = listOf(
        item("a1", Kind.SECRET), item("t1", Kind.TEXT), item("p1", Kind.IMAGE), item("t2", Kind.TEXT),
        item("f1", Kind.FILE), item("a2", Kind.SECRET), item("p2", Kind.IMAGE),
    )

    @Test fun passwordBoxPutsPasswordsFirst() {
        assertEquals(listOf(Kind.SECRET, Kind.TEXT, Kind.IMAGE, Kind.FILE), MynaVaultSections.kinds(mixed, passwordBox = true))
    }

    @Test fun chatPutsTextAndPicturesFirstAndPasswordsLast() {
        assertEquals(listOf(Kind.TEXT, Kind.IMAGE, Kind.FILE, Kind.SECRET), MynaVaultSections.kinds(mixed, passwordBox = false))
    }

    @Test fun kindsWithoutItemsAreLeftOut() {
        assertEquals(listOf(Kind.TEXT), MynaVaultSections.kinds(listOf(item("t", Kind.TEXT)), passwordBox = true))
    }

    @Test fun buildGroupsByKindInTheIndexOrderWithHeadersAndCounts() {
        val e = MynaVaultSections.build(mixed, passwordBox = false)
        assertEquals(Entry.Header(Kind.TEXT, 2), e[0])
        assertEquals(listOf("t1", "t2"), e.subList(1, 3).map { (it as Entry.Item).item.id })
        assertTrue((e[1] as Entry.Item).first && !(e[1] as Entry.Item).last)
        assertTrue((e[2] as Entry.Item).last)
        assertEquals(Entry.Header(Kind.IMAGE, 2), e[3])
        assertEquals(Entry.Header(Kind.SECRET, 2), e[8])
        assertEquals(11, e.size) // 4 headers + 7 items, no hint above 3 items
    }

    @Test fun railAndHeaderCountTheSameRowsIncludingDetailsUnderText() {
        val doc = VaultIndex.Item("d1", Kind.IMAGE, "Aadhaar", details = listOf(VaultIndex.Detail("Number", "123456789012")))
        val items = mixed + doc
        assertEquals(3, MynaVaultSections.count(items, Kind.TEXT))   // 2 texts + 1 detail
        assertEquals(3, MynaVaultSections.count(items, Kind.IMAGE))
        assertEquals(2, MynaVaultSections.count(items, Kind.SECRET))
        val headers = MynaVaultSections.build(items, passwordBox = false).filterIsInstance<Entry.Header>()
        for (h in headers) assertEquals(MynaVaultSections.count(items, h.kind), h.count)
    }

    @Test fun hintOnlyForOneToThreeItems() {
        assertTrue(MynaVaultSections.build(mixed.take(1), false).last() == Entry.Hint)
        assertTrue(MynaVaultSections.build(mixed.take(3), false).last() == Entry.Hint)
        assertTrue(MynaVaultSections.build(mixed.take(4), false).none { it == Entry.Hint })
        assertTrue(MynaVaultSections.build(emptyList(), false).isEmpty())
    }

    @Test fun theQuestionSitsRightUnderItsPasswordWhichIsThenNotTheLastRow() {
        val e = MynaVaultSections.build(mixed, passwordBox = false, confirmId = "a2")
        val at = e.indexOfFirst { it is Entry.Confirm }
        assertEquals("a2", (e[at - 1] as Entry.Item).item.id)
        assertTrue(!(e[at - 1] as Entry.Item).last)
        assertEquals(Entry.Confirm("a2"), e[at])
        // a question for something that is not a password is never shown
        assertTrue(MynaVaultSections.build(mixed, false, confirmId = "t1").none { it is Entry.Confirm })
    }

    @Test fun picturesTakeOneColumnEverythingElseTheRow() {
        val e = MynaVaultSections.build(mixed, passwordBox = false)
        for (x in e) {
            val expected = if (x is Entry.Item && x.item.kind == Kind.IMAGE) 1 else 4
            assertEquals(expected, MynaVaultSections.spanSize(x, 4))
        }
        assertEquals(4, MynaVaultSections.spanSize(null, 4))
    }

    @Test fun columnsFollowTheListWidth() {
        assertEquals(4, MynaVaultSections.columns(355f)) // 411dp phone
        assertEquals(3, MynaVaultSections.columns(304f)) // 360dp phone
        assertEquals(3, MynaVaultSections.columns(120f))
        assertEquals(5, MynaVaultSections.columns(900f))
    }

    @Test fun railHighlightsTheSectionAtTheTop() {
        val e = MynaVaultSections.build(mixed, passwordBox = false)
        // [0]H text [1] [2] [3]H pic [4] [5] [6]H file [7] [8]H pw [9] [10]
        assertEquals(Kind.TEXT, MynaVaultSections.inView(e, 0, 4, atEnd = false))
        assertEquals(Kind.TEXT, MynaVaultSections.inView(e, 2, 6, atEnd = false))
        assertEquals(Kind.IMAGE, MynaVaultSections.inView(e, 3, 7, atEnd = false))
        assertEquals(Kind.FILE, MynaVaultSections.inView(e, 7, 9, atEnd = false))
        // scrolled to the end: the short last section is highlighted once its header shows
        assertEquals(Kind.SECRET, MynaVaultSections.inView(e, 5, 9, atEnd = true))
        assertEquals(Kind.IMAGE, MynaVaultSections.inView(e, 4, 7, atEnd = true))
        assertNull(MynaVaultSections.inView(emptyList(), 0, 0, false))
        assertEquals(mapOf(Kind.TEXT to 0, Kind.IMAGE to 3, Kind.FILE to 6, Kind.SECRET to 8), MynaVaultSections.starts(e))
        assertEquals(Entry.Header(Kind.IMAGE, 2), MynaVaultSections.headerFor(e, 5))
    }

    @Test fun bottomRowLeavesWithThePageBeforeTheVaultAndComesBackAfterIt() {
        val vault = 2
        assertEquals(0f, MynaVaultSections.bottomRowShift(0f, vault))
        assertEquals(0f, MynaVaultSections.bottomRowShift(1f, vault))
        assertEquals(-0.5f, MynaVaultSections.bottomRowShift(1.5f, vault))
        assertEquals(-1f, MynaVaultSections.bottomRowShift(2f, vault))
        assertEquals(0.5f, MynaVaultSections.bottomRowShift(2.5f, vault))
        assertEquals(0f, MynaVaultSections.bottomRowShift(3f, vault))
        assertEquals(0f, MynaVaultSections.bottomRowShift(1f, -1))
    }

    @Test fun sizesAndPreviews() {
        assertEquals("88 KB", MynaVaultSections.size(88 * 1024))
        assertEquals("1.8 MB", MynaVaultSections.size((1.8 * 1024 * 1024).toLong()))
        assertEquals("2 MB", MynaVaultSections.size(2L * 1024 * 1024))
        assertEquals("", MynaVaultSections.size(0))
        assertEquals("Flat 3B, Station Road", MynaVaultSections.preview("  Flat 3B,\n  Station Road\n"))
        assertEquals(160, MynaVaultSections.preview("x".repeat(500)).length)
    }
}
