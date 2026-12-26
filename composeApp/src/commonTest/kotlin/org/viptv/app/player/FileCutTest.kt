package org.viptv.app.player

import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class FileCutTest {
    private fun minutes(value: Int) = value * 60_000L

    @Test fun aWholeFileOfATitleListedLongerEndsNormally() {
        for (size in FileSize.entries) assertFalse(endsAtACut(minutes(42) - 500, minutes(42), size, damaged = false), "$size")
    }

    @Test fun lessThanAMinuteMissingEndsNormally() =
        assertFalse(endsAtACut(minutes(120) - 20_000, minutes(120), FileSize.RunsPast, damaged = true))

    @Test fun aFileThatEndsLongBeforeItsOwnLengthIsCut() {
        assertTrue(endsAtACut(minutes(108), minutes(120), FileSize.RunsPast, damaged = false))
        assertTrue(endsAtACut(minutes(108), minutes(120), FileSize.Undeclared, damaged = false))
        assertTrue(endsAtACut(minutes(119), minutes(120), FileSize.Undeclared, damaged = false))
    }

    @Test fun aWholeFileWhoseHeaderSaysTooMuchEndsNormally() =
        assertFalse(endsAtACut(minutes(115), minutes(120), FileSize.Whole, damaged = false))

    @Test fun damageWithNothingBehindItIsACut() =
        assertTrue(endsAtACut(minutes(108), minutes(120), FileSize.Whole, damaged = true))

    @Test fun withoutALengthOnlyAnotherSignCounts() {
        assertFalse(endsAtACut(minutes(42), null, FileSize.Undeclared, damaged = false))
        assertFalse(endsAtACut(minutes(42), null, FileSize.Whole, damaged = false))
        assertTrue(endsAtACut(minutes(42), null, FileSize.RunsPast, damaged = false))
        assertTrue(endsAtACut(minutes(42), null, FileSize.Undeclared, damaged = true))
    }
}
