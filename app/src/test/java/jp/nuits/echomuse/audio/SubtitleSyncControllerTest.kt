package jp.nuits.echomuse.audio

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SubtitleSyncControllerTest {

    @Test
    fun `progressive reveal advances monotonically as headFrames increases`() {
        val controller = SubtitleSyncController(sampleRate = 24_000)
        val text = "こんにちは、元気ですか。"
        val seg = controller.beginPcmSegment(text = text, isNewResponse = false, startFrame = 0L)
        assertTrue(controller.hasPendingSegments())

        val first = controller.tickPcm(headFrames = 2_400L, nowMs = 100L)
        assertNotNull(first)
        assertTrue(first!!.isNotEmpty())
        assertTrue(first.length < text.length)
        assertTrue(text.startsWith(first))

        // Same head position returns null (no duplicate emit)
        assertNull(controller.tickPcm(headFrames = 2_400L, nowMs = 133L))

        val mid = controller.tickPcm(headFrames = 24_000L, nowMs = 1_000L)
        assertNotNull(mid)
        assertTrue(mid!!.length >= first.length)
        assertTrue(text.startsWith(mid))
        // Still streaming: must not reveal the very last character before finishPcmSegment
        assertTrue(mid.length < text.length)

        // Finish with shorter endFrame must remain monotonic (never shrink)
        controller.finishPcmSegment(seg, endFrame = 28_000L, nowMs = 1_050L)
        val afterFinish = controller.tickPcm(headFrames = 24_000L, nowMs = 1_060L)
        if (afterFinish != null) {
            assertTrue(afterFinish.length >= mid.length)
        }

        // Reaching endFrame completes the segment and clears pending state
        val done = controller.tickPcm(headFrames = 28_000L, nowMs = 1_200L)
        assertEquals(text, done ?: afterFinish)
        assertFalse(controller.hasPendingSegments())
    }

    @Test
    fun `second segment waits for its startFrame and adds paragraph break on new response`() {
        val controller = SubtitleSyncController(sampleRate = 24_000)
        val seg1 = controller.beginPcmSegment(text = "最初の文です。", isNewResponse = false, startFrame = 0L)
        controller.finishPcmSegment(seg1, endFrame = 20_000L, nowMs = 500L)
        controller.beginPcmSegment(text = "次の応答です。", isNewResponse = true, startFrame = 20_000L)

        val midSeg1 = controller.tickPcm(headFrames = 10_000L, nowMs = 550L)
        assertNotNull(midSeg1)
        assertTrue("最初の文です。".startsWith(midSeg1!!))

        val boundary = controller.tickPcm(headFrames = 20_000L, nowMs = 800L)
        assertNotNull(boundary)
        assertTrue(boundary!!.startsWith("最初の文です。\n\n"))
        assertTrue(boundary.length > "最初の文です。\n\n".length)
    }

    @Test
    fun `hal stall fallback completes final characters when head stops advancing`() {
        val controller = SubtitleSyncController(sampleRate = 24_000)
        val text = "最後まで表示します。"
        val seg = controller.beginPcmSegment(text = text, isNewResponse = false, startFrame = 0L)
        controller.finishPcmSegment(seg, endFrame = 24_000L, nowMs = 1_000L)

        // Head stalls partway through the segment (before full text is revealed)
        val partial = controller.tickPcm(headFrames = 12_000L, nowMs = 1_050L)
        assertNotNull(partial)
        assertTrue(partial!!.length < text.length)
        // Within grace window: still waiting for playback head
        assertNull(controller.tickPcm(headFrames = 12_000L, nowMs = 1_250L))
        // After both write grace (300ms) and head stall grace (250ms): completes full text
        val completed = controller.tickPcm(headFrames = 12_000L, nowMs = 1_310L)
        assertEquals(text, completed)
        assertFalse(controller.hasPendingSegments())
    }

    @Test
    fun `onInterrupt keeps revealed prefix and discards unplayed tail`() {
        val controller = SubtitleSyncController(sampleRate = 24_000)
        val seg1 = controller.beginPcmSegment(text = "あいうえおかきくけこ", isNewResponse = false, startFrame = 0L)
        controller.finishPcmSegment(seg1, endFrame = 48_000L, nowMs = 200L)
        controller.beginPcmSegment(text = "まだ話していない文", isNewResponse = false, startFrame = 48_000L)

        val revealed = controller.tickPcm(headFrames = 12_000L, nowMs = 500L)
        assertNotNull(revealed)
        assertTrue(revealed!!.length in 1 until "あいうえおかきくけこ".length)

        // Interrupting keeps exact revealed prefix and clears remaining segments
        assertNull(controller.onInterrupt())
        assertFalse(controller.hasPendingSegments())

        // Subsequent segment appends right after the interrupted prefix
        val seg3 = controller.beginPcmSegment(text = "新しい話", isNewResponse = true, startFrame = 0L)
        controller.finishPcmSegment(seg3, endFrame = 10_000L, nowMs = 700L)
        val after = controller.tickPcm(headFrames = 10_000L, nowMs = 800L)
        assertEquals("$revealed\n\n新しい話", after)
    }

    @Test
    fun `subtitle output is capped at 2400 characters`() {
        val controller = SubtitleSyncController(sampleRate = 24_000)
        val longText = "あ".repeat(2600)
        val seg = controller.beginPcmSegment(text = longText, isNewResponse = false, startFrame = 0L)
        controller.finishPcmSegment(seg, endFrame = 100_000L, nowMs = 1_000L)

        val emitted = controller.tickPcm(headFrames = 100_000L, nowMs = 1_100L)
        assertNotNull(emitted)
        assertEquals(SubtitleSyncController.MAX_SUBTITLE_CHARS, emitted!!.length)
    }

    @Test
    fun `mp3 progressive reveal and finish`() {
        val controller = SubtitleSyncController(sampleRate = 24_000)
        val text = "テストの文章です。"
        val est = controller.beginMp3Segment(text, isNewResponse = false, nowMs = 0L)
        assertTrue(est >= 300L)

        val mid = controller.tickMp3(text, elapsedMs = est / 2L, estimatedMs = est)
        assertNotNull(mid)
        assertTrue(mid!!.length in 1 until text.length)

        val done = controller.finishMp3Segment(text, actualElapsedMs = est)
        assertEquals(text, done)
        assertFalse(controller.hasPendingSegments())
    }

    @Test
    fun `appendCommittedLine inserts paragraph break before next reply segment`() {
        val controller = SubtitleSyncController(sampleRate = 24_000)
        val userLine = controller.appendCommittedLine("あなた: こんにちは")
        assertEquals("あなた: こんにちは", userLine)

        val seg = controller.beginPcmSegment(text = "こんにちは！", isNewResponse = true, startFrame = 0L)
        controller.finishPcmSegment(seg, endFrame = 20_000L, nowMs = 500L)

        val first = controller.tickPcm(headFrames = 5_000L, nowMs = 600L)
        assertNotNull(first)
        assertTrue(first!!.startsWith("あなた: こんにちは\n\n"))

        val done = controller.tickPcm(headFrames = 20_000L, nowMs = 900L)
        assertEquals("あなた: こんにちは\n\nこんにちは！", done)
    }
}
