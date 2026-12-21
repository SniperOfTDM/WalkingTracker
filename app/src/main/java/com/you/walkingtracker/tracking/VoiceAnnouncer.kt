package com.you.walkingtracker.tracking

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioDeviceInfo
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.os.Bundle
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import com.you.walkingtracker.data.Units
import com.you.walkingtracker.util.Formatters
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.util.Locale

/**
 * v5 Part 2 (5): Offline TextToSpeech Voice Announcer.
 *
 * - Default OFF (`voiceEnabled = false`).
 * - Options:
 *   - Every km (`announceSplit`)
 *   - Every 10 minutes of moving time (`announceTenMinuteMilestone`)
 *   - Pace alerts (`announcePaceAlert`)
 *   - Only with headphones connected (`headphonesOnly`, default `true`)
 * - Requests transient audio focus with ducking (`AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK`) before speaking
 *   and abandons focus when utterance finishes.
 * - Verifies whether an offline voice is installed on the device and exposes [offlineVoiceStatus]
 *   so the UI can display a clear warning if no offline voice data is installed.
 */
class VoiceAnnouncer(private val context: Context) : TextToSpeech.OnInitListener {

    companion object {
        private val _offlineVoiceStatus = MutableStateFlow("Checking offline TTS voice…")
        val offlineVoiceStatus: StateFlow<String> = _offlineVoiceStatus.asStateFlow()

        private val _hasOfflineVoice = MutableStateFlow(true)
        val hasOfflineVoice: StateFlow<Boolean> = _hasOfflineVoice.asStateFlow()
    }

    private val audioManager = context.getSystemService(AudioManager::class.java)
    private var tts: TextToSpeech? = null
    private var ready = false
    private var focusRequest: AudioFocusRequest? = null

    var enabled: Boolean = false
    var everyKm: Boolean = true
    var every10Min: Boolean = false
    var paceAlerts: Boolean = true
    var headphonesOnly: Boolean = true

    private var lastAnnounced10MinBucket: Int = 0

    init {
        runCatching {
            tts = TextToSpeech(context.applicationContext, this)
        }.onFailure {
            _hasOfflineVoice.value = false
            _offlineVoiceStatus.value = "No offline Text-To-Speech engine installed on this device."
        }
    }

    override fun onInit(status: Int) {
        val engine = tts ?: return
        if (status != TextToSpeech.SUCCESS) {
            ready = false
            _hasOfflineVoice.value = false
            _offlineVoiceStatus.value = "Offline voice unavailable (TTS init failed)."
            return
        }

        val locale = Locale.getDefault()
        val langRes = engine.setLanguage(locale)
        val voices = runCatching { engine.voices.orEmpty() }.getOrDefault(emptyList())
        val offlineVoices = voices.filter { v ->
            !v.isNetworkConnectionRequired &&
                v.features?.contains(TextToSpeech.Engine.KEY_FEATURE_NOT_INSTALLED) != true
        }

        if (langRes == TextToSpeech.LANG_MISSING_DATA || langRes == TextToSpeech.LANG_NOT_SUPPORTED ||
            (voices.isNotEmpty() && offlineVoices.isEmpty())
        ) {
            val enRes = engine.setLanguage(Locale.US)
            if (enRes == TextToSpeech.LANG_MISSING_DATA || enRes == TextToSpeech.LANG_NOT_SUPPORTED) {
                ready = false
                _hasOfflineVoice.value = false
                _offlineVoiceStatus.value = "No offline TTS voice installed. Install an offline voice in Android Settings -> Text-to-speech."
                return
            }
        }

        ready = true
        _hasOfflineVoice.value = true
        _offlineVoiceStatus.value = "Offline voice ready (${offlineVoices.size.coerceAtLeast(1)} local voice(s))"

        engine.setOnUtteranceProgressListener(
            object : UtteranceProgressListener() {
                override fun onStart(utteranceId: String?) = Unit
                override fun onDone(utteranceId: String?) = abandonFocus()
                @Deprecated("Deprecated in Java")
                override fun onError(utteranceId: String?) = abandonFocus()
            },
        )
    }

    fun resetWalkCounters() {
        lastAnnounced10MinBucket = 0
    }

    fun announceSplit(split: LiveSplitEvent, units: Units) {
        if (!enabled || !everyKm) return
        val unitWord = if (units == Units.METRIC) "kilometer" else "mile"
        val mins = split.splitDurationS / 60
        val secs = split.splitDurationS % 60
        val totalMins = split.cumulativeMovingTimeS / 60
        val text = "$unitWord ${split.splitNumber}. Split time $mins minutes $secs seconds. Total moving time $totalMins minutes."
        speak(text)
    }

    fun checkTenMinuteAnnouncement(movingTimeS: Long, distanceM: Double, units: Units) {
        if (!enabled || !every10Min) return
        val bucket = (movingTimeS / 600L).toInt()
        if (bucket >= 1 && bucket > lastAnnounced10MinBucket) {
            lastAnnounced10MinBucket = bucket
            val mins = bucket * 10
            val distStr = Formatters.distance(distanceM, units)
            speak("$mins minutes walked. Distance $distStr.")
        }
    }

    fun announcePaceAlert(currentSpeedMps: Double, targetSpeedMps: Double, units: Units) {
        if (!enabled || !paceAlerts) return
        val cur = Formatters.speed(currentSpeedMps, units)
        val tgt = Formatters.speed(targetSpeedMps, units)
        speak("Pace alert. Current speed $cur, target $tgt.")
    }

    fun isHeadphonesConnected(): Boolean {
        val am = audioManager ?: return false
        val devices = am.getDevices(AudioManager.GET_DEVICES_OUTPUTS)
        return devices.any { d ->
            when (d.type) {
                AudioDeviceInfo.TYPE_WIRED_HEADSET,
                AudioDeviceInfo.TYPE_WIRED_HEADPHONES,
                AudioDeviceInfo.TYPE_BLUETOOTH_A2DP,
                AudioDeviceInfo.TYPE_BLUETOOTH_SCO,
                AudioDeviceInfo.TYPE_USB_HEADSET,
                AudioDeviceInfo.TYPE_BLE_HEADSET,
                AudioDeviceInfo.TYPE_BLE_SPEAKER,
                AudioDeviceInfo.TYPE_HEARING_AID,
                -> true
                else -> false
            }
        }
    }

    private fun speak(text: String) {
        if (!ready || !enabled) return
        if (headphonesOnly && !isHeadphonesConnected()) return
        val engine = tts ?: return

        requestDuckingFocus()
        val params = Bundle().apply {
            putInt(TextToSpeech.Engine.KEY_PARAM_STREAM, AudioManager.STREAM_NOTIFICATION)
        }
        engine.speak(text, TextToSpeech.QUEUE_ADD, params, "wt_tts_${System.currentTimeMillis()}")
    }

    private fun requestDuckingFocus() {
        val am = audioManager ?: return
        runCatching {
            val attrs = AudioAttributes.Builder()
                .setUsage(AudioAttributes.USAGE_ASSISTANCE_NAVIGATION_GUIDANCE)
                .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                .build()
            val req = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK)
                .setAudioAttributes(attrs)
                .setWillPauseWhenDucked(false)
                .build()
            focusRequest = req
            am.requestAudioFocus(req)
        }
    }

    private fun abandonFocus() {
        val am = audioManager ?: return
        val req = focusRequest ?: return
        runCatching { am.abandonAudioFocusRequest(req) }
    }

    fun shutdown() {
        abandonFocus()
        runCatching {
            tts?.stop()
            tts?.shutdown()
        }
        tts = null
        ready = false
    }
}
