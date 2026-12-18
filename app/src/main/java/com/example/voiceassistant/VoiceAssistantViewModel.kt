package com.example.voiceassistant

import android.app.Application
import android.content.Context
import android.content.Intent
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.Bundle
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import android.speech.tts.TextToSpeech
import android.util.Log
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.Dispatchers
import java.util.Locale

enum class AssistantState { Idle, Listening, Thinking, Opening, NotFound, Error }

enum class SpeechLanguage(val tag: String, val label: String) {
    ENGLISH("en-IN", "English / Tenglish"),
    TELUGU("te-IN", "తెలుగు")
}

data class UiState(
    val state: AssistantState = AssistantState.Idle,
    val status: String = "Tap the mic and say an app name",
    val heard: String = "",
    val apiKey: String = "",
    val language: SpeechLanguage = SpeechLanguage.ENGLISH
)

class VoiceAssistantViewModel(application: Application) :
    AndroidViewModel(application), RecognitionListener, TextToSpeech.OnInitListener {

    private val ctx: Context = application.applicationContext
    private val prefs = ctx.getSharedPreferences("assistant_prefs", Context.MODE_PRIVATE)
    private val scanner = AppScanner(ctx)
    private val gemini = GeminiAssistantHelper()

    private val _ui = MutableStateFlow(
        UiState(
            apiKey = prefs.getString(PREF_API_KEY, "").orEmpty(),
            language = runCatching {
                SpeechLanguage.valueOf(prefs.getString(PREF_LANG, null) ?: "ENGLISH")
            }.getOrDefault(SpeechLanguage.ENGLISH)
        )
    )
    val ui: StateFlow<UiState> = _ui.asStateFlow()

    private var recognizer: SpeechRecognizer? = null
    private var tts: TextToSpeech? = TextToSpeech(ctx, this)
    private var ttsReady = false
    private var pipelineJob: Job? = null

    // ---------------- UI actions ----------------

    fun onApiKeyChange(key: String) {
        _ui.update { it.copy(apiKey = key) }
        prefs.edit().putString(PREF_API_KEY, key.trim()).apply()
    }

    fun onLanguageChange(lang: SpeechLanguage) {
        _ui.update { it.copy(language = lang) }
        prefs.edit().putString(PREF_LANG, lang.name).apply()
    }

    fun onPermissionDenied() = setState(
        AssistantState.Error,
        "Microphone permission is required. Enable it in Settings → Apps → Permissions."
    )

    /** Mic button: start listening, or stop if already listening. */
    fun onMicTapped() {
        when (_ui.value.state) {
            AssistantState.Listening -> recognizer?.stopListening()
            AssistantState.Thinking, AssistantState.Opening -> Unit
            else -> startListening()
        }
    }

    fun cancelListening() {
        if (_ui.value.state == AssistantState.Listening) {
            recognizer?.cancel()
            setState(AssistantState.Idle, "Tap the mic and say an app name")
        }
    }

    // ---------------- Speech recognition ----------------

    private fun startListening() {
        if (!SpeechRecognizer.isRecognitionAvailable(ctx)) {
            setState(AssistantState.Error, "Speech recognition isn't available on this device.")
            return
        }
        tts?.stop()
        if (recognizer == null) {
            recognizer = SpeechRecognizer.createSpeechRecognizer(ctx).also {
                it.setRecognitionListener(this)
            }
        }
        val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
            putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
            putExtra(RecognizerIntent.EXTRA_LANGUAGE, _ui.value.language.tag)
            putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
            putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 3)
            putExtra(RecognizerIntent.EXTRA_CALLING_PACKAGE, ctx.packageName)
        }
        _ui.update { it.copy(heard = "") }
        setState(AssistantState.Listening, "Listening…")
        recognizer?.startListening(intent)
    }

    override fun onReadyForSpeech(params: Bundle?) {}
    override fun onBeginningOfSpeech() {}
    override fun onRmsChanged(rmsdB: Float) {}
    override fun onBufferReceived(buffer: ByteArray?) {}
    override fun onEndOfSpeech() {}
    override fun onEvent(eventType: Int, params: Bundle?) {}

    override fun onPartialResults(partialResults: Bundle?) {
        val partial = partialResults
            ?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull()
        if (!partial.isNullOrBlank()) _ui.update { it.copy(heard = partial) }
    }

    override fun onResults(results: Bundle?) {
        val all = results?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION).orEmpty()
            .filter { it.isNotBlank() }
        if (all.isEmpty()) {
            setState(AssistantState.Error, "Didn't catch that. Tap the mic and try again.")
            return
        }
        handleCommand(all.first(), all)
    }

    override fun onError(error: Int) {
        if (_ui.value.state != AssistantState.Listening) return // e.g. cancelled by us
        val msg = when (error) {
            SpeechRecognizer.ERROR_NO_MATCH,
            SpeechRecognizer.ERROR_SPEECH_TIMEOUT -> "Didn't catch that. Tap the mic and try again."
            SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS -> "Microphone permission is missing."
            SpeechRecognizer.ERROR_NETWORK,
            SpeechRecognizer.ERROR_NETWORK_TIMEOUT -> "Speech recognition needs a connection for this language."
            SpeechRecognizer.ERROR_RECOGNIZER_BUSY -> "Recognizer busy. Try again."
            SpeechRecognizer.ERROR_LANGUAGE_NOT_SUPPORTED,
            SpeechRecognizer.ERROR_LANGUAGE_UNAVAILABLE -> "This language isn't available. Try English."
            else -> "Speech error ($error). Try again."
        }
        Log.w(TAG, "Recognizer error $error")
        setState(AssistantState.Error, msg)
    }

    // ---------------- AI + launch pipeline ----------------

    private fun handleCommand(text: String, alternatives: List<String>) {
        pipelineJob?.cancel()
        pipelineJob = viewModelScope.launch {
            _ui.update { it.copy(heard = text) }
            setState(AssistantState.Thinking, "Thinking…")

            val apps = withContext(Dispatchers.IO) { scanner.scan() }
            var match: InstalledApp? = null
            var resolved = false

            val key = _ui.value.apiKey.trim()
            if (key.isNotEmpty() && isOnline()) {
                when (val r = gemini.resolveApp(key, text, alternatives, apps)) {
                    is GeminiResult.Found -> { match = r.app; resolved = true }
                    GeminiResult.NotFound -> resolved = true // Gemini says nothing matches
                    is GeminiResult.Error -> Log.w(TAG, "Gemini failed, using local fallback", r.cause)
                }
            }
            if (!resolved) {
                match = withContext(Dispatchers.Default) { scanner.fuzzyMatch(alternatives, apps) }
            }

            if (match != null && openApp(match)) {
                delay(1800)
                setState(AssistantState.Idle, "Tap the mic and say an app name")
            } else {
                setState(AssistantState.NotFound, "App not found")
                speak("App not found")
            }
        }
    }

    private fun openApp(app: InstalledApp): Boolean {
        setState(AssistantState.Opening, "Opening ${app.name}")
        val ok = scanner.launch(app.packageName)
        if (ok) speak("Opening ${app.name}")
        return ok
    }

    // ---------------- TTS ----------------

    override fun onInit(status: Int) {
        if (status == TextToSpeech.SUCCESS) {
            val r = tts?.setLanguage(Locale("en", "IN"))
            if (r == TextToSpeech.LANG_MISSING_DATA || r == TextToSpeech.LANG_NOT_SUPPORTED) {
                tts?.setLanguage(Locale.US)
            }
            ttsReady = true
        }
    }

    private fun speak(text: String) {
        if (ttsReady) tts?.speak(text, TextToSpeech.QUEUE_FLUSH, null, "assistant_utterance")
    }

    // ---------------- helpers ----------------

    private fun isOnline(): Boolean {
        val cm = ctx.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
        val caps = cm.getNetworkCapabilities(cm.activeNetwork) ?: return false
        return caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) &&
            caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)
    }

    private fun setState(state: AssistantState, status: String) =
        _ui.update { it.copy(state = state, status = status) }

    override fun onCleared() {
        pipelineJob?.cancel()
        recognizer?.destroy()
        recognizer = null
        tts?.stop()
        tts?.shutdown()
        tts = null
        super.onCleared()
    }

    private companion object {
        const val TAG = "VoiceAssistantVM"
        const val PREF_API_KEY = "AQ.Ab8RN6Ju7mx3XM4Elu8yvmhZvBkmh-vBRGO18sKQZKsDc-gPtw"
        const val PREF_LANG = "speech_language"
    }
}
