package com.example.kws

import android.content.Context
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

enum class KwsMode(val label: String, val description: String) {
    SMART_AUTO(
        label = "Smart Auto",
        description = "Uses enrolled Acoustic DSP voiceprint if available, otherwise On-Device Speech"
    ),
    ON_DEVICE_SPEECH(
        label = "On-Device Speech",
        description = "Zero-setup Android offline speech recognizer matching 'Hey Mona'"
    ),
    ACOUSTIC_DSP(
        label = "Acoustic DSP",
        description = "Ultra-low-power VAD + local MFCC/DTW voiceprint engine"
    )
}

@Serializable
data class VoiceprintTemplate(
    val id: String,
    val createdAtMs: Long,
    val frames: List<List<Float>>
) {
    fun toMfccArray(): Array<FloatArray> = frames.map { it.toFloatArray() }.toTypedArray()

    companion object {
        fun fromMfccArray(id: String, mfccs: Array<FloatArray>): VoiceprintTemplate {
            return VoiceprintTemplate(
                id = id,
                createdAtMs = System.currentTimeMillis(),
                frames = mfccs.map { it.toList() }
            )
        }
    }
}

class VoiceprintRepository(context: Context) {

    private val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
    private val json = Json { ignoreUnknownKeys = true }

    fun isWakeWordEnabled(): Boolean = prefs.getBoolean(KEY_WAKE_WORD_ENABLED, true)

    fun setWakeWordEnabled(enabled: Boolean) {
        prefs.edit().putBoolean(KEY_WAKE_WORD_ENABLED, enabled).apply()
    }

    fun getKwsMode(): KwsMode {
        val raw = prefs.getString(KEY_KWS_MODE, KwsMode.SMART_AUTO.name)
        return KwsMode.entries.firstOrNull { it.name == raw } ?: KwsMode.SMART_AUTO
    }

    fun setKwsMode(mode: KwsMode) {
        prefs.edit().putString(KEY_KWS_MODE, mode.name).apply()
    }

    fun getSensitivity(): Float = prefs.getFloat(KEY_SENSITIVITY, 0.68f).coerceIn(0.50f, 0.88f)

    fun setSensitivity(value: Float) {
        prefs.edit().putFloat(KEY_SENSITIVITY, value.coerceIn(0.50f, 0.88f)).apply()
    }

    fun getAutoSleepSeconds(): Int = prefs.getInt(KEY_AUTO_SLEEP_SEC, 25)

    fun setAutoSleepSeconds(seconds: Int) {
        prefs.edit().putInt(KEY_AUTO_SLEEP_SEC, seconds.coerceAtLeast(0)).apply()
    }

    fun getTemplates(): List<VoiceprintTemplate> {
        val raw = prefs.getString(KEY_TEMPLATES, null) ?: return emptyList()
        return try {
            json.decodeFromString<List<VoiceprintTemplate>>(raw)
        } catch (_: Exception) {
            emptyList()
        }
    }

    fun addTemplate(mfccs: Array<FloatArray>): Int {
        val existing = getTemplates().toMutableList()
        val id = "mona_${System.currentTimeMillis()}"
        existing.add(VoiceprintTemplate.fromMfccArray(id, mfccs))
        val trimmed = if (existing.size > MAX_TEMPLATES) existing.takeLast(MAX_TEMPLATES) else existing
        prefs.edit().putString(KEY_TEMPLATES, json.encodeToString(trimmed)).apply()
        return trimmed.size
    }

    fun clearTemplates() {
        prefs.edit().remove(KEY_TEMPLATES).apply()
    }

    companion object {
        private const val PREFS_NAME = "ZoyaKwsPrefs"
        private const val KEY_WAKE_WORD_ENABLED = "wake_word_enabled"
        private const val KEY_KWS_MODE = "kws_mode"
        private const val KEY_SENSITIVITY = "kws_sensitivity"
        private const val KEY_AUTO_SLEEP_SEC = "auto_sleep_seconds"
        private const val KEY_TEMPLATES = "hey_mona_templates"
        const val MAX_TEMPLATES = 3
    }
}
