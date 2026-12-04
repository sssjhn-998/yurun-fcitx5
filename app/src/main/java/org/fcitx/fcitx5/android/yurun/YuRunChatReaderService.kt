package org.fcitx.fcitx5.android.yurun

import android.accessibilityservice.AccessibilityService
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.graphics.Rect
import android.provider.Settings
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import android.view.accessibility.AccessibilityWindowInfo
import android.widget.Toast
import java.lang.ref.WeakReference
import kotlin.math.abs

data class ChatBubble(
    val speaker: String, // "对方" 或 "我"
    val text: String,
    val top: Int
)

data class ChatScreenSnapshot(
    val messages: List<ChatBubble>,
    val formattedContext: String,
    val latestIncoming: String,
    val sourcePackage: String,
    val timestamp: Long
)

/**
 * 语润无障碍屏幕读消息服务：
 * 仅在用户主动开启后，按需读取当前聊天窗口（微信/QQ/钉钉/飞书/小红书/短信等）的可见气泡文字，
 * 通过气泡左右坐标自动区分「对方」与「我」，供「帮我回」直接看懂上下文。
 */
class YuRunChatReaderService : AccessibilityService() {

    private var lastAutoCaptureMs = 0L

    override fun onServiceConnected() {
        super.onServiceConnected()
        instanceRef = WeakReference(this)
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        if (event == null) return
        val pkg = event.packageName?.toString().orEmpty()
        if (pkg.isBlank() || pkg == packageName || pkg == "com.android.systemui" || pkg == "android") return
        val now = System.currentTimeMillis()
        if (now - lastAutoCaptureMs < 700L) return
        lastAutoCaptureMs = now
        val snap = extractFromWindows(excludeInputText = "")
        if (snap != null && snap.messages.isNotEmpty()) {
            cachedSnapshot = snap
        }
    }

    override fun onInterrupt() = Unit

    override fun onDestroy() {
        super.onDestroy()
        if (instanceRef?.get() === this) {
            instanceRef = null
        }
    }

    private fun extractFromWindows(excludeInputText: String): ChatScreenSnapshot? {
        val dm = resources.displayMetrics
        val screenW = dm.widthPixels.coerceAtLeast(360)
        val screenH = dm.heightPixels.coerceAtLeast(640)
        val density = dm.density.coerceAtLeast(1f)
        fun dpPx(v: Int): Int = (v * density).toInt()

        var targetRoot: AccessibilityNodeInfo? = null
        var targetPkg = ""
        val winRect = Rect(0, 0, screenW, screenH)

        try {
            val allWindows = windows
            if (!allWindows.isNullOrEmpty()) {
                // 优先取处于前台、面积最大的非输入法应用窗口（键盘弹出时依然能拿到微信聊天窗）
                var bestArea = -1L
                for (w in allWindows) {
                    if (w.type != AccessibilityWindowInfo.TYPE_APPLICATION) continue
                    val r = try { w.root } catch (_: Exception) { null } ?: continue
                    val pkg = r.packageName?.toString().orEmpty()
                    if (pkg.isBlank() || pkg == packageName || pkg == "com.android.systemui" || pkg == "android") continue
                    val b = Rect()
                    w.getBoundsInScreen(b)
                    val area = b.width().toLong() * b.height().toLong()
                    val score = if (w.isActive) area + 1_000_000_000L else area
                    if (score > bestArea) {
                        bestArea = score
                        targetRoot = r
                        targetPkg = pkg
                        winRect.set(b)
                    }
                }
            }
            if (targetRoot == null) {
                val r = rootInActiveWindow
                val pkg = r?.packageName?.toString().orEmpty()
                if (r != null && pkg.isNotBlank() && pkg != packageName && pkg != "com.android.systemui") {
                    targetRoot = r
                    targetPkg = pkg
                    r.getBoundsInScreen(winRect)
                }
            }
        } catch (_: Exception) {
            return null
        }

        val root = targetRoot ?: return null
        val normalizedExclude = excludeInputText.trim()
        val topCutoff = (screenH * 0.095f).toInt()
        val bottomCutoff = (winRect.bottom - dpPx(52)).coerceAtMost((screenH * 0.90f).toInt())

        val collected = mutableListOf<ChatBubble>()
        val rect = Rect()
        var visited = 0

        fun walk(node: AccessibilityNodeInfo?, depth: Int) {
            if (node == null || depth > 30 || visited > 1200) return
            visited++
            if (!node.isVisibleToUser) return

            val cls = node.className?.toString().orEmpty()
            // 跳过输入框本身（防止把正在打的草稿当成聊天记录）
            if (cls.contains("EditText", ignoreCase = true) || node.isEditable) return

            val childCount = node.childCount
            val rawText = node.text?.toString()?.trim().orEmpty()
            if (rawText.isNotEmpty() && (childCount == 0 || cls.contains("TextView", ignoreCase = true))) {
                node.getBoundsInScreen(rect)
                if (rect.width() > 0 && rect.height() > 0 &&
                    rect.bottom > topCutoff &&
                    rect.top < bottomCutoff &&
                    rect.height() < screenH * 0.55f
                ) {
                    if (isValidChatText(rawText, normalizedExclude)) {
                        val leftMargin = rect.left.coerceAtLeast(0)
                        val rightMargin = (screenW - rect.right).coerceAtLeast(0)
                        val isCenteredSystemNotice = abs(leftMargin - rightMargin) < dpPx(18) &&
                            rect.width() < screenW * 0.68f &&
                            isLikelySystemNotice(rawText)
                        if (!isCenteredSystemNotice) {
                            val speaker = when {
                                rightMargin + dpPx(10) < leftMargin -> "我"
                                leftMargin + dpPx(10) < rightMargin -> "对方"
                                rect.centerX() > screenW * 0.53f -> "我"
                                else -> "对方"
                            }
                            collected.add(ChatBubble(speaker, rawText, rect.top))
                        }
                    }
                }
            }

            for (i in 0 until childCount) {
                val child = try { node.getChild(i) } catch (_: Exception) { null }
                if (child != null) walk(child, depth + 1)
            }
        }

        walk(root, 0)
        if (collected.isEmpty()) return null

        val sorted = collected.sortedBy { it.top }
        val deduped = mutableListOf<ChatBubble>()
        for (item in sorted) {
            val prev = deduped.lastOrNull()
            if (prev != null && prev.text == item.text && abs(prev.top - item.top) < dpPx(24)) continue
            deduped.add(item)
        }
        val recent = deduped.takeLast(8)
        val formatted = recent.joinToString("\n") { "[${it.speaker}]：${it.text}" }
        val latestIncoming = recent.lastOrNull { it.speaker == "对方" }?.text
            ?: recent.lastOrNull()?.text.orEmpty()

        return ChatScreenSnapshot(
            messages = recent,
            formattedContext = formatted,
            latestIncoming = latestIncoming,
            sourcePackage = targetPkg,
            timestamp = System.currentTimeMillis()
        )
    }

    private fun isValidChatText(text: String, excludeInput: String): Boolean {
        if (text.length < 2 && !text.any { it.code in 0x4E00..0x9FFF }) return false
        if (excludeInput.isNotEmpty() && text == excludeInput) return false
        if (text.length > 600) return false
        if (IGNORED_UI_LABELS.contains(text)) return false
        if (TIME_REGEX.matches(text)) return false
        if (DATE_HEADER_REGEX.matches(text)) return false
        if (VOICE_DURATION_REGEX.matches(text)) return false
        if (text.all { !it.isLetterOrDigit() && it.code !in 0x4E00..0x9FFF }) return false
        return true
    }

    private fun isLikelySystemNotice(text: String): Boolean {
        return text.contains("撤回了一条消息") ||
            text.contains("拍了拍") ||
            text.contains("以上是打招呼") ||
            text.contains("以下为新消息") ||
            text.contains("已成为好友") ||
            text.contains("邀请你加入") ||
            text.contains("开启了朋友验证")
    }

    companion object {
        @Volatile
        private var instanceRef: WeakReference<YuRunChatReaderService>? = null

        @Volatile
        private var cachedSnapshot: ChatScreenSnapshot? = null

        private val TIME_REGEX = Regex("^\\d{1,2}:\\d{2}$")
        private val DATE_HEADER_REGEX = Regex("^(昨天|前天|今天|星期[一二三四五六日天]|周[一二三四五六日天]|上午|下午|晚上|凌晨|\\d{1,2}月\\d{1,2}日|\\d{4}年\\d{1,2}月\\d{1,2}日).*")
        private val VOICE_DURATION_REGEX = Regex("^\\d{1,2}\\s*[\"'”秒]$")

        private val IGNORED_UI_LABELS = setOf(
            "发送", "按住 说话", "按住说话", "松开 结束", "表情", "语音", "更多",
            "返回", "聊天信息", "切换到按住说话", "切换到键盘", "更多功能按钮",
            "相册", "拍摄", "视频通话", "语音通话", "位置", "红包", "转账",
            "文件", "收藏", "名片", "语音输入", "通讯录", "发现", "微信", "我",
            "未读", "已读", "引用", "复制", "转发", "删除", "多选", "搜一搜"
        )

        fun isServiceEnabled(context: Context): Boolean {
            if (instanceRef?.get() != null) return true
            return try {
                val expected = ComponentName(context, YuRunChatReaderService::class.java).flattenToString()
                val enabled = Settings.Secure.getString(
                    context.contentResolver,
                    Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES
                ).orEmpty()
                enabled.split(':').any {
                    it.equals(expected, ignoreCase = true) ||
                        it.endsWith("/.yurun.YuRunChatReaderService", ignoreCase = true) ||
                        it.endsWith("YuRunChatReaderService", ignoreCase = true)
                }
            } catch (_: Exception) {
                false
            }
        }

        fun openAccessibilitySettings(context: Context) {
            try {
                val intent = Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS).apply {
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                }
                context.startActivity(intent)
                Toast.makeText(
                    context,
                    "请在「已下载的应用 / 无障碍」中找到并开启「语润屏幕读消息」",
                    Toast.LENGTH_LONG
                ).show()
            } catch (_: Exception) {
                Toast.makeText(context, "请前往系统设置 → 快捷与辅助 → 无障碍中开启语润", Toast.LENGTH_LONG).show()
            }
        }

        /**
         * 实时读取当前屏幕聊天对话；若键盘短暂遮挡则自动使用最近 5 分钟内缓存的对话快照
         */
        fun captureChatContext(currentInputText: String = ""): ChatScreenSnapshot? {
            val svc = instanceRef?.get()
            if (svc != null) {
                val live = svc.extractFromWindows(excludeInputText = currentInputText)
                if (live != null && live.messages.isNotEmpty()) {
                    cachedSnapshot = live
                    return live
                }
            }
            val snap = cachedSnapshot
            if (snap != null && System.currentTimeMillis() - snap.timestamp <= 5 * 60 * 1000L) {
                return snap
            }
            return null
        }
    }
}
