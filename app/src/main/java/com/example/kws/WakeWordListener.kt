package com.example.kws

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import android.util.Log
import androidx.core.content.ContextCompat
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.abs

data class WakeWordDetection(
    val engine: String,
    val matchedPhrase: String,
    val confidence: Float,
    val trailingCommand: String? = null
)

data class KwsDiagnostics(
    val isListening: Boolean = false,
    val activeEngine: String = "Idle",
    val onDeviceSpeechAvailable: Boolean = false,
    val enrolledCount: Int = 0,
    val speechActivityDetected: Boolean = false,
    val ambientDbFs: Float = -60f,
    val lastDetectedText: String? = null,
    val lastConfidence: Float = 0f,
    val statusNote: String = "Standby inactive"
)

data class EnrollmentResult(
    val success: Boolean,
    val frameCount: Int = 0,
    val totalEnrolled: Int = 0,
    val message: String
)

/**
 * Local, low-power keyword spotting listener for "Hey Mona".
 *
 * Supports two purely local engines without sending standby audio to the cloud:
 * 1. Acoustic DSP (AudioRecord + Adaptive VAD + 1.8s Ring Buffer + MFCC/DTW voiceprint matching)
 * 2. On-Device SpeechRecognizer (createOnDeviceSpeechRecognizer on API 31+ / EXTRA_PREFER_OFFLINE)
 */
class WakeWordListener(
    private val context: Context,
    private val repository: VoiceprintRepository,
    private val onWakeWordDetected: (WakeWordDetection) -> Unit
) {
    private val tag = "HeyMonaKWS"
    private val mainHandler = Handler(Looper.getMainLooper())
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    private val isListening = AtomicBoolean(false)
    private val isEnrolling = AtomicBoolean(false)

    private var dspJob: Job? = null
    private var audioRecord: AudioRecord? = null

    private var speechRecognizer: SpeechRecognizer? = null
    private var restartRunnable: Runnable? = null
    private var consecutiveErrors = 0

    private val _diagnostics = MutableStateFlow(
        KwsDiagnostics(
            onDeviceSpeechAvailable = checkOnDeviceSpeechAvailable(),
            enrolledCount = repository.getTemplates().size
        )
    )
    val diagnostics: StateFlow<KwsDiagnostics> = _diagnostics.asStateFlow()

    fun refreshDiagnostics() {
        _diagnostics.update {
            it.copy(
                onDeviceSpeechAvailable = checkOnDeviceSpeechAvailable(),
                enrolledCount = repository.getTemplates().size
            )
        }
    }

    fun start() {
        if (isEnrolling.get()) return
        if (!hasRecordPermission()) {
            _diagnostics.update {
                it.copy(
                    isListening = false,
                    activeEngine = "Permission Required",
                    statusNote = "Microphone permission required for 'Hey Mona' standby"
                )
            }
            return
        }

        if (isListening.getAndSet(true)) return

        val templates = repository.getTemplates()
        val mode = repository.getKwsMode()
        val useAcousticDsp = when (mode) {
            KwsMode.ACOUSTIC_DSP -> true
            KwsMode.ON_DEVICE_SPEECH -> false
            KwsMode.SMART_AUTO -> templates.isNotEmpty()
        }

        Log.i(tag, "Starting local 'Hey Mona' listener. mode=$mode, templates=${templates.size}, useAcousticDsp=$useAcousticDsp")

        if (useAcousticDsp) {
            if (templates.isEmpty()) {
                // Fall back to on-device speech if Acoustic DSP selected without enrollment
                if (SpeechRecognizer.isRecognitionAvailable(context) || checkOnDeviceSpeechAvailable()) {
                    _diagnostics.update {
                        it.copy(
                            isListening = true,
                            enrolledCount = 0,
                            statusNote = "No voiceprint enrolled yet; using On-Device Speech"
                        )
                    }
                    startSpeechRecognizerLoop()
                } else {
                    isListening.set(false)
                    _diagnostics.update {
                        it.copy(
                            isListening = false,
                            activeEngine = "Acoustic DSP (Needs Enrollment)",
                            enrolledCount = 0,
                            statusNote = "Record 1-3 'Hey Mona' samples to enable offline Acoustic DSP"
                        )
                    }
                }
            } else {
                startAcousticDspLoop(templates.map { it.toMfccArray() })
            }
        } else {
            startSpeechRecognizerLoop()
        }
    }

    fun stop() {
        if (!isListening.getAndSet(false)) {
            stopSpeechRecognizerOnMain()
            return
        }
        Log.i(tag, "Stopping local 'Hey Mona' listener.")
        dspJob?.cancel()
        dspJob = null
        releaseAudioRecord()
        stopSpeechRecognizerOnMain()
        _diagnostics.update {
            it.copy(
                isListening = false,
                speechActivityDetected = false,
                ambientDbFs = -60f,
                statusNote = "Standby paused"
            )
        }
    }

    /**
     * Records a short ~1.8s spoken sample of "Hey Mona" locally, extracts MFCCs, and persists it.
     */
    suspend fun enrollSample(): EnrollmentResult = withContext(Dispatchers.IO) {
        if (!hasRecordPermission()) {
            return@withContext EnrollmentResult(false, message = "Microphone permission is required.")
        }
        val wasListening = isListening.get()
        if (wasListening) stop()
        isEnrolling.set(true)

        try {
            // Brief settle delay so previous AudioRecord / SpeechRecognizer releases mic cleanly
            delay(180)
            val sampleRate = 16_000
            val minBuf = AudioRecord.getMinBufferSize(
                sampleRate,
                AudioFormat.CHANNEL_IN_MONO,
                AudioFormat.ENCODING_PCM_16BIT
            )
            val bufSize = (if (minBuf > 0) minBuf else 3200) * 2
            val recorder = createLowPowerAudioRecord(sampleRate, bufSize)
                ?: return@withContext EnrollmentResult(false, message = "Failed to initialize microphone.")

            if (recorder.state != AudioRecord.STATE_INITIALIZED) {
                recorder.release()
                return@withContext EnrollmentResult(false, message = "Microphone busy or unavailable.")
            }

            val totalMaxSamples = sampleRate * 2 // 2 seconds max window
            val captured = ShortArray(totalMaxSamples)
            var collected = 0
            val frame = ShortArray(320) // 20ms
            val vad = AdaptiveVad(sampleRate = sampleRate, hangoverFrames = 14, minSpeechFrames = 8)
            var heardSpeech = false

            try {
                recorder.startRecording()
                while (collected + frame.size <= totalMaxSamples) {
                    val read = recorder.read(frame, 0, frame.size)
                    if (read > 0) {
                        System.arraycopy(frame, 0, captured, collected, read)
                        collected += read
                        val res = vad.processFrame(frame, read)
                        _diagnostics.update {
                            it.copy(
                                speechActivityDetected = res.isSpeechActive,
                                ambientDbFs = res.dbFs
                            )
                        }
                        if (res.isSpeechActive) heardSpeech = true
                        if (heardSpeech && res.utteranceJustCompleted && collected >= sampleRate) {
                            break
                        }
                    } else if (read < 0) {
                        break
                    }
                }
            } finally {
                try { recorder.stop() } catch (_: Exception) {}
                try { recorder.release() } catch (_: Exception) {}
            }

            val slice = captured.copyOf(collected)
            val mfccs = MfccDtwSpotter.extractMfccSequence(slice)
            if (mfccs.size < 16) {
                return@withContext EnrollmentResult(
                    success = false,
                    frameCount = mfccs.size,
                    totalEnrolled = repository.getTemplates().size,
                    message = "Didn't catch clear speech. Speak 'Hey Mona' clearly near the mic."
                )
            }

            val total = repository.addTemplate(mfccs)
            refreshDiagnostics()
            return@withContext EnrollmentResult(
                success = true,
                frameCount = mfccs.size,
                totalEnrolled = total,
                message = "Saved voiceprint #$total (${mfccs.size} MFCC frames)"
            )
        } finally {
            isEnrolling.set(false)
            if (wasListening) {
                start()
            }
        }
    }

    private fun startAcousticDspLoop(templates: List<Array<FloatArray>>) {
        val sampleRate = 16_000
        val minBuf = AudioRecord.getMinBufferSize(
            sampleRate,
            AudioFormat.CHANNEL_IN_MONO,
            AudioFormat.ENCODING_PCM_16BIT
        )
        val bufSize = (if (minBuf > 0) minBuf * 2 else 6400)

        var recorder = createLowPowerAudioRecord(sampleRate, bufSize)
        if (recorder == null || recorder.state != AudioRecord.STATE_INITIALIZED) {
            recorder?.release()
            try { Thread.sleep(180) } catch (_: InterruptedException) {}
            recorder = createLowPowerAudioRecord(sampleRate, bufSize)
        }
        if (recorder == null || recorder.state != AudioRecord.STATE_INITIALIZED) {
            recorder?.release()
            isListening.set(false)
            _diagnostics.update {
                it.copy(
                    isListening = false,
                    activeEngine = "Acoustic DSP Error",
                    statusNote = "Could not open low-power microphone stream"
                )
            }
            return
        }

        audioRecord = recorder
        val ringBuffer = PcmRingBuffer(capacitySamples = 28_800) // 1.8s rolling pre-roll
        val vad = AdaptiveVad(sampleRate = sampleRate)
        val frameSize = 320 // 20ms frame at 16kHz
        val frameBuffer = ShortArray(frameSize)

        _diagnostics.update {
            it.copy(
                isListening = true,
                activeEngine = "Acoustic DSP (MFCC-DTW)",
                enrolledCount = templates.size,
                statusNote = "Low-power VAD gate active • say 'Hey Mona'"
            )
        }

        dspJob = scope.launch {
            try {
                recorder.startRecording()
                var frameCounter = 0
                while (isActive && isListening.get()) {
                    val read = recorder.read(frameBuffer, 0, frameSize)
                    if (read <= 0) {
                        delay(40)
                        continue
                    }

                    ringBuffer.write(frameBuffer, read)
                    val vadResult = vad.processFrame(frameBuffer, read)
                    frameCounter++

                    // Throttle UI dBFS updates to ~10 Hz while silent to minimize main-thread wakeups
                    if (vadResult.isSpeechActive || frameCounter % 5 == 0) {
                        _diagnostics.update {
                            it.copy(
                                speechActivityDetected = vadResult.isSpeechActive,
                                ambientDbFs = vadResult.dbFs
                            )
                        }
                    }

                    if (vadResult.utteranceJustCompleted) {
                        val segment = ringBuffer.readLast(vadResult.utteranceSampleCount)
                        val liveMfccs = MfccDtwSpotter.extractMfccSequence(segment)
                        val score = MfccDtwSpotter.bestMatchScore(liveMfccs, templates)
                        val threshold = repository.getSensitivity()

                        Log.d(tag, "Acoustic utterance evaluated: frames=${liveMfccs.size}, score=$score, threshold=$threshold")
                        _diagnostics.update {
                            it.copy(
                                lastDetectedText = if (score >= threshold) "Hey Mona (Acoustic)" else "Speech (${(score * 100).toInt()}%)",
                                lastConfidence = score
                            )
                        }

                        if (score >= threshold) {
                            triggerDetection(
                                WakeWordDetection(
                                    engine = "Acoustic DSP",
                                    matchedPhrase = "Hey Mona",
                                    confidence = score
                                )
                            )
                            break
                        }
                    }
                }
            } catch (e: Exception) {
                Log.e(tag, "Acoustic DSP loop error", e)
            } finally {
                releaseAudioRecord()
            }
        }
    }

    private fun startSpeechRecognizerLoop() {
        mainHandler.post {
            if (!isListening.get()) return@post
            consecutiveErrors = 0
            val onDeviceAvailable = checkOnDeviceSpeechAvailable()
            val anyRecognizerAvailable = onDeviceAvailable || SpeechRecognizer.isRecognitionAvailable(context)

            if (!anyRecognizerAvailable) {
                isListening.set(false)
                _diagnostics.update {
                    it.copy(
                        isListening = false,
                        activeEngine = "No On-Device ASR",
                        onDeviceSpeechAvailable = false,
                        statusNote = "Speech service unavailable; enroll 'Hey Mona' for offline Acoustic DSP"
                    )
                }
                return@post
            }

            createAndStartRecognizer(onDeviceAvailable)
        }
    }

    private fun createAndStartRecognizer(useOnDeviceApi: Boolean) {
        if (!isListening.get()) return
        destroySpeechRecognizerOnly()

        val recognizer = try {
            if (useOnDeviceApi && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                SpeechRecognizer.createOnDeviceSpeechRecognizer(context)
            } else {
                SpeechRecognizer.createSpeechRecognizer(context)
            }
        } catch (e: Exception) {
            Log.e(tag, "Failed to create SpeechRecognizer", e)
            null
        }

        if (recognizer == null) {
            isListening.set(false)
            _diagnostics.update {
                it.copy(
                    isListening = false,
                    activeEngine = "Speech Init Failed",
                    statusNote = "Unable to bind speech recognizer; try Acoustic DSP enrollment"
                )
            }
            return
        }

        speechRecognizer = recognizer
        val engineName = if (useOnDeviceApi) "On-Device Speech" else "Offline Speech"

        _diagnostics.update {
            it.copy(
                isListening = true,
                activeEngine = engineName,
                onDeviceSpeechAvailable = useOnDeviceApi,
                statusNote = "Low-power standby • say 'Hey Mona'"
            )
        }

        recognizer.setRecognitionListener(object : RecognitionListener {
            override fun onReadyForSpeech(params: Bundle?) {
                consecutiveErrors = 0
            }

            override fun onBeginningOfSpeech() {
                _diagnostics.update { it.copy(speechActivityDetected = true) }
            }

            override fun onRmsChanged(rmsdB: Float) {
                // SpeechRecognizer rmsdB roughly spans -2..10 dB; map to [-60..0] dBFS scale
                val mappedDb = ((rmsdB + 2f) * 5f - 60f).coerceIn(-60f, 0f)
                _diagnostics.update { it.copy(ambientDbFs = mappedDb) }
            }

            override fun onBufferReceived(buffer: ByteArray?) {}

            override fun onEndOfSpeech() {
                _diagnostics.update { it.copy(speechActivityDetected = false) }
            }

            override fun onError(error: Int) {
                if (!isListening.get()) return
                _diagnostics.update { it.copy(speechActivityDetected = false) }

                consecutiveErrors++
                val backoffMs = when (error) {
                    SpeechRecognizer.ERROR_NO_MATCH,
                    SpeechRecognizer.ERROR_SPEECH_TIMEOUT -> 450L
                    SpeechRecognizer.ERROR_RECOGNIZER_BUSY,
                    SpeechRecognizer.ERROR_AUDIO -> (800L * consecutiveErrors.coerceAtMost(4))
                    SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS -> {
                        stop()
                        _diagnostics.update {
                            it.copy(statusNote = "Microphone permission denied")
                        }
                        return
                    }
                    else -> (700L * consecutiveErrors.coerceAtMost(5))
                }

                // If on-device recognizer isn't downloaded on device, gracefully degrade once to standard offline-preferred
                if (useOnDeviceApi && error == SpeechRecognizer.ERROR_LANGUAGE_NOT_SUPPORTED && SpeechRecognizer.isRecognitionAvailable(context)) {
                    scheduleRecognizerRestart(backoffMs, useOnDevice = false)
                } else {
                    scheduleRecognizerRestart(backoffMs, useOnDevice = useOnDeviceApi)
                }
            }

            override fun onResults(results: Bundle?) {
                if (!isListening.get()) return
                val matches = results?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION).orEmpty()
                if (evaluateTranscripts(matches, engineName)) return
                scheduleRecognizerRestart(250L, useOnDevice = useOnDeviceApi)
            }

            override fun onPartialResults(partialResults: Bundle?) {
                if (!isListening.get()) return
                val matches = partialResults?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION).orEmpty()
                evaluateTranscripts(matches, engineName)
            }

            override fun onEvent(eventType: Int, params: Bundle?) {}
        })

        val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
            putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
            putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
            putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 3)
            putExtra(RecognizerIntent.EXTRA_PREFER_OFFLINE, true)
            putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_MINIMUM_LENGTH_MILLIS, 1200L)
            putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_COMPLETE_SILENCE_LENGTH_MILLIS, 900L)
            putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_POSSIBLY_COMPLETE_SILENCE_LENGTH_MILLIS, 700L)
        }

        try {
            recognizer.startListening(intent)
        } catch (e: Exception) {
            Log.e(tag, "startListening failed", e)
            scheduleRecognizerRestart(1200L, useOnDevice = useOnDeviceApi)
        }
    }

    private fun evaluateTranscripts(hypotheses: List<String>, engineName: String): Boolean {
        if (hypotheses.isEmpty()) return false
        val firstHypothesis = hypotheses.first()
        for (text in hypotheses) {
            val match = WakeWordMatcher.match(text)
            if (match.matched) {
                Log.i(tag, "Wake word detected via $engineName: '$text' -> phrase='${match.matchedPhrase}', trailing='${match.trailingCommand}'")
                _diagnostics.update {
                    it.copy(
                        lastDetectedText = text,
                        lastConfidence = match.confidence,
                        statusNote = "Activated by '${match.matchedPhrase}'"
                    )
                }
                triggerDetection(
                    WakeWordDetection(
                        engine = engineName,
                        matchedPhrase = match.matchedPhrase,
                        confidence = match.confidence,
                        trailingCommand = match.trailingCommand
                    )
                )
                return true
            }
        }
        _diagnostics.update {
            it.copy(lastDetectedText = firstHypothesis, lastConfidence = 0f)
        }
        return false
    }

    private fun scheduleRecognizerRestart(delayMs: Long, useOnDevice: Boolean) {
        restartRunnable?.let { mainHandler.removeCallbacks(it) }
        val runnable = Runnable {
            if (isListening.get()) {
                createAndStartRecognizer(useOnDevice)
            }
        }
        restartRunnable = runnable
        mainHandler.postDelayed(runnable, delayMs)
    }

    private fun triggerDetection(detection: WakeWordDetection) {
        stop()
        onWakeWordDetected(detection)
    }

    private fun stopSpeechRecognizerOnMain() {
        mainHandler.post {
            restartRunnable?.let { mainHandler.removeCallbacks(it) }
            restartRunnable = null
            destroySpeechRecognizerOnly()
        }
    }

    private fun destroySpeechRecognizerOnly() {
        try {
            speechRecognizer?.cancel()
        } catch (_: Exception) {}
        try {
            speechRecognizer?.destroy()
        } catch (_: Exception) {}
        speechRecognizer = null
    }

    private fun createLowPowerAudioRecord(sampleRate: Int, bufferSize: Int): AudioRecord? {
        if (!hasRecordPermission()) return null
        val ctx = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            context.createAttributionContext("zoya_audio")
        } else {
            context
        }
        return try {
            AudioRecord.Builder()
                .setContext(ctx)
                .setAudioSource(MediaRecorder.AudioSource.VOICE_RECOGNITION)
                .setAudioFormat(
                    AudioFormat.Builder()
                        .setSampleRate(sampleRate)
                        .setChannelMask(AudioFormat.CHANNEL_IN_MONO)
                        .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                        .build()
                )
                .setBufferSizeInBytes(bufferSize)
                .build()
        } catch (e: SecurityException) {
            Log.e(tag, "SecurityException creating AudioRecord", e)
            null
        } catch (e: Exception) {
            Log.e(tag, "Error creating AudioRecord", e)
            null
        }
    }

    private fun releaseAudioRecord() {
        try { audioRecord?.stop() } catch (_: Exception) {}
        try { audioRecord?.release() } catch (_: Exception) {}
        audioRecord = null
    }

    private fun hasRecordPermission(): Boolean {
        return ContextCompat.checkSelfPermission(
            context,
            Manifest.permission.RECORD_AUDIO
        ) == PackageManager.PERMISSION_GRANTED
    }

    private fun checkOnDeviceSpeechAvailable(): Boolean {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            try {
                SpeechRecognizer.isOnDeviceRecognitionAvailable(context)
            } catch (_: Exception) {
                false
            }
        } else {
            false
        }
    }
}
