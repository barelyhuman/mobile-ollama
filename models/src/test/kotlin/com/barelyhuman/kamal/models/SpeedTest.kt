package com.barelyhuman.kamal.models

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class SpeedTest {
    @Test fun `a 2_5 GB file is about 4 tokens a second`() {
        assertEquals(4, estimatedTokensPerSecond(2_497_281_120))
        assertEquals("about 4 tok/s, slow", speedNote(2_497_281_120))
    }

    @Test fun `a 1_1 GB file is about 9 tokens a second`() {
        assertEquals(9, estimatedTokensPerSecond(1_107_409_472))
        assertEquals("about 9 tok/s", speedNote(1_107_409_472))
    }

    @Test fun `small models read fast and huge ones are useless`() {
        assertEquals(28, estimatedTokensPerSecond(387_000_000))
        assertEquals("about 1 tok/s, too slow to read", speedNote(6_000_000_000))
        assertEquals("about 5 tok/s, slow", speedNote(2_100_000_000))
    }

    @Test fun `an unknown size says nothing`() {
        assertNull(estimatedTokensPerSecond(0))
        assertNull(speedNote(0))
    }
}
