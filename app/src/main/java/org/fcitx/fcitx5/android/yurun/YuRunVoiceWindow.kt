package org.fcitx.fcitx5.android.yurun

import android.Manifest
import android.annotation.SuppressLint
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import android.text.TextUtils
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.content.ContextCompat
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.fcitx.fcitx5.android.input.FcitxInputMethodService
import org.fcitx.fcitx5.android.input.dependency.inputMethodService
import org.fcitx.fcitx5.android.input.dependency.theme
import org.fcitx.fcitx5.android.input.keyboard.KeyboardWindow
import org.fcitx.fcitx5.android.input.wm.InputWindow
import org.fcitx.fcitx5.android.input.wm.InputWindowManager
import org.mechdancer.dependency.manager.must
import splitties.dimensions.dp
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.sqrt

/**
 * 键盘内原生极速 AI 语音面板（长按空格原位展开，绝不跳转 App 界面）
 * - 零跳转、零切窗、识别完毕 0ms 直接 commitText 上屏并自动切回 26 键
 * - 启动即后台预热 TLS 长连接，纯内存收音 + 首尾空白静音裁剪 + 0.85 秒极速断句
 */
class YuRunVoiceWindow : InputWindow.ExtendedInputWindow<YuRunVoiceWindow>() {

    private val service: FcitxInputMethodService by manager.inputMethodService()
    private val windowManager: InputWindowManager by manager.must()
    private val theme by manager.theme()

    private val repository by lazy { YuRunRepository(context) }

    private lateinit var tvStatus: TextView
    private lateinit var tvHint: TextView
    private lateinit var btnCancel: TextView
    private lateinit var btnAction: TextView
    private val waveBars = mutableListOf<View>()

    @Volatile
    private var isRecording = false
    private var isTranscribing = false
    private var recordJob: Job? = null
    private var transcribeJob: Job? = null

    override val title: String = "✦ 语润极速语音"

    override fun onCreateBarExtension(): View {
        return LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, 0, context.dp(6), 0)

            val btnSettings = TextView(context).apply {
                text = "语音设置"
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
                setTextColor(theme.keyTextColor)
                gravity = Gravity.CENTER
                setPadding(context.dp(10), context.dp(4), context.dp(10), context.dp(4))
                background = roundedBg(theme.keyBackgroundColor, 14f, theme.dividerColor)
                layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, context.dp(28))
                setOnClickListener {
                    stopAll(discard = true)
                    val intent = Intent(context, YuRunHomeActivity::class.java).apply {
                        addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                        putExtra(YuRunHomeActivity.EXTRA_TAB, YuRunHomeActivity.TAB_AI)
                    }
                    context.startActivity(intent)
                }
            }
            addView(btnSettings)
        }
    }

    override fun onCreateView(): View {
        val root = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            setBackgroundColor(theme.keyboardColor)
            setPadding(context.dp(16), context.dp(10), context.dp(16), context.dp(12))
            // 说话中轻点空白区域即可 0ms 立即提交转写
            setOnClickListener {
                if (isRecording) {
                    isRecording = false
                }
            }
        }

        // 中间实时声浪 + 状态区（自动居中撑满键盘高度）
        val centerArea = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
        }

        val waveRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
            setPadding(0, context.dp(4), 0, context.dp(10))
        }
        waveBars.clear()
        listOf(12, 20, 30, 38, 30, 20, 12).forEachIndexed { idx, h ->
            val bar = View(context).apply {
                background = GradientDrawable().apply {
                    shape = GradientDrawable.RECTANGLE
                    cornerRadius = context.dp(3f)
                    setColor(theme.accentKeyBackgroundColor)
                }
            }
            waveBars.add(bar)
            waveRow.addView(bar, LinearLayout.LayoutParams(context.dp(5), context.dp(h)).apply {
                if (idx > 0) marginStart = context.dp(7)
            })
        }
        centerArea.addView(waveRow, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, context.dp(56)))

        tvStatus = TextView(context).apply {
            text = "正在启动麦克风…"
            setTextColor(theme.accentKeyBackgroundColor)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f)
            typeface = Typeface.DEFAULT_BOLD
            gravity = Gravity.CENTER
        }
        centerArea.addView(tvStatus)

        tvHint = TextView(context).apply {
            text = "停顿 0.85 秒自动秒出字 · 轻点面板立即转写"
            setTextColor(theme.altKeyTextColor)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            gravity = Gravity.CENTER
            maxLines = 2
            ellipsize = TextUtils.TruncateAt.END
            setPadding(context.dp(8), context.dp(4), context.dp(8), 0)
        }
        centerArea.addView(tvHint)

        root.addView(centerArea, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))

        // 底部双按钮栏：取消 / 说完立即转写
        val btnRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, context.dp(6), 0, 0)
        }
        btnCancel = TextView(context).apply {
            text = "取消"
            gravity = Gravity.CENTER
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13.5f)
            setTextColor(theme.altKeyTextColor)
            background = roundedBg(theme.keyBackgroundColor, 18f, theme.dividerColor)
            setOnClickListener {
                stopAll(discard = true)
                windowManager.attachWindow(KeyboardWindow)
            }
        }
        btnAction = TextView(context).apply {
            text = "说完 · 立即转写"
            gravity = Gravity.CENTER
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13.5f)
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(theme.accentKeyTextColor)
            background = roundedBg(theme.accentKeyBackgroundColor, 18f, 0)
            setOnClickListener { onActionClicked() }
        }
        btnRow.addView(btnCancel, LinearLayout.LayoutParams(0, context.dp(40), 1f))
        btnRow.addView(btnAction, LinearLayout.LayoutParams(0, context.dp(40), 1.6f).apply {
            marginStart = context.dp(10)
        })
        root.addView(btnRow, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))

        return root
    }

    override fun onAttached() {
        val apiConfig = repository.getApiConfig()
        val voiceConfig = repository.getVoiceConfig()
        // 展开瞬间后台预热硅基流动 / 语音接口 TLS 长连接
        service.lifecycleScope.launch {
            YuRunAiClient.prewarmVoiceConnection(apiConfig, voiceConfig)
        }

        if (ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            showPermissionRequiredUi()
            return
        }
        startFastInKeyboardRecording()
    }

    override fun onDetached() {
        stopAll(discard = true)
    }

    private fun showPermissionRequiredUi() {
        updateWaveBars(0f)
        tvStatus.setTextColor(theme.accentKeyBackgroundColor)
        tvStatus.text = "首次使用需授予麦克风权限"
        tvHint.text = "授权一次后即可在键盘内直接极速录音，不再弹出任何窗口"
        btnAction.text = "一键授权麦克风"
        btnAction.setOnClickListener {
            val intent = Intent(context, YuRunVoiceActivity::class.java).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_NO_ANIMATION)
                putExtra(YuRunVoiceActivity.EXTRA_PERMISSION_ONLY, true)
            }
            context.startActivity(intent)
            windowManager.attachWindow(KeyboardWindow)
        }
    }

    private fun onActionClicked() {
        when {
            isRecording -> isRecording = false
            isTranscribing -> Unit
            else -> startFastInKeyboardRecording()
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
    private fun startFastInKeyboardRecording() {
        stopAll(discard = true)
        val apiConfig = repository.getApiConfig()
        val voiceConfig = repository.getVoiceConfig()
        val effectiveKey = voiceConfig.apiKey.ifBlank { apiConfig.apiKey }

        if (effectiveKey.isBlank()) {
            updateWaveBars(0f)
            tvStatus.setTextColor(theme.keyTextColor)
            tvStatus.text = "尚未配置免费语音 API Key"
            tvHint.text = "点右上角「语音设置」填入硅基流动免费 Key（SenseVoiceSmall 永久免费）"
            btnAction.text = "去填写免费 Key"
            btnAction.setOnClickListener {
                val intent = Intent(context, YuRunHomeActivity::class.java).apply {
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    putExtra(YuRunHomeActivity.EXTRA_TAB, YuRunHomeActivity.TAB_AI)
                }
                context.startActivity(intent)
                windowManager.attachWindow(KeyboardWindow)
            }
            return
        }

        btnAction.setOnClickListener { onActionClicked() }
        btnAction.isEnabled = true
        btnAction.alpha = 1f
        btnAction.text = "说完 · 立即转写"
        tvStatus.setTextColor(theme.accentKeyBackgroundColor)
        tvStatus.text = "请说话 · 00:00"
        tvHint.text = "停顿 0.85 秒自动上屏 · 轻点面板立即转写"

        isRecording = true
        recordJob = service.lifecycleScope.launch(Dispatchers.IO) {
            val sampleRate = 16000
            val channelConfig = AudioFormat.CHANNEL_IN_MONO
            val audioFormat = AudioFormat.ENCODING_PCM_16BIT
            val minBuf = AudioRecord.getMinBufferSize(sampleRate, channelConfig, audioFormat)
            val bufferSize = maxOf(minBuf * 2, 3200)

            val recorder = createBestAudioRecord(sampleRate, channelConfig, audioFormat, bufferSize)
            if (recorder == null || recorder.state != AudioRecord.STATE_INITIALIZED) {
                isRecording = false
                withContext(Dispatchers.Main) {
                    updateWaveBars(0f)
                    tvStatus.setTextColor(theme.keyTextColor)
                    tvStatus.text = "键盘内麦克风暂时被系统限制"
                    tvHint.text = "可点下方使用透明悬浮录音（绝不跳转主 App）"
                    btnAction.text = "开启悬浮录音"
                    btnAction.setOnClickListener {
                        YuRunVoiceBridge.attachService(service)
                        val intent = Intent(context, YuRunVoiceActivity::class.java).apply {
                            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_NO_ANIMATION)
                        }
                        context.startActivity(intent)
                        windowManager.attachWindow(KeyboardWindow)
                    }
                }
                return@launch
            }

            val pcmStream = ByteArrayOutputStream(160 * 1024)
            val startMs = System.currentTimeMillis()
            var hasDetectedSpeech = false
            var speechFrames = 0
            var firstSpeechByte = -1
            var lastSpeechByte = -1
            var lastSpeechMs = startMs
            var lastUiMs = 0L

            var noiseSamples = 0
            var noiseSum = 0f
            var speechThreshold = 420f

            try {
                recorder.startRecording()
                val shortBuf = ShortArray(640) // 40ms/帧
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
                    updateWaveBars(0f)
                    tvStatus.setTextColor(theme.keyTextColor)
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
            if (rawPcm.size < 8000) {
                withContext(Dispatchers.Main) {
                    updateWaveBars(0f)
                    tvStatus.setTextColor(theme.altKeyTextColor)
                    tvStatus.text = "录音时间太短"
                    tvHint.text = "请点「重试」正常说完一句话"
                    btnAction.text = "重试"
                }
                return@launch
            }

            val trimmedPcm = trimSilencePcm(rawPcm, firstSpeechByte, lastSpeechByte, sampleRate)
            val wavBytes = buildWavInMemory(trimmedPcm, sampleRate)

            withContext(Dispatchers.Main) {
                startFastTranscription(apiConfig, voiceConfig, wavBytes)
            }
        }
    }

    private fun startFastTranscription(
        apiConfig: YuRunApiConfig,
        voiceConfig: YuRunVoiceConfig,
        wavBytes: ByteArray
    ) {
        isTranscribing = true
        updateWaveBars(0.28f)
        tvStatus.setTextColor(theme.accentKeyBackgroundColor)
        tvStatus.text = "极速识别中…"
        tvHint.text = "正在自动加标点并直接上屏"
        btnAction.isEnabled = false
        btnAction.alpha = 0.6f
        btnAction.text = "识别中…"

        transcribeJob = service.lifecycleScope.launch {
            val res = YuRunAiClient.transcribeAudioBytes(apiConfig, voiceConfig, wavBytes)
            isTranscribing = false
            btnAction.isEnabled = true
            btnAction.alpha = 1f

            res.onSuccess { text ->
                // 键盘内原位 0ms 直接提交到当前微信输入框，无需切窗！
                service.currentInputConnection?.finishComposingText()
                service.commitText(text)
                YuRunMemoryManager.recordCommittedText(context, text)
                windowManager.attachWindow(KeyboardWindow)
            }.onFailure { err ->
                updateWaveBars(0f)
                tvStatus.setTextColor(theme.keyTextColor)
                tvStatus.text = "AI 识别失败"
                tvHint.text = err.message ?: "请检查网络或免费 Key 配置"
                btnAction.text = "重试"
            }
        }
    }

    private fun trimSilencePcm(rawPcm: ByteArray, firstSpeech: Int, lastSpeech: Int, sampleRate: Int): ByteArray {
        if (firstSpeech < 0 || lastSpeech <= firstSpeech) return rawPcm
        val bytesPerMs = (sampleRate * 2) / 1000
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

    private fun updateWaveBars(level: Float) {
        val weights = floatArrayOf(0.45f, 0.7f, 0.9f, 1.0f, 0.9f, 0.7f, 0.45f)
        val jitter = (System.currentTimeMillis() % 7).toInt()
        waveBars.forEachIndexed { idx, bar ->
            val phase = if ((idx + jitter) % 2 == 0) 1.0f else 0.78f
            val hDp = (8f + 38f * level * weights[idx] * phase).toInt().coerceIn(8, 46)
            val lp = bar.layoutParams
            if (lp.height != context.dp(hDp)) {
                lp.height = context.dp(hDp)
                bar.layoutParams = lp
            }
        }
    }

    private fun roundedBg(fillColor: Int, radiusDp: Float, strokeColor: Int) = GradientDrawable().apply {
        shape = GradientDrawable.RECTANGLE
        cornerRadius = context.dp(radiusDp)
        setColor(fillColor)
        if (strokeColor != 0) setStroke(context.dp(1), strokeColor)
    }
}
