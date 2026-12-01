package com.barelyhuman.kamal.ui

import org.junit.Assert.assertEquals
import org.junit.Test

class RelativeAgeTest {
    private val now = 10_000_000_000L
    private val min = 60_000L
    private val hour = 60 * min
    private val day = 24 * hour
    private fun ago(ms: Long) = relativeAge(now - ms, now)

    @Test fun `buckets`() {
        assertEquals("now", ago(0))
        assertEquals("now", ago(59_999))
        assertEquals("1m", ago(min))
        assertEquals("5m", ago(5 * min + 1))
        assertEquals("59m", ago(hour - 1))
        assertEquals("1h", ago(hour))
        assertEquals("3h", ago(3 * hour))
        assertEquals("23h", ago(day - 1))
        assertEquals("1d", ago(day))
        assertEquals("6d", ago(7 * day - 1))
        assertEquals("1w", ago(7 * day))
        assertEquals("2w", ago(15 * day))
        assertEquals("1y", ago(366 * day))
    }

    @Test fun `a future timestamp reads as now`() = assertEquals("now", relativeAge(now + day, now))

    @Test fun `status words`() {
        assertEquals("Approve", threadStateText(ThreadStatus.NeedsApproval, 0, now))
        assertEquals("New reply", threadStateText(ThreadStatus.NewReply, 0, now))
        assertEquals("Running", threadStateText(ThreadStatus.Running, 0, now))
        assertEquals("Failed", threadStateText(ThreadStatus.Failed, 0, now))
        assertEquals("Stopped", threadStateText(ThreadStatus.Stopped, 0, now))
        assertEquals("Interrupted", threadStateText(ThreadStatus.Interrupted, 0, now))
    }

    @Test fun `no status shows the age`() = assertEquals("3h", threadStateText(null, now - 3 * hour, now))
}
