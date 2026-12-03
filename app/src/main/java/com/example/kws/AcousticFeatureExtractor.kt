package com.example.kws

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.ln
import kotlin.math.log10
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Fixed-capacity circular buffer for 16kHz mono PCM audio frames.
 * Zero allocations during steady-state writes so low-power standby listening avoids GC wakeups.
 */
class PcmRingBuffer(val capacitySamples: Int = 28_800) { // 1.8s at 16kHz
    private val buffer = ShortArray(capacitySamples)
    private var writePos = 0
    private var totalWritten = 0L

    @Synchronized
    fun write(samples: ShortArray, length: Int) {
        val count = min(length, samples.size)
        for (i in 0 until count) {
            buffer[writePos] = samples[i]
            writePos = (writePos + 1) % capacitySamples
        }
        totalWritten += count
    }

    @Synchronized
    fun readLast(requestedSamples: Int): ShortArray {
        val available = min(requestedSamples.toLong(), min(totalWritten, capacitySamples.toLong())).toInt()
        if (available <= 0) return ShortArray(0)
        val out = ShortArray(available)
        var readIdx = (writePos - available + capacitySamples) % capacitySamples
        for (i in 0 until available) {
            out[i] = buffer[readIdx]
            readIdx = (readIdx + 1) % capacitySamples
        }
        return out
    }

    @Synchronized
    fun clear() {
        buffer.fill(0)
        writePos = 0
        totalWritten = 0L
    }
}

data class VadFrameResult(
    val isSpeechActive: Boolean,
    val utteranceJustCompleted: Boolean,
    val rms: Float,
    val dbFs: Float,
    val utteranceSampleCount: Int
)

/**
 * Lightweight, adaptive Voice Activity Detector (VAD) operating on 20ms PCM frames.
 * Adapts to ambient room noise so only real speech bursts wake heavier MFCC/DTW classification.
 */
class AdaptiveVad(
    private val sampleRate: Int = 16_000,
    private val minSpeechRms: Float = 280f,
    private val snrMultiplier: Float = 2.6f,
    private val hangoverFrames: Int = 16,      // ~320ms pause tolerance between "Hey" and "Mona"
    private val minSpeechFrames: Int = 10,     // >= 200ms of speech
    private val maxSpeechFrames: Int = 80      // <= 1.6s utterance window
) {
    private var noiseFloor = 180f
    private var activeSpeechFrames = 0
    private var totalSegmentFrames = 0
    private var silenceHangoverCount = 0
    private var inUtterance = false

    fun reset() {
        noiseFloor = 180f
        activeSpeechFrames = 0
        totalSegmentFrames = 0
        silenceHangoverCount = 0
        inUtterance = false
    }

    fun processFrame(frame: ShortArray, length: Int): VadFrameResult {
        if (length <= 0) {
            return VadFrameResult(false, false, 0f, -60f, 0)
        }

        var sumSq = 0.0
        var zeroCrossings = 0
        var prevSample = frame[0].toInt()
        for (i in 0 until length) {
            val s = frame[i].toInt()
            sumSq += s.toDouble() * s.toDouble()
            if ((s >= 0 && prevSample < 0) || (s < 0 && prevSample >= 0)) {
                zeroCrossings++
            }
            prevSample = s
        }

        val rms = sqrt(sumSq / length).toFloat()
        val zcr = zeroCrossings.toFloat() / length.toFloat()
        val normalizedRms = (rms / 32768f).coerceAtLeast(1e-5f)
        val dbFs = (20f * log10(normalizedRms)).coerceIn(-60f, 0f)

        val threshold = max(minSpeechRms, noiseFloor * snrMultiplier)
        // Human speech typically has moderate ZCR (< 0.45 at 16kHz); broadband hiss has very high ZCR.
        val isFrameVoiced = rms > threshold && zcr < 0.48f

        var utteranceCompleted = false
        var completedSamples = 0

        if (!inUtterance) {
            if (isFrameVoiced) {
                inUtterance = true
                activeSpeechFrames = 1
                totalSegmentFrames = 1
                silenceHangoverCount = 0
            } else {
                // Slow exponential moving average for background noise floor
                noiseFloor = (noiseFloor * 0.95f + rms * 0.05f).coerceIn(80f, 2500f)
            }
        } else {
            totalSegmentFrames++
            if (isFrameVoiced) {
                activeSpeechFrames++
                silenceHangoverCount = 0
            } else {
                silenceHangoverCount++
            }

            if (silenceHangoverCount >= hangoverFrames || totalSegmentFrames >= maxSpeechFrames) {
                if (activeSpeechFrames >= minSpeechFrames) {
                    utteranceCompleted = true
                    // Include 200ms pre-roll (10 frames) around the utterance
                    val preRollSamples = (sampleRate * 0.2f).toInt()
                    completedSamples = min(
                        (totalSegmentFrames * length) + preRollSamples,
                        (sampleRate * 1.75f).toInt()
                    )
                }
                inUtterance = false
                activeSpeechFrames = 0
                totalSegmentFrames = 0
                silenceHangoverCount = 0
            }
        }

        return VadFrameResult(
            isSpeechActive = inUtterance,
            utteranceJustCompleted = utteranceCompleted,
            rms = rms,
            dbFs = dbFs,
            utteranceSampleCount = completedSamples
        )
    }
}

/**
 * Pure-Kotlin 13-coefficient MFCC extractor + Sakoe-Chiba constrained DTW matcher
 * for ultra-low-power offline acoustic keyword spotting.
 */
object MfccDtwSpotter {
    private const val SAMPLE_RATE = 16_000
    private const val FFT_SIZE = 512
    private const val FRAME_SIZE = 400 // 25ms
    private const val HOP_SIZE = 160   // 10ms
    private const val NUM_MEL_FILTERS = 26
    private const val NUM_MFCC = 13

    private val hammingWindow = FloatArray(FRAME_SIZE) { i ->
        (0.54 - 0.46 * cos(2.0 * PI * i / (FRAME_SIZE - 1))).toFloat()
    }

    private val melFilterBank: Array<FloatArray> by lazy { buildMelFilterBank() }

    fun extractMfccSequence(pcm: ShortArray): Array<FloatArray> {
        if (pcm.size < FRAME_SIZE) return emptyArray()

        // Trim leading & trailing silence inside the buffered snippet
        val trimmed = trimSilence(pcm)
        if (trimmed.size < FRAME_SIZE) return emptyArray()

        // Pre-emphasis: y[n] = x[n] - 0.97 * x[n-1]
        val preEmph = FloatArray(trimmed.size)
        preEmph[0] = trimmed[0].toFloat() / 32768f
        for (i in 1 until trimmed.size) {
            val cur = trimmed[i].toFloat() / 32768f
            val prev = trimmed[i - 1].toFloat() / 32768f
            preEmph[i] = cur - 0.97f * prev
        }

        val numFrames = ((preEmph.size - FRAME_SIZE) / HOP_SIZE) + 1
        if (numFrames <= 0) return emptyArray()

        val sequence = Array(numFrames) { FloatArray(NUM_MFCC) }
        val real = FloatArray(FFT_SIZE)
        val imag = FloatArray(FFT_SIZE)
        val powerSpec = FloatArray(FFT_SIZE / 2 + 1)
        val melEnergies = FloatArray(NUM_MEL_FILTERS)

        for (f in 0 until numFrames) {
            val offset = f * HOP_SIZE
            real.fill(0f)
            imag.fill(0f)
            for (i in 0 until FRAME_SIZE) {
                real[i] = preEmph[offset + i] * hammingWindow[i]
            }

            fftRadix2(real, imag)

            for (k in 0..FFT_SIZE / 2) {
                powerSpec[k] = (real[k] * real[k] + imag[k] * imag[k]) / FFT_SIZE
            }

            for (m in 0 until NUM_MEL_FILTERS) {
                var energy = 0f
                val filter = melFilterBank[m]
                for (k in 0..FFT_SIZE / 2) {
                    energy += powerSpec[k] * filter[k]
                }
                melEnergies[m] = ln(max(energy, 1e-10f))
            }

            // DCT-II for coefficients 1..13 (skipping C0 DC energy for volume invariance)
            for (c in 0 until NUM_MFCC) {
                val coeffIdx = c + 1
                var sum = 0.0
                for (m in 0 until NUM_MEL_FILTERS) {
                    sum += melEnergies[m] * cos(PI * coeffIdx * (m + 0.5) / NUM_MEL_FILTERS)
                }
                sequence[f][c] = sum.toFloat()
            }
        }

        // Cepstral Mean & Variance Normalization (CMVN) for mic/channel invariance
        applyCmvn(sequence)
        return sequence
    }

    /**
     * Compares a live speech MFCC sequence against stored "Hey Mona" voiceprint templates.
     * Returns similarity score in [0.0, 1.0], where >= 0.68 indicates a strong local match.
     */
    fun bestMatchScore(
        liveMfccs: Array<FloatArray>,
        templates: List<Array<FloatArray>>
    ): Float {
        if (liveMfccs.size < 12 || templates.isEmpty()) return 0f

        var bestSimilarity = 0f
        for (template in templates) {
            if (template.size < 12) continue
            // Reject grossly mismatched durations (> 2.3x length ratio)
            val ratio = max(liveMfccs.size, template.size).toFloat() / min(liveMfccs.size, template.size).toFloat()
            if (ratio > 2.3f) continue

            val avgDist = dtwDistance(liveMfccs, template)
            // Empirically calibrated mapping from normalized CMVN Euclidean MFCC distance to [0..1]
            val similarity = (1f - (avgDist / 6.5f)).coerceIn(0f, 1f)
            if (similarity > bestSimilarity) {
                bestSimilarity = similarity
            }
        }
        return bestSimilarity
    }

    private fun dtwDistance(a: Array<FloatArray>, b: Array<FloatArray>): Float {
        val n = a.size
        val m = b.size
        val window = max(abs(n - m) + 4, (max(n, m) * 0.30f).toInt())

        val dp = Array(n + 1) { FloatArray(m + 1) { Float.POSITIVE_INFINITY } }
        dp[0][0] = 0f

        for (i in 1..n) {
            val jStart = max(1, i - window)
            val jEnd = min(m, i + window)
            for (j in jStart..jEnd) {
                val cost = euclideanDistance(a[i - 1], b[j - 1])
                val minPrev = min(
                    dp[i - 1][j],
                    min(dp[i][j - 1], dp[i - 1][j - 1])
                )
                dp[i][j] = cost + minPrev
            }
        }
        return dp[n][m] / (n + m)
    }

    private fun euclideanDistance(v1: FloatArray, v2: FloatArray): Float {
        var sum = 0f
        for (i in v1.indices) {
            val d = v1[i] - v2[i]
            sum += d * d
        }
        return sqrt(sum)
    }

    private fun applyCmvn(seq: Array<FloatArray>) {
        val n = seq.size
        if (n == 0) return
        val mean = FloatArray(NUM_MFCC)
        val std = FloatArray(NUM_MFCC)

        for (frame in seq) {
            for (c in 0 until NUM_MFCC) {
                mean[c] += frame[c]
            }
        }
        for (c in 0 until NUM_MFCC) {
            mean[c] /= n
        }
        for (frame in seq) {
            for (c in 0 until NUM_MFCC) {
                val d = frame[c] - mean[c]
                std[c] += d * d
            }
        }
        for (c in 0 until NUM_MFCC) {
            std[c] = sqrt(std[c] / n).coerceAtLeast(1e-5f)
        }
        for (frame in seq) {
            for (c in 0 until NUM_MFCC) {
                frame[c] = (frame[c] - mean[c]) / std[c]
            }
        }
    }

    private fun trimSilence(pcm: ShortArray): ShortArray {
        val step = 160
        var maxEnergy = 0f
        for (i in pcm.indices step step) {
            val end = min(i + step, pcm.size)
            var sum = 0f
            for (j in i until end) {
                sum += abs(pcm[j].toFloat())
            }
            val avg = sum / (end - i)
            if (avg > maxEnergy) maxEnergy = avg
        }
        if (maxEnergy < 120f) return ShortArray(0)

        val thresh = max(120f, maxEnergy * 0.14f)
        var startIdx = 0
        while (startIdx + step < pcm.size) {
            var sum = 0f
            for (j in startIdx until startIdx + step) sum += abs(pcm[j].toFloat())
            if (sum / step >= thresh) break
            startIdx += step
        }

        var endIdx = pcm.size
        while (endIdx - step > startIdx) {
            var sum = 0f
            for (j in endIdx - step until endIdx) sum += abs(pcm[j].toFloat())
            if (sum / step >= thresh) break
            endIdx -= step
        }

        val paddedStart = max(0, startIdx - 320)
        val paddedEnd = min(pcm.size, endIdx + 320)
        return pcm.copyOfRange(paddedStart, paddedEnd)
    }

    private fun buildMelFilterBank(): Array<FloatArray> {
        val lowMel = hzToMel(250.0)
        val highMel = hzToMel(7600.0)
        val melPoints = DoubleArray(NUM_MEL_FILTERS + 2) { i ->
            lowMel + (highMel - lowMel) * i / (NUM_MEL_FILTERS + 1)
        }
        val binIndices = IntArray(NUM_MEL_FILTERS + 2) { i ->
            val hz = melToHz(melPoints[i])
            ((FFT_SIZE + 1) * hz / SAMPLE_RATE).toInt().coerceIn(0, FFT_SIZE / 2)
        }

        return Array(NUM_MEL_FILTERS) { m ->
            FloatArray(FFT_SIZE / 2 + 1).apply {
                val left = binIndices[m]
                val center = binIndices[m + 1]
                val right = binIndices[m + 2]
                for (k in left until center) {
                    if (center > left) {
                        this[k] = (k - left).toFloat() / (center - left).toFloat()
                    }
                }
                for (k in center..right) {
                    if (right > center) {
                        this[k] = (right - k).toFloat() / (right - center).toFloat()
                    }
                }
            }
        }
    }

    private fun hzToMel(hz: Double): Double = 2595.0 * log10(1.0 + hz / 700.0)
    private fun melToHz(mel: Double): Double = 700.0 * (10.0.pow(mel / 2595.0) - 1.0)

    private fun fftRadix2(real: FloatArray, imag: FloatArray) {
        val n = real.size
        var j = 0
        for (i in 1 until n) {
            var bit = n shr 1
            while (j and bit != 0) {
                j = j xor bit
                bit = bit shr 1
            }
            j = j xor bit
            if (i < j) {
                val tr = real[i]; real[i] = real[j]; real[j] = tr
                val ti = imag[i]; imag[i] = imag[j]; imag[j] = ti
            }
        }

        var len = 2
        while (len <= n) {
            val angle = -2.0 * PI / len
            val wLenR = cos(angle).toFloat()
            val wLenI = sin(angle).toFloat()
            for (i in 0 until n step len) {
                var wR = 1f
                var wI = 0f
                val half = len / 2
                for (k in 0 until half) {
                    val uR = real[i + k]
                    val uI = imag[i + k]
                    val idx2 = i + k + half
                    val vR = real[idx2] * wR - imag[idx2] * wI
                    val vI = real[idx2] * wI + imag[idx2] * wR
                    real[i + k] = uR + vR
                    imag[i + k] = uI + vI
                    real[idx2] = uR - vR
                    imag[idx2] = uI - vI
                    val nextWR = wR * wLenR - wI * wLenI
                    wI = wR * wLenI + wI * wLenR
                    wR = nextWR
                }
            }
            len = len shl 1
        }
    }
}
