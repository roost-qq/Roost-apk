package io.github.roostqq.mobile

import org.junit.Assert.*
import org.junit.Test

class PhoneLayoutTest {
    @Test fun compactPhonesKeepTheStatusAndPrimaryActionVisible() {
        val small = PhoneLayout(320, 568, 1f)
        assertTrue(small.narrow && small.compact)
        assertFalse(small.inlineDock)
        assertFalse(small.counterRows)
        assertTrue(small.width - 2 * small.margin - small.artInset - 17 >= 160)
        val common = PhoneLayout(360, 640, 1f)
        assertFalse(common.narrow || common.stack)
        assertFalse(common.inlineDock)
        assertTrue(common.width - 2 * common.margin - common.artInset - 17 >= 180)
    }

    @Test fun increasedFontSizePreservesSpaceForLabelsAndCounters() {
        val reading = PhoneLayout(360, 760, 1.5f)
        assertTrue(reading.large)
        assertTrue(reading.stack)
        assertTrue(reading.inlineDock)
        assertTrue(reading.counterRows)
        assertTrue(reading.artInset < PhoneLayout(360, 760, 1f).artInset)
        assertTrue(PhoneLayout(320, 520, 2f).counterRows)
    }

    @Test fun landscapeKeepsActionsInScrollContentAndTabletsUseTheAvailableWidth() {
        assertTrue(PhoneLayout(740, 350, 1f).inlineDock)
        val wide = PhoneLayout(700, 980, 1.4f)
        assertFalse(wide.counterRows)
        assertFalse(wide.stack)
        assertTrue(wide.inlineDock)
        assertEquals(22, wide.margin)
    }
}
