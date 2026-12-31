package com.els.suarajembatan

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import android.speech.tts.TextToSpeech
import android.view.View
import android.webkit.CookieManager
import android.webkit.JavascriptInterface
import android.webkit.PermissionRequest
import android.webkit.WebChromeClient
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.ProgressBar
import androidx.activity.OnBackPressedCallback
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.webkit.WebSettingsCompat
import androidx.webkit.WebViewFeature
import java.util.Locale

class MainActivity : AppCompatActivity(), TextToSpeech.OnInitListener {

    companion object {
        private const val TARGET_URL = "https://thebestmygame.github.io/Bahasa-App/"
        private const val TARGET_HOST = "thebestmygame.github.io"
    }

    private lateinit var webView: WebView
    private lateinit var loadingBar: ProgressBar
    private val mainHandler = Handler(Looper.getMainLooper())

    private var pendingWebPermission: PermissionRequest? = null
    private var pendingSpeechDir: String = "id"
    private var pendingSpeechLang: String = "id-ID"

    private var tts: TextToSpeech? = null
    private var ttsReady: Boolean = false

    private var speechRecognizer: SpeechRecognizer? = null
    private var keepListening: Boolean = false

    private val audioPermissionLauncher =
        registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
            val webReq = pendingWebPermission
            pendingWebPermission = null
            if (webReq != null) {
                if (granted) webReq.grant(webReq.resources) else webReq.deny()
            }
            if (granted && keepListening) {
                startListeningOnce(pendingSpeechDir, pendingSpeechLang)
            }
        }

    @SuppressLint("SetJavaScriptEnabled")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)

        webView = findViewById(R.id.webView)
        loadingBar = findViewById(R.id.loadingBar)

        tts = TextToSpeech(this, this)
        configureWebView()
        configureBackNavigation()

        if (savedInstanceState != null) {
            webView.restoreState(savedInstanceState)
        } else {
            webView.loadUrl(TARGET_URL)
        }
    }

    override fun onInit(status: Int) {
        if (status == TextToSpeech.SUCCESS) {
            ttsReady = true
            tts?.language = Locale("id", "ID")
        }
    }

    @SuppressLint("SetJavaScriptEnabled")
    private fun configureWebView() {
        CookieManager.getInstance().apply {
            setAcceptCookie(true)
            setAcceptThirdPartyCookies(webView, true)
        }

        webView.settings.apply {
            javaScriptEnabled = true
            domStorageEnabled = true
            databaseEnabled = true
            allowFileAccess = true
            mediaPlaybackRequiresUserGesture = false
            mixedContentMode = WebSettings.MIXED_CONTENT_NEVER_ALLOW
            setSupportZoom(false)
            builtInZoomControls = false
            displayZoomControls = false
            loadWithOverviewMode = true
            useWideViewPort = true
            textZoom = 100
            cacheMode = if (isOnline()) WebSettings.LOAD_DEFAULT else WebSettings.LOAD_CACHE_ELSE_NETWORK
        }

        if (WebViewFeature.isFeatureSupported(WebViewFeature.ALGORITHMIC_DARKENING)) {
            WebSettingsCompat.setAlgorithmicDarkeningAllowed(webView.settings, false)
        }

        webView.addJavascriptInterface(AndroidBridge(), "AndroidBridge")

        webView.webViewClient = object : WebViewClient() {
            override fun shouldOverrideUrlLoading(view: WebView?, request: WebResourceRequest?): Boolean {
                val uri = request?.url ?: return false
                val host = uri.host.orEmpty()
                return if (host.equals(TARGET_HOST, ignoreCase = true) || uri.scheme == "about" || uri.scheme == "data") {
                    false
                } else {
                    startActivity(Intent(Intent.ACTION_VIEW, uri))
                    true
                }
            }

            override fun onReceivedError(view: WebView?, request: WebResourceRequest?, error: WebResourceError?) {
                super.onReceivedError(view, request, error)
                if (request?.isForMainFrame == true && !isOnline()) {
                    view?.settings?.cacheMode = WebSettings.LOAD_CACHE_ELSE_NETWORK
                }
            }
        }

        webView.webChromeClient = object : WebChromeClient() {
            override fun onProgressChanged(view: WebView?, newProgress: Int) {
                if (newProgress in 1..99) {
                    loadingBar.visibility = View.VISIBLE
                    loadingBar.progress = newProgress
                } else {
                    loadingBar.visibility = View.GONE
                }
            }

            override fun onPermissionRequest(request: PermissionRequest) {
                val wantsAudio = request.resources.contains(PermissionRequest.RESOURCE_AUDIO_CAPTURE)
                if (!wantsAudio) { request.deny(); return }
                val isGranted = ContextCompat.checkSelfPermission(this@MainActivity, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED
                if (isGranted) request.grant(request.resources)
                else {
                    pendingWebPermission = request
                    audioPermissionLauncher.launch(Manifest.permission.RECORD_AUDIO)
                }
            }
        }
    }

    private fun mapLocale(langCode: String): Locale {
        return when (langCode.lowercase(Locale.ROOT)) {
            "id", "id-id" -> Locale("id", "ID")
            "en", "en-us" -> Locale.US
            "en-gb" -> Locale.UK
            "ja", "ja-jp" -> Locale.JAPAN
            "zh", "zh-cn" -> Locale.SIMPLIFIED_CHINESE
            "ko", "ko-kr" -> Locale.KOREA
            "ar", "ar-sa" -> Locale("ar", "SA")
            else -> Locale.forLanguageTag(langCode)
        }
    }

    private fun startListeningOnce(dir: String, langCode: String) {
        runOnUiThread {
            if (!keepListening || !SpeechRecognizer.isRecognitionAvailable(this)) return@runOnUiThread
            destroyRecognizerOnly()

            val recognizer = SpeechRecognizer.createSpeechRecognizer(this)
            recognizer.setRecognitionListener(object : RecognitionListener {
                override fun onReadyForSpeech(params: Bundle?) {}
                override fun onBeginningOfSpeech() {}
                override fun onRmsChanged(rmsdB: Float) {}
                override fun onBufferReceived(buffer: ByteArray?) {}
                override fun onEndOfSpeech() {}

                override fun onError(error: Int) {
                    if (keepListening) {
                        mainHandler.postDelayed({ startListeningOnce(dir, langCode) }, 250)
                    }
                }

                override fun onResults(results: Bundle?) {
                    val text = results?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull().orEmpty()
                    if (text.isNotBlank()) sendSpeechResultToJs(dir, text)
                    if (keepListening) {
                        mainHandler.postDelayed({ startListeningOnce(dir, langCode) }, 200)
                    }
                }

                override fun onPartialResults(partialResults: Bundle?) {}
                override fun onEvent(eventType: Int, params: Bundle?) {}
            })

            val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
                putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
                putExtra(RecognizerIntent.EXTRA_LANGUAGE, langCode)
                putExtra(RecognizerIntent.EXTRA_LANGUAGE_PREFERENCE, langCode)
                putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, false)
                putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 1)
            }

            speechRecognizer = recognizer
            recognizer.startListening(intent)
        }
    }

    private fun destroyRecognizerOnly() {
        try {
            speechRecognizer?.stopListening()
            speechRecognizer?.cancel()
            speechRecognizer?.destroy()
        } catch (_: Exception) {
        } finally {
            speechRecognizer = null
        }
    }

    private fun stopNativeSpeechInternal() {
        keepListening = false
        mainHandler.removeCallbacksAndMessages(null)
        runOnUiThread { destroyRecognizerOnly() }
    }

    private fun sendSpeechResultToJs(dir: String, text: String) {
        val escapedDir = escapeJs(dir)
        val escapedText = escapeJs(text)
        runOnUiThread {
            webView.evaluateJavascript(
                "window.onNativeSpeechResult && window.onNativeSpeechResult('$escapedDir', '$escapedText');",
                null
            )
        }
    }

    private fun escapeJs(value: String): String {
        return value.replace("\\", "\\\\").replace("'", "\\'").replace("\n", " ").replace("\r", " ")
    }

    private fun applyVoiceByGender(engine: TextToSpeech, locale: Locale, genderPref: String) {
        engine.language = locale
        val voices = engine.voices ?: return
        val langVoices = voices.filter { it.locale.language.equals(locale.language, ignoreCase = true) }
        if (langVoices.isEmpty()) return

        val picked = when (genderPref.lowercase(Locale.ROOT)) {
            "male" -> langVoices.firstOrNull {
                val n = it.name.lowercase(Locale.ROOT)
                n.contains("male") || n.contains("man") || n.contains("iod") || n.contains("dfg")
            }
            "female" -> langVoices.firstOrNull {
                val n = it.name.lowercase(Locale.ROOT)
                n.contains("female") || n.contains("woman") || n.contains("dfc")
            }
            else -> null
        }
        if (picked != null) engine.voice = picked
    }

    inner class AndroidBridge {
        @JavascriptInterface
        fun startSpeech(dir: String, langCode: String) {
            pendingSpeechDir = dir
            pendingSpeechLang = langCode
            keepListening = true
            val granted = ContextCompat.checkSelfPermission(this@MainActivity, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED
            if (granted) startListeningOnce(dir, langCode)
            else runOnUiThread { audioPermissionLauncher.launch(Manifest.permission.RECORD_AUDIO) }
        }

        @JavascriptInterface
        fun stopSpeech() {
            stopNativeSpeechInternal()
        }

        @JavascriptInterface
        fun speak(text: String, langCode: String, rate: Float) {
            speak(text, langCode, rate, 1.0f, "auto")
        }

        @JavascriptInterface
        fun speak(text: String, langCode: String, rate: Float, pitch: Float) {
            speak(text, langCode, rate, pitch, "auto")
        }

        @JavascriptInterface
        fun speak(text: String, langCode: String, rate: Float, pitch: Float, genderPref: String) {
            runOnUiThread {
                val engine = tts ?: return@runOnUiThread
                if (!ttsReady) return@runOnUiThread
                applyVoiceByGender(engine, mapLocale(langCode), genderPref)
                engine.setSpeechRate(rate.coerceIn(0.5f, 2.0f))
                engine.setPitch(pitch.coerceIn(0.5f, 2.0f))
                engine.speak(text, TextToSpeech.QUEUE_FLUSH, null, "jb_tts_${System.currentTimeMillis()}")
            }
        }
    }

    private fun configureBackNavigation() {
        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                if (keepListening) { stopNativeSpeechInternal(); return }
                if (webView.canGoBack()) webView.goBack() else finish()
            }
        })
    }

    private fun isOnline(): Boolean {
        val cm = getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
        val network = cm.activeNetwork ?: return false
        val capabilities = cm.getNetworkCapabilities(network) ?: return false
        return capabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        webView.saveState(outState)
    }

    override fun onResume() {
        super.onResume()
        webView.settings.cacheMode = if (isOnline()) WebSettings.LOAD_DEFAULT else WebSettings.LOAD_CACHE_ELSE_NETWORK
        webView.onResume()
    }

    override fun onPause() {
        stopNativeSpeechInternal()
        webView.onPause()
        super.onPause()
    }

    override fun onDestroy() {
        stopNativeSpeechInternal()
        try { tts?.stop(); tts?.shutdown() } catch (_: Exception) {}
        webView.stopLoading()
        webView.webChromeClient = null
        webView.destroy()
        super.onDestroy()
    }
}
