package com.cfmoto.carwithin

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import java.util.Locale
import kotlin.math.roundToInt

/** Service-owned controller. All public methods must be called on the main thread. */
class NavigationVoice(context: Context) {
    private val app = context.applicationContext
    private val handler = Handler(Looper.getMainLooper())
    private val audio = app.getSystemService(Context.AUDIO_SERVICE) as AudioManager
    private val attributes = AudioAttributes.Builder()
        .setUsage(AudioAttributes.USAGE_ASSISTANCE_NAVIGATION_GUIDANCE)
        .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build()
    private var tts: TextToSpeech? = null
    private var closed = false
    var ready = false
        private set
    var voiceStatus = "Initializing voice"
        private set
    private var focus: AudioFocusRequest? = null
    private var utterance = 0L
    private var currentId: String? = null
    private var speakingTurn = false
    private var previous = NavigationStatus.IDLE
    private var previousRoute: MotorcycleRoute? = null
    private var previousReroute = ReroutingState()
    private var maneuver = -1
    private var announced = 0
    private var lastTurnAt = -10000L
    private var previousSimulation = false
    private var hadFix = false
    private var lostFix = false
    private var enabled = true
    private var settings = VoiceSettings()
    private var initialized = false

    init {
        tts = TextToSpeech(app) { result -> handler.post { initialize(result) } }
    }

    private fun initialize(result: Int) {
        if (closed) return
        val engine = tts ?: return
        if (result != TextToSpeech.SUCCESS) { voiceStatus = "TTS initialization failed"; return }
        initialized = true
        engine.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
            override fun onStart(utteranceId: String?) = Unit
            override fun onDone(utteranceId: String?) { finish(utteranceId) }
            @Deprecated("Deprecated in Android")
            override fun onError(utteranceId: String?) { finish(utteranceId) }
            override fun onStop(utteranceId: String?, interrupted: Boolean) { finish(utteranceId) }
        })
        configureVoice()
    }

    private fun configureVoice() {
        val engine = tts ?: return
        ready = false
        val voice = engine.voices.orEmpty().filter {
            it.locale.language == "en" && !it.isNetworkConnectionRequired &&
                !it.features.orEmpty().contains("notInstalled")
        }.sortedWith(compareBy<android.speech.tts.Voice> {
            when (it.locale.country) { Locale.forLanguageTag(settings.language).country -> 0; "GB" -> 1; "US" -> 2; else -> 3 }
        }.thenByDescending { it.quality }).firstOrNull()
        if (voice == null || engine.setVoice(voice) != TextToSpeech.SUCCESS) {
            voiceStatus = "Install an offline English TTS voice"; return
        }
        engine.setAudioAttributes(attributes)
        engine.setSpeechRate(settings.rate)
        engine.setPitch(settings.pitch)
        ready = true
        voiceStatus = "Offline voice: ${voice.locale.toLanguageTag()}"
    }

    private fun finish(id: String?) {
        handler.post { if (id == currentId) { currentId = null; speakingTurn = false; releaseFocus() } }
    }

    private fun releaseFocus() {
        focus?.let { audio.abandonAudioFocusRequest(it) }
        focus = null
    }

    private fun silence() {
        currentId = null
        speakingTurn = false
        tts?.stop()
        releaseFocus()
    }

    private fun speak(text: String, turn: Boolean = false): Boolean {
        if (!enabled || !ready || closed || text.isBlank()) return false
        silence()
        val request = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK)
            .setAudioAttributes(attributes)
            .setOnAudioFocusChangeListener({ change ->
                if (change == AudioManager.AUDIOFOCUS_LOSS || change == AudioManager.AUDIOFOCUS_LOSS_TRANSIENT) silence()
            }, handler).build()
        if (settings.duck) {
            if (audio.requestAudioFocus(request) != AudioManager.AUDIOFOCUS_REQUEST_GRANTED) return false
            focus = request
        }
        val id = "navigation-${++utterance}"
        currentId = id
        speakingTurn = turn
        if (tts?.speak(text, TextToSpeech.QUEUE_FLUSH, null, id) != TextToSpeech.SUCCESS) {
            silence(); return false
        }
        handler.postDelayed({ if (currentId == id) silence() }, 20000L)
        return true
    }

    fun applySettings(value: VoiceSettings) {
        if (settings == value) return
        val languageChanged = settings.language != value.language
        settings = value
        silence()
        enabled = value.enabled
        if (initialized) {
            if (languageChanged || !ready) configureVoice()
            else { tts?.setSpeechRate(value.rate); tts?.setPitch(value.pitch) }
        }
    }
    private fun event(key: String, text: String): Boolean = if (key in settings.events) speak(text) else false
    fun setEnabled(value: Boolean) { enabled = value; if (!value) silence() }
    fun testVoice(): Boolean = speak("In 200 meters, turn right onto Jalan Kluang.")

    /** Feed current snapshots from the service, including while the screen is off. */
    fun update(nav: NavigationState, route: MotorcycleRoute?, reroute: ReroutingState, simulation: Boolean) {
        if (closed || !ready) return
        if (simulation != previousSimulation) {
            val endedSimulation = previousSimulation && !simulation && previous != NavigationStatus.IDLE
            silence(); previous = NavigationStatus.IDLE; previousRoute = null
            previousReroute = ReroutingState(); maneuver = -1; announced = 0
            hadFix = false; lostFix = false; previousSimulation = simulation
            if (endedSimulation && nav.status == NavigationStatus.IDLE) { event("end", "Simulation ended."); return }
        }
        val old = previous
        val oldReroute = previousReroute
        val routeChanged = route !== previousRoute
        previous = nav.status; previousRoute = route; previousReroute = reroute
        if (routeChanged) { silence(); maneuver = -1; announced = 0; lastTurnAt = -10000L }
        if (nav.status == NavigationStatus.IDLE) {
            if (old != NavigationStatus.IDLE) { silence(); event("end", "Navigation ended.") }
            hadFix = false; lostFix = false; return
        }
        if (nav.arrived || nav.status == NavigationStatus.ARRIVED) {
            if (old != NavigationStatus.ARRIVED) event("arrival", "You have arrived at your destination.")
            return
        }
        if (!nav.active) return
        if (old == NavigationStatus.IDLE) { event("start", if (simulation) "Simulation started." else "Navigation started."); return }
        if (!nav.gpsReliable || nav.status == NavigationStatus.WAITING_GPS) {
            if (hadFix && !lostFix) { lostFix = true; silence(); event("gps", "GPS signal lost.") }
            return
        }
        hadFix = true
        if (lostFix) { lostFix = false; event("gps", "GPS signal restored."); return }
        if (reroute.successfulRequests > oldReroute.successfulRequests) { event("success", "New route found."); return }
        if (reroute.requesting && !oldReroute.requesting) { event("request", "Recalculating route."); return }
        if (!reroute.requesting && reroute.message.startsWith("重新規劃失敗") &&
            (oldReroute.requesting || reroute.retryAtElapsedMs != oldReroute.retryAtElapsedMs)) {
            event("failure", "Unable to recalculate route."); return
        }
        if (nav.status == NavigationStatus.OFF_ROUTE) {
            if (old != NavigationStatus.OFF_ROUTE) { silence(); event("off", "You are off route.") }
            return
        }
        if (reroute.requesting || nav.status != NavigationStatus.NAVIGATING) return
        if (maneuver != nav.maneuverIndex) { maneuver = nav.maneuverIndex; announced = 0; if (speakingTurn) silence() }
        val distance = nav.distanceToNextTurnMeters
        if (!distance.isFinite() || distance < 0 || nav.instruction.isBlank()) return
        val limits = when {
            nav.speedKmh <= 40 -> intArrayOf(200, 80, 20)
            nav.speedKmh <= 70 -> intArrayOf(400, 150, 40)
            nav.speedKmh <= 100 -> intArrayOf(800, 300, 80)
            else -> intArrayOf(1000, 500, 100)
        }
        val stage = when { distance <= limits[2] -> 3; distance <= limits[1] -> 2; distance <= limits[0] -> 1; else -> 0 }
        val special = nav.instruction.contains("roundabout", true) || nav.instruction.contains("exit", true)
        if ((if (special) "exit" else "turn") !in settings.events) return
        if (settings.detail == "minimal" && stage != 3) return
        val now = SystemClock.elapsedRealtime()
        if (stage <= announced || now - lastTurnAt < (if (settings.detail == "detailed") 1500L else 2500L) || currentId != null) return
        val instruction = nav.instruction.trim().removePrefix("TEST ONLY: ")
        val meters = ((distance / 10).roundToInt() * 10).coerceAtLeast(10)
        val prefix = if (simulation) "Simulation. " else ""
        val phrase = if (stage == 3) instruction else "In $meters meters, ${instruction.replaceFirstChar { it.lowercase(Locale.ENGLISH) }}"
        if (speak(prefix + phrase, turn = true)) { announced = stage; lastTurnAt = now }
    }

    fun close() {
        if (closed) return
        closed = true; ready = false; silence(); handler.removeCallbacksAndMessages(null)
        tts?.shutdown(); tts = null
    }
}
