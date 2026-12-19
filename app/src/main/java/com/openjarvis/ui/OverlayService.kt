package com.openjarvis.ui

import android.Manifest
import android.animation.ObjectAnimator
import android.animation.PropertyValuesHolder
import android.animation.ValueAnimator
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.drawable.GradientDrawable
import android.media.AudioManager
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.provider.Settings
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import android.text.InputType
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.ImageButton
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import com.openjarvis.R
import com.openjarvis.agent.AgentCore
import com.openjarvis.agent.AgentState
import com.openjarvis.agent.AliasStore
import com.openjarvis.agent.CommandRouter
import com.openjarvis.agent.ProductivityAssistant
import com.openjarvis.agent.MessagingAssistant
import com.openjarvis.voice.VoiceInput
import com.openjarvis.graphify.GraphifyRepository
import com.openjarvis.ui.chat.ChatMessage
import com.openjarvis.ui.chat.ChatStore
import com.openjarvis.llm.UniversalAdapter
import com.openjarvis.settings.AppSettings
import com.openjarvis.voice.AndroidTTSEngine
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.Locale
import kotlin.math.abs

class OverlayService : Service() {

    private enum class Mode { OFF, WAKE, COMMAND }

    private lateinit var wm: WindowManager
    private lateinit var settings: AppSettings
    private val main = Handler(Looper.getMainLooper())
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)

    private val agentCore by lazy { AgentCore(this) }
    private val ttsEngine by lazy {
        AndroidTTSEngine(this).also { e -> e.onDone = { main.post { onSpeechDone() } } }
    }

    // Island views
    private var root: FrameLayout? = null
    private var params: WindowManager.LayoutParams? = null
    private var pill: View? = null
    private var panel: View? = null
    private var replyView: TextView? = null
    private var statusView: TextView? = null
    private var inputView: EditText? = null
    private var modeBtn: TextView? = null
    private var orbs = ArrayList<View>()
    private var orbAnim: ObjectAnimator? = null
    private var expanded = false
    private var commandMode = false

    // Voice
    private var recognizer: SpeechRecognizer? = null
    private var listenMode = Mode.OFF
    private var wakeOn = false
    private var busy = false
    private var speaking = false
    private var listenAfterSpeech = false
    private var lastFromVoice = false
    private var errorStreak = 0
    private var pausedUntil = 0L

    private val chatHistory = ArrayList<String>()
    private var stateJob: Job? = null

    override fun onCreate() {
        super.onCreate()
        instance = this
        CrashHandler.install(this)
        wm = getSystemService(WINDOW_SERVICE) as WindowManager
        settings = AppSettings(this)
        goForeground(false)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_STOP -> {
                settings.islandEnabled = false
                settings.wakeWordEnabled = false
                stopSelf()
                return START_NOT_STICKY
            }
            ACTION_OPEN -> {
                applySettings()
                main.post { expandIsland() }
            }
            else -> applySettings()
        }
        return START_STICKY
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onDestroy() {
        instance = null
        scope.cancel()
        stopListening()
        muteBeep(false)
        removeIsland()
        try { ttsEngine.release() } catch (e: Exception) {}
        super.onDestroy()
    }

    // ---------------------------------------------------------------- setup

    private fun hasMic() =
        ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED

    private fun applySettings() {
        val island = settings.islandEnabled && Settings.canDrawOverlays(this)
        val wake = settings.wakeWordEnabled && hasMic()
        if (!island && !wake) {
            stopSelf()
            return
        }
        goForeground(wake)
        if (island) showIsland() else removeIsland()
        wakeOn = wake
        if (wake) {
            if (listenMode == Mode.OFF && !busy && !speaking) startListening(Mode.WAKE)
        } else if (listenMode == Mode.WAKE) {
            stopListening()
        }
    }

    private fun goForeground(withMic: Boolean) {
        val n = createNotification()
        try {
            if (Build.VERSION.SDK_INT >= 34) {
                var t = ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE
                if (withMic) t = t or ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE
                startForeground(NOTIFICATION_ID, n, t)
            } else if (Build.VERSION.SDK_INT >= 30 && withMic) {
                startForeground(NOTIFICATION_ID, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE)
            } else {
                startForeground(NOTIFICATION_ID, n)
            }
        } catch (e: Exception) {
            try { startForeground(NOTIFICATION_ID, n) } catch (e2: Exception) {}
        }
    }

    private fun createNotification(): Notification {
        val channel = NotificationChannel(
            CHANNEL_ID,
            getString(R.string.notification_channel_name),
            NotificationManager.IMPORTANCE_LOW
        ).apply { description = getString(R.string.notification_channel_description) }
        getSystemService(NotificationManager::class.java).createNotificationChannel(channel)

        val open = PendingIntent.getActivity(
            this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE
        )
        val stop = PendingIntent.getService(
            this, 1, Intent(this, OverlayService::class.java).setAction(ACTION_STOP),
            PendingIntent.FLAG_IMMUTABLE
        )
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setContentTitle(getString(R.string.notification_title))
            .setContentText(getString(R.string.notification_text))
            .setSmallIcon(R.drawable.ic_notification)
            .setContentIntent(open)
            .addAction(R.drawable.ic_notification, "Detener", stop)
            .setOngoing(true)
            .build()
    }

    // ---------------------------------------------------------------- island UI

    private fun dp(v: Int): Int = (v * resources.displayMetrics.density).toInt()

    private fun circle(c1: String, c2: String, size: Int): GradientDrawable =
        GradientDrawable().apply {
            shape = GradientDrawable.OVAL
            gradientType = GradientDrawable.RADIAL_GRADIENT
            gradientRadius = size / 2f
            colors = intArrayOf(Color.parseColor(c1), Color.parseColor(c2))
        }

    private fun makeOrb(sizeDp: Int): View =
        View(this).apply {
            layoutParams = LinearLayout.LayoutParams(dp(sizeDp), dp(sizeDp))
            background = circle("#22D3EE", "#8B5CF6", dp(sizeDp))
            orbs.add(this)
        }

    private fun roundBg(color: String, radiusDp: Int, stroke: String? = null): GradientDrawable =
        GradientDrawable().apply {
            setColor(Color.parseColor(color))
            cornerRadius = dp(radiusDp).toFloat()
            if (stroke != null) setStroke(dp(1), Color.parseColor(stroke))
        }

    private fun showIsland() {
        if (root != null) return
        orbs.clear()
        val r = FrameLayout(this)

        // Collapsed pill
        val p = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(14), dp(10), dp(20), dp(10))
            background = roundBg("#F2121626", 28, "#668B5CF6")
            addView(makeOrb(26))
            addView(TextView(this@OverlayService).apply {
                text = "Jarvis"
                setTextColor(Color.WHITE)
                textSize = 14f
                setPadding(dp(10), 0, 0, 0)
            })
        }

        // Expanded panel
        val width = minOf(resources.displayMetrics.widthPixels - dp(32), dp(340))
        val pn = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(14), dp(16), dp(14))
            background = roundBg("#F20A0C14", 24, "#668B5CF6")
            layoutParams = FrameLayout.LayoutParams(width, FrameLayout.LayoutParams.WRAP_CONTENT)
            visibility = View.GONE
        }

        val header = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        header.addView(makeOrb(22))
        header.addView(TextView(this).apply {
            text = "Jarvis"
            setTextColor(Color.WHITE)
            textSize = 16f
            setPadding(dp(10), 0, 0, 0)
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        })
        val mode = TextView(this).apply {
            text = "Charla"
            setTextColor(Color.WHITE)
            textSize = 12f
            setPadding(dp(12), dp(6), dp(12), dp(6))
            background = roundBg("#8B5CF6", 14)
            setOnClickListener {
                commandMode = !commandMode
                text = if (commandMode) "Comando" else "Charla"
            }
        }
        modeBtn = mode
        header.addView(mode)
        header.addView(TextView(this).apply {
            text = "✕"
            setTextColor(Color.parseColor("#94A3B8"))
            textSize = 18f
            setPadding(dp(14), 0, dp(2), 0)
            setOnClickListener { collapseIsland() }
        })
        pn.addView(header)

        val reply = TextView(this).apply {
            text = "¿En qué te ayudo?"
            setTextColor(Color.parseColor("#F1F5F9"))
            textSize = 15f
            setPadding(dp(2), dp(10), dp(2), dp(6))
        }
        replyView = reply
        pn.addView(ScrollView(this).apply {
            layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dp(140))
            addView(reply)
        })
        val status = TextView(this).apply {
            text = ""
            setTextColor(Color.parseColor("#64748B"))
            textSize = 11f
            setPadding(dp(2), 0, dp(2), dp(6))
        }
        statusView = status
        pn.addView(status)

        val input = EditText(this).apply {
            hint = "Pregúntale a Jarvis..."
            setHintTextColor(Color.parseColor("#64748B"))
            setTextColor(Color.WHITE)
            textSize = 14f
            maxLines = 3
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_SENTENCES
            imeOptions = EditorInfo.IME_ACTION_SEND
            background = roundBg("#1A1E2E", 18, "#2A3045")
            setPadding(dp(14), dp(10), dp(14), dp(10))
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
            setOnEditorActionListener { _, actionId, _ ->
                if (actionId == EditorInfo.IME_ACTION_SEND) {
                    submit(text.toString(), false)
                    true
                } else false
            }
        }
        inputView = input

        fun iconButton(res: Int, onClick: () -> Unit) = ImageButton(this).apply {
            setImageResource(res)
            setColorFilter(Color.WHITE)
            background = circle("#8B5CF6", "#5B3FA8", dp(44))
            layoutParams = LinearLayout.LayoutParams(dp(44), dp(44)).apply { marginStart = dp(8) }
            setOnClickListener { onClick() }
        }

        val bar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        bar.addView(input)
        bar.addView(iconButton(android.R.drawable.ic_btn_speak_now) { micPressed() })
        bar.addView(iconButton(android.R.drawable.ic_menu_send) { submit(input.text.toString(), false) })
        pn.addView(bar)

        r.addView(p)
        r.addView(pn)
        pill = p
        panel = pn
        root = r

        attachDrag(p) { expandIsland() }
        attachDrag(header, null)
        r.setOnTouchListener { _, e ->
            if (e.action == MotionEvent.ACTION_OUTSIDE && expanded) collapseIsland()
            false
        }

        val lp = WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or
                WindowManager.LayoutParams.FLAG_WATCH_OUTSIDE_TOUCH,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.CENTER_HORIZONTAL
            x = 0
            y = resources.displayMetrics.heightPixels / 3
            softInputMode = WindowManager.LayoutParams.SOFT_INPUT_ADJUST_PAN
        }
        params = lp
        try {
            wm.addView(r, lp)
        } catch (e: Exception) {
            root = null
        }
    }

    private fun removeIsland() {
        orbAnim?.cancel()
        orbAnim = null
        root?.let { try { wm.removeView(it) } catch (e: Exception) {} }
        root = null
        pill = null
        panel = null
        expanded = false
    }

    private fun attachDrag(v: View, onClick: (() -> Unit)?) {
        var sx = 0f
        var sy = 0f
        var ox = 0
        var oy = 0
        var moved = false
        v.setOnTouchListener { _, e ->
            val lp = params ?: return@setOnTouchListener false
            when (e.action) {
                MotionEvent.ACTION_DOWN -> {
                    sx = e.rawX; sy = e.rawY; ox = lp.x; oy = lp.y; moved = false
                    true
                }
                MotionEvent.ACTION_MOVE -> {
                    val dx = (e.rawX - sx).toInt()
                    val dy = (e.rawY - sy).toInt()
                    if (abs(dx) > 10 || abs(dy) > 10) moved = true
                    if (moved) {
                        lp.x = ox + dx
                        lp.y = oy + dy
                        root?.let { try { wm.updateViewLayout(it, lp) } catch (e2: Exception) {} }
                    }
                    true
                }
                MotionEvent.ACTION_UP -> {
                    if (!moved) onClick?.invoke()
                    true
                }
                else -> false
            }
        }
    }

    private fun expandIsland() {
        val lp = params ?: return
        val r = root ?: return
        pill?.visibility = View.GONE
        panel?.visibility = View.VISIBLE
        expanded = true
        lp.flags = lp.flags and WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE.inv()
        try { wm.updateViewLayout(r, lp) } catch (e: Exception) {}
    }

    private fun collapseIsland() {
        val lp = params ?: return
        val r = root ?: return
        try {
            (getSystemService(INPUT_METHOD_SERVICE) as InputMethodManager)
                .hideSoftInputFromWindow(r.windowToken, 0)
        } catch (e: Exception) {}
        panel?.visibility = View.GONE
        pill?.visibility = View.VISIBLE
        expanded = false
        lp.flags = lp.flags or WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
        try { wm.updateViewLayout(r, lp) } catch (e: Exception) {}
    }

    private fun setOrbActive(active: Boolean) {
        orbAnim?.cancel()
        orbAnim = null
        orbs.forEach { it.scaleX = 1f; it.scaleY = 1f }
        if (active && orbs.isNotEmpty()) {
            val first = orbs.first()
            orbAnim = ObjectAnimator.ofPropertyValuesHolder(
                first,
                PropertyValuesHolder.ofFloat("scaleX", 1f, 1.3f),
                PropertyValuesHolder.ofFloat("scaleY", 1f, 1.3f)
            ).apply {
                duration = 600
                repeatMode = ValueAnimator.REVERSE
                repeatCount = ValueAnimator.INFINITE
                start()
            }
        }
    }

    private fun showReply(text: String) {
        replyView?.text = text
        statusView?.text = ""
    }

    private fun showStatus(text: String) {
        statusView?.text = text
    }

    // ---------------------------------------------------------------- conversation

    private val commandRegex = Regex(
        "^(abre|abrir|abrí|abrime|ábreme|llama|llamá|manda|mandá|envía|envia|enviar|busca|buscá|buscar|pon|poné|reproduce|activa|desactiva|enciende|apaga|sube|baja|toma|captura|escribe|cierra|ve a|ir a|navega|inicia|lanza)\\b",
        RegexOption.IGNORE_CASE
    )

    private val voiceInput by lazy { VoiceInput(this) }
    private var capturing = false

    private fun micPressed() {
        if (!hasMic()) {
            showReply("⚠ Necesito el permiso del micrófono. Actívalo en Ajustes → Permisos.")
            return
        }
        if (voiceInput.active) {
            voiceInput.stop()
            return
        }
        if (busy) return
        captureCommand()
    }

    private fun captureCommand() {
        stopListening()
        capturing = true
        setOrbActive(true)
        voiceInput.start(object : VoiceInput.Callback {
            override fun onListening() { showStatus("🎙 Te escucho… toca el micrófono para enviar") }
            override fun onTranscribing() { showStatus("Transcribiendo…") }
            override fun onResult(text: String) {
                capturing = false
                setOrbActive(false)
                submit(text, true)
            }
            override fun onError(message: String) {
                capturing = false
                setOrbActive(false)
                showReply("⚠ $message")
                if (wakeOn) main.postDelayed({ if (!busy && !speaking) startListening(Mode.WAKE) }, 800)
            }
        })
    }

    private fun submit(raw: String, fromVoice: Boolean) {
        val t = raw.trim()
        if (t.isEmpty() || busy) return
        lastFromVoice = fromVoice
        inputView?.setText("")
        busy = true
        stopListening()
        setOrbActive(true)
        showReply("Tú: $t")
        showStatus("Pensando...")
        try { ChatStore.append(this, ChatStore.islandId(this), ChatMessage(t, true)) } catch (e: Exception) {}
        scope.launch {
            val processed = AliasStore.process(this@OverlayService, t)
            if (processed.reply != null) {
                respond(processed.reply)
                return@launch
            }
            val cmd = processed.text
            val prod = try {
                ProductivityAssistant.handle(this@OverlayService, cmd)
            } catch (e: Exception) {
                CommandRouter.Outcome("⚠ Error: ${e.message ?: e.javaClass.simpleName}", false)
            }
            if (prod != null) {
                try { GraphifyRepository(this@OverlayService).logTask(t, prod.message, "productividad") } catch (e: Exception) {}
                respond((if (prod.success || prod.message.startsWith("⚠")) "" else "⚠ ") + prod.message)
                return@launch
            }
            val routed = try { CommandRouter.tryHandle(this@OverlayService, cmd) } catch (e: Exception) { null }
            if (routed != null) {
                try { GraphifyRepository(this@OverlayService).logTask(t, routed.message, "comando") } catch (e: Exception) {}
                respond((if (routed.success) "" else "⚠ ") + routed.message)
                return@launch
            }
            val msg = try {
                MessagingAssistant.handle(this@OverlayService, cmd)
            } catch (e: Exception) {
                CommandRouter.Outcome("Error de mensajería: ${e.message ?: e.javaClass.simpleName}", false)
            }
            if (msg != null) {
                try { GraphifyRepository(this@OverlayService).logTask(t, msg.message, "mensajes") } catch (e: Exception) {}
                respond((if (msg.success || msg.message.startsWith("⚠")) "" else "⚠ ") + msg.message)
                return@launch
            }
            val a11y = AppSettings.isAccessibilityOn(this@OverlayService)
            val wantsCommand = commandMode || commandRegex.containsMatchIn(cmd)
            when {
                wantsCommand && a11y -> runCommand(cmd)
                wantsCommand && !a11y -> respond("⚠ Eso necesita el servicio de accesibilidad. Actívalo en Ajustes → Permisos. (Abrir apps, alarmas, linterna y mensajes funcionan sin él.)")
                else -> runChat(t)
            }
        }
    }

    private fun runChat(t: String) {
        scope.launch {
            val turns = try {
                ChatStore.messages(this@OverlayService, ChatStore.islandId(this@OverlayService))
            } catch (e: Exception) {
                emptyList()
            }.filter { !it.text.startsWith("⚠") }
                .takeLast(24)
                .map { (if (it.fromUser) "user" else "assistant") to it.text }
            val finalTurns = if (turns.lastOrNull()?.second == t) turns else turns + ("user" to t)
            val r = withContext(Dispatchers.IO) {
                try {
                    UniversalAdapter(this@OverlayService).chat(SYSTEM_PROMPT, finalTurns)
                } catch (e: Exception) {
                    Result.failure(e)
                }
            }
            val out = r.getOrNull()
            if (out != null) {
                respond(out.trim())
            } else {
                respond("⚠ No pude responder: ${r.exceptionOrNull()?.message ?: "error"}. Revisa tu proveedor, modelo y clave API en Ajustes.")
            }
        }
    }

    private fun runCommand(t: String) {
        var sawRunning = false
        stateJob?.cancel()
        stateJob = scope.launch {
            val watcher = launch {
                agentCore.state.collect { s ->
                    when (s) {
                        is AgentState.Running -> {
                            sawRunning = true
                            showStatus(s.step)
                        }
                        is AgentState.Done -> if (sawRunning) {
                            respond("Listo ✓")
                            stateJob?.cancel()
                        }
                        is AgentState.Error -> if (sawRunning) {
                            respond("⚠ Error: ${s.message}")
                            stateJob?.cancel()
                        }
                        else -> {}
                    }
                }
            }
            agentCore.executeTask(t)
            delay(60000)
            watcher.cancel()
            if (busy) respond("El comando tardó demasiado.")
        }
    }

    private fun respond(text: String) {
        try { ChatStore.append(this, ChatStore.islandId(this), ChatMessage(text, false)) } catch (e: Exception) {}
        showReply(text)
        setOrbActive(false)
        busy = false
        val shouldSpeak = lastFromVoice ||
            (settings.speakResults && (settings.voiceEnabled || settings.wakeWordEnabled))
        if (shouldSpeak) speak(text) else resumeAfterSpeech()
    }

    // ---------------------------------------------------------------- speech

    private fun speak(text: String) {
        stopListening()
        speaking = true
        ttsEngine.speak(text)
        main.postDelayed({
            if (speaking) {
                speaking = false
                resumeAfterSpeech()
            }
        }, 6000L + text.length * 90L)
    }

    private fun onSpeechDone() {
        if (!speaking) return
        speaking = false
        resumeAfterSpeech()
    }

    private fun resumeAfterSpeech() {
        if (busy || speaking) return
        if (listenAfterSpeech) {
            listenAfterSpeech = false
            captureCommand()
        } else if (wakeOn) {
            startListening(Mode.WAKE)
        }
    }

    fun pauseWake(ms: Long) {
        pausedUntil = System.currentTimeMillis() + ms
        if (listenMode == Mode.WAKE) stopListening()
        main.postDelayed({ if (wakeOn && listenMode == Mode.OFF && !busy && !speaking) startListening(Mode.WAKE) }, ms + 300)
    }

    private fun muteBeep(mute: Boolean) {
        try {
            val am = getSystemService(AUDIO_SERVICE) as AudioManager
            am.adjustStreamVolume(
                AudioManager.STREAM_SYSTEM,
                if (mute) AudioManager.ADJUST_MUTE else AudioManager.ADJUST_UNMUTE,
                0
            )
        } catch (e: Exception) {}
    }

    private val wakeRegex = Regex(
        "(?<![\\p{L}])(?:[jyhg][aá]rv[iíe]s?|[jy][aá]rbis|jarbis)(?![\\p{L}])",
        RegexOption.IGNORE_CASE
    )

    private val listener = object : RecognitionListener {
        override fun onReadyForSpeech(params: android.os.Bundle?) {}
        override fun onBeginningOfSpeech() {}
        override fun onRmsChanged(rmsdB: Float) {}
        override fun onBufferReceived(buffer: ByteArray?) {}
        override fun onEndOfSpeech() {}
        override fun onPartialResults(partialResults: android.os.Bundle?) {}
        override fun onEvent(eventType: Int, params: android.os.Bundle?) {}

        override fun onResults(results: android.os.Bundle?) {
            val list = results?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION) ?: arrayListOf()
            errorStreak = 0
            handleResults(list)
        }

        override fun onError(error: Int) {
            handleError(error)
        }
    }

    private fun startListening(mode: Mode) {
        if (!hasMic()) return
        if (capturing && mode == Mode.WAKE) return
        if (System.currentTimeMillis() < pausedUntil) return
        if (!SpeechRecognizer.isRecognitionAvailable(this)) {
            showStatus("El reconocimiento de voz no está disponible en este teléfono.")
            return
        }
        main.post {
            destroyRecognizer()
            listenMode = mode
            val r = SpeechRecognizer.createSpeechRecognizer(this)
            r.setRecognitionListener(listener)
            recognizer = r
            val lang = if (Locale.getDefault().language == "es") Locale.getDefault().toLanguageTag() else "es-ES"
            val i = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
                putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
                putExtra(RecognizerIntent.EXTRA_LANGUAGE, lang)
                putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 3)
                putExtra(RecognizerIntent.EXTRA_CALLING_PACKAGE, packageName)
            }
            if (mode == Mode.WAKE) muteBeep(true) else muteBeep(false)
            try {
                r.startListening(i)
            } catch (e: Exception) {
                listenMode = Mode.OFF
            }
            if (mode == Mode.COMMAND) {
                setOrbActive(true)
                showStatus("Te escucho...")
            }
        }
    }

    private fun destroyRecognizer() {
        try { recognizer?.cancel() } catch (e: Exception) {}
        try { recognizer?.destroy() } catch (e: Exception) {}
        recognizer = null
    }

    private fun stopListening() {
        main.post {
            destroyRecognizer()
            listenMode = Mode.OFF
            muteBeep(false)
        }
    }

    private fun handleResults(list: List<String>) {
        val mode = listenMode
        listenMode = Mode.OFF
        when (mode) {
            Mode.COMMAND -> {
                setOrbActive(false)
                val text = list.firstOrNull()?.trim().orEmpty()
                if (text.isEmpty()) {
                    showStatus("No te escuché.")
                    if (wakeOn) startListening(Mode.WAKE)
                } else {
                    submit(text, true)
                }
            }
            Mode.WAKE -> {
                var rest: String? = null
                for (full in list) {
                    val m = wakeRegex.find(full)
                    if (m != null) {
                        rest = full.substring(m.range.last + 1).trim(' ', ',', '.', '¡', '!', ':')
                        break
                    }
                }
                if (rest == null) {
                    main.postDelayed({ if (wakeOn && listenMode == Mode.OFF && !busy && !speaking) startListening(Mode.WAKE) }, 250)
                } else {
                    muteBeep(false)
                    expandIsland()
                    if (rest.length >= 3) {
                        submit(rest, true)
                    } else {
                        lastFromVoice = true
                        listenAfterSpeech = true
                        showReply("Te escucho...")
                        speak("Dime")
                    }
                }
            }
            Mode.OFF -> {}
        }
    }

    private fun handleError(code: Int) {
        val mode = listenMode
        listenMode = Mode.OFF
        when (mode) {
            Mode.COMMAND -> {
                setOrbActive(false)
                showStatus("No te escuché. Toca el micrófono para intentar de nuevo.")
                if (wakeOn) main.postDelayed({ startListening(Mode.WAKE) }, 600)
            }
            Mode.WAKE -> {
                if (code == SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS) {
                    wakeOn = false
                    return
                }
                errorStreak++
                val delayMs = when {
                    code == SpeechRecognizer.ERROR_RECOGNIZER_BUSY -> 1500L
                    errorStreak > 6 -> 3000L
                    else -> 350L
                }
                main.postDelayed({
                    if (wakeOn && listenMode == Mode.OFF && !busy && !speaking) startListening(Mode.WAKE)
                }, delayMs)
            }
            Mode.OFF -> {}
        }
    }

    companion object {
        private const val CHANNEL_ID = "jarvis_overlay_channel"
        private const val NOTIFICATION_ID = 1
        const val ACTION_REFRESH = "com.openjarvis.action.REFRESH"
        const val ACTION_OPEN = "com.openjarvis.action.OPEN"
        const val ACTION_STOP = "com.openjarvis.action.STOP"
        private const val SYSTEM_PROMPT =
            "Eres Jarvis, un asistente personal amable, claro y conciso. Responde siempre en español, en pocas frases."

        @Volatile
        var instance: OverlayService? = null

        fun start(context: Context) = refresh(context)

        fun refresh(context: Context) {
            val s = AppSettings(context)
            if (!s.islandEnabled && !s.wakeWordEnabled) {
                context.stopService(Intent(context, OverlayService::class.java))
                return
            }
            val intent = Intent(context, OverlayService::class.java).setAction(ACTION_REFRESH)
            context.startForegroundService(intent)
        }
    }
}
