package com.example

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.AudioTrack
import android.media.MediaRecorder
import android.os.Build
import android.os.IBinder
import android.util.Log
import androidx.core.app.NotificationCompat
import com.example.kws.EnrollmentResult
import com.example.kws.KwsDiagnostics
import com.example.kws.VoiceprintRepository
import com.example.kws.WakeWordListener
import com.example.live.LiveSessionManager
import com.example.live.ZoyaState
import com.example.tools.ToolExecutionEngine
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.sin

class ZoyaForegroundService : Service() {

    private val job = SupervisorJob()
    private val scope = CoroutineScope(Dispatchers.IO + job)

    private var audioRecord: AudioRecord? = null
    private var micLoopJob: Job? = null
    private var audioTrack: AudioTrack? = null

    lateinit var liveSessionManager: LiveSessionManager
    private lateinit var toolEngine: ToolExecutionEngine
    lateinit var voiceprintRepository: VoiceprintRepository
        private set
    lateinit var wakeWordListener: WakeWordListener
        private set

    @Volatile
    private var isRecording = false

    @Volatile
    private var isInStandby = false

    @Volatile
    private var lastVoiceActivityMs = 0L

    private var lastReconnectAttemptMs = 0L

    // Configuration for Gemini Live Audio (16kHz, Mono, PCM 16-bit)
    private val sampleRate = 16000
    private val channelConfig = AudioFormat.CHANNEL_IN_MONO
    private val audioFormat = AudioFormat.ENCODING_PCM_16BIT

    // Configuration for audio output (24kHz, Mono, PCM 16-bit for Gemini Live output)
    private val outputSampleRate = 24000
    private val outChannelConfig = AudioFormat.CHANNEL_OUT_MONO

    private val audioOutputQueue = LinkedBlockingQueue<ByteArray>()

    @Volatile
    private var isAudioPlaybackActive = false

    companion object {
        const val ACTION_START_STANDBY = "com.example.action.START_STANDBY"
        const val ACTION_START_ACTIVE = "com.example.action.START_ACTIVE"
        const val ACTION_RETURN_TO_STANDBY = "com.example.action.RETURN_TO_STANDBY"
        const val ACTION_STOP = "STOP"

        private const val NOTIFICATION_ID = 1
        private const val CHANNEL_ID = "ZOYA_CHANNEL"

        private val _stateFlow = MutableStateFlow(ZoyaState.IDLE)
        val stateFlow: StateFlow<ZoyaState> = _stateFlow.asStateFlow()

        var currentState: ZoyaState = ZoyaState.IDLE
            private set
        var onStateChange: ((ZoyaState) -> Unit)? = null

        private val _messages = MutableStateFlow<List<String>>(emptyList())
        val messages: StateFlow<List<String>> = _messages.asStateFlow()

        private val _kwsDiagnostics = MutableStateFlow(KwsDiagnostics())
        val kwsDiagnostics: StateFlow<KwsDiagnostics> = _kwsDiagnostics.asStateFlow()

        var activeService: ZoyaForegroundService? = null
    }

    override fun onCreate() {
        super.onCreate()
        try {
            activeService = this
            toolEngine = ToolExecutionEngine(this)
            voiceprintRepository = VoiceprintRepository(this)

            val onAudioOut: (ByteArray) -> Unit = { audioData ->
                playAudio(audioData)
            }

            val onInterruptOut: () -> Unit = {
                try {
                    audioOutputQueue.clear()
                    if (audioTrack?.playState == AudioTrack.PLAYSTATE_PLAYING) {
                        audioTrack?.pause()
                        audioTrack?.flush()
                        audioTrack?.play()
                    }
                } catch (e: Exception) {
                    Log.e("ZoyaDiagnostic", "Error flushing track on interrupt", e)
                }
            }

            liveSessionManager = LiveSessionManager(this, toolEngine, onAudioOut, onInterruptOut)

            wakeWordListener = WakeWordListener(this, voiceprintRepository) { detection ->
                scope.launch {
                    val pct = (detection.confidence * 100).toInt()
                    liveSessionManager.addLogMessage(
                        "Wake word detected (${detection.engine}, $pct%): '${detection.matchedPhrase}'"
                    )
                    playWakeChime()
                    activateGeminiSession(
                        wakeTriggered = true,
                        initialCommand = detection.trailingCommand
                    )
                }
            }

            createNotificationChannel()
            val initialNotification = createNotification(
                title = "Zoya Assistant Ready",
                body = "Initializing audio pipeline..."
            )
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                try {
                    startForeground(
                        NOTIFICATION_ID,
                        initialNotification,
                        ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE
                    )
                } catch (e: Exception) {
                    try {
                        startForeground(NOTIFICATION_ID, initialNotification)
                    } catch (_: Exception) {
                    }
                }
            } else {
                try {
                    startForeground(NOTIFICATION_ID, initialNotification)
                } catch (_: Exception) {
                }
            }

            scope.launch {
                liveSessionManager.zoyaState.collect { state ->
                    val effectiveState = if (isInStandby && state == ZoyaState.IDLE) {
                        ZoyaState.STANDBY
                    } else {
                        state
                    }
                    if (effectiveState == ZoyaState.SPEAKING || effectiveState == ZoyaState.THINKING) {
                        lastVoiceActivityMs = System.currentTimeMillis()
                    }
                    publishState(effectiveState)
                }
            }

            scope.launch {
                liveSessionManager.messages.collect { msgList ->
                    _messages.value = msgList
                }
            }

            scope.launch {
                wakeWordListener.diagnostics.collect { diag ->
                    _kwsDiagnostics.value = diag
                }
            }

            initAudioTrack()
        } catch (e: Exception) {
            Log.e("ZoyaService", "Error in onCreate", e)
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_STOP -> {
                stopSelf()
                return START_NOT_STICKY
            }
            ACTION_START_STANDBY, ACTION_RETURN_TO_STANDBY -> {
                enterStandbyMode()
            }
            ACTION_START_ACTIVE -> {
                activateGeminiSession(wakeTriggered = false, initialCommand = null)
            }
            else -> {
                if (voiceprintRepository.isWakeWordEnabled()) {
                    enterStandbyMode()
                } else {
                    activateGeminiSession(wakeTriggered = false, initialCommand = null)
                }
            }
        }
        return START_STICKY
    }

    fun enterStandbyMode() {
        Log.i("ZoyaService", "Entering low-power 'Hey Mona' standby mode")
        isInStandby = true
        stopMicrophoneLoop()
        audioOutputQueue.clear()
        liveSessionManager.stopSession(targetState = ZoyaState.STANDBY)
        publishState(ZoyaState.STANDBY)
        updateNotification(
            title = "Listening for \"Hey Mona\"",
            body = "Low-power local standby • Gemini session dormant"
        )
        wakeWordListener.refreshDiagnostics()
        wakeWordListener.start()
    }

    fun activateGeminiSession(wakeTriggered: Boolean = false, initialCommand: String? = null) {
        Log.i("ZoyaService", "Activating Gemini Live voice session (wakeTriggered=$wakeTriggered)")
        isInStandby = false
        wakeWordListener.stop()
        lastVoiceActivityMs = System.currentTimeMillis()
        updateNotification(
            title = "Zoya Voice Active",
            body = "Connected to Gemini Live"
        )
        startMicrophoneLoop()
        liveSessionManager.startSession(
            wakeTriggered = wakeTriggered,
            initialCommand = initialCommand
        )
    }

    fun wakeUpNow(trailingCommand: String? = null) {
        scope.launch {
            playWakeChime()
            activateGeminiSession(wakeTriggered = true, initialCommand = trailingCommand)
        }
    }

    fun returnToStandby() {
        enterStandbyMode()
    }

    fun reloadWakeWordConfig() {
        wakeWordListener.refreshDiagnostics()
        if (isInStandby) {
            wakeWordListener.stop()
            wakeWordListener.start()
        }
    }

    suspend fun enrollVoiceprintSample(): EnrollmentResult {
        val result = wakeWordListener.enrollSample()
        if (isInStandby && !wakeWordListener.diagnostics.value.isListening) {
            wakeWordListener.start()
        }
        return result
    }

    private fun publishState(state: ZoyaState) {
        currentState = state
        _stateFlow.value = state
        onStateChange?.invoke(state)
    }

    private fun startAudioPlaybackLoop() {
        isAudioPlaybackActive = true
        scope.launch(Dispatchers.IO) {
            while (isActive && isAudioPlaybackActive) {
                try {
                    val data = audioOutputQueue.poll(50, TimeUnit.MILLISECONDS)
                    if (data != null) {
                        if (audioTrack?.playState != AudioTrack.PLAYSTATE_PLAYING) {
                            audioTrack?.play()
                        }
                        audioTrack?.write(data, 0, data.size)
                    }
                } catch (e: Exception) {
                    Log.e("ZoyaDiagnostic", "Playback loop error", e)
                }
            }
        }
    }

    private fun initAudioTrack() {
        try {
            val minBuf = AudioTrack.getMinBufferSize(outputSampleRate, outChannelConfig, audioFormat)
            val finalBuf = if (minBuf > 0) minBuf * 4 else 8192

            audioTrack = AudioTrack.Builder()
                .setAudioAttributes(
                    AudioAttributes.Builder()
                        .setUsage(AudioAttributes.USAGE_MEDIA)
                        .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                        .build()
                )
                .setAudioFormat(
                    AudioFormat.Builder()
                        .setEncoding(audioFormat)
                        .setSampleRate(outputSampleRate)
                        .setChannelMask(outChannelConfig)
                        .build()
                )
                .setBufferSizeInBytes(finalBuf)
                .setTransferMode(AudioTrack.MODE_STREAM)
                .build()

            audioTrack?.play()
            startAudioPlaybackLoop()
        } catch (e: Exception) {
            Log.e("ZoyaService", "Error initializing AudioTrack", e)
        }
    }

    private fun playAudio(data: ByteArray) {
        try {
            audioOutputQueue.offer(data)
        } catch (e: Exception) {
            Log.e("ZoyaDiagnostic", "Error queueing audio", e)
        }
    }

    /**
     * Synthesizes a subtle rising 2-note PCM chime (523Hz -> 784Hz) at 24kHz so the user
     * gets crisp tactile audio confirmation when "Hey Mona" wakes the Gemini session.
     */
    private fun playWakeChime() {
        try {
            val durationMs = 150
            val numSamples = (outputSampleRate * durationMs) / 1000
            val pcmBytes = ByteArray(numSamples * 2)
            for (i in 0 until numSamples) {
                val t = i.toDouble() / outputSampleRate
                val freq = if (i < numSamples / 2) 523.25 else 783.99
                val env = sin(PI * i / numSamples) // smooth Hann fade-in/out
                val sample = (sin(2.0 * PI * freq * t) * env * 6500.0).toInt().toShort()
                pcmBytes[i * 2] = (sample.toInt() and 0xFF).toByte()
                pcmBytes[i * 2 + 1] = ((sample.toInt() shr 8) and 0xFF).toByte()
            }
            audioOutputQueue.offer(pcmBytes)
        } catch (e: Exception) {
            Log.w("ZoyaService", "Could not play wake chime", e)
        }
    }

    private fun startMicrophoneLoop() {
        if (isRecording) return
        if (checkSelfPermission(android.Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            Log.e("ZoyaDiagnostic", "Missing RECORD_AUDIO permission")
            return
        }

        try {
            val minBuf = AudioRecord.getMinBufferSize(sampleRate, channelConfig, audioFormat)
            val finalBuf = if (minBuf > 0) minBuf * 4 else 8192

            Log.i("ZoyaDiagnostic", "Starting active Gemini microphone loop. bufSize=$finalBuf")

            val ctx = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                createAttributionContext("zoya_audio")
            } else {
                this
            }
            val recorder = AudioRecord.Builder()
                .setContext(ctx)
                .setAudioSource(MediaRecorder.AudioSource.VOICE_COMMUNICATION)
                .setAudioFormat(
                    AudioFormat.Builder()
                        .setSampleRate(sampleRate)
                        .setChannelMask(channelConfig)
                        .setEncoding(audioFormat)
                        .build()
                )
                .setBufferSizeInBytes(finalBuf)
                .build()

            if (recorder.state != AudioRecord.STATE_INITIALIZED) {
                Log.e("ZoyaDiagnostic", "AudioRecord initialization failed!")
                recorder.release()
                return
            }

            audioRecord = recorder
            recorder.startRecording()
            isRecording = true
            lastVoiceActivityMs = System.currentTimeMillis()

            micLoopJob = scope.launch(Dispatchers.IO) {
                val chunkSize = 1600 // 100ms at 16kHz
                val audioBuffer = ShortArray(chunkSize)
                while (isActive && isRecording && !isInStandby) {
                    try {
                        val readResult = recorder.read(audioBuffer, 0, chunkSize)
                        if (readResult > 0) {
                            processAudio(audioBuffer, readResult)
                        } else if (readResult < 0) {
                            Log.e("ZoyaDiagnostic", "Microphone read failed: $readResult")
                            delay(50)
                        }
                    } catch (e: Exception) {
                        Log.e("ZoyaDiagnostic", "Error reading audio", e)
                    }
                }
                Log.i("ZoyaDiagnostic", "Active microphone loop stopped.")
            }
        } catch (e: Exception) {
            Log.e("ZoyaDiagnostic", "Error starting microphone", e)
        }
    }

    private fun stopMicrophoneLoop() {
        isRecording = false
        micLoopJob?.cancel()
        micLoopJob = null
        try { audioRecord?.stop() } catch (_: Exception) {}
        try { audioRecord?.release() } catch (_: Exception) {}
        audioRecord = null
    }

    private fun processAudio(buffer: ShortArray, length: Int) {
        if (isInStandby) return

        val state = liveSessionManager.zoyaState.value
        if (state != ZoyaState.IDLE && state != ZoyaState.STANDBY) {
            liveSessionManager.sendAudioData(buffer, length)

            var sum = 0L
            for (i in 0 until length) {
                sum += abs(buffer[i].toLong())
            }
            val avg = if (length > 0) sum / length else 0L
            val now = System.currentTimeMillis()
            if (avg > 320L || state != ZoyaState.LISTENING) {
                lastVoiceActivityMs = now
            } else if (voiceprintRepository.isWakeWordEnabled()) {
                val autoSleepSec = voiceprintRepository.getAutoSleepSeconds()
                if (autoSleepSec > 0 && now - lastVoiceActivityMs > autoSleepSec * 1000L) {
                    Log.i("ZoyaService", "Auto-sleeping Gemini session after ${autoSleepSec}s of silence")
                    liveSessionManager.addLogMessage("Auto-sleep after ${autoSleepSec}s silence -> returning to 'Hey Mona' standby.")
                    scope.launch { enterStandbyMode() }
                }
            }
        } else if (!isInStandby && liveSessionManager.hasConfiguredApiKey()) {
            val now = System.currentTimeMillis()
            if (now - lastReconnectAttemptMs > 3000L) {
                lastReconnectAttemptMs = now
                liveSessionManager.startSession(wakeTriggered = false)
            }
        }
    }

    override fun onBind(intent: Intent?): IBinder? = null

    fun sendTextMessage(text: String) {
        liveSessionManager.sendTextMessage(text)
    }

    fun reconnectSession() {
        activateGeminiSession(wakeTriggered = false)
    }

    override fun onDestroy() {
        super.onDestroy()
        activeService = null
        isInStandby = false
        isAudioPlaybackActive = false
        wakeWordListener.stop()
        stopMicrophoneLoop()
        audioOutputQueue.clear()
        try { audioTrack?.stop() } catch (_: Exception) {}
        try { audioTrack?.release() } catch (_: Exception) {}
        try { liveSessionManager.stopSession(targetState = ZoyaState.IDLE) } catch (_: Exception) {}
        publishState(ZoyaState.IDLE)
        job.cancel()
    }

    private fun createNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val serviceChannel = NotificationChannel(
                CHANNEL_ID,
                "Zoya Assistant Service",
                NotificationManager.IMPORTANCE_LOW
            )
            val manager = getSystemService(NotificationManager::class.java)
            manager?.createNotificationChannel(serviceChannel)
        }
    }

    private fun createNotification(title: String, body: String): Notification {
        val openAppIntent = Intent(this, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_SINGLE_TOP
        }
        val pendingIntent = PendingIntent.getActivity(
            this,
            0,
            openAppIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setContentTitle(title)
            .setContentText(body)
            .setSmallIcon(R.mipmap.ic_launcher_round)
            .setContentIntent(pendingIntent)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .setOngoing(true)
            .build()
    }

    private fun updateNotification(title: String, body: String) {
        try {
            val manager = getSystemService(NotificationManager::class.java)
            manager?.notify(NOTIFICATION_ID, createNotification(title, body))
        } catch (e: Exception) {
            Log.w("ZoyaService", "Failed to update notification", e)
        }
    }
}
