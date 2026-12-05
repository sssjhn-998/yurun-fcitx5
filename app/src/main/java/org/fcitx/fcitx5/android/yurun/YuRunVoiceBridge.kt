package org.fcitx.fcitx5.android.yurun

import android.os.Handler
import android.os.Looper
import org.fcitx.fcitx5.android.input.FcitxInputMethodService
import java.lang.ref.WeakReference

object YuRunVoiceBridge {

    private val mainHandler = Handler(Looper.getMainLooper())

    @Volatile
    private var serviceRef: WeakReference<FcitxInputMethodService>? = null

    @Volatile
    private var pendingVoiceText: String? = null

    fun attachService(service: FcitxInputMethodService) {
        serviceRef = WeakReference(service)
    }

    /**
     * 先存入 pending 队列，保证在透明语音浮窗关闭、原应用输入框重新获焦后稳定上屏；
     * 若宿主应用未触发 onStartInputView，则在 240ms 后自动兜底提交，不丢字也不重复提交。
     */
    fun deliverVoiceText(text: String) {
        val clean = text.trim()
        if (clean.isEmpty()) return
        synchronized(this) {
            pendingVoiceText = clean
        }
        val tryCommit = Runnable {
            val remaining = consumePendingText()
            if (!remaining.isNullOrEmpty()) {
                val svc = serviceRef?.get()
                if (svc != null && svc.currentInputConnection != null) {
                    svc.commitText(remaining)
                } else {
                    synchronized(this) {
                        if (pendingVoiceText == null) pendingVoiceText = remaining
                    }
                }
            }
        }
        // 极速 65ms 优先提交，220ms 二次兜底，不丢字不重复
        mainHandler.postDelayed(tryCommit, 65L)
        mainHandler.postDelayed(tryCommit, 220L)
    }

    fun consumePendingText(): String? {
        synchronized(this) {
            val t = pendingVoiceText
            pendingVoiceText = null
            return t
        }
    }
}
