package jp.nuits.echomuse.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class StandbyPeekTest {

    @Test
    fun canPeek_allowsOnlyWhenBrightStandbyIdleAndEnabled() {
        assertTrue(StandbyPeekPlanner.canPeek(true, true, false, false))
        assertFalse(StandbyPeekPlanner.canPeek(false, true, false, false))
        assertFalse(StandbyPeekPlanner.canPeek(true, false, false, false))
        assertFalse(StandbyPeekPlanner.canPeek(true, true, true, false))
        assertFalse(StandbyPeekPlanner.canPeek(true, true, false, true))
    }

    @Test
    fun pickEdge_choosesOppositeSideFromMainAvatar() {
        assertEquals(PeekEdge.LEFT, StandbyPeekPlanner.pickEdge(avatarOnLeft = false))
        assertEquals(PeekEdge.RIGHT, StandbyPeekPlanner.pickEdge(avatarOnLeft = true))
    }
}
