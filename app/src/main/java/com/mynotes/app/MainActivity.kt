package com.mynotes.app

import android.Manifest
import android.annotation.SuppressLint
import android.app.Activity
import android.app.AlarmManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.media.MediaRecorder
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.speech.RecognizerIntent
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import android.util.Base64
import android.webkit.JavascriptInterface
import android.webkit.ValueCallback
import android.webkit.WebChromeClient
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.activity.OnBackPressedCallback
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat
import org.json.JSONObject
import java.io.File
import java.util.Calendar
import java.util.Locale

class MainActivity : AppCompatActivity(), TextToSpeech.OnInitListener {

    private lateinit var webView: WebView
    private var fileChooserCallback: ValueCallback<Array<Uri>>? = null
    private var tts: TextToSpeech? = null
    private var ttsReady = false
    private var mediaRecorder: MediaRecorder? = null
    private var audioFile: File? = null

    private val fileChooserLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { result ->
        if (result.resultCode == Activity.RESULT_OK && result.data != null) {
            val clip = result.data?.clipData
            if (clip != null && clip.itemCount > 0) {
                val uris = Array(clip.itemCount) { i -> clip.getItemAt(i).uri }
                fileChooserCallback?.onReceiveValue(uris)
            } else {
                val uri = result.data?.data
                fileChooserCallback?.onReceiveValue(if (uri != null) arrayOf(uri) else null)
            }
        } else {
            fileChooserCallback?.onReceiveValue(null)
        }
        fileChooserCallback = null
    }

    private val speechLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { result ->
        if (result.resultCode == Activity.RESULT_OK && result.data != null) {
            val matches = result.data?.getStringArrayListExtra(RecognizerIntent.EXTRA_RESULTS)
            val spoken = matches?.firstOrNull() ?: ""
            if (spoken.isNotEmpty()) {
                val quoted = JSONObject.quote(spoken)
                webView.evaluateJavascript("window.onAndroidSpeechResult && window.onAndroidSpeechResult($quoted)", null)
            }
        }
    }

    inner class AlarmBridge(private val context: Context) {
        @JavascriptInterface
        fun scheduleAlarm(slotIndex: Int, taskText: String, hour: Int, minute: Int) {
            val alarmManager = context.getSystemService(Context.ALARM_SERVICE) as AlarmManager
            val intent = Intent(context, AlarmReceiver::class.java).apply {
                putExtra("taskText", taskText)
                putExtra("slotIndex", slotIndex)
            }
            val pendingIntent = PendingIntent.getBroadcast(
                context,
                slotIndex,
                intent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )

            val calendar = Calendar.getInstance().apply {
                set(Calendar.HOUR_OF_DAY, hour)
                set(Calendar.MINUTE, minute)
                set(Calendar.SECOND, 0)
                set(Calendar.MILLISECOND, 0)
                if (timeInMillis <= System.currentTimeMillis()) {
                    add(Calendar.DAY_OF_YEAR, 1)
                }
            }

            try {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && !alarmManager.canScheduleExactAlarms()) {
                    alarmManager.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, calendar.timeInMillis, pendingIntent)
                } else {
                    alarmManager.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, calendar.timeInMillis, pendingIntent)
                }
            } catch (e: SecurityException) {
                alarmManager.set(AlarmManager.RTC_WAKEUP, calendar.timeInMillis, pendingIntent)
            }
        }

        @JavascriptInterface
        fun cancelAlarm(slotIndex: Int) {
            val alarmManager = context.getSystemService(Context.ALARM_SERVICE) as AlarmManager
            val intent = Intent(context, AlarmReceiver::class.java)
            val pendingIntent = PendingIntent.getBroadcast(
                context,
                slotIndex,
                intent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )
            alarmManager.cancel(pendingIntent)
        }
    }

    inner class TTSBridge {
        @JavascriptInterface
        fun speak(text: String, langCode: String, voiceGender: String) {
            runOnUiThread {
                if (!ttsReady || tts == null) {
                    webView.evaluateJavascript("window.onAndroidTTSEnd && window.onAndroidTTSEnd()", null)
                    return@runOnUiThread
                }
                val locale = if (langCode == "ar") Locale("ar") else Locale.US
                tts?.language = locale
                tts?.setPitch(if (voiceGender == "female") 1.18f else 0.82f)
                tts?.speak(text, TextToSpeech.QUEUE_FLUSH, null, "note_read_1")
            }
        }

        @JavascriptInterface
        fun stop() {
            runOnUiThread {
                tts?.stop()
            }
        }
    }

    inner class AudioRecorderBridge {
        @JavascriptInterface
        fun startRecording(): Boolean {
            if (ContextCompat.checkSelfPermission(this@MainActivity, Manifest.permission.RECORD_AUDIO)
                != PackageManager.PERMISSION_GRANTED
            ) {
                ActivityCompat.requestPermissions(this@MainActivity, arrayOf(Manifest.permission.RECORD_AUDIO), 102)
                return false
            }
            return try {
                val outFile = File(cacheDir, "voice_${System.currentTimeMillis()}.m4a")
                audioFile = outFile
                val mr = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                    MediaRecorder(this@MainActivity)
                } else {
                    @Suppress("DEPRECATION")
                    MediaRecorder()
                }
                mr.apply {
                    setAudioSource(MediaRecorder.AudioSource.MIC)
                    setOutputFormat(MediaRecorder.OutputFormat.MPEG_4)
                    setAudioEncoder(MediaRecorder.AudioEncoder.AAC)
                    setAudioSamplingRate(16000)
                    setAudioEncodingBitRate(32000)
                    setOutputFile(outFile.absolutePath)
                    prepare()
                    start()
                }
                mediaRecorder = mr
                true
            } catch (e: Exception) {
                runOnUiThread {
                    webView.evaluateJavascript("window.onAndroidAudioError && window.onAndroidAudioError()", null)
                }
                false
            }
        }

        @JavascriptInterface
        fun stopRecording() {
            try {
                mediaRecorder?.apply {
                    stop()
                    release()
                }
                mediaRecorder = null
                val f = audioFile
                if (f != null && f.exists()) {
                    val bytes = f.readBytes()
                    f.delete()
                    val b64 = Base64.encodeToString(bytes, Base64.NO_WRAP)
                    val dataUrl = "data:audio/mp4;base64,$b64"
                    runOnUiThread {
                        webView.evaluateJavascript("window.onAndroidAudioRecorded && window.onAndroidAudioRecorded('$dataUrl')", null)
                    }
                }
            } catch (e: Exception) {
                mediaRecorder = null
                runOnUiThread {
                    webView.evaluateJavascript("window.onAndroidAudioError && window.onAndroidAudioError()", null)
                }
            }
        }
    }

    inner class SpeechBridge {
        @JavascriptInterface
        fun startDictation(langCode: String) {
            runOnUiThread {
                try {
                    val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
                        putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
                        putExtra(RecognizerIntent.EXTRA_LANGUAGE, langCode)
                        putExtra(RecognizerIntent.EXTRA_PROMPT, "تحدث الآن...")
                    }
                    speechLauncher.launch(intent)
                } catch (e: Exception) {
                    webView.evaluateJavascript("window.onAndroidSpeechError && window.onAndroidSpeechError()", null)
                }
            }
        }
    }

    override fun onInit(status: Int) {
        if (status == TextToSpeech.SUCCESS) {
            ttsReady = true
            tts?.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
                override fun onStart(utteranceId: String?) {}
                override fun onDone(utteranceId: String?) {
                    runOnUiThread {
                        webView.evaluateJavascript("window.onAndroidTTSEnd && window.onAndroidTTSEnd()", null)
                    }
                }
                @Deprecated("Deprecated in Java")
                override fun onError(utteranceId: String?) {
                    runOnUiThread {
                        webView.evaluateJavascript("window.onAndroidTTSEnd && window.onAndroidTTSEnd()", null)
                    }
                }
            })
        }
    }

    @SuppressLint("SetJavaScriptEnabled")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        tts = TextToSpeech(this, this)

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            if (ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS)
                != PackageManager.PERMISSION_GRANTED
            ) {
                ActivityCompat.requestPermissions(this, arrayOf(Manifest.permission.POST_NOTIFICATIONS), 101)
            }
        }

        webView = WebView(this)
        setContentView(webView)

        webView.settings.apply {
            javaScriptEnabled = true
            domStorageEnabled = true
            allowFileAccess = true
            cacheMode = WebSettings.LOAD_DEFAULT
        }

        webView.addJavascriptInterface(AlarmBridge(this), "AndroidAlarm")
        webView.addJavascriptInterface(TTSBridge(), "AndroidTTS")
        webView.addJavascriptInterface(AudioRecorderBridge(), "AndroidRecorder")
        webView.addJavascriptInterface(SpeechBridge(), "AndroidSpeech")
        webView.webViewClient = WebViewClient()
        webView.webChromeClient = object : WebChromeClient() {
            override fun onShowFileChooser(
                webView: WebView?,
                filePathCallback: ValueCallback<Array<Uri>>?,
                fileChooserParams: FileChooserParams?
            ): Boolean {
                fileChooserCallback?.onReceiveValue(null)
                fileChooserCallback = filePathCallback
                return try {
                    val intent = Intent(Intent.ACTION_GET_CONTENT).apply {
                        addCategory(Intent.CATEGORY_OPENABLE)
                        type = "image/*"
                        putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true)
                    }
                    fileChooserLauncher.launch(Intent.createChooser(intent, "اختر صورة"))
                    true
                } catch (e: Exception) {
                    fileChooserCallback?.onReceiveValue(null)
                    fileChooserCallback = null
                    false
                }
            }
        }
        webView.loadUrl("file:///android_asset/index.html")

        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                if (webView.canGoBack()) webView.goBack() else finish()
            }
        })
    }

    override fun onDestroy() {
        tts?.stop()
        tts?.shutdown()
        mediaRecorder?.release()
        super.onDestroy()
    }
}
