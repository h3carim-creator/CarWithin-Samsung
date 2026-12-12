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
    private var speakingStraight = false
    private var speechStartedAt = 0L
    private var speechEstimateMs = 0L
    private var lastSpeechEnd = -10000L
    private var recentSpeed = 0.0
    private var speedSampleAt = 0L
    private fun estimateMs(text: String): Long =
        ((text.trim().split(Regex("\\s+")).size / (2.2 * settings.rate.coerceIn(0.7f, 1.5f)) + 1.5) * 1000).toLong().coerceAtLeast(2500L)

    private var previous = NavigationStatus.IDLE
    private var previousRoute: MotorcycleRoute? = null
    private var previousReroute = ReroutingState()
    private var maneuver = -1
    private var announced = 0
    private var lastTurnAt = -10000L
    private var straightAnchor: Double? = null
    private var previewedIndex = -1
    private var guidanceIndex = -1
    private var lastGuidanceAt = -10000L

    private fun resetGuidance() {
        straightAnchor = null; previewedIndex = -1; guidanceIndex = -1
        announced = 0; lastTurnAt = -10000L; lastGuidanceAt = -10000L
        recentSpeed = 0.0; speedSampleAt = 0L
    }

    // Valhalla Continue (8) only: retain stays, merges, ramps and name changes.
    private fun plainContinue(m: RouteManeuver): Boolean = m.type == 8 &&
        m.instruction.trim().startsWith("Continue", ignoreCase = true) &&
        !Regex("\\b(left|right|exit|fork|merge|lane|ramp|roundabout|keep|bear)\\b", RegexOption.IGNORE_CASE).containsMatchIn(m.instruction)
    private fun eventKey(m: RouteManeuver): String =
        if (m.type in 18..19 || m.type in 26..27 || m.instruction.contains("roundabout", true) || m.instruction.contains("exit", true)) "exit" else "turn"
    private fun clean(m: RouteManeuver): String = m.instruction.trim().removePrefix("TEST ONLY: ").trimEnd('.', ' ')
    private fun lower(text: String) = text.replaceFirstChar { it.lowercase(Locale.ENGLISH) }
    private fun metersText(m: Double): String = if (m >= 1000) "${String.format(Locale.US, "%.1f", m / 1000)} kilometres" else "${((m / 10).roundToInt() * 10).coerceAtLeast(10)} meters"

    private var previousSimulation = false
    private var previousSession: Long? = null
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
            override fun onStart(utteranceId: String?) { handler.post { if (utteranceId == currentId && currentId != null) speechStartedAt = SystemClock.elapsedRealtime() } }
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
        handler.post { if (id != null && id == currentId) { currentId = null; speakingTurn = false; speakingStraight = false; lastSpeechEnd = SystemClock.elapsedRealtime(); releaseFocus() } }
    }

    private fun releaseFocus() {
        focus?.let { audio.abandonAudioFocusRequest(it) }
        focus = null
    }

    private fun silence() {
        if (currentId != null) lastSpeechEnd = SystemClock.elapsedRealtime()
        currentId = null
        speakingStraight = false
        speakingTurn = false
        tts?.stop()
        releaseFocus()
    }

    private fun speak(text: String, turn: Boolean = false, straight: Boolean = false): Boolean {
        if (!enabled || !ready || closed || text.isBlank()) return false
        if (turn && currentId != null) return false
        silence()
        val id = "navigation-${++utterance}"
        val request = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK)
            .setAudioAttributes(attributes)
            .setOnAudioFocusChangeListener({ change ->
                if (currentId == id && (change == AudioManager.AUDIOFOCUS_LOSS || change == AudioManager.AUDIOFOCUS_LOSS_TRANSIENT)) silence()
            }, handler).build()
        if (settings.duck) {
            if (audio.requestAudioFocus(request) != AudioManager.AUDIOFOCUS_REQUEST_GRANTED) return false
            focus = request
        }
        currentId = id
        speakingTurn = turn
        speakingStraight = straight
        speechStartedAt = SystemClock.elapsedRealtime()
        speechEstimateMs = estimateMs(text)
        if (tts?.speak(text, TextToSpeech.QUEUE_FLUSH, null, id) != TextToSpeech.SUCCESS) {
            silence(); return false
        }
        handler.postDelayed({ if (currentId == id) silence() }, maxOf(20000L, speechEstimateMs + 8000L))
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

    /** Main-thread lifecycle boundary; old TTS callbacks cannot match a new utterance. */
    fun invalidateSession() {
        silence()
        previousSession = null
        previous = NavigationStatus.IDLE
        previousRoute = null
        previousReroute = ReroutingState()
        maneuver = -1
        resetGuidance()
        hadFix = false; lostFix = false
        lastSpeechEnd = -10000L
    }

    /** Feed current snapshots from the service, including while the screen is off. */
    fun update(nav: NavigationState, route: MotorcycleRoute?, reroute: ReroutingState, simulation: Boolean, sessionId: Long) {
        if (closed) return
        if (simulation != previousSimulation || previousSession != sessionId) {
            invalidateSession()
            previousSimulation = simulation
            previousSession = sessionId
        }
        if (!ready) return
        val old = previous
        val oldReroute = previousReroute
        val routeChanged = route !== previousRoute
        previous = nav.status; previousRoute = route; previousReroute = reroute
        if (routeChanged) { silence(); maneuver = -1; resetGuidance() }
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
            if (hadFix && !lostFix) { lostFix = true; previewedIndex = -1; silence(); event("gps", "GPS signal lost.") }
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
            if (old != NavigationStatus.OFF_ROUTE) { previewedIndex = -1; silence(); event("off", "You are off route.") }
            return
        }
        if (reroute.requesting || nav.status != NavigationStatus.NAVIGATING) return
        val steps = route?.maneuvers ?: return
        val raw = nav.maneuverIndex
        if (raw !in steps.indices) return
        var index = raw
        var distance = nav.distanceToNextTurnMeters
        if (!distance.isFinite() || distance < 0) return
        // Look through ordinary continuation steps using along-route leg lengths.
        while (index < steps.lastIndex && plainContinue(steps[index])) {
            val length = steps[index].distanceKm * 1000.0
            if (!length.isFinite() || length < 0) return
            distance += length
            index++
        }
        val step = steps[index]
        if (guidanceIndex != index) {
            guidanceIndex = index; announced = if (previewedIndex == index) 1 else 0
            if (speakingTurn && previewedIndex != index) silence()
            if (previewedIndex != index) previewedIndex = -1
        }
        val now = SystemClock.elapsedRealtime()
        val speed = nav.speedKmh.takeIf { it.isFinite() }?.coerceAtLeast(0.0) ?: 0.0
        // Retain recent higher speed briefly to avoid late prompts during acceleration/deceleration.
        val elapsed = if (speedSampleAt == 0L) 0.0 else (now - speedSampleAt).coerceAtLeast(0L) / 1000.0
        recentSpeed = maxOf(speed, recentSpeed - elapsed * 4.0)
        speedSampleAt = now
        val predictionSpeed = recentSpeed.coerceAtLeast(15.0) / 3.6
        val secondsToTurn = distance / predictionSpeed
        val reaction = when { recentSpeed <= 40 -> 8.0; recentSpeed <= 70 -> 12.0; recentSpeed <= 100 -> 18.0; else -> 22.0 }
        val instruction = clean(step)
        val earlySpeech = estimateMs("In ${metersText(distance)}, ${lower(instruction)}.") / 1000.0
        val immediateWindow = maxOf(4.0, earlySpeech + 2.0)
        val earlyWindow = reaction + earlySpeech + 2.0
        val limits = when {
            recentSpeed <= 40 -> intArrayOf(200, 80, 20)
            recentSpeed <= 70 -> intArrayOf(400, 150, 40)
            recentSpeed <= 100 -> intArrayOf(800, 300, 80)
            else -> intArrayOf(1000, 500, 100)
        }
        val stage = when {
            distance <= limits[2] || secondsToTurn <= immediateWindow -> 3
            distance <= limits[1] -> 2
            distance <= limits[0] || secondsToTurn <= earlyWindow -> 1
            else -> 0
        }
        // Cancel low-priority speech only if a maneuver is becoming time-critical.
        if (speakingStraight && stage > 0) silence()
        val remaining = nav.remainingDistanceMeters
        if (straightAnchor == null && remaining.isFinite()) straightAnchor = remaining
        val interval = if (settings.detail == "detailed") 5000.0 else 10000.0
        if (stage == 0 && settings.detail != "minimal" && "turn" in settings.events &&
            remaining.isFinite() && (straightAnchor ?: remaining) - remaining >= interval &&
            currentId == null && now - lastGuidanceAt >= 8000L) {
            val text = "Continue for ${metersText(distance)} to the next instruction."
            val needed = estimateMs(text) / 1000.0 + 8.0 + maxOf(earlyWindow, limits[0] / predictionSpeed)
            if (secondsToTurn <= needed || now - lastSpeechEnd < 8000L) return
            if (speak(text, turn = true, straight = true)) {
                straightAnchor = remaining; lastGuidanceAt = now
            }
            return
        }
        if (step.type in 1..6 || plainContinue(step) || eventKey(step) !in settings.events) return
        if (stage == 0 || stage <= announced || (settings.detail == "minimal" && stage != 3)) return
        if (settings.detail != "detailed" && stage == 2 && announced >= 1) return
        if (stage != 3 && (now - lastGuidanceAt < 8000L || now - lastSpeechEnd < 8000L || currentId != null)) return
        // Never interrupt a status warning with a turn reminder.
        if (currentId != null && !speakingTurn) return
        if (currentId != null) return
        if (instruction.isBlank()) return
        var phrase = "In ${metersText(distance)}, ${lower(instruction)}"
        if (stage == 3 && distance <= 10) phrase = instruction
        var combined = -1
        if (stage != 3 && index < steps.lastIndex && previewedIndex != index) {
            val next = steps[index + 1]
            val gap = step.distanceKm * 1000.0
            val speed = nav.speedKmh.coerceAtLeast(20.0)
            val cap = when { speed <= 40 -> 100; speed <= 70 -> 200; speed <= 100 -> 300; else -> 400 }
            // Only ordinary turns; do not combine ambiguous exits or roundabouts.
            if (step.type in 9..16 && next.type in 9..16 && eventKey(next) in settings.events &&
                gap.isFinite() && gap > 0 && gap <= cap && gap / (speed / 3.6) <= 15 && clean(next).isNotBlank()) {
                phrase += ", then after ${metersText(gap)}, ${lower(clean(next))}"
                combined = index + 1
            }
        }
        // Do not begin a long compound phrase too close to the first maneuver.
        if (combined >= 0 && secondsToTurn < estimateMs(phrase) / 1000.0 + 2.0) {
            phrase = "In ${metersText(distance)}, ${lower(instruction)}"
            combined = -1
        }
        if (speak(phrase + ".", turn = true)) {
            announced = stage; lastTurnAt = now; lastGuidanceAt = now
            straightAnchor = remaining
            if (combined >= 0) previewedIndex = combined
        }
    }

    fun close() {
        if (closed) return
        closed = true; ready = false; silence(); handler.removeCallbacksAndMessages(null)
        tts?.shutdown(); tts = null
    }
}
