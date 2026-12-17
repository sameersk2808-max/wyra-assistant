package com.wyra.assistant

import android.app.Activity
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Intent
import android.content.pm.ServiceInfo
import android.graphics.Bitmap
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import android.speech.tts.TextToSpeech
import androidx.core.app.NotificationCompat
import com.google.ai.client.generativeai.GenerativeModel
import com.google.ai.client.generativeai.type.content
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.Locale

class WyraForegroundService : Service(), TextToSpeech.OnInitListener {

    companion object {
        const val EXTRA_HAS_PROJECTION = "extra_has_projection"
        const val EXTRA_PROJECTION_RESULT_CODE = "extra_projection_result_code"
        const val EXTRA_PROJECTION_DATA = "extra_projection_data"
    }

    private val serviceJob = SupervisorJob()
    private val serviceScope = CoroutineScope(Dispatchers.Main + serviceJob)
    private val mainHandler = Handler(Looper.getMainLooper())

    private lateinit var phoneControlHelper: PhoneControlHelper
    private var speechRecognizer: SpeechRecognizer? = null
    private var tts: TextToSpeech? = null
    private var isTtsReady = false
    private var isListening = false
    private var isAwake = false
    private var isDestroyed = false

    private var hasScreenProjection = false
    private var projectionResultCode: Int = Activity.RESULT_CANCELED
    private var projectionData: Intent? = null

    private var generativeModel: GenerativeModel? = null

    override fun onCreate() {
        super.onCreate()
        phoneControlHelper = PhoneControlHelper(this)
        initGeminiModel()
        tts = TextToSpeech(this, this)
        startAsForeground()
        setupSpeechRecognizer()
        startListeningSafely()
    }

    private fun initGeminiModel() {
        val apiKey = getSharedPreferences("wyra_prefs", MODE_PRIVATE)
            .getString("gemini_api_key", "")
            .orEmpty()

        if (apiKey.isNotBlank()) {
            generativeModel = GenerativeModel(
                modelName = "gemini-2.5-flash",
                apiKey = apiKey
            )
        }
    }

    private fun startAsForeground() {
        val channelId = "wyra_service_channel"
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(
                channelId,
                "Wyra Background Service",
                NotificationManager.IMPORTANCE_LOW
            )
            getSystemService(NotificationManager::class.java)?.createNotificationChannel(channel)
        }

        val notification: Notification = NotificationCompat.Builder(this, channelId)
            .setContentTitle("Wyra is active")
            .setContentText("Say 'Hello Wyra' for apps, brightness, flashlight, volume, alarm, or screen")
            .setSmallIcon(android.R.drawable.ic_btn_speak_now)
            .setOngoing(true)
            .build()

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            val fgType = if (hasScreenProjection) {
                ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE or
                    ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION
            } else {
                ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE
            }
            startForeground(1001, notification, fgType)
        } else {
            startForeground(1001, notification)
        }
    }

    private fun setupSpeechRecognizer() {
        if (!SpeechRecognizer.isRecognitionAvailable(this)) return

        speechRecognizer?.destroy()
        speechRecognizer = SpeechRecognizer.createSpeechRecognizer(this).apply {
            setRecognitionListener(object : RecognitionListener {
                override fun onReadyForSpeech(params: Bundle?) {}
                override fun onBeginningOfSpeech() {}
                override fun onRmsChanged(rmsdB: Float) {}
                override fun onBufferReceived(buffer: ByteArray?) {}
                override fun onEndOfSpeech() {
                    isListening = false
                }

                override fun onError(error: Int) {
                    isListening = false
                    scheduleRestart(700L)
                }

                override fun onResults(results: Bundle?) {
                    isListening = false
                    val matches = results?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
                    val heardText = matches?.firstOrNull()?.trim().orEmpty()
                    handleHeardSpeech(heardText)
                    scheduleRestart(400L)
                }

                override fun onPartialResults(partialResults: Bundle?) {}
                override fun onEvent(eventType: Int, params: Bundle?) {}
            })
        }
    }

    private fun handleHeardSpeech(text: String) {
        if (text.isBlank()) return
        val normalized = text.lowercase(Locale.ROOT)

        val wakeVariants = listOf("hello wyra", "hello vira", "hey wyra", "hello wira", "wyra")
        val matchedWake = wakeVariants.firstOrNull { normalized.contains(it) }

        if (!isAwake && matchedWake != null) {
            val afterWake = normalized.substringAfter(matchedWake).trim()
            if (afterWake.length > 2) {
                processCommand(afterWake)
            } else {
                isAwake = true
                speak("Cheppandi, em command ledha doubt undhi?")
            }
            return
        }

        if (isAwake) {
            isAwake = false
            processCommand(text)
        }
    }

    private fun processCommand(command: String) {
        val deviceReply = phoneControlHelper.handleDeviceCommand(command)
        if (deviceReply != null) {
            speak(deviceReply)
            return
        }
        askGeminiAndSpeak(command)
    }

    private fun isScreenQuery(command: String): Boolean {
        val lower = command.lowercase(Locale.ROOT)
        val keywords = listOf(
            "screen", "hero", "actor", "actress", "who is", "who's", "what is this",
            "what's this", "this person", "on screen", "chudu", "choodu", "screen pina",
            "screen meeda", "evadu", "evaru", "em undhi", "details", "movie", "song"
        )
        return keywords.any { lower.contains(it) }
    }

    private fun captureCurrentScreen(): Bitmap? {
        val data = projectionData ?: return null
        if (!hasScreenProjection || projectionResultCode != Activity.RESULT_OK) return null
        val helper = ScreenCaptureHelper(this, projectionResultCode, data)
        return try {
            Thread.sleep(150L)
            kotlinx.coroutines.runBlocking {
                helper.captureFrame(timeoutMs = 2500L)
            }
        } catch (_: Exception) {
            helper.cleanup()
            null
        }
    }

    private fun askGeminiAndSpeak(prompt: String) {
        if (generativeModel == null) {
            initGeminiModel()
        }
        val model = generativeModel
        if (model == null) {
            speak("Gemini API key set cheyyaledhu.")
            return
        }

        val shouldInspectScreen = isScreenQuery(prompt)

        serviceScope.launch {
            try {
                val reply = withContext(Dispatchers.IO) {
                    val screenshot: Bitmap? = if (shouldInspectScreen) {
                        captureCurrentScreen()
                    } else {
                        null
                    }

                    val response = if (screenshot != null) {
                        try {
                            model.generateContent(
                                content {
                                    image(screenshot)
                                    text(
                                        "The user is viewing this phone screen and asked: '$prompt'. " +
                                            "Identify any visible person, hero/celebrity, text, or item relevant to the question and give concise, helpful details. " +
                                            "Reply in natural spoken Telugu or English matching the user's language, with no markdown symbols or bullet characters."
                                    )
                                }
                            )
                        } finally {
                            if (!screenshot.isRecycled) {
                                screenshot.recycle()
                            }
                        }
                    } else if (shouldInspectScreen && !hasScreenProjection) {
                        model.generateContent(
                            "Tell the user briefly in simple Telugu or English that screen capture permission was not enabled when starting Wyra, so I cannot see the screen right now, and ask them to restart Wyra with screen capture allowed if they want screen details."
                        )
                    } else {
                        model.generateContent(
                            "Answer clearly and concisely in simple spoken Telugu or English matching the user's language. Avoid markdown or symbols: $prompt"
                        )
                    }

                    response.text?.trim().orEmpty()
                }

                if (reply.isNotBlank()) {
                    speak(reply)
                } else {
                    speak("Sorry, answer dorakaledhu.")
                }
            } catch (_: Exception) {
                speak("Screen capture ledha network error vacchindhi.")
            }
        }
    }

    private fun speak(message: String) {
        if (!isTtsReady) return
        val teluguLocale = Locale("te", "IN")
        val langResult = tts?.isLanguageAvailable(teluguLocale) ?: TextToSpeech.LANG_NOT_SUPPORTED
        if (langResult == TextToSpeech.LANG_AVAILABLE || langResult == TextToSpeech.LANG_COUNTRY_AVAILABLE) {
            tts?.language = teluguLocale
        } else {
            tts?.language = Locale("en", "IN")
        }
        tts?.speak(message, TextToSpeech.QUEUE_FLUSH, null, "wyra_utt_${System.currentTimeMillis()}")
    }

    private fun startListeningSafely() {
        if (isDestroyed || isListening) return
        val recognizer = speechRecognizer ?: return

        val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
            putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
            putExtra(RecognizerIntent.EXTRA_LANGUAGE, "en-IN")
            putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 3)
        }

        try {
            isListening = true
            recognizer.startListening(intent)
        } catch (_: Exception) {
            isListening = false
            scheduleRestart(1000L)
        }
    }

    private fun scheduleRestart(delayMs: Long) {
        if (isDestroyed) return
        mainHandler.removeCallbacksAndMessages(null)
        mainHandler.postDelayed({
            if (!isDestroyed) {
                startListeningSafely()
            }
        }, delayMs)
    }

    override fun onInit(status: Int) {
        isTtsReady = (status == TextToSpeech.SUCCESS)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent != null && intent.hasExtra(EXTRA_HAS_PROJECTION)) {
            hasScreenProjection = intent.getBooleanExtra(EXTRA_HAS_PROJECTION, false)
            projectionResultCode = intent.getIntExtra(
                EXTRA_PROJECTION_RESULT_CODE,
                Activity.RESULT_CANCELED
            )
            projectionData = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                intent.getParcelableExtra(EXTRA_PROJECTION_DATA, Intent::class.java)
            } else {
                @Suppress("DEPRECATION")
                intent.getParcelableExtra(EXTRA_PROJECTION_DATA)
            }
        }

        startAsForeground()
        startListeningSafely()
        return START_STICKY
    }

    override fun onDestroy() {
        isDestroyed = true
        mainHandler.removeCallbacksAndMessages(null)
        serviceJob.cancel()
        phoneControlHelper.release()
        speechRecognizer?.stopListening()
        speechRecognizer?.destroy()
        speechRecognizer = null
        tts?.stop()
        tts?.shutdown()
        tts = null
        projectionData = null
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null
}
