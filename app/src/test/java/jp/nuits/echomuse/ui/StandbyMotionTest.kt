package jp.nuits.echomuse.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class StandbyMotionTest {

    @Test
    fun iconProgress_startsAtZeroAndEndsAtOneForAllCounts() {
        for (count in listOf(3, 4, 5)) {
            for (i in 0 until count) {
                assertEquals(
                    "count=$count index=$i at t=0",
                    0f,
                    StandbyMotion.iconProgress(0f, i, count),
                    1e-6f,
                )
                assertEquals(
                    "count=$count index=$i at t=1",
                    1f,
                    StandbyMotion.iconProgress(1f, i, count),
                    1e-6f,
                )
            }
            assertTrue(
                "count=$count mid-animation should stagger",
                StandbyMotion.iconProgress(0.5f, 0, count) >
                    StandbyMotion.iconProgress(0.5f, count - 1, count),
            )
        }
    }
}
