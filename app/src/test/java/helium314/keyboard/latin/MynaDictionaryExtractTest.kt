// SPDX-License-Identifier: GPL-3.0-only
package helium314.keyboard.latin

import helium314.keyboard.latin.dictionary.DictionaryInfoUtils
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import java.io.File
import java.util.Locale
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * Myna: two loads of the same language at first start (two resetDictionaries 200 ms apart) used to extract the built-in
 * dictionary into the same file at once; one read the other's half-written file, failed and deleted it, and English
 * came up without its main dictionary. Extraction now writes a temporary file outside the locale folder and moves it
 * into place in one step.
 */
@RunWith(RobolectricTestRunner::class)
class MynaDictionaryExtractTest {
    @Test fun `parallel extractions leave one whole dictionary and no temporary files`() {
        org.robolectric.shadows.ShadowLog.stream = System.out
        val context = RuntimeEnvironment.getApplication()
        val locale = Locale.forLanguageTag("hi-Latn")
        val name = "main_hi-Latn.dict"
        val expected = context.assets.open("dicts/$name").use { it.readBytes() }
        val pool = Executors.newFixedThreadPool(4)
        val start = CountDownLatch(1)
        val results = (1..4).map {
            pool.submit<File?> { start.await(); DictionaryInfoUtils.extractAssetsDictionary(name, locale, context) }
        }
        start.countDown()
        val files = results.map { it.get(60, TimeUnit.SECONDS) }
        pool.shutdown()
        assertTrue(files.all { it != null })
        val target = files.first()!!
        assertContentEquals(expected, target.readBytes())
        // the locale folder holds only the dictionary: no temporary file a loader would take for one
        assertEquals(listOf("main.dict"), target.parentFile!!.list()!!.toList())
        val root = File(DictionaryInfoUtils.getWordListCacheDirectory(context))
        assertTrue(root.listFiles()!!.none { it.name.startsWith(".extracting-") })
    }
}
