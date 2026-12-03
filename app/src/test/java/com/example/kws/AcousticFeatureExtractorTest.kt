package com.example.kws

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.PI
import kotlin.math.sin

class AcousticFeatureExtractorTest {

    @Test
    fun `PcmRingBuffer preserves chronological order across wrap-around`() {
        val ring = PcmRingBuffer(capacitySamples = 10)
        ring.write(ShortArray(6) { (it + 1).toShort() }, 6)
        ring.write(ShortArray(7) { (it + 7).toShort() }, 7) // wraps past 10; total 13 -> last 10 are 4..13

        val lastFive = ring.readLast(5)
        assertEquals(listOf<Short>(9, 10, 11, 12, 13), lastFive.toList())

        val allBuffered = ring.readLast(20)
        assertEquals(listOf<Short>(4, 5, 6, 7, 8, 9, 10, 11, 12, 13), allBuffered.toList())
    }

    @Test
    fun `AdaptiveVad stays quiet on low noise and triggers on voiced speech burst`() {
        val vad = AdaptiveVad(sampleRate = 16_000, hangoverFrames = 5, minSpeechFrames = 5)
        val frameSize = 320

        // 15 quiet frames (~300ms)
        val quietFrame = ShortArray(frameSize) { (it % 7).toShort() }
        repeat(15) {
            val res = vad.processFrame(quietFrame, frameSize)
            assertFalse(res.isSpeechActive)
            assertFalse(res.utteranceJustCompleted)
        }

        // 12 voiced 350Hz frames (~240ms)
        val voicedFrame = ShortArray(frameSize) { idx ->
            (sin(2.0 * PI * 350.0 * idx / 16_000.0) * 9000.0).toInt().toShort()
        }
        var detectedActive = false
        repeat(12) {
            val res = vad.processFrame(voicedFrame, frameSize)
            if (res.isSpeechActive) detectedActive = true
        }
        assertTrue(detectedActive)

        // Hangover silence completes utterance
        var completed = false
        repeat(8) {
            val res = vad.processFrame(quietFrame, frameSize)
            if (res.utteranceJustCompleted) completed = true
        }
        assertTrue(completed)
    }

    @Test
    fun `MfccDtwSpotter scores matching synthetic contour much higher than mismatched signal`() {
        val sampleRate = 16_000
        val totalSamples = 12_800 // 0.8s

        // Synthetic two-syllable speech-like sweep ("Hey" -> "Mona")
        fun makeTemplateSweep(freqStart: Double, freqEnd: Double, amp: Double): ShortArray {
            return ShortArray(totalSamples) { i ->
                val t = i.toDouble() / sampleRate
                val progress = i.toDouble() / totalSamples
                val freq = freqStart + (freqEnd - freqStart) * progress
                val envelope = if (i in 4_800..6_000) 0.1 else 1.0 // brief syllable dip
                (sin(2.0 * PI * freq * t) * amp * envelope).toInt().toShort()
            }
        }

        val enrolled = makeTemplateSweep(320.0, 950.0, 10_000.0)
        val samePhraseSlightlyDifferentPitch = makeTemplateSweep(335.0, 975.0, 8_500.0)
        val completelyDifferentPhrase = makeTemplateSweep(2_800.0, 1_400.0, 10_000.0)

        val enrolledMfcc = MfccDtwSpotter.extractMfccSequence(enrolled)
        val positiveMfcc = MfccDtwSpotter.extractMfccSequence(samePhraseSlightlyDifferentPitch)
        val negativeMfcc = MfccDtwSpotter.extractMfccSequence(completelyDifferentPhrase)

        assertTrue(enrolledMfcc.size > 20)

        val positiveScore = MfccDtwSpotter.bestMatchScore(positiveMfcc, listOf(enrolledMfcc))
        val negativeScore = MfccDtwSpotter.bestMatchScore(negativeMfcc, listOf(enrolledMfcc))

        assertTrue("Expected positiveScore ($positiveScore) > 0.70", positiveScore > 0.70f)
        assertTrue(
            "Expected positiveScore ($positiveScore) > negativeScore ($negativeScore)",
            positiveScore > negativeScore + 0.15f
        )
    }
}
