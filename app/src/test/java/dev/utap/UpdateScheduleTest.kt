package dev.utap

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class UpdateScheduleTest {
    @Test fun automaticChecksRespectOptOutIntervalAndClockRollback() {
        val now = 1_800_000_000_000L
        assertFalse(shouldCheckUpdates(false, 0, now))
        assertTrue(shouldCheckUpdates(true, 0, now))
        assertFalse(shouldCheckUpdates(true, now - 86_399_999, now))
        assertTrue(shouldCheckUpdates(true, now - 86_400_000, now))
        assertTrue(shouldCheckUpdates(true, now + 1, now))
    }
}
