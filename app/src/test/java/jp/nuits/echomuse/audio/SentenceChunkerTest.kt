package jp.nuits.echomuse.audio

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class SentenceChunkerTest {
    @Test
    fun splitsFirstSentenceWhenLongEnoughAndFlushesTailOnDone() {
        val chunker = SentenceChunker()
        assertTrue(chunker.onDelta("r1", "こんにちは").isEmpty())
        assertEquals(listOf("こんにちは。"), chunker.onDelta("r1", "。元気"))
        assertTrue(chunker.onDelta("r1", "ですか？").isEmpty())
        assertEquals(listOf("元気ですか？"), chunker.onDone("r1", "こんにちは。元気ですか？"))
    }

    @Test
    fun mergesTinyOpeningInterjectionWithFollowingSentence() {
        val chunker = SentenceChunker(minFirstChars = 6, minSubsequentChars = 18)
        // "はい。" is only 3 chars — merges with the next phrase instead of a 2-char TTS call.
        assertTrue(chunker.onDelta("r1", "はい。").isEmpty())
        assertEquals(listOf("はい。了解だよ。"), chunker.onDelta("r1", "了解だよ。"))
        assertTrue(chunker.onDelta("r1", "今すぐ調べるね。").isEmpty())
        assertEquals(
            listOf("今すぐ調べるね。少しだけ待っててね。"),
            chunker.onDelta("r1", "少しだけ待っててね。"),
        )
        assertTrue(chunker.onDelta("r1", "完了したよ。").isEmpty())
        assertEquals(listOf("完了したよ。"), chunker.onDone("r1", ""))
    }

    @Test
    fun splitsLongSentenceAtJapaneseComma() {
        val chunker = SentenceChunker(maxChunkLength = 30)
        val long = "今日は天気がとても良いので、" + "あいうえおかきくけこさしすせそたちつてと"
        val out = chunker.onDelta("r1", long)
        assertEquals(1, out.size)
        assertEquals("今日は天気がとても良いので、", out[0])
        assertEquals(listOf("あいうえおかきくけこさしすせそたちつてと"), chunker.flushIdle(minChars = 1))
    }

    @Test
    fun suppressesDuplicateSentences() {
        val chunker = SentenceChunker()
        assertEquals(listOf("おはようございます！"), chunker.onDelta("r1", "おはようございます！"))
        assertTrue(chunker.onDelta("r1", "おはようございます！").isEmpty())
        assertTrue(chunker.onDone("r1", "おはようございます！").isEmpty())
    }

    @Test
    fun onDoneFallbackEmitsAllSentencesWhenNoDeltasArrived() {
        val chunker = SentenceChunker()
        assertEquals(
            listOf("承知しました。", "少し待ってね。"),
            chunker.onDone("r2", "承知しました。少し待ってね。"),
        )
    }
}
