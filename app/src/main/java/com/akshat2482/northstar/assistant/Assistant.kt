package com.akshat2482.northstar.assistant

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import androidx.core.content.ContextCompat
import com.akshat2482.northstar.Api
import com.akshat2482.northstar.NavEngine
import com.akshat2482.northstar.core.LngLat
import com.akshat2482.northstar.core.Place
import com.akshat2482.northstar.core.distanceBetween
import com.akshat2482.northstar.core.formatDistance
import com.akshat2482.northstar.map.MapScene
import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.Executors

/**
 * The voice assistant. Listens through the phone's speech recognition, asks a free Groq model
 * what was meant, then drives the map: navigate, add a stop, 2D/3D, mute and so on.
 * Anything that changes the trip is read back and waits for a yes.
 */
object Assistant {
    enum class State { IDLE, LISTENING, THINKING, SPEAKING }

    /** What the phone or the car screen provides to the assistant. */
    interface Host {
        fun requestMic(done: (Boolean) -> Unit)
        fun scene(): MapScene?
        /** Called when no API key is saved; the phone asks for one, the car points at the phone. */
        fun needKey()
    }

    fun interface Listener { fun onAssistantChanged() }

    private class Pending(val kind: String, val place: Place, val name: String = "")

    private val main = Handler(Looper.getMainLooper())
    private val network = Executors.newSingleThreadExecutor()
    private val listeners = CopyOnWriteArrayList<Listener>()
    private lateinit var app: Context
    private var recognizer: SpeechRecognizer? = null
    private var pending: Pending? = null
    private val history = ArrayList<Pair<String, String>>() // what you said, what it answered

    var phoneHost: Host? = null
    var carHost: Host? = null
    private val host: Host? get() = carHost ?: phoneHost

    var state = State.IDLE; private set
    /** Microphone loudness from 0 to 1 while listening. */
    @Volatile var level = 0f; private set
    var caption = ""; private set
    val confirming: Boolean get() = pending != null

    var key: String = ""
        private set
    val hasKey: Boolean get() = key.isNotBlank()

    fun init(context: Context) {
        if (::app.isInitialized) return
        app = context.applicationContext
        SavedPlaces.init(app)
        key = prefs().getString("groq_key", "") ?: ""
        voiceKey = prefs().getString("eleven_key", "") ?: ""
    }

    private fun prefs() = app.getSharedPreferences("northstar", Context.MODE_PRIVATE)

    var voiceKey: String = ""
        private set

    fun saveKeys(brain: String, voice: String) {
        key = brain.trim()
        voiceKey = voice.trim()
        prefs().edit().putString("groq_key", key).putString("eleven_key", voiceKey).apply()
    }

    fun addListener(l: Listener) { listeners.addIfAbsent(l) }
    fun removeListener(l: Listener) { listeners.remove(l) }
    private fun changed() = listeners.forEach { it.onAssistantChanged() }

    private fun set(newState: State, text: String? = null) {
        state = newState
        if (text != null) caption = text
        if (newState != State.LISTENING) level = 0f
        changed()
    }

    /** The assistant button: start listening, or stop whatever it is doing. */
    fun activate() {
        if (!::app.isInitialized) return
        if (state != State.IDLE) return cancel()
        if (!hasKey) { host?.needKey(); return }
        val h = host ?: return
        if (ContextCompat.checkSelfPermission(app, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED) {
            listen()
        } else {
            h.requestMic { granted ->
                if (granted) listen() else reply("I need the microphone to listen.", listenAfter = false)
            }
        }
    }

    fun cancel() {
        stopVoice()
        NavEngine.stopSpeaking()
        recognizer?.destroy(); recognizer = null
        pending = null
        set(State.IDLE, "")
    }

    /** Yes or no from the on-screen buttons. */
    fun answer(yes: Boolean) {
        if (pending == null) return
        NavEngine.stopSpeaking()
        recognizer?.destroy(); recognizer = null
        resolvePending(yes)
    }

    // ---- listening -------------------------------------------------------------------------

    private fun listen() {
        if (!SpeechRecognizer.isRecognitionAvailable(app)) {
            return reply("Speech recognition isn't available on this phone.", listenAfter = false)
        }
        NavEngine.stopSpeaking()
        recognizer?.destroy()
        val r = SpeechRecognizer.createSpeechRecognizer(app)
        recognizer = r
        r.setRecognitionListener(object : RecognitionListener {
            override fun onReadyForSpeech(params: Bundle?) { set(State.LISTENING, if (pending != null) "Say yes or no" else "Listening…") }
            override fun onBeginningOfSpeech() {}
            override fun onRmsChanged(rmsdB: Float) {
                level = ((rmsdB + 2f) / 12f).coerceIn(0f, 1f)
            }
            override fun onBufferReceived(buffer: ByteArray?) {}
            override fun onEndOfSpeech() { level = 0f }
            override fun onError(error: Int) {
                recognizer?.destroy(); recognizer = null
                val quiet = error == SpeechRecognizer.ERROR_NO_MATCH || error == SpeechRecognizer.ERROR_SPEECH_TIMEOUT
                pending = null
                if (quiet) set(State.IDLE, "") else reply("I couldn't hear that. Try again.", listenAfter = false)
            }
            override fun onResults(results: Bundle?) {
                val text = results?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull().orEmpty()
                recognizer?.destroy(); recognizer = null
                if (text.isBlank()) { pending = null; set(State.IDLE, ""); return }
                heard(text)
            }
            override fun onPartialResults(partial: Bundle?) {
                val text = partial?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull().orEmpty()
                if (text.isNotBlank()) { caption = text; changed() }
            }
            override fun onEvent(eventType: Int, params: Bundle?) {}
        })
        r.startListening(
            Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH)
                .putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
                .putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
                .putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 1),
        )
        set(State.LISTENING, if (pending != null) "Say yes or no" else "Listening…")
    }

    // ---- understanding ---------------------------------------------------------------------

    private val yesWords = setOf("yes", "yeah", "yep", "yup", "sure", "ok", "okay", "confirm", "go", "do it", "correct", "please", "absolutely", "go ahead", "add it", "sounds good")
    private val noWords = setOf("no", "nope", "nah", "cancel", "stop", "don't", "never mind", "nevermind", "forget it", "negative")

    private fun heard(text: String) {
        caption = text
        val ask = pending
        if (ask != null) {
            val said = text.lowercase().replace(Regex("[^a-z' ]"), "").trim()
            val words = said.split(" ")
            when {
                words.any { it in noWords } || said in noWords -> return resolvePending(false)
                words.any { it in yesWords } || said in yesWords -> return resolvePending(true)
            }
            pending = null // something else entirely: treat it as a new request
        }
        set(State.THINKING, text)
        val snapshot = stateSummary()
        network.execute {
            val result = runCatching { think(text, snapshot) }
            main.post { result.fold({ act(text, it) }, { reply(failure(it), listenAfter = false) }) }
        }
    }

    private fun failure(error: Throwable): String {
        val m = error.message.orEmpty()
        return when {
            m.contains("401") || m.contains("403") -> "The assistant key was rejected. Check it in the phone app."
            m.contains("429") -> "The assistant is busy. Try again in a moment."
            m.contains("(404)") || m.contains("(400)") -> "The assistant's model isn't available right now."
            else -> "I couldn't reach the assistant."
        }
    }

    private fun stateSummary(): String {
        val e = NavEngine
        val g = e.guidance
        val sb = StringBuilder()
        sb.append("navigating=").append(e.driving)
        e.destination?.let { sb.append("; destination=").append(it.name) }
        if (e.stops.isNotEmpty()) sb.append("; stops=").append(e.stops.joinToString(" then ") { it.name })
        if (g != null && e.driving) {
            sb.append("; miles_left=").append(String.format("%.1f", g.remainingMeters / 1609.344))
            sb.append("; minutes_left=").append((g.remainingSeconds / 60).toInt())
            g.nextStep?.let { sb.append("; next_turn_in_ft=").append((g.distanceToNext * 3.281).toInt()).append(" (").append(it.name).append(")") }
            g.speedLimit?.let { sb.append("; speed_limit_mph=").append(it) }
        }
        val saved = SavedPlaces.names()
        sb.append("; saved_places=").append(if (saved.isEmpty()) "none" else saved.joinToString(", "))
        sb.append("; speed_mph=").append((e.currentSpeed * 2.237).toInt())
        sb.append("; turn_voice=").append(if (e.voiceEnabled) "on" else "muted")
        return sb.toString()
    }

    private class Intent2(val say: String, val action: String, val query: String, val where: String = "")

    private fun think(text: String, summary: String): Intent2 {
        val system = """You are the voice assistant inside a car navigation app. Reply with one JSON object only:
{"say": string, "action": string, "query": string, "where": string}
"say" is the spoken reply. Keep it short and natural: one or two sentences, under 45 words.
"action" is exactly one of:
- "navigate": go to a place; "query" is the place name or address as spoken.
- "add_stop": add a stop on the way (gas, food, coffee, a store); "query" is what to search for, with the brand if named, e.g. "Costco gas station".
- "remove_stop": remove the last stop added.
- "save_place": remember a place under a name. "query" is the name (e.g. "home", "school", "work"). Leave "where" empty to save the user's CURRENT location; if they name a specific place or address to save, put it in "where".
- "delete_place": forget a saved place; "query" is its name.
- "cancel_route": end navigation and clear the route.
- "voice_on", "voice_off": turn spoken turn directions on or muted.
- "view_2d", "view_3d": switch map view.
- "recenter": return the map to the car.
- "zoom_in", "zoom_out": zoom the map.
- "none": answer in "say". You can answer ANY question, not just driving ones: general knowledge, maths, conversions, definitions, advice, small talk, jokes. For trip questions (ETA, distance left, next turn, speed, limit) use the trip state below.
Use "" for query and where when not needed. When the user says "home", "work", "school" or another saved place name, use navigate or add_stop with that name as the query. Never invent places, traffic or trip details you were not told about; for facts you are unsure of, say so. The user may be driving, so keep answers brief and easy to hear.
Trip state: $summary"""
        val messages = JSONArray().put(JSONObject().put("role", "system").put("content", system))
        history.takeLast(4).forEach { (said, answer) ->
            messages.put(JSONObject().put("role", "user").put("content", said))
            messages.put(JSONObject().put("role", "assistant").put("content", answer))
        }
        messages.put(JSONObject().put("role", "user").put("content", text))
        var last: Throwable? = null
        val tried = HashSet<String>()
        var candidates = ArrayDeque(listOf(workingModel ?: "openai/gpt-oss-120b", "openai/gpt-oss-20b", "openai/gpt-oss-120b"))
        var refreshed = false
        while (candidates.isNotEmpty()) {
            val model = candidates.removeFirst()
            if (!tried.add(model)) continue
            try {
                val body = JSONObject().put("model", model).put("temperature", 0.2)
                    .put("response_format", JSONObject().put("type", "json_object")).put("messages", messages)
                if (model.contains("gpt-oss")) {
                    // These models think first; keep that short and leave room for the answer.
                    body.put("reasoning_effort", "low").put("max_completion_tokens", 1500)
                } else body.put("max_tokens", 300)
                val connection = URL("https://api.groq.com/openai/v1/chat/completions").openConnection() as HttpURLConnection
                connection.requestMethod = "POST"
                connection.connectTimeout = 10000
                connection.readTimeout = 25000
                connection.doOutput = true
                connection.setRequestProperty("Authorization", "Bearer $key")
                connection.setRequestProperty("Content-Type", "application/json")
                connection.outputStream.use { it.write(body.toString().toByteArray()) }
                val code = connection.responseCode
                if (code != 200) {
                    val detail = runCatching { connection.errorStream?.bufferedReader()?.readText() }.getOrNull().orEmpty()
                    connection.disconnect()
                    throw java.io.IOException("Assistant request failed ($code) ${detail.take(160)}")
                }
                val raw = connection.inputStream.bufferedReader().use { it.readText() }
                connection.disconnect()
                val content = JSONObject(raw).getJSONArray("choices").getJSONObject(0).getJSONObject("message").getString("content")
                val json = JSONObject(content.substring(content.indexOf('{'), content.lastIndexOf('}') + 1))
                workingModel = model
                return Intent2(json.optString("say"), json.optString("action", "none"), json.optString("query"), json.optString("where"))
            } catch (error: Throwable) {
                last = error
                val m = error.message.orEmpty()
                // A bad key or rate limit will not be fixed by another model.
                if (m.contains("(401)") || m.contains("(403)") || m.contains("(429)")) break
                // A retired or unknown model: ask Groq which chat models exist now and try those.
                if ((m.contains("(404)") || m.contains("(400)")) && !refreshed) {
                    refreshed = true
                    workingModel = null
                    runCatching { listModels() }.getOrNull()?.let { candidates.addAll(it) }
                }
            }
        }
        throw last ?: java.io.IOException("Assistant failed")
    }

    private var workingModel: String? = null

    /** Chat model ids Groq offers right now, best first. */
    private fun listModels(): List<String> {
        val connection = URL("https://api.groq.com/openai/v1/models").openConnection() as HttpURLConnection
        connection.connectTimeout = 8000
        connection.readTimeout = 10000
        connection.setRequestProperty("Authorization", "Bearer $key")
        if (connection.responseCode != 200) { connection.disconnect(); return emptyList() }
        val raw = connection.inputStream.bufferedReader().use { it.readText() }
        connection.disconnect()
        val data = JSONObject(raw).getJSONArray("data")
        val ids = (0 until data.length()).map { data.getJSONObject(it).getString("id") }
            .filter { id -> listOf("whisper", "tts", "orpheus", "guard", "safeguard", "compound", "embed").none { id.contains(it) } }
        return ids.sortedBy { id ->
            when {
                id.contains("gpt-oss-120b") -> 0
                id.contains("gpt-oss") -> 1
                id.contains("qwen") -> 2
                id.contains("llama") -> 3
                else -> 4
            }
        }
    }

    // ---- acting ----------------------------------------------------------------------------

    private fun act(said: String, intent: Intent2) {
        val scene = host?.scene()
        fun done(text: String) { history.add(said to text); reply(text, listenAfter = false) }
        when (intent.action) {
            "save_place" -> savePlace(intent, ::done)
            "delete_place" -> done(if (SavedPlaces.remove(intent.query)) "Forgot ${intent.query}." else "I don't have a place called ${intent.query}.")
            "navigate" -> search(intent.query, false) { place, note ->
                if (place == null) done(note) else ask("navigate", place, "Navigate to ${place.name}${spokenArea(place)}?")
            }
            "add_stop" -> {
                if (NavEngine.destination == null) {
                    done("Start a route first, then I can add a stop. Or say navigate to a place.")
                } else search(intent.query, true) { place, note ->
                    if (place == null) done(note) else ask("stop", place, note)
                }
            }
            "remove_stop" -> {
                val gone = NavEngine.removeLastStop()
                done(if (gone != null) "Removed the stop at ${gone.name}." else "There are no stops to remove.")
            }
            "cancel_route" -> { NavEngine.clear(); done("Route cancelled.") }
            "voice_on" -> { NavEngine.setVoice(true); done("Voice directions on.") }
            "voice_off" -> { NavEngine.setVoice(false); done("Voice directions muted.") }
            "view_2d" -> { scene?.let { it.flat = true; if (!NavEngine.driving || !it.following) it.adjust(tilt = 0.0) }; done("Switched to 2D.") }
            "view_3d" -> { scene?.let { it.flat = false; if (!NavEngine.driving || !it.following) it.adjust(tilt = 60.0) }; done("Switched to 3D.") }
            "recenter" -> { scene?.recenter(); done("Recentered.") }
            "zoom_in" -> { scene?.zoomBy(1.0); done("Zoomed in.") }
            "zoom_out" -> { scene?.zoomBy(-1.0); done("Zoomed out.") }
            else -> done(intent.say.ifBlank { "Sorry, I didn't get that." })
        }
    }

    private fun savePlace(intent: Intent2, done: (String) -> Unit) {
        val name = intent.query.trim()
        if (name.isBlank()) return done("What should I call it?")
        if (intent.where.isBlank()) {
            val here = NavEngine.vehicle ?: NavEngine.location ?: return done("I don't have your location yet.")
            network.execute {
                val address = Api.addressAt(here) ?: "Saved location"
                main.post {
                    val place = SavedPlaces.save(name, here, address)
                    done("Saved your current location as ${place.name}.")
                }
            }
        } else search(intent.where, false) { place, note ->
            if (place == null) done(note)
            else ask("save", place, "Save ${place.name}${spokenArea(place)} as $name?", name)
        }
    }

    private fun spokenArea(place: Place): String {
        val bits = place.label.split(",").map { it.trim() }.filter { it.isNotBlank() && it != place.name }
        return if (bits.size >= 2) ", ${bits[bits.size - 2]}" else ""
    }

    /** Finds the best match: least detour from the route, or the nearest to you with no route. */
    private fun search(query: String, alongRoute: Boolean, done: (Place?, String) -> Unit) {
        if (query.isBlank()) return done(null, "What should I look for?")
        SavedPlaces.find(query)?.let { return done(it, if (alongRoute) "${it.name}. Add it as a stop?" else "${it.name}.") }
        val here = NavEngine.vehicle ?: NavEngine.origin
        val guidance = NavEngine.guidance
        val ahead: List<LngLat> = if (alongRoute && guidance != null) {
            guidance.route.points.drop(guidance.pose.segmentEnd.coerceAtLeast(0))
        } else emptyList()
        network.execute {
            val outcome = runCatching { Api.places(query, here, 10) }
            main.post {
                val found = outcome.getOrNull()
                if (found == null) return@post done(null, "I couldn't search for that right now.")
                var best: Place? = null
                var bestScore = Double.MAX_VALUE
                var detour = 0.0
                for (p in found) {
                    val offRoute = if (ahead.isNotEmpty()) ahead.minOf { distanceBetween(it, p.point) } else distanceBetween(here, p.point)
                    val score = offRoute + distanceBetween(here, p.point) * 0.05
                    if (score < bestScore) { bestScore = score; best = p; detour = offRoute }
                }
                if (best == null || detour > 40_000) return@post done(null, "I couldn't find $query nearby.")
                val away = formatDistance(distanceBetween(here, best.point)).replace(" mi", " miles").replace(" ft", " feet")
                val note = if (alongRoute && ahead.isNotEmpty()) {
                    "${best.name}${spokenArea(best)}, $away from you and ${formatDistance(detour).replace(" mi", " miles").replace(" ft", " feet")} off your route. Add it as a stop?"
                } else "${best.name}${spokenArea(best)}, $away away."
                done(best, note)
            }
        }
    }

    private fun ask(kind: String, place: Place, question: String, name: String = "") {
        pending = Pending(kind, place, name)
        reply(question, listenAfter = true)
    }

    private fun resolvePending(yes: Boolean) {
        val ask = pending ?: return
        pending = null
        if (!yes) return reply("Okay, cancelled.", listenAfter = false)
        when (ask.kind) {
            "save" -> {
                val saved = SavedPlaces.save(ask.name, ask.place.point, ask.place.label)
                reply("Saved as ${saved.name}.", listenAfter = false)
            }
            "stop" -> {
                NavEngine.addStop(ask.place)
                reply("Added ${ask.place.name}. Rebuilding your route.", listenAfter = false)
            }
            else -> {
                NavEngine.setDestination(ask.place)
                reply("Starting navigation to ${ask.place.name}.", listenAfter = false)
                startWhenReady(0)
            }
        }
    }

    /** Waits for the new route, then starts driving it. */
    private fun startWhenReady(tries: Int) {
        main.postDelayed({
            when {
                NavEngine.route != null && !NavEngine.routing -> NavEngine.startNavigation()
                NavEngine.routing && tries < 40 -> startWhenReady(tries + 1)
            }
        }, 400)
    }

    // ---- talking ---------------------------------------------------------------------------

    private fun reply(text: String, listenAfter: Boolean) {
        set(State.SPEAKING, text)
        val finished = {
            if (state == State.SPEAKING) { // not cancelled meanwhile
                if (listenAfter) listen() else set(State.IDLE, "")
            }
        }
        if (voiceKey.isBlank()) return NavEngine.speak(text) { finished() }
        speakWithEleven(text, finished) { NavEngine.speak(text) { finished() } }
    }

    private var player: android.media.MediaPlayer? = null
    private var voiceToken = 0

    private fun stopVoice() {
        voiceToken++
        runCatching { player?.stop() }
        player?.release()
        player = null
    }

    /** Speaks with ElevenLabs; [fallback] runs if the voice can't be fetched or played. */
    private fun speakWithEleven(text: String, done: () -> Unit, fallback: () -> Unit) {
        val token = ++voiceToken
        network.execute {
            val file = runCatching {
                val connection = URL("https://api.elevenlabs.io/v1/text-to-speech/21m00Tcm4TlvDq8ikWAM?output_format=mp3_44100_64")
                    .openConnection() as HttpURLConnection
                connection.requestMethod = "POST"
                connection.connectTimeout = 10000
                connection.readTimeout = 20000
                connection.doOutput = true
                connection.setRequestProperty("xi-api-key", voiceKey)
                connection.setRequestProperty("Content-Type", "application/json")
                val body = JSONObject().put("text", text).put("model_id", "eleven_flash_v2_5")
                connection.outputStream.use { it.write(body.toString().toByteArray()) }
                if (connection.responseCode != 200) {
                    connection.disconnect()
                    throw java.io.IOException("Voice failed")
                }
                val out = java.io.File(app.cacheDir, "reply-$token.mp3")
                connection.inputStream.use { input -> out.outputStream().use { input.copyTo(it) } }
                connection.disconnect()
                out
            }.getOrNull()
            main.post {
                if (token != voiceToken || state != State.SPEAKING) { file?.delete(); return@post }
                if (file == null) return@post fallback()
                val p = android.media.MediaPlayer()
                player = p
                try {
                    p.setAudioAttributes(
                        android.media.AudioAttributes.Builder()
                            .setUsage(android.media.AudioAttributes.USAGE_ASSISTANCE_NAVIGATION_GUIDANCE)
                            .setContentType(android.media.AudioAttributes.CONTENT_TYPE_SPEECH).build(),
                    )
                    p.setDataSource(file.absolutePath)
                    p.setOnCompletionListener { file.delete(); stopVoice(); done() }
                    p.setOnErrorListener { _, _, _ -> file.delete(); stopVoice(); fallback(); true }
                    p.setOnPreparedListener { it.start() }
                    p.prepareAsync()
                } catch (error: Exception) {
                    file.delete(); stopVoice(); fallback()
                }
            }
        }
    }
}
