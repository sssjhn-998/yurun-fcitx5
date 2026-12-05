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
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.sqrt

/**
 * 苹果风极速 AI 语音输入浮窗（长按空格触发 · 纯 AI 高精度识别，已移除系统语音）
 * 提速引擎：
 * 1. 启动瞬间后台预热 TLS 长连接（省去 300~600ms 握手时间）
 * 2. 纯内存 16kHz 收音 + 自适应环境底噪 + 首尾空白静音自动裁剪（零磁盘 I/O）
 * 3. 停顿 0.85 秒自动转写，或轻点卡片/按钮 0ms 立即提交，关闭零动画瞬间上屏
 */
class YuRunVoiceActivity : AppCompatActivity() {

    private lateinit var repository: YuRunRepository
    private var apiConfig = YuRunApiConfig()
    private var voiceConfig = YuRunVoiceConfig()

    private lateinit var tvTitle: TextView
    private lateinit var tvStatus: TextView
    private lateinit var tvHint: TextView
    private lateinit var btnCancel: Button
    private lateinit var btnAction: Button
    private val waveBars = mutableListOf<View>()

    @Volatile
    private var isRecording = false
    private var isTranscribing = false
    private var recordJob: Job? = null
    private var transcribeJob: Job? = null

    private val isNight: Boolean
        get() = (resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) == Configuration.UI_MODE_NIGHT_YES

    private val cardBg get() = if (isNight) Color.parseColor("#1C1C1E") else Color.parseColor("#FFFFFF")
    private val subtleBg get() = if (isNight) Color.parseColor("#2C2C2E") else Color.parseColor("#E5E5EA")
    private val textPrimary get() = if (isNight) Color.parseColor("#FFFFFF") else Color.parseColor("#1C1C1E")
    private val textSecondary get() = if (isNight) Color.parseColor("#98989D") else Color.parseColor("#8E8E93")
    private val accent get() = if (isNight) Color.parseColor("#0A84FF") else Color.parseColor("#007AFF")
    private val danger get() = if (isNight) Color.parseColor("#FF453A") else Color.parseColor("#FF3B30")

    private val requestAudioPerm = registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (intent?.getBooleanExtra(EXTRA_PERMISSION_ONLY, false) == true) {
            if (granted) {
                Toast.makeText(this, "麦克风已授权，长按空格即可在键盘内极速语音输入", Toast.LENGTH_SHORT).show()
            } else {
                Toast.makeText(this, "需要麦克风权限才能使用空格语音输入", Toast.LENGTH_LONG).show()
            }
            finishAndRemoveTaskInstant()
            return@registerForActivityResult
        }
        if (granted) {
            startFastAiRecording()
        } else {
            Toast.makeText(this, "需要麦克风权限才能使用空格语音输入", Toast.LENGTH_LONG).show()
            finishInstant()
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        supportActionBar?.hide()

        // 仅用于首次请求麦克风权限的透明窗口（独立 taskAffinity，绝不拉起主 App）
        if (intent?.getBooleanExtra(EXTRA_PERMISSION_ONLY, false) == true) {
            if (ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED) {
                finishAndRemoveTaskInstant()
            } else {
                requestAudioPerm.launch(Manifest.permission.RECORD_AUDIO)
            }
            return
        }

        repository = YuRunRepository(this)
        apiConfig = repository.getApiConfig()
        voiceConfig = repository.getVoiceConfig()

        // 浮窗启动瞬间后台预热硅基流动 / 语音接口 TLS 长连接
        lifecycleScope.launch {
            YuRunAiClient.prewarmVoiceConnection(apiConfig, voiceConfig)
        }

        setContentView(buildUi())

        if (ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED) {
            startFastAiRecording()
        } else {
            requestAudioPerm.launch(Manifest.permission.RECORD_AUDIO)
        }
    }

    override fun onDestroy() {
        super.onDestroy()
        stopAll(discard = true)
    }

    private fun buildUi(): FrameLayout {
        val root = FrameLayout(this).apply {
            setBackgroundColor(Color.parseColor("#5C000000"))
            setPadding(dp(16), dp(16), dp(16), dp(26))
            setOnClickListener {
                stopAll(discard = true)
                finishInstant()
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
            // 说话过程中点击卡片任意处即可 0ms 立即提交转写
            setOnClickListener {
                if (isRecording) {
                    isRecording = false
                }
            }
        }

        tvTitle = TextView(this).apply {
            text = "✦ 语润极速 AI 语音"
            setTextColor(textSecondary)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            typeface = Typeface.DEFAULT_BOLD
            background = pillBg(subtleBg, 12f)
            setPadding(dp(12), dp(4), dp(12), dp(4))
        }
        card.addView(tvTitle)

        // 7 柱苹果风实时声浪
        val waveRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
            setPadding(0, dp(16), 0, dp(8))
        }
        waveBars.clear()
        listOf(12, 20, 30, 38, 30, 20, 12).forEachIndexed { idx, h ->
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
        card.addView(waveRow, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, dp(62)))

        tvStatus = TextView(this).apply {
            text = "正在启动麦克风…"
            setTextColor(accent)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f)
            typeface = Typeface.DEFAULT_BOLD
            setPadding(0, dp(2), 0, dp(4))
        }
        card.addView(tvStatus)

        tvHint = TextView(this).apply {
            text = "直接说话，停顿片刻自动秒出字 · 轻点卡片立即转写"
            setTextColor(textSecondary)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f)
            gravity = Gravity.CENTER
            setPadding(dp(6), dp(2), dp(6), dp(14))
        }
        card.addView(tvHint)

        val btnRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        btnCancel = Button(this).apply {
            text = "取消"
            isAllCaps = false
            setTextColor(textSecondary)
            background = pillBg(subtleBg, 22f)
            setOnClickListener {
                stopAll(discard = true)
                finishInstant()
            }
        }
        btnAction = Button(this).apply {
            text = "说完 · 立即转写"
            isAllCaps = false
            setTextColor(Color.WHITE)
            typeface = Typeface.DEFAULT_BOLD
            background = pillBg(accent, 22f)
            setOnClickListener { onActionClicked() }
        }
        btnRow.addView(btnCancel, LinearLayout.LayoutParams(0, dp(44), 1f))
        btnRow.addView(btnAction, LinearLayout.LayoutParams(0, dp(44), 1.55f).apply { marginStart = dp(10) })
        card.addView(btnRow, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))

        root.addView(
            card,
            FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.BOTTOM)
        )
        return root
    }

    private fun onActionClicked() {
        when {
            isRecording -> isRecording = false
            isTranscribing -> Unit
            else -> startFastAiRecording()
        }
    }

    private fun stopAll(discard: Boolean) {
        isRecording = false
        if (discard) {
            recordJob?.cancel()
            recordJob = null
            transcribeJob?.cancel()
            transcribeJob = null
            isTranscribing = false
        }
    }

    @SuppressLint("MissingPermission")
    private fun startFastAiRecording() {
        stopAll(discard = true)
        apiConfig = repository.getApiConfig()
        voiceConfig = repository.getVoiceConfig()

        val effectiveKey = voiceConfig.apiKey.ifBlank { apiConfig.apiKey }
        if (effectiveKey.isBlank()) {
            updateWaveBars(0f)
            tvStatus.setTextColor(danger)
            tvStatus.text = "尚未配置免费语音 Key"
            tvHint.setTextColor(textSecondary)
            tvHint.text = "前往「语润 AI」页填入免费的硅基流动 Key（SenseVoiceSmall 永久免费）"
            btnAction.text = "去填写免费 Key"
            btnAction.setOnClickListener {
                val intent = Intent(this, YuRunHomeActivity::class.java).apply {
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    putExtra(YuRunHomeActivity.EXTRA_TAB, YuRunHomeActivity.TAB_AI)
                }
                startActivity(intent)
                finishInstant()
            }
            return
        }

        btnAction.setOnClickListener { onActionClicked() }
        btnAction.isEnabled = true
        btnAction.text = "说完 · 立即转写"
        tvStatus.setTextColor(accent)
        tvStatus.text = "请说话 · 00:00"
        tvHint.setTextColor(textSecondary)
        tvHint.text = "停顿 0.85 秒自动转写 · 轻点卡片立即上屏"

        isRecording = true
        recordJob = lifecycleScope.launch(Dispatchers.IO) {
            val sampleRate = 16000
            val channelConfig = AudioFormat.CHANNEL_IN_MONO
            val audioFormat = AudioFormat.ENCODING_PCM_16BIT
            val minBuf = AudioRecord.getMinBufferSize(sampleRate, channelConfig, audioFormat)
            val bufferSize = maxOf(minBuf * 2, 3200)

            val recorder = createBestAudioRecord(sampleRate, channelConfig, audioFormat, bufferSize)
            if (recorder == null || recorder.state != AudioRecord.STATE_INITIALIZED) {
                isRecording = false
                withContext(Dispatchers.Main) {
                    tvStatus.setTextColor(danger)
                    tvStatus.text = "麦克风启动失败"
                    tvHint.text = "请确认麦克风权限未被其他应用占用"
                    btnAction.text = "重试"
                }
                return@launch
            }

            // 纯内存缓冲（32KB/s，预分配 160KB ≈ 5秒，零磁盘 I/O）
            val pcmStream = ByteArrayOutputStream(160 * 1024)
            val startMs = System.currentTimeMillis()
            var hasDetectedSpeech = false
            var speechFrames = 0
            var firstSpeechByte = -1
            var lastSpeechByte = -1
            var lastSpeechMs = startMs
            var lastUiMs = 0L

            // 自适应环境底噪标定（前 3 帧约 120ms）
            var noiseSamples = 0
            var noiseSum = 0f
            var speechThreshold = 420f

            try {
                recorder.startRecording()
                val shortBuf = ShortArray(640) // 40ms/帧，高灵敏度低延迟
                val byteBuf = ByteArray(shortBuf.size * 2)

                while (isActive && isRecording) {
                    val read = recorder.read(shortBuf, 0, shortBuf.size)
                    if (read <= 0) continue

                    var sumSq = 0.0
                    for (i in 0 until read) {
                        val s = shortBuf[i].toInt()
                        sumSq += s * s
                        byteBuf[i * 2] = (s and 0xFF).toByte()
                        byteBuf[i * 2 + 1] = ((s ushr 8) and 0xFF).toByte()
                    }
                    val frameStartByte = pcmStream.size()
                    val frameBytes = read * 2
                    pcmStream.write(byteBuf, 0, frameBytes)

                    val rms = sqrt(sumSq / read).toFloat()
                    val now = System.currentTimeMillis()
                    val elapsedMs = now - startMs

                    if (!hasDetectedSpeech && noiseSamples < 3) {
                        noiseSamples++
                        noiseSum += rms
                        val avgNoise = noiseSum / noiseSamples
                        speechThreshold = (avgNoise * 2.1f).coerceIn(360f, 1400f)
                    }

                    if (rms > speechThreshold) {
                        speechFrames++
                        if (speechFrames >= 2) {
                            if (!hasDetectedSpeech) {
                                hasDetectedSpeech = true
                                firstSpeechByte = frameStartByte
                            }
                            lastSpeechByte = frameStartByte + frameBytes
                            lastSpeechMs = now
                        }
                    } else if (!hasDetectedSpeech) {
                        speechFrames = 0
                    }

                    if (now - lastUiMs >= 60L) {
                        lastUiMs = now
                        val level = ((rms - speechThreshold * 0.35f) / 3400f).coerceIn(0.06f, 1f)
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

                    // 极速断句：说话后静音 0.85 秒立即结束并转写；单次最长 45 秒
                    if (hasDetectedSpeech && elapsedMs >= 650L && (now - lastSpeechMs) >= 850L) {
                        isRecording = false
                        break
                    }
                    if (elapsedMs >= 45_000L) {
                        isRecording = false
                        break
                    }
                }
            } catch (e: Exception) {
                isRecording = false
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

            val rawPcm = pcmStream.toByteArray()
            // 少于 0.25 秒直接提示重录
            if (rawPcm.size < 8000) {
                withContext(Dispatchers.Main) {
                    updateWaveBars(0f)
                    tvStatus.setTextColor(textSecondary)
                    tvStatus.text = "录音时间太短"
                    tvHint.text = "请点「重试」正常说完一句话"
                    btnAction.text = "重试"
                }
                return@launch
            }

            // 内存首尾静音裁剪（保留前 160ms + 后 180ms 缓冲避免切字，体积减少 30%~50% 且加速服务端推理）
            val trimmedPcm = trimSilencePcm(rawPcm, firstSpeechByte, lastSpeechByte, sampleRate)
            val wavBytes = buildWavInMemory(trimmedPcm, sampleRate)

            withContext(Dispatchers.Main) {
                startFastTranscription(wavBytes)
            }
        }
    }

    private fun trimSilencePcm(rawPcm: ByteArray, firstSpeech: Int, lastSpeech: Int, sampleRate: Int): ByteArray {
        if (firstSpeech < 0 || lastSpeech <= firstSpeech) return rawPcm
        val bytesPerMs = (sampleRate * 2) / 1000 // 32 bytes/ms
        val start = ((firstSpeech - 160 * bytesPerMs).coerceAtLeast(0)) and 0x7FFFFFFE
        val end = ((lastSpeech + 180 * bytesPerMs).coerceAtMost(rawPcm.size)) and 0x7FFFFFFE
        if (end - start < 6400) return rawPcm
        return rawPcm.copyOfRange(start, end)
    }

    private fun buildWavInMemory(pcm: ByteArray, sampleRate: Int): ByteArray {
        val pcmSize = pcm.size
        val out = ByteArray(44 + pcmSize)
        val header = ByteBuffer.wrap(out, 0, 44).order(ByteOrder.LITTLE_ENDIAN)
        header.put("RIFF".toByteArray(Charsets.US_ASCII))
        header.putInt(pcmSize + 36)
        header.put("WAVE".toByteArray(Charsets.US_ASCII))
        header.put("fmt ".toByteArray(Charsets.US_ASCII))
        header.putInt(16)
        header.putShort(1)
        header.putShort(1)
        header.putInt(sampleRate)
        header.putInt(sampleRate * 2)
        header.putShort(2)
        header.putShort(16)
        header.put("data".toByteArray(Charsets.US_ASCII))
        header.putInt(pcmSize)
        System.arraycopy(pcm, 0, out, 44, pcmSize)
        return out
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

    private fun startFastTranscription(wavBytes: ByteArray) {
        isTranscribing = true
        updateWaveBars(0.28f)
        tvStatus.setTextColor(accent)
        tvStatus.text = "极速识别中…"
        tvHint.setTextColor(textSecondary)
        tvHint.text = "正在自动加标点并上屏"
        btnAction.isEnabled = false
        btnAction.text = "识别中…"

        transcribeJob = lifecycleScope.launch {
            val res = YuRunAiClient.transcribeAudioBytes(apiConfig, voiceConfig, wavBytes)
            isTranscribing = false
            btnAction.isEnabled = true

            res.onSuccess { text ->
                tvHint.setTextColor(textPrimary)
                tvHint.text = text
                YuRunVoiceBridge.deliverVoiceText(text)
                finishInstant()
            }.onFailure { err ->
                updateWaveBars(0f)
                tvStatus.setTextColor(danger)
                tvStatus.text = "AI 识别失败"
                tvHint.setTextColor(textSecondary)
                tvHint.text = err.message ?: "请检查网络或免费 Key 配置"
                btnAction.text = "重试"
            }
        }
    }

    @Suppress("DEPRECATION")
    private fun finishInstant() {
        finish()
        overridePendingTransition(0, 0)
    }

    @Suppress("DEPRECATION")
    private fun finishAndRemoveTaskInstant() {
        finishAndRemoveTask()
        overridePendingTransition(0, 0)
    }

    companion object {
        const val EXTRA_PERMISSION_ONLY = "yurun_voice_permission_only"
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

    private fun pillBg(color: Int, radiusDp: Float) = GradientDrawable().apply {
        shape = GradientDrawable.RECTANGLE
        cornerRadius = dp(radiusDp)
        setColor(color)
    }
}
