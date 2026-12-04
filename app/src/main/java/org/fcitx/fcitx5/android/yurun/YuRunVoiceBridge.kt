package org.fcitx.fcitx5.android.yurun

import org.fcitx.fcitx5.android.input.FcitxInputMethodService
import java.lang.ref.WeakReference

object YuRunVoiceBridge {

    @Volatile
    private var serviceRef: WeakReference<FcitxInputMethodService>? = null

    @Volatile
    private var pendingVoiceText: String? = null

    fun attachService(service: FcitxInputMethodService) {
        serviceRef = WeakReference(service)
    }

    fun deliverVoiceText(text: String) {
        val clean = text.trim()
        if (clean.isEmpty()) return
        val svc = serviceRef?.get()
        if (svc != null && svc.currentInputConnection != null) {
            svc.commitText(clean)
        } else {
            pendingVoiceText = clean
        }
    }

    fun consumePendingText(): String? {
        val t = pendingVoiceText
        pendingVoiceText = null
        return t
    }
}
