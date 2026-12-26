package jp.nuits.echomuse.ui

internal enum class PeekEdge {
    LEFT,
    RIGHT,
}

internal object StandbyPeekPlanner {
    fun canPeek(
        standbyVisible: Boolean,
        peekEnabled: Boolean,
        nightDimEnabled: Boolean,
        motionAnimating: Boolean,
    ): Boolean = standbyVisible && peekEnabled && !nightDimEnabled && !motionAnimating

    fun pickEdge(avatarOnLeft: Boolean): PeekEdge =
        if (avatarOnLeft) PeekEdge.RIGHT else PeekEdge.LEFT
}
