package com.els.suarajembatan

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.Bundle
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
import android.widget.Toast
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

    private var pendingWebPermission: PermissionRequest? = null
    private var pendingSpeechDir: String = "id"
    private var pendingSpeechLang: String = "id-ID"

    private var tts: TextToSpeech? = null
    private var ttsReady: Boolean = false

    private var speechRecognizer: SpeechRecognizer? = null
    private var isListeningNative: Boolean = false

    private val audioPermissionLauncher =
        registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
            val webReq = pendingWebPermission
            pendingWebPermission = null
            if (webReq != null) {
                if (granted) webReq.grant(webReq.resources) else webReq.deny()
            }

            if (granted) {
                startNativeSpeechInternal(pendingSpeechDir, pendingSpeechLang)
            } else {
                sendSpeechErrorToJs("Izin mikrofon ditolak.")
                Toast.makeText(
                    this,
                    "Izin mikrofon diperlukan untuk fitur bicara.",
                    Toast.LENGTH_SHORT
                ).show()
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
            cacheMode = if (isOnline()) {
                WebSettings.LOAD_DEFAULT
            } else {
                WebSettings.LOAD_CACHE_ELSE_NETWORK
            }
        }

        if (WebViewFeature.isFeatureSupported(WebViewFeature.ALGORITHMIC_DARKENING)) {
            WebSettingsCompat.setAlgorithmicDarkeningAllowed(webView.settings, false)
        }

        webView.addJavascriptInterface(AndroidBridge(), "AndroidBridge")

        webView.webViewClient = object : WebViewClient() {
            override fun shouldOverrideUrlLoading(
                view: WebView?,
                request: WebResourceRequest?
            ): Boolean {
                val uri = request?.url ?: return false
                val host = uri.host.orEmpty()
                return if (host.equals(TARGET_HOST, ignoreCase = true) ||
                    uri.scheme == "about" ||
                    uri.scheme == "data"
                ) {
                    false
                } else {
                    startActivity(Intent(Intent.ACTION_VIEW, uri))
                    true
                }
            }

            override fun onReceivedError(
                view: WebView?,
                request: WebResourceRequest?,
                error: WebResourceError?
            ) {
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
                if (!wantsAudio) {
                    request.deny()
                    return
                }

                val isGranted = ContextCompat.checkSelfPermission(
                    this@MainActivity,
                    Manifest.permission.RECORD_AUDIO
                ) == PackageManager.PERMISSION_GRANTED

                if (isGranted) {
                    request.grant(request.resources)
                } else {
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

    private fun startNativeSpeechInternal(dir: String, langCode: String) {
        runOnUiThread {
            if (!SpeechRecognizer.isRecognitionAvailable(this)) {
                sendSpeechErrorToJs("SpeechRecognizer native tidak tersedia di HP ini.")
                return@runOnUiThread
            }

            stopNativeSpeechInternal()
            pendingSpeechDir = dir
            pendingSpeechLang = langCode

            val recognizer = SpeechRecognizer.createSpeechRecognizer(this)
            recognizer.setRecognitionListener(object : RecognitionListener {
                override fun onReadyForSpeech(params: Bundle?) {}
                override fun onBeginningOfSpeech() {}
                override fun onRmsChanged(rmsdB: Float) {}
                override fun onBufferReceived(buffer: ByteArray?) {}
                override fun onEndOfSpeech() {
                    isListeningNative = false
                }

                override fun onError(error: Int) {
                    isListeningNative = false
                    sendSpeechErrorToJs("Rekaman gagal (kode: $error).")
                }

                override fun onResults(results: Bundle?) {
                    isListeningNative = false
                    val matches = results?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
                    val text = matches?.firstOrNull().orEmpty()
                    sendSpeechResultToJs(pendingSpeechDir, text)
                }

                override fun onPartialResults(partialResults: Bundle?) {
                    val matches = partialResults?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
                    val text = matches?.firstOrNull().orEmpty()
                    if (text.isNotBlank()) {
                        sendSpeechResultToJs(pendingSpeechDir, text)
                    }
                }

                override fun onEvent(eventType: Int, params: Bundle?) {}
            })

            val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
                putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
                putExtra(RecognizerIntent.EXTRA_LANGUAGE, langCode)
                putExtra(RecognizerIntent.EXTRA_LANGUAGE_PREFERENCE, langCode)
                putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
                putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 1)
            }

            speechRecognizer = recognizer
            isListeningNative = true
            recognizer.startListening(intent)
        }
    }

    private fun stopNativeSpeechInternal() {
        runOnUiThread {
            isListeningNative = false
            try {
                speechRecognizer?.stopListening()
                speechRecognizer?.cancel()
                speechRecognizer?.destroy()
            } catch (_: Exception) {
            } finally {
                speechRecognizer = null
            }
        }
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

    private fun sendSpeechErrorToJs(message: String) {
        val escapedMsg = escapeJs(message)
        runOnUiThread {
            webView.evaluateJavascript(
                "window.onNativeSpeechError && window.onNativeSpeechError('$escapedMsg');",
                null
            )
        }
    }

    private fun escapeJs(value: String): String {
        return value
            .replace("\\", "\\\\")
            .replace("'", "\\'")
            .replace("\n", " ")
            .replace("\r", " ")
    }

    inner class AndroidBridge {
        @JavascriptInterface
        fun startSpeech(dir: String, langCode: String) {
            pendingSpeechDir = dir
            pendingSpeechLang = langCode
            val granted = ContextCompat.checkSelfPermission(
                this@MainActivity,
                Manifest.permission.RECORD_AUDIO
            ) == PackageManager.PERMISSION_GRANTED

            if (granted) {
                startNativeSpeechInternal(dir, langCode)
            } else {
                runOnUiThread {
                    audioPermissionLauncher.launch(Manifest.permission.RECORD_AUDIO)
                }
            }
        }

        @JavascriptInterface
        fun stopSpeech() {
            stopNativeSpeechInternal()
        }

        @JavascriptInterface
        fun speak(text: String, langCode: String, rate: Float) {
            speak(text, langCode, rate, 1.0f)
        }

        @JavascriptInterface
        fun speak(text: String, langCode: String, rate: Float, pitch: Float) {
            runOnUiThread {
                val engine = tts ?: return@runOnUiThread
                if (!ttsReady) return@runOnUiThread
                val locale = mapLocale(langCode)
                engine.language = locale
                engine.setSpeechRate(rate.coerceIn(0.5f, 2.0f))
                engine.setPitch(pitch.coerceIn(0.5f, 2.0f))
                engine.speak(
                    text,
                    TextToSpeech.QUEUE_FLUSH,
                    null,
                    "jb_tts_${System.currentTimeMillis()}"
                )
            }
        }
    }

    private fun configureBackNavigation() {
        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                if (isListeningNative) {
                    stopNativeSpeechInternal()
                    return
                }
                if (webView.canGoBack()) {
                    webView.goBack()
                } else {
                    finish()
                }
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
        webView.settings.cacheMode = if (isOnline()) {
            WebSettings.LOAD_DEFAULT
        } else {
            WebSettings.LOAD_CACHE_ELSE_NETWORK
        }
        webView.onResume()
    }

    override fun onPause() {
        stopNativeSpeechInternal()
        webView.onPause()
        super.onPause()
    }

    override fun onDestroy() {
        stopNativeSpeechInternal()
        try {
            tts?.stop()
            tts?.shutdown()
        } catch (_: Exception) {
        }
        webView.stopLoading()
        webView.webChromeClient = null
        webView.destroy()
        super.onDestroy()
    }
}
