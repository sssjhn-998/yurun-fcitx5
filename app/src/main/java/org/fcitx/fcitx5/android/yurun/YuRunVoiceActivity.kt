package org.fcitx.fcitx5.android.yurun

import android.Manifest
import android.annotation.SuppressLint
import android.content.Intent
import android.content.pm.PackageManager
import android.content.res.Configuration
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import android.os.Bundle
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import splitties.dimensions.dp
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.sqrt

/**
 * 苹果风高精度语音输入浮窗（长按空格触发）
 * 默认采用 AI 高精度语音转写（16kHz WAV 录音 + SenseVoice / Whisper / GLM-ASR），
 * 自动断句、带实时声浪波形，并可一键切换回系统语音兜底。
 */
class YuRunVoiceActivity : AppCompatActivity() {

    private lateinit var repository: YuRunRepository
    private var voiceConfig = YuRunVoiceConfig()
    private var useAiMode = true

    private lateinit var segAiBtn: TextView
    private lateinit var segSysBtn: TextView
    private lateinit var tvStatus: TextView
    private lateinit var tvTranscript: TextView
    private lateinit var btnCancel: Button
    private lateinit var btnAction: Button
    private val waveBars = mutableListOf<View>()

    // AI 录音状态
    @Volatile
    private var isRecordingAi = false
    private var recordJob: Job? = null
    private var transcribeJob: Job? = null
    private var isTranscribing = false

    // 系统语音识别状态
    private var speechRecognizer: SpeechRecognizer? = null
    private var latestSysText: String = ""
    private var isListeningSys = false

    private val isNight: Boolean
        get() = (resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) == Configuration.UI_MODE_NIGHT_YES

    private val cardBg get() = if (isNight) Color.parseColor("#1C1C1E") else Color.parseColor("#FFFFFF")
    private val subtleBg get() = if (isNight) Color.parseColor("#2C2C2E") else Color.parseColor("#E5E5EA")
    private val segBg get() = if (isNight) Color.parseColor("#2C2C2E") else Color.parseColor("#EEEEF0")
    private val segActiveBg get() = if (isNight) Color.parseColor("#3A3A3C") else Color.parseColor("#FFFFFF")
    private val textPrimary get() = if (isNight) Color.parseColor("#FFFFFF") else Color.parseColor("#1C1C1E")
    private val textSecondary get() = if (isNight) Color.parseColor("#98989D") else Color.parseColor("#8E8E93")
    private val accent get() = if (isNight) Color.parseColor("#0A84FF") else Color.parseColor("#007AFF")
    private val danger get() = if (isNight) Color.parseColor("#FF453A") else Color.parseColor("#FF3B30")

    private val requestAudioPerm = registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (granted) {
            startCurrentMode()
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
        repository = YuRunRepository(this)
        voiceConfig = repository.getVoiceConfig()
        useAiMode = voiceConfig.useAiAsr

        setContentView(buildUi())
        refreshModeSegmentUi()

        if (ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED) {
            startCurrentMode()
        } else {
            requestAudioPerm.launch(Manifest.permission.RECORD_AUDIO)
        }
    }

    override fun onDestroy() {
        super.onDestroy()
        stopAllEngines(discard = true)
    }

    private fun buildUi(): FrameLayout {
        val root = FrameLayout(this).apply {
            setBackgroundColor(Color.parseColor("#66000000"))
            setPadding(dp(16), dp(16), dp(16), dp(26))
            setOnClickListener {
                stopAllEngines(discard = true)
                finish()
            }
        }

        val card = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            background = GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                cornerRadius = dp(24f)
                setColor(cardBg)
            }
            setPadding(dp(18), dp(16), dp(18), dp(18))
            setOnClickListener { /* intercept backdrop click */ }
        }

        // 顶部 iOS 风格分段切换：AI 精准识别 / 系统语音
        val segContainer = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            background = pillBg(segBg, 14f)
            setPadding(dp(3), dp(3), dp(3), dp(3))
        }
        segAiBtn = TextView(this).apply {
            text = "✦ AI 精准识别"
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f)
            gravity = Gravity.CENTER
            setPadding(dp(12), dp(6), dp(12), dp(6))
            setOnClickListener { switchMode(ai = true) }
        }
        segSysBtn = TextView(this).apply {
            text = "系统语音"
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f)
            gravity = Gravity.CENTER
            setPadding(dp(12), dp(6), dp(12), dp(6))
            setOnClickListener { switchMode(ai = false) }
        }
        segContainer.addView(segAiBtn, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        segContainer.addView(segSysBtn, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        card.addView(segContainer, LinearLayout.LayoutParams(dp(236), ViewGroup.LayoutParams.WRAP_CONTENT))

        // 实时声浪可视化区域
        val waveRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
            setPadding(0, dp(16), 0, dp(8))
        }
        waveBars.clear()
        val baseHeights = listOf(12, 20, 30, 38, 30, 20, 12)
        baseHeights.forEachIndexed { idx, h ->
            val bar = View(this).apply {
                background = GradientDrawable().apply {
                    shape = GradientDrawable.RECTANGLE
                    cornerRadius = dp(3f)
                    setColor(accent)
                }
            }
            waveBars.add(bar)
            waveRow.addView(bar, LinearLayout.LayoutParams(dp(5), dp(h)).apply {
                if (idx > 0) marginStart = dp(6)
            })
        }
        card.addView(waveRow, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, dp(64)))

        tvStatus = TextView(this).apply {
            text = "正在准备麦克风…"
            setTextColor(accent)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
            typeface = Typeface.DEFAULT_BOLD
            setPadding(0, dp(4), 0, dp(4))
        }
        card.addView(tvStatus)

        tvTranscript = TextView(this).apply {
            text = "请直接说中文，停顿片刻或点「说完转写」自动上屏"
            setTextColor(textSecondary)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13.5f)
            gravity = Gravity.CENTER
            setPadding(dp(6), dp(4), dp(6), dp(14))
        }
        card.addView(tvTranscript)

        val btnRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        btnCancel = Button(this).apply {
            text = "取消"
            isAllCaps = false
            setTextColor(textSecondary)
            background = pillBg(subtleBg, 22f)
            setOnClickListener {
                stopAllEngines(discard = true)
                finish()
            }
        }
        btnAction = Button(this).apply {
            text = "说完 · 立即转写"
            isAllCaps = false
            setTextColor(Color.WHITE)
            typeface = Typeface.DEFAULT_BOLD
            background = pillBg(accent, 22f)
            setOnClickListener { onPrimaryActionClicked() }
        }
        btnRow.addView(btnCancel, LinearLayout.LayoutParams(0, dp(44), 1f))
        btnRow.addView(btnAction, LinearLayout.LayoutParams(0, dp(44), 1.5f).apply { marginStart = dp(10) })
        card.addView(btnRow, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))

        root.addView(
            card,
            FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.BOTTOM)
        )
        return root
    }

    private fun switchMode(ai: Boolean) {
        if (useAiMode == ai && (isRecordingAi || isListeningSys)) return
        useAiMode = ai
        voiceConfig = voiceConfig.copy(useAiAsr = ai)
        repository.saveVoiceConfig(voiceConfig)
        refreshModeSegmentUi()
        stopAllEngines(discard = true)
        startCurrentMode()
    }

    private fun refreshModeSegmentUi() {
        segAiBtn.background = if (useAiMode) pillBg(segActiveBg, 11f) else null
        segAiBtn.setTextColor(if (useAiMode) accent else textSecondary)
        segAiBtn.typeface = if (useAiMode) Typeface.DEFAULT_BOLD else Typeface.DEFAULT

        segSysBtn.background = if (!useAiMode) pillBg(segActiveBg, 11f) else null
        segSysBtn.setTextColor(if (!useAiMode) textPrimary else textSecondary)
        segSysBtn.typeface = if (!useAiMode) Typeface.DEFAULT_BOLD else Typeface.DEFAULT
    }

    private fun startCurrentMode() {
        if (useAiMode) {
            startAiVoiceRecording()
        } else {
            startSystemVoiceListening()
        }
    }

    private fun stopAllEngines(discard: Boolean) {
        isRecordingAi = false
        if (discard) {
            recordJob?.cancel()
            recordJob = null
            transcribeJob?.cancel()
            transcribeJob = null
            isTranscribing = false
        }
        isListeningSys = false
        try {
            speechRecognizer?.destroy()
        } catch (_: Exception) {
        }
        speechRecognizer = null
    }

    private fun onPrimaryActionClicked() {
        if (useAiMode) {
            when {
                isRecordingAi -> {
                    // 立即结束录音并提交 AI 转写
                    isRecordingAi = false
                }
                isTranscribing -> {
                    // 转写中忽略重复点击
                }
                else -> {
                    startAiVoiceRecording()
                }
            }
        } else {
            if (latestSysText.isNotBlank()) {
                YuRunVoiceBridge.deliverVoiceText(latestSysText)
                finish()
            } else if (isListeningSys) {
                speechRecognizer?.stopListening()
            } else {
                startSystemVoiceListening()
            }
        }
    }

    // ==================== 模式 A：AI 高精度 WAV 录音 + 云端精准转写 ====================

    @SuppressLint("MissingPermission")
    private fun startAiVoiceRecording() {
        stopAllEngines(discard = true)

        val apiCfg = repository.getApiConfig()
        val effectiveKey = voiceConfig.apiKey.ifBlank { apiCfg.apiKey }
        if (effectiveKey.isBlank()) {
            tvStatus.setTextColor(danger)
            tvStatus.text = "尚未配置 AI 接口 Key"
            tvTranscript.setTextColor(textSecondary)
            tvTranscript.text = "请先在桌面打开「语润输入法 → 语润 AI」填写免费的硅基流动 Key，或点击上方「系统语音」临时使用"
            btnAction.text = "改用系统语音"
            btnAction.setOnClickListener {
                btnAction.setOnClickListener { onPrimaryActionClicked() }
                switchMode(ai = false)
            }
            updateWaveBars(0f)
            return
        }

        btnAction.setOnClickListener { onPrimaryActionClicked() }
        btnAction.isEnabled = true
        btnAction.text = "说完 · 立即转写"
        tvStatus.setTextColor(accent)
        tvStatus.text = "AI 精准聆听中 · 00:00"
        tvTranscript.setTextColor(textSecondary)
        tvTranscript.text = "请直接说话，停顿 1.8 秒自动转写，或点下方按钮立即上屏"

        val pcmFile = File(cacheDir, "yurun_voice.pcm")
        val wavFile = File(cacheDir, "yurun_voice.wav")
        if (pcmFile.exists()) pcmFile.delete()
        if (wavFile.exists()) wavFile.delete()

        isRecordingAi = true
        recordJob = lifecycleScope.launch(Dispatchers.IO) {
            val sampleRate = 16000
            val channelConfig = AudioFormat.CHANNEL_IN_MONO
            val audioFormat = AudioFormat.ENCODING_PCM_16BIT
            val minBuf = AudioRecord.getMinBufferSize(sampleRate, channelConfig, audioFormat)
            val bufferSize = maxOf(minBuf * 2, 4096)

            val recorder = createBestAudioRecord(sampleRate, channelConfig, audioFormat, bufferSize)
            if (recorder == null || recorder.state != AudioRecord.STATE_INITIALIZED) {
                isRecordingAi = false
                withContext(Dispatchers.Main) {
                    tvStatus.setTextColor(danger)
                    tvStatus.text = "麦克风启动失败"
                    tvTranscript.text = "请检查麦克风权限是否被其他应用占用"
                    btnAction.text = "重试"
                }
                return@launch
            }

            val startMs = System.currentTimeMillis()
            var hasDetectedSpeech = false
            var speechFrames = 0
            var lastSpeechMs = startMs
            var totalPcmBytes = 0L
            var lastUiMs = 0L

            try {
                recorder.startRecording()
                val shortBuf = ShortArray(1024) // ~64ms per read at 16kHz
                val byteBuf = ByteArray(shortBuf.size * 2)

                FileOutputStream(pcmFile).use { fos ->
                    while (isActive && isRecordingAi) {
                        val read = recorder.read(shortBuf, 0, shortBuf.size)
                        if (read <= 0) continue

                        var sumSq = 0.0
                        for (i in 0 until read) {
                            val s = shortBuf[i].toInt()
                            sumSq += s * s
                            byteBuf[i * 2] = (s and 0xFF).toByte()
                            byteBuf[i * 2 + 1] = ((s ushr 8) and 0xFF).toByte()
                        }
                        fos.write(byteBuf, 0, read * 2)
                        totalPcmBytes += read * 2

                        val rms = sqrt(sumSq / read).toFloat()
                        val now = System.currentTimeMillis()
                        val elapsedMs = now - startMs

                        // 语音活性检测（VAD）：连续 3 帧超过底噪即认定开口说话
                        if (rms > 420f) {
                            speechFrames++
                            if (speechFrames >= 3) {
                                hasDetectedSpeech = true
                                lastSpeechMs = now
                            }
                        } else {
                            if (!hasDetectedSpeech) speechFrames = 0
                        }

                        if (now - lastUiMs >= 75L) {
                            lastUiMs = now
                            val level = ((rms - 150f) / 3800f).coerceIn(0.05f, 1f)
                            val sec = (elapsedMs / 1000L).toInt()
                            withContext(Dispatchers.Main) {
                                updateWaveBars(level)
                                tvStatus.text = if (hasDetectedSpeech) {
                                    String.format("正在收音 · 00:%02d", sec)
                                } else {
                                    String.format("请说话 · 00:%02d", sec)
                                }
                            }
                        }

                        // 说话后静音超过 1.8 秒自动结束并转写；最长录音 60 秒
                        if (hasDetectedSpeech && elapsedMs >= 900L && (now - lastSpeechMs) >= 1800L) {
                            isRecordingAi = false
                            break
                        }
                        if (elapsedMs >= 60_000L) {
                            isRecordingAi = false
                            break
                        }
                    }
                    fos.flush()
                }
            } catch (e: Exception) {
                isRecordingAi = false
                withContext(Dispatchers.Main) {
                    tvStatus.setTextColor(danger)
                    tvStatus.text = "录音异常：${e.message ?: "请重试"}"
                    btnAction.text = "重试"
                }
                return@launch
            } finally {
                try {
                    if (recorder.recordingState == AudioRecord.RECORDSTATE_RECORDING) {
                        recorder.stop()
                    }
                } catch (_: Exception) {
                }
                try {
                    recorder.release()
                } catch (_: Exception) {
                }
            }

            if (!isActive) return@launch

            // 少于 0.35 秒的音频（约 11200 字节）直接提示重录
            if (totalPcmBytes < 11200L) {
                withContext(Dispatchers.Main) {
                    updateWaveBars(0f)
                    tvStatus.setTextColor(textSecondary)
                    tvStatus.text = "录音时间太短"
                    tvTranscript.text = "请点「重试」并正常说完一句话"
                    btnAction.text = "重试"
                }
                return@launch
            }

            writeWavHeaderAndCopy(pcmFile, wavFile, totalPcmBytes, sampleRate)
            pcmFile.delete()

            withContext(Dispatchers.Main) {
                startAiTranscription(wavFile)
            }
        }
    }

    @SuppressLint("MissingPermission")
    private fun createBestAudioRecord(sampleRate: Int, channelConfig: Int, audioFormat: Int, bufferSize: Int): AudioRecord? {
        val sources = listOf(MediaRecorder.AudioSource.VOICE_RECOGNITION, MediaRecorder.AudioSource.MIC)
        for (src in sources) {
            try {
                val r = AudioRecord(src, sampleRate, channelConfig, audioFormat, bufferSize)
                if (r.state == AudioRecord.STATE_INITIALIZED) return r
                r.release()
            } catch (_: Exception) {
            }
        }
        return null
    }

    private fun startAiTranscription(wavFile: File) {
        isTranscribing = true
        updateWaveBars(0.25f)
        tvStatus.setTextColor(accent)
        tvStatus.text = "AI 正在高精度转写…"
        tvTranscript.setTextColor(textSecondary)
        tvTranscript.text = "正在自动加标点并校正同音字"
        btnAction.isEnabled = false
        btnAction.text = "转写中…"

        transcribeJob = lifecycleScope.launch {
            val res = YuRunAiClient.transcribeAudio(repository.getApiConfig(), voiceConfig, wavFile)
            wavFile.delete()
            isTranscribing = false
            btnAction.isEnabled = true

            res.onSuccess { text ->
                tvTranscript.setTextColor(textPrimary)
                tvTranscript.text = text
                YuRunVoiceBridge.deliverVoiceText(text)
                finish()
            }.onFailure { err ->
                updateWaveBars(0f)
                tvStatus.setTextColor(danger)
                tvStatus.text = "AI 转写未完成"
                tvTranscript.setTextColor(textSecondary)
                tvTranscript.text = err.message ?: "请检查网络或重试"
                btnAction.text = "重试"
            }
        }
    }

    private fun writeWavHeaderAndCopy(pcmFile: File, wavFile: File, pcmSize: Long, sampleRate: Int) {
        val totalDataLen = pcmSize + 36
        val byteRate = sampleRate * 2 // 16-bit mono = 2 bytes/sample
        val header = ByteBuffer.allocate(44).order(ByteOrder.LITTLE_ENDIAN).apply {
            put("RIFF".toByteArray(Charsets.US_ASCII))
            putInt(totalDataLen.toInt())
            put("WAVE".toByteArray(Charsets.US_ASCII))
            put("fmt ".toByteArray(Charsets.US_ASCII))
            putInt(16) // PCM chunk size
            putShort(1) // PCM format
            putShort(1) // Mono
            putInt(sampleRate)
            putInt(byteRate)
            putShort(2) // Block align
            putShort(16) // Bits per sample
            put("data".toByteArray(Charsets.US_ASCII))
            putInt(pcmSize.toInt())
        }.array()

        FileOutputStream(wavFile).use { out ->
            out.write(header)
            FileInputStream(pcmFile).use { inp ->
                val buf = ByteArray(8192)
                while (true) {
                    val n = inp.read(buf)
                    if (n == -1) break
                    out.write(buf, 0, n)
                }
            }
            out.flush()
        }
    }

    private fun updateWaveBars(level: Float) {
        val weights = floatArrayOf(0.45f, 0.7f, 0.9f, 1.0f, 0.9f, 0.7f, 0.45f)
        val jitter = (System.currentTimeMillis() % 7).toInt()
        waveBars.forEachIndexed { idx, bar ->
            val phase = if ((idx + jitter) % 2 == 0) 1.0f else 0.78f
            val hDp = (10f + 42f * level * weights[idx] * phase).toInt().coerceIn(8, 52)
            val lp = bar.layoutParams
            if (lp.height != dp(hDp)) {
                lp.height = dp(hDp)
                bar.layoutParams = lp
            }
        }
    }

    // ==================== 模式 B：Android 系统语音识别兜底 ====================

    private fun startSystemVoiceListening() {
        stopAllEngines(discard = true)
        latestSysText = ""
        btnAction.setOnClickListener { onPrimaryActionClicked() }
        btnAction.isEnabled = true
        btnAction.text = "完成上屏"
        tvStatus.setTextColor(accent)
        tvStatus.text = "系统语音聆听中…"
        tvTranscript.setTextColor(textSecondary)
        tvTranscript.text = "若系统识别不准，建议点击上方切回「AI 精准识别」"

        val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
            putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
            putExtra(RecognizerIntent.EXTRA_LANGUAGE, "zh-CN")
            putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
            putExtra(RecognizerIntent.EXTRA_PROMPT, "语润语音输入：请直接说中文")
        }

        if (!SpeechRecognizer.isRecognitionAvailable(this)) {
            try {
                systemRecognizerLauncher.launch(intent)
            } catch (_: Exception) {
                tvStatus.setTextColor(danger)
                tvStatus.text = "当前系统无内置语音引擎"
                tvTranscript.text = "推荐点击上方切换为「✦ AI 精准识别」获得超高准确率中文转写"
                btnAction.text = "切到 AI 精准识别"
                btnAction.setOnClickListener {
                    btnAction.setOnClickListener { onPrimaryActionClicked() }
                    switchMode(ai = true)
                }
            }
            return
        }

        speechRecognizer = SpeechRecognizer.createSpeechRecognizer(this).apply {
            setRecognitionListener(object : RecognitionListener {
                override fun onReadyForSpeech(params: Bundle?) {
                    isListeningSys = true
                    tvStatus.text = "正在聆听，请说话…"
                }

                override fun onBeginningOfSpeech() {
                    tvStatus.text = "识别中…"
                }

                override fun onRmsChanged(rmsdB: Float) {
                    val level = ((rmsdB + 2f) / 12f).coerceIn(0.08f, 1f)
                    updateWaveBars(level)
                }

                override fun onBufferReceived(buffer: ByteArray?) = Unit
                override fun onEndOfSpeech() {
                    isListeningSys = false
                    tvStatus.text = "正在整理文字…"
                }

                override fun onError(error: Int) {
                    isListeningSys = false
                    updateWaveBars(0f)
                    if (latestSysText.isNotBlank()) {
                        YuRunVoiceBridge.deliverVoiceText(latestSysText)
                        finish()
                    } else {
                        tvStatus.setTextColor(danger)
                        tvStatus.text = "系统语音未识别成功（错误码 $error）"
                        tvTranscript.text = "国产手机系统语音常不稳定，强烈建议切到上方「✦ AI 精准识别」"
                        btnAction.text = "重试"
                    }
                }

                override fun onResults(results: Bundle?) {
                    isListeningSys = false
                    val list = results?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
                    val text = list?.firstOrNull().orEmpty().trim()
                    val finalStr = text.ifBlank { latestSysText }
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
                        latestSysText = partial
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
