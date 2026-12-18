// SPDX-License-Identifier: GPL-3.0-only
package helium314.keyboard.latin

import kotlin.test.Test
import kotlin.test.assertEquals

class MynaGboardDefaultsTest {
    @Test fun aHandPickedHeightKeepsItsSizeOnAWidePhone() {
        // 411dp wide: the old default was 0.618 x 411 = 254dp of keys, the new one 0.5883 x 411 = 241.8dp
        val ratio = MynaGboardDefaults.heightRatio(411f, 914f)
        assertEquals(0.618f / 0.5883f, ratio, 1e-4f)
        // someone who picked 90% had 228.6dp; 90% x 1.0505 of 241.8dp is the same 228.6dp
        val kept = MynaGboardDefaults.keptHeightScale(0.9f, ratio)
        assertEquals(0.9f * 254.0f, kept * 241.8f, 0.2f)
    }

    @Test fun aHandPickedHeightWithTheNumberRowKeepsItsSize() {
        // 411 x 914dp: the old number-row height was min(205.6 x 1.33, 0.46 x 914) = 273.4dp (above the 254dp minimum),
        // the new one 241.8 x 1.2 = 290.2dp: a stored scale must shrink, not grow by the 4-row ratio (that gave ~305dp)
        val ratio = MynaGboardDefaults.heightRatio(411f, 914f, numberRow = true)
        assertEquals(205.6f * 1.33f / (0.5883f * 411f * 1.2f), ratio, 1e-4f)
        val kept = MynaGboardDefaults.keptHeightScale(1f, ratio)
        assertEquals(273.4f, kept * 0.5883f * 411f * 1.2f, 0.3f)
    }

    @Test fun narrowPhonesWhereTheFixedDefaultWinsAreUntouched() {
        // 320dp wide: both minimums (197.8dp, 188.3dp) are below the 205.6dp default, so nothing changed there
        assertEquals(1f, MynaGboardDefaults.heightRatio(320f, 570f), 1e-6f)
    }

    @Test fun theSlidersRangeHolds() {
        assertEquals(1.5f, MynaGboardDefaults.keptHeightScale(1.48f, 1.05f), 1e-6f)
        assertEquals(0.3f, MynaGboardDefaults.keptHeightScale(0.2f, 1.05f), 1e-6f)
    }

    @Test fun nonsenseScreensChangeNothing() {
        assertEquals(1f, MynaGboardDefaults.heightRatio(0f, 900f), 1e-6f)
    }
}
