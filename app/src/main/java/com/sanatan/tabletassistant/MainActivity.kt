package com.sanatan.tabletassistant
import android.Manifest
import android.app.Activity
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Bundle
import android.provider.Settings
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import android.speech.tts.TextToSpeech
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView
import java.util.Locale

class MainActivity : Activity(), TextToSpeech.OnInitListener {
    private lateinit var status: TextView
    private lateinit var tts: TextToSpeech
    private var speech: SpeechRecognizer? = null
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        tts = TextToSpeech(this, this)
        val layout = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(36, 48, 36, 36) }
        layout.addView(TextView(this).apply { text = "Personal AI Tablet Assistant"; textSize = 25f })
        status = TextView(this).apply { text = "नमस्ते! पहले Accessibility अनुमति चालू करें।"; textSize = 17f; setPadding(0, 24, 0, 24) }
        layout.addView(status)
        layout.addView(makeButton("Accessibility चालू करें") { startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)) })
        layout.addView(makeButton("हिंदी में बोलकर आदेश दें") { listen() })
        layout.addView(makeButton("YouTube खोलो") { openApp("youtube") })
        layout.addView(makeButton("Home") { localAction("home") })
        layout.addView(makeButton("Back") { localAction("back") })
        layout.addView(makeButton("Notifications") { localAction("notifications") })
        layout.addView(makeButton("Quick Settings") { localAction("quick_settings") })
        layout.addView(makeButton("Wi-Fi settings") { startActivity(Intent(Settings.ACTION_WIFI_SETTINGS)) })
        layout.addView(makeButton("Bluetooth settings") { startActivity(Intent(Settings.ACTION_BLUETOOTH_SETTINGS)) })
        layout.addView(makeButton("ऐप अनइंस्टॉल करें") { status.text = "यह सुविधा अगले चरण में जोड़ी जाएगी।"; speak("यह सुविधा अगले चरण में आएगी") })
        setContentView(layout)
        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED)
            requestPermissions(arrayOf(Manifest.permission.RECORD_AUDIO), 10)
    }
    private fun makeButton(label: String, action: () -> Unit) =
        Button(this).apply { text = label; setOnClickListener { action() } }
    private fun listen() {
        if (!SpeechRecognizer.isRecognitionAvailable(this)) { status.text = "Speech Recognition उपलब्ध नहीं है।"; return }
        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(arrayOf(Manifest.permission.RECORD_AUDIO), 10); return
        }
        speech?.destroy()
        speech = SpeechRecognizer.createSpeechRecognizer(this)
        speech?.setRecognitionListener(object : android.speech.RecognitionListener {
            override fun onReadyForSpeech(params: Bundle?) { status.text = "सुन रहा हूँ..." }
            override fun onBeginningOfSpeech() {}
            override fun onRmsChanged(rmsdB: Float) {}
            override fun onBufferReceived(buffer: ByteArray?) {}
            override fun onEndOfSpeech() { status.text = "समझ रहा हूँ..." }
            override fun onError(error: Int) { status.text = "आवाज़ पहचानने में समस्या ($error)। फिर प्रयास करें।" }
            override fun onResults(results: Bundle?) {
                val words = results?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull().orEmpty()
                status.text = "आपने कहा: $words"; handleCommand(words)
            }
            override fun onPartialResults(partialResults: Bundle?) {}
            override fun onEvent(eventType: Int, params: Bundle?) {}
        })
        val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
            putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
            putExtra(RecognizerIntent.EXTRA_LANGUAGE, "hi-IN")
            putExtra(RecognizerIntent.EXTRA_PROMPT, "अपना आदेश बोलिए")
        }
        speech?.startListening(intent)
    }
    private fun handleCommand(raw: String) {
        val s = raw.lowercase(Locale.ROOT)
        when {
            s.contains("youtube") || s.contains("यूट्यूब") -> openApp("youtube")
            s.contains("वापस") || s == "back" -> localAction("back")
            s.contains("होम") || s == "home" -> localAction("home")
            s.contains("notification") || s.contains("नोटिफिकेशन") -> localAction("notifications")
            s.contains("quick settings") || s.contains("क्विक सेटिंग") -> localAction("quick_settings")
            s.contains("वाईफाई") || s.contains("wi-fi") -> startActivity(Intent(Settings.ACTION_WIFI_SETTINGS))
            s.contains("ब्लूटूथ") || s.contains("bluetooth") -> startActivity(Intent(Settings.ACTION_BLUETOOTH_SETTINGS))
            else -> { status.text = "यह आदेश अभी उपलब्ध नहीं है।"; speak("यह आदेश अभी उपलब्ध नहीं है") }
        }
    }
    private fun localAction(action: String) {
        val ok = TabletAccessibilityService.instance?.runLocalAction(action) == true
        if (!ok) { status.text = "पहले Accessibility अनुमति चालू करें।"; speak("पहले एक्सेसिबिलिटी अनुमति चालू करें") }
    }
    private fun openApp(name: String) {
        val pm = packageManager
        val candidates = pm.queryIntentActivities(Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER), 0)
        val match = candidates.firstOrNull { it.loadLabel(pm).toString().contains(name, ignoreCase = true) }
        val launch = match?.activityInfo?.let { Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER).setClassName(it.packageName, it.name) }
        if (launch != null) startActivity(launch)
        else { status.text = "YouTube ऐप नहीं मिला।"; speak("YouTube ऐप नहीं मिला") }
    }
    private fun speak(text: String) { if (::tts.isInitialized) tts.speak(text, TextToSpeech.QUEUE_FLUSH, null, "assistant") }
    override fun onInit(statusCode: Int) { if (statusCode == TextToSpeech.SUCCESS) tts.language = Locale("hi", "IN") }
    override fun onDestroy() { speech?.destroy(); if (::tts.isInitialized) tts.shutdown(); super.onDestroy() }
}
