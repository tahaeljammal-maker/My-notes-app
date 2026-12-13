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
import android.webkit.PermissionRequest
import android.webkit.ValueCallback
import android.webkit.WebChromeClient
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.appcompat.app.AppCompatActivity
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat
import org.json.JSONObject
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.util.Calendar
import java.util.Locale

class MainActivity : AppCompatActivity(), TextToSpeech.OnInitListener {

    private lateinit var webView: WebView
    private var fileUploadCallback: ValueCallback<Array<Uri>>? = null
    private var tts: TextToSpeech? = null
    private var ttsReady = false
    private var mediaRecorder: MediaRecorder? = null
    private var audioFile: File? = null

    companion object {
        private const val REQ_FILE_CHOOSER = 1001
        private const val REQ_SPEECH = 2002
        private const val REQ_AUDIO_PERM = 3003
    }

    @SuppressLint("SetJavaScriptEnabled")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        tts = TextToSpeech(this, this)

        webView = WebView(this)
        setContentView(webView)

        webView.settings.apply {
            javaScriptEnabled = true
            domStorageEnabled = true
            databaseEnabled = true
            allowFileAccess = true
            allowContentAccess = true
            mediaPlaybackRequiresUserGesture = false
        }

        webView.webViewClient = WebViewClient()
        webView.webChromeClient = object : WebChromeClient() {
            override fun onShowFileChooser(
                wv: WebView?,
                filePathCallback: ValueCallback<Array<Uri>>?,
                fileChooserParams: FileChooserParams?
            ): Boolean {
                fileUploadCallback?.onReceiveValue(null)
                fileUploadCallback = filePathCallback
                val intent = Intent(Intent.ACTION_GET_CONTENT).apply {
                    addCategory(Intent.CATEGORY_OPENABLE)
                    type = "image/*"
                    putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true)
                }
                startActivityForResult(Intent.createChooser(intent, "Select Images"), REQ_FILE_CHOOSER)
                return true
            }

            override fun onPermissionRequest(request: PermissionRequest?) {
                request?.grant(request.resources)
            }
        }

        webView.addJavascriptInterface(AlarmBridge(), "AndroidAlarm")
        webView.addJavascriptInterface(TTSBridge(), "AndroidTTS")
        webView.addJavascriptInterface(AudioRecorderBridge(), "AndroidRecorder")
        webView.addJavascriptInterface(SpeechBridge(), "AndroidSpeech")
        webView.addJavascriptInterface(AndroidHttpBridge(), "AndroidHttp")

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            if (ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
                ActivityCompat.requestPermissions(this, arrayOf(Manifest.permission.POST_NOTIFICATIONS), 101)
            }
        }

        webView.loadUrl("file:///android_asset/index.html")
    }

    override fun onInit(status: Int) {
        if (status == TextToSpeech.SUCCESS) {
            ttsReady = true
            tts?.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
                override fun onStart(utteranceId: String?) {}
                override fun onDone(utteranceId: String?) {
                    webView.post { webView.evaluateJavascript("window.onAndroidTTSEnd && window.onAndroidTTSEnd();", null) }
                }
                @Deprecated("Deprecated in Java")
                override fun onError(utteranceId: String?) {
                    webView.post { webView.evaluateJavascript("window.onAndroidTTSEnd && window.onAndroidTTSEnd();", null) }
                }
            })
        }
    }

    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode == REQ_FILE_CHOOSER) {
            var results: Array<Uri>? = null
            if (resultCode == Activity.RESULT_OK && data != null) {
                val clip = data.clipData
                if (clip != null && clip.itemCount > 0) {
                    results = Array(clip.itemCount) { i -> clip.getItemAt(i).uri }
                } else if (data.data != null) {
                    results = arrayOf(data.data!!)
                }
            }
            fileUploadCallback?.onReceiveValue(results)
            fileUploadCallback = null
        } else if (requestCode == REQ_SPEECH) {
            if (resultCode == Activity.RESULT_OK && data != null) {
                val matches = data.getStringArrayListExtra(RecognizerIntent.EXTRA_RESULTS)
                val spoken = matches?.firstOrNull() ?: ""
                val safe = JSONObject.quote(spoken)
                webView.post { webView.evaluateJavascript("window.onAndroidSpeechResult && window.onAndroidSpeechResult($safe);", null) }
            } else {
                webView.post { webView.evaluateJavascript("window.onAndroidSpeechError && window.onAndroidSpeechError();", null) }
            }
        }
    }

    override fun onBackPressed() {
        if (webView.canGoBack()) webView.goBack() else super.onBackPressed()
    }

    override fun onDestroy() {
        tts?.stop()
        tts?.shutdown()
        super.onDestroy()
    }

    inner class AlarmBridge {
        @JavascriptInterface
        fun scheduleAlarm(slotIndex: Int, title: String, hour: Int, minute: Int) {
            val am = getSystemService(Context.ALARM_SERVICE) as AlarmManager
            val intent = Intent(this@MainActivity, AlarmReceiver::class.java).apply {
                putExtra("title", title)
                putExtra("slotIndex", slotIndex)
            }
            val pi = PendingIntent.getBroadcast(
                this@MainActivity,
                slotIndex + 100,
                intent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )
            val cal = Calendar.getInstance().apply {
                set(Calendar.HOUR_OF_DAY, hour)
                set(Calendar.MINUTE, minute)
                set(Calendar.SECOND, 0)
                if (timeInMillis <= System.currentTimeMillis()) add(Calendar.DAY_OF_YEAR, 1)
            }
            try {
                am.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, cal.timeInMillis, pi)
            } catch (e: SecurityException) {
                am.set(AlarmManager.RTC_WAKEUP, cal.timeInMillis, pi)
            }
        }

        @JavascriptInterface
        fun cancelAlarm(slotIndex: Int) {
            val am = getSystemService(Context.ALARM_SERVICE) as AlarmManager
            val intent = Intent(this@MainActivity, AlarmReceiver::class.java)
            val pi = PendingIntent.getBroadcast(
                this@MainActivity,
                slotIndex + 100,
                intent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )
            am.cancel(pi)
        }
    }

    inner class TTSBridge {
        @JavascriptInterface
        fun speak(text: String, langCode: String, gender: String) {
            if (!ttsReady) return
            val loc = if (langCode.startsWith("en")) Locale.US else Locale("ar")
            tts?.language = loc
            tts?.setPitch(if (gender == "female") 1.18f else 0.85f)
            tts?.speak(text, TextToSpeech.QUEUE_FLUSH, null, "utt_${System.currentTimeMillis()}")
        }

        @JavascriptInterface
        fun stop() {
            tts?.stop()
        }
    }

    inner class AudioRecorderBridge {
        @JavascriptInterface
        fun startRecording(): Boolean {
            if (ContextCompat.checkSelfPermission(this@MainActivity, Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
                ActivityCompat.requestPermissions(this@MainActivity, arrayOf(Manifest.permission.RECORD_AUDIO), REQ_AUDIO_PERM)
                return false
            }
            return try {
                val f = File(cacheDir, "rec_${System.currentTimeMillis()}.m4a")
                audioFile = f
                mediaRecorder = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                    MediaRecorder(this@MainActivity)
                } else {
                    @Suppress("DEPRECATION")
                    MediaRecorder()
                }.apply {
                    setAudioSource(MediaRecorder.AudioSource.MIC)
                    setOutputFormat(MediaRecorder.OutputFormat.MPEG_4)
                    setAudioEncoder(MediaRecorder.AudioEncoder.AAC)
                    setOutputFile(f.absolutePath)
                    prepare()
                    start()
                }
                true
            } catch (e: Exception) {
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
                    val b64 = Base64.encodeToString(f.readBytes(), Base64.NO_WRAP)
                    val dataUrl = JSONObject.quote("data:audio/mp4;base64,$b64")
                    webView.post { webView.evaluateJavascript("window.onAndroidAudioRecorded && window.onAndroidAudioRecorded($dataUrl);", null) }
                    f.delete()
                }
            } catch (e: Exception) {
                mediaRecorder = null
                webView.post { webView.evaluateJavascript("window.onAndroidAudioError && window.onAndroidAudioError();", null) }
            }
        }
    }

    inner class SpeechBridge {
        @JavascriptInterface
        fun startDictation(langCode: String) {
            val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
                putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
                putExtra(RecognizerIntent.EXTRA_LANGUAGE, if (langCode.startsWith("en")) "en-US" else "ar-SA")
            }
            try {
                startActivityForResult(intent, REQ_SPEECH)
            } catch (e: Exception) {
                webView.post { webView.evaluateJavascript("window.onAndroidSpeechError && window.onAndroidSpeechError();", null) }
            }
        }
    }

    inner class AndroidHttpBridge {
        @JavascriptInterface
        fun request(urlStr: String, method: String, projectId: String, bodyStr: String, cbName: String) {
            Thread {
                var code = 0
                var resp = ""
                try {
                    val conn = (URL(urlStr).openConnection() as HttpURLConnection).apply {
                        requestMethod = if (method == "PATCH") "POST" else method
                        if (method == "PATCH") setRequestProperty("X-HTTP-Method-Override", "PATCH")
                        setRequestProperty("Content-Type", "application/json")
                        setRequestProperty("X-Appwrite-Project", projectId)
                        connectTimeout = 15000
                        readTimeout = 15000
                        if (bodyStr.isNotEmpty() && method != "GET") {
                            doOutput = true
                            outputStream.use { it.write(bodyStr.toByteArray(Charsets.UTF_8)) }
                        }
                    }
                    code = conn.responseCode
                    val stream = if (code in 200..299) conn.inputStream else conn.errorStream
                    resp = stream?.bufferedReader()?.use { it.readText() } ?: ""
                } catch (e: Exception) {
                    code = 0
                    resp = "{\"message\":\"${(e.message ?: "Network error").replace("\"", "'")}\"}"
                }
                val safeResp = JSONObject.quote(resp)
                webView.post {
                    webView.evaluateJavascript("window['$cbName'] && window['$cbName']($code, $safeResp);", null)
                }
            }.start()
        }
    }
}
