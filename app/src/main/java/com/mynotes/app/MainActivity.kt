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
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.activity.OnBackPressedCallback
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat
import com.google.firebase.messaging.FirebaseMessaging
import org.json.JSONObject
import java.io.DataOutputStream
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.util.Calendar
import java.util.Locale

class MainActivity : AppCompatActivity(), TextToSpeech.OnInitListener {

    private lateinit var webView: WebView
    private var filePathCallback: ValueCallback<Array<Uri>>? = null
    private var tts: TextToSpeech? = null
    private var ttsReady = false

    private val fileChooserLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { result ->
        val uris: Array<Uri>? = if (result.resultCode == Activity.RESULT_OK) {
            val data = result.data
            when {
                data?.clipData != null -> {
                    val count = data.clipData!!.itemCount
                    Array(count) { i -> data.clipData!!.getItemAt(i).uri }
                }
                data?.data != null -> arrayOf(data.data!!)
                else -> null
            }
        } else null
        filePathCallback?.onReceiveValue(uris)
        filePathCallback = null
    }

    private val speechLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { result ->
        if (result.resultCode == Activity.RESULT_OK) {
            val matches = result.data?.getStringArrayListExtra(RecognizerIntent.EXTRA_RESULTS)
            val text = matches?.firstOrNull() ?: ""
            val quoted = JSONObject.quote(text)
            webView.evaluateJavascript("if(window.onAndroidSpeechResult)window.onAndroidSpeechResult($quoted);", null)
        } else {
            webView.evaluateJavascript("if(window.onAndroidSpeechError)window.onAndroidSpeechError();", null)
        }
    }

    @SuppressLint("SetJavaScriptEnabled")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        tts = TextToSpeech(this, this)

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            if (ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
                ActivityCompat.requestPermissions(this, arrayOf(Manifest.permission.POST_NOTIFICATIONS), 205)
            }
        }

        webView = WebView(this).apply {
            settings.javaScriptEnabled = true
            settings.domStorageEnabled = true
            settings.allowFileAccess = true
            settings.mediaPlaybackRequiresUserGesture = false
            webViewClient = WebViewClient()
            webChromeClient = object : WebChromeClient() {
                override fun onShowFileChooser(
                    webView: WebView?,
                    filePathCallback: ValueCallback<Array<Uri>>?,
                    fileChooserParams: FileChooserParams?
                ): Boolean {
                    this@MainActivity.filePathCallback?.onReceiveValue(null)
                    this@MainActivity.filePathCallback = filePathCallback
                    return try {
                        val intent = fileChooserParams?.createIntent() ?: Intent(Intent.ACTION_GET_CONTENT).apply {
                            addCategory(Intent.CATEGORY_OPENABLE)
                            type = "*/*"
                        }
                        fileChooserLauncher.launch(intent)
                        true
                    } catch (e: Exception) {
                        this@MainActivity.filePathCallback = null
                        false
                    }
                }
            }
            addJavascriptInterface(AndroidHttp(), "AndroidHttp")
            addJavascriptInterface(AndroidTTS(), "AndroidTTS")
            addJavascriptInterface(AndroidSpeech(), "AndroidSpeech")
            addJavascriptInterface(AndroidRecorder(), "AndroidRecorder")
            addJavascriptInterface(AndroidChatRecorder(), "AndroidChatRecorder")
            addJavascriptInterface(AndroidAlarm(), "AndroidAlarm")
            addJavascriptInterface(AndroidPush(), "AndroidPush")
            loadUrl("file:///android_asset/index.html")
        }

        setContentView(webView)

        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                if (webView.canGoBack()) {
                    webView.goBack()
                } else {
                    isEnabled = false
                    onBackPressedDispatcher.onBackPressed()
                }
            }
        })
    }

    override fun onInit(status: Int) {
        if (status == TextToSpeech.SUCCESS) {
            ttsReady = true
            tts?.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
                override fun onStart(utteranceId: String?) {}
                override fun onDone(utteranceId: String?) {
                    runOnUiThread {
                        webView.evaluateJavascript("if(window.onAndroidTTSEnd)window.onAndroidTTSEnd();", null)
                    }
                }
                @Deprecated("Deprecated in Java")
                override fun onError(utteranceId: String?) {
                    runOnUiThread {
                        webView.evaluateJavascript("if(window.onAndroidTTSEnd)window.onAndroidTTSEnd();", null)
                    }
                }
            })
        }
    }

    override fun onDestroy() {
        tts?.stop()
        tts?.shutdown()
        super.onDestroy()
    }

    private fun hasMicPermission(): Boolean {
        return ContextCompat.checkSelfPermission(
            this,
            Manifest.permission.RECORD_AUDIO
        ) == PackageManager.PERMISSION_GRANTED
    }

    private fun requestMicPermission() {
        ActivityCompat.requestPermissions(this, arrayOf(Manifest.permission.RECORD_AUDIO), 202)
    }

    private fun createMediaRecorder(): MediaRecorder {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            MediaRecorder(this)
        } else {
            @Suppress("DEPRECATION")
            MediaRecorder()
        }
    }

    inner class AndroidPush {
        @JavascriptInterface
        fun requestToken() {
            FirebaseMessaging.getInstance().token.addOnSuccessListener { token ->
                if (!token.isNullOrEmpty()) {
                    val quoted = JSONObject.quote(token)
                    runOnUiThread {
                        webView.evaluateJavascript("if(window.__onFcmToken)window.__onFcmToken($quoted);", null)
                    }
                }
            }
        }
    }

    inner class AndroidHttp {
        @JavascriptInterface
        fun request(urlStr: String, method: String, projectId: String, payload: String, cbName: String) {
            Thread {
                var status = 0
                var responseText = ""
                try {
                    val conn = (URL(urlStr).openConnection() as HttpURLConnection).apply {
                        requestMethod = method
                        connectTimeout = 15000
                        readTimeout = 15000
                        setRequestProperty("X-Appwrite-Project", projectId)
                        setRequestProperty("Content-Type", "application/json")
                        if (payload.isNotEmpty() && (method == "POST" || method == "PATCH" || method == "PUT")) {
                            doOutput = true
                            outputStream.use { it.write(payload.toByteArray(Charsets.UTF_8)) }
                        }
                    }
                    status = conn.responseCode
                    val stream = if (status in 200..299) conn.inputStream else (conn.errorStream ?: conn.inputStream)
                    responseText = stream?.bufferedReader(Charsets.UTF_8)?.use { it.readText() } ?: ""
                } catch (e: Exception) {
                    status = 0
                    responseText = JSONObject(mapOf("message" to (e.message ?: "Network error"))).toString()
                }
                val quoted = JSONObject.quote(responseText)
                val cbQuoted = JSONObject.quote(cbName)
                runOnUiThread {
                    webView.evaluateJavascript("if(window[$cbQuoted])window[$cbQuoted]($status,$quoted);", null)
                }
            }.start()
        }

        @JavascriptInterface
        fun uploadFile(urlStr: String, projectId: String, fileName: String, mimeType: String, base64Data: String, cbName: String) {
            Thread {
                var status = 0
                var responseText = ""
                val boundary = "----VaunterBoundary" + System.currentTimeMillis()
                try {
                    val fileBytes = Base64.decode(base64Data, Base64.DEFAULT)
                    val conn = (URL(urlStr).openConnection() as HttpURLConnection).apply {
                        requestMethod = "POST"
                        connectTimeout = 25000
                        readTimeout = 25000
                        doOutput = true
                        setRequestProperty("X-Appwrite-Project", projectId)
                        setRequestProperty("Content-Type", "multipart/form-data; boundary=$boundary")
                    }
                    DataOutputStream(conn.outputStream).use { out ->
                        out.writeBytes("--$boundary\r\n")
                        out.writeBytes("Content-Disposition: form-data; name=\"fileId\"\r\n\r\n")
                        out.writeBytes("unique()\r\n")
                        out.writeBytes("--$boundary\r\n")
                        out.writeBytes("Content-Disposition: form-data; name=\"file\"; filename=\"$fileName\"\r\n")
                        out.writeBytes("Content-Type: $mimeType\r\n\r\n")
                        out.write(fileBytes)
                        out.writeBytes("\r\n--$boundary--\r\n")
                        out.flush()
                    }
                    status = conn.responseCode
                    val stream = if (status in 200..299) conn.inputStream else (conn.errorStream ?: conn.inputStream)
                    responseText = stream?.bufferedReader(Charsets.UTF_8)?.use { it.readText() } ?: ""
                } catch (e: Exception) {
                    status = 0
                    responseText = JSONObject(mapOf("message" to (e.message ?: "Upload error"))).toString()
                }
                val quoted = JSONObject.quote(responseText)
                val cbQuoted = JSONObject.quote(cbName)
                runOnUiThread {
                    webView.evaluateJavascript("if(window[$cbQuoted])window[$cbQuoted]($status,$quoted);", null)
                }
            }.start()
        }
    }

    inner class AndroidTTS {
        @JavascriptInterface
        fun speak(text: String, langCode: String, gender: String) {
            runOnUiThread {
                if (!ttsReady) {
                    webView.evaluateJavascript("if(window.onAndroidTTSEnd)window.onAndroidTTSEnd();", null)
                    return@runOnUiThread
                }
                val locale = if (langCode.startsWith("en")) Locale.US else Locale("ar")
                tts?.language = locale
                tts?.setPitch(if (gender == "female") 1.12f else 0.95f)
                tts?.speak(text, TextToSpeech.QUEUE_FLUSH, null, "vaunter_tts_${System.currentTimeMillis()}")
            }
        }

        @JavascriptInterface
        fun stop() {
            runOnUiThread { tts?.stop() }
        }
    }

    inner class AndroidSpeech {
        @JavascriptInterface
        fun startDictation(langCode: String) {
            runOnUiThread {
                if (!hasMicPermission()) {
                    requestMicPermission()
                    webView.evaluateJavascript("if(window.onAndroidSpeechError)window.onAndroidSpeechError();", null)
                    return@runOnUiThread
                }
                try {
                    val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
                        putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
                        putExtra(RecognizerIntent.EXTRA_LANGUAGE, if (langCode.startsWith("en")) "en-US" else "ar-LB")
                    }
                    speechLauncher.launch(intent)
                } catch (e: Exception) {
                    webView.evaluateJavascript("if(window.onAndroidSpeechError)window.onAndroidSpeechError();", null)
                }
            }
        }
    }

    inner class AndroidRecorder {
        private var recorder: MediaRecorder? = null
        private var outFile: File? = null

        @JavascriptInterface
        fun startRecording(): Boolean {
            if (!hasMicPermission()) {
                runOnUiThread { requestMicPermission() }
                return false
            }
            return try {
                outFile = File(cacheDir, "note_voice.m4a")
                recorder = createMediaRecorder().apply {
                    setAudioSource(MediaRecorder.AudioSource.MIC)
                    setOutputFormat(MediaRecorder.OutputFormat.MPEG_4)
                    setAudioEncoder(MediaRecorder.AudioEncoder.AAC)
                    setAudioEncodingBitRate(64000)
                    setAudioSamplingRate(22050)
                    setOutputFile(outFile!!.absolutePath)
                    prepare()
                    start()
                }
                true
            } catch (e: Exception) {
                runOnUiThread {
                    webView.evaluateJavascript("if(window.onAndroidAudioError)window.onAndroidAudioError();", null)
                }
                false
            }
        }

        @JavascriptInterface
        fun stopRecording() {
            runOnUiThread {
                try {
                    recorder?.stop()
                    recorder?.release()
                    recorder = null
                    val bytes = outFile?.readBytes()
                    if (bytes != null && bytes.isNotEmpty()) {
                        val dataUrl = "data:audio/mp4;base64," + Base64.encodeToString(bytes, Base64.NO_WRAP)
                        val quoted = JSONObject.quote(dataUrl)
                        webView.evaluateJavascript("if(window.onAndroidAudioRecorded)window.onAndroidAudioRecorded($quoted);", null)
                    } else {
                        webView.evaluateJavascript("if(window.onAndroidAudioError)window.onAndroidAudioError();", null)
                    }
                } catch (e: Exception) {
                    recorder?.release()
                    recorder = null
                    webView.evaluateJavascript("if(window.onAndroidAudioError)window.onAndroidAudioError();", null)
                }
            }
        }
    }

    inner class AndroidChatRecorder {
        private var recorder: MediaRecorder? = null
        private var outFile: File? = null
        private var startMs: Long = 0L

        @JavascriptInterface
        fun startRecording() {
            runOnUiThread {
                if (!hasMicPermission()) {
                    requestMicPermission()
                    webView.evaluateJavascript("if(window.__onNativeRecordError)window.__onNativeRecordError('اسمح بصلاحية الميكروفون ثم اضغط 🎙️ مرة أخرى');", null)
                    return@runOnUiThread
                }
                try {
                    outFile = File(cacheDir, "chat_voice.m4a")
                    recorder = createMediaRecorder().apply {
                        setAudioSource(MediaRecorder.AudioSource.MIC)
                        setOutputFormat(MediaRecorder.OutputFormat.MPEG_4)
                        setAudioEncoder(MediaRecorder.AudioEncoder.AAC)
                        setAudioEncodingBitRate(64000)
                        setAudioSamplingRate(22050)
                        setOutputFile(outFile!!.absolutePath)
                        prepare()
                        start()
                    }
                    startMs = System.currentTimeMillis()
                    webView.evaluateJavascript("if(window.__onNativeRecordStarted)window.__onNativeRecordStarted();", null)
                } catch (e: Exception) {
                    webView.evaluateJavascript("if(window.__onNativeRecordError)window.__onNativeRecordError('تعذر تشغيل الميكروفون');", null)
                }
            }
        }

        @JavascriptInterface
        fun stopRecording() {
            runOnUiThread {
                try {
                    recorder?.stop()
                    recorder?.release()
                    recorder = null
                    val dur = ((System.currentTimeMillis() - startMs) / 1000).toInt().coerceAtLeast(1)
                    val bytes = outFile?.readBytes()
                    if (bytes != null && bytes.isNotEmpty()) {
                        val b64 = Base64.encodeToString(bytes, Base64.NO_WRAP)
                        webView.evaluateJavascript("if(window.__onNativeAudioRecorded)window.__onNativeAudioRecorded('$b64',$dur);", null)
                    } else {
                        webView.evaluateJavascript("if(window.__onNativeRecordError)window.__onNativeRecordError('التسجيل فارغ');", null)
                    }
                } catch (e: Exception) {
                    recorder?.release()
                    recorder = null
                    webView.evaluateJavascript("if(window.__onNativeRecordError)window.__onNativeRecordError('فشل حفظ التسجيل');", null)
                }
            }
        }

        @JavascriptInterface
        fun cancelRecording() {
            runOnUiThread {
                try { recorder?.stop() } catch (_: Exception) {}
                recorder?.release()
                recorder = null
                outFile?.delete()
            }
        }
    }

    inner class AndroidAlarm {
        @JavascriptInterface
        fun scheduleAlarm(index: Int, title: String, hour: Int, minute: Int) {
            try {
                val cls = Class.forName("com.mynotes.app.AlarmReceiver")
                val am = getSystemService(Context.ALARM_SERVICE) as AlarmManager
                val intent = Intent(this@MainActivity, cls).apply {
                    putExtra("title", title)
                    putExtra("index", index)
                }
                val pi = PendingIntent.getBroadcast(
                    this@MainActivity,
                    1000 + index,
                    intent,
                    PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
                )
                val cal = Calendar.getInstance().apply {
                    set(Calendar.HOUR_OF_DAY, hour)
                    set(Calendar.MINUTE, minute)
                    set(Calendar.SECOND, 0)
                    if (timeInMillis <= System.currentTimeMillis()) add(Calendar.DAY_OF_YEAR, 1)
                }
                am.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, cal.timeInMillis, pi)
            } catch (_: Exception) {}
        }

        @JavascriptInterface
        fun cancelAlarm(index: Int) {
            try {
                val cls = Class.forName("com.mynotes.app.AlarmReceiver")
                val am = getSystemService(Context.ALARM_SERVICE) as AlarmManager
                val intent = Intent(this@MainActivity, cls)
                val pi = PendingIntent.getBroadcast(
                    this@MainActivity,
                    1000 + index,
                    intent,
                    PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
                )
                am.cancel(pi)
            } catch (_: Exception) {}
        }
    }
}
