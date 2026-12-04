package org.fcitx.fcitx5.android.yurun

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.content.res.Configuration
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import android.util.TypedValue
import android.view.Gravity
import android.view.ViewGroup
import android.widget.Button
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import splitties.dimensions.dp

/**
 * 苹果风极简中文语音听写浮窗：长按空格触发，实时听写并自动填回当前微信/应用输入框
 */
class YuRunVoiceActivity : AppCompatActivity() {

    private var speechRecognizer: SpeechRecognizer? = null
    private lateinit var tvStatus: TextView
    private lateinit var tvTranscript: TextView
    private lateinit var btnAction: Button
    private var latestText: String = ""
    private var isListening = false

    private val isNight: Boolean
        get() = (resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) == Configuration.UI_MODE_NIGHT_YES

    private val cardBg get() = if (isNight) Color.parseColor("#1C1C1E") else Color.parseColor("#FFFFFF")
    private val subtleBg get() = if (isNight) Color.parseColor("#2C2C2E") else Color.parseColor("#E5E5EA")
    private val textPrimary get() = if (isNight) Color.parseColor("#FFFFFF") else Color.parseColor("#1C1C1E")
    private val textSecondary get() = if (isNight) Color.parseColor("#98989D") else Color.parseColor("#8E8E93")
    private val accent get() = if (isNight) Color.parseColor("#0A84FF") else Color.parseColor("#007AFF")

    private val requestAudioPerm = registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (granted) {
            startVoiceListening()
        } else {
            Toast.makeText(this, "需要麦克风权限才能使用空格语音输入", Toast.LENGTH_LONG).show()
            finish()
        }
    }

    private val systemRecognizerLauncher = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { res ->
        val matches = res.data?.getStringArrayListExtra(RecognizerIntent.EXTRA_RESULTS)
        val text = matches?.firstOrNull().orEmpty().trim()
        if (text.isNotEmpty()) {
            YuRunVoiceBridge.deliverVoiceText(text)
        }
        finish()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        supportActionBar?.hide()
        setContentView(buildUi())

        if (ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED) {
            startVoiceListening()
        } else {
            requestAudioPerm.launch(Manifest.permission.RECORD_AUDIO)
        }
    }

    override fun onDestroy() {
        super.onDestroy()
        try {
            speechRecognizer?.destroy()
        } catch (_: Exception) {
        }
        speechRecognizer = null
    }

    private fun buildUi(): FrameLayout {
        val root = FrameLayout(this).apply {
            setBackgroundColor(Color.parseColor("#66000000"))
            setPadding(dp(18), dp(18), dp(18), dp(28))
            setOnClickListener { finish() }
        }

        val card = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            background = GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                cornerRadius = dp(24f)
                setColor(cardBg)
            }
            setPadding(dp(20), dp(22), dp(20), dp(20))
            setOnClickListener { /* intercept */ }
        }

        val tvMic = TextView(this).apply {
            text = "🎙"
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 34f)
            gravity = Gravity.CENTER
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(subtleBg)
            }
        }
        card.addView(tvMic, LinearLayout.LayoutParams(dp(68), dp(68)))

        tvStatus = TextView(this).apply {
            text = "正在聆听中文语音…"
            setTextColor(accent)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
            typeface = Typeface.DEFAULT_BOLD
            setPadding(0, dp(12), 0, dp(6))
        }
        card.addView(tvStatus)

        tvTranscript = TextView(this).apply {
            text = "请直接说话，说完自动上屏"
            setTextColor(textSecondary)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f)
            gravity = Gravity.CENTER
            setPadding(dp(8), dp(6), dp(8), dp(16))
        }
        card.addView(tvTranscript)

        val btnRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        val btnCancel = Button(this).apply {
            text = "取消"
            isAllCaps = false
            setTextColor(textSecondary)
            background = pillBg(subtleBg, 22f)
            setOnClickListener { finish() }
        }
        btnAction = Button(this).apply {
            text = "完成上屏"
            isAllCaps = false
            setTextColor(Color.WHITE)
            typeface = Typeface.DEFAULT_BOLD
            background = pillBg(accent, 22f)
            setOnClickListener {
                if (latestText.isNotBlank()) {
                    YuRunVoiceBridge.deliverVoiceText(latestText)
                    finish()
                } else if (isListening) {
                    speechRecognizer?.stopListening()
                } else {
                    startVoiceListening()
                }
            }
        }
        btnRow.addView(btnCancel, LinearLayout.LayoutParams(0, dp(44), 1f))
        btnRow.addView(btnAction, LinearLayout.LayoutParams(0, dp(44), 1.4f).apply { marginStart = dp(10) })
        card.addView(btnRow, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))

        root.addView(
            card,
            FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.BOTTOM)
        )
        return root
    }

    private fun startVoiceListening() {
        val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
            putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
            putExtra(RecognizerIntent.EXTRA_LANGUAGE, "zh-CN")
            putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
            putExtra(RecognizerIntent.EXTRA_PROMPT, "语润语音输入：请直接说中文")
        }

        if (!SpeechRecognizer.isRecognitionAvailable(this)) {
            // 尝试拉起系统语音 Intent（兼容 vivo 原生语音识别服务）
            try {
                systemRecognizerLauncher.launch(intent)
            } catch (_: Exception) {
                Toast.makeText(this, "当前系统未安装语音识别服务，请在系统设置中启用语音识别", Toast.LENGTH_LONG).show()
                finish()
            }
            return
        }

        speechRecognizer?.destroy()
        speechRecognizer = SpeechRecognizer.createSpeechRecognizer(this).apply {
            setRecognitionListener(object : RecognitionListener {
                override fun onReadyForSpeech(params: Bundle?) {
                    isListening = true
                    tvStatus.text = "正在聆听，请说话…"
                }

                override fun onBeginningOfSpeech() {
                    tvStatus.text = "识别中…"
                }

                override fun onRmsChanged(rmsdB: Float) = Unit
                override fun onBufferReceived(buffer: ByteArray?) = Unit
                override fun onEndOfSpeech() {
                    isListening = false
                    tvStatus.text = "正在整理文字…"
                }

                override fun onError(error: Int) {
                    isListening = false
                    if (latestText.isNotBlank()) {
                        YuRunVoiceBridge.deliverVoiceText(latestText)
                        finish()
                    } else {
                        tvStatus.text = "未识别到清晰语音，点「重试」再说"
                        btnAction.text = "重试"
                    }
                }

                override fun onResults(results: Bundle?) {
                    isListening = false
                    val list = results?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
                    val text = list?.firstOrNull().orEmpty().trim()
                    val finalStr = text.ifBlank { latestText }
                    if (finalStr.isNotBlank()) {
                        YuRunVoiceBridge.deliverVoiceText(finalStr)
                        finish()
                    } else {
                        tvStatus.text = "未识别到语音，点「重试」再说"
                        btnAction.text = "重试"
                    }
                }

                override fun onPartialResults(partialResults: Bundle?) {
                    val partial = partialResults?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
                        ?.firstOrNull().orEmpty().trim()
                    if (partial.isNotBlank()) {
                        latestText = partial
                        tvTranscript.setTextColor(textPrimary)
                        tvTranscript.text = partial
                    }
                }

                override fun onEvent(eventType: Int, params: Bundle?) = Unit
            })
            startListening(intent)
        }
    }

    private fun pillBg(color: Int, radiusDp: Float) = GradientDrawable().apply {
        shape = GradientDrawable.RECTANGLE
        cornerRadius = dp(radiusDp)
        setColor(color)
    }
}
