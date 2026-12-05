package org.fcitx.fcitx5.android.yurun

import android.content.ClipboardManager as SystemClipboardManager
import android.content.Context
import android.content.Intent
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.text.TextUtils
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.ExtractedTextRequest
import android.widget.GridLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import org.fcitx.fcitx5.android.data.clipboard.ClipboardManager
import org.fcitx.fcitx5.android.input.FcitxInputMethodService
import org.fcitx.fcitx5.android.input.dependency.inputMethodService
import org.fcitx.fcitx5.android.input.dependency.theme
import org.fcitx.fcitx5.android.input.keyboard.KeyboardWindow
import org.fcitx.fcitx5.android.input.wm.InputWindow
import org.fcitx.fcitx5.android.input.wm.InputWindowManager
import org.mechdancer.dependency.manager.must
import splitties.dimensions.dp

/**
 * 跨面板持久化的润色会话状态：
 * 即使开启了「润色后自动切回键盘」或用户临时收起再点开 AI✦，
 * 依然保留本次润色前的原文、上次润色结果与对象，保证「撤回原文 / 换一版 / 更简短 / 更委婉」随时可用。
 */
object YuRunPolishSession {
    var originalText: String? = null
    var lastPolishedText: String? = null
    var lastPersona: YuRunPersona? = null
    var savedByClearAll: Boolean = false
    var savedAtMs: Long = 0L

    fun markSavedFromClearAll(text: String) {
        originalText = text
        lastPolishedText = null
        savedByClearAll = true
        savedAtMs = System.currentTimeMillis()
    }

    fun clear() {
        originalText = null
        lastPolishedText = null
        savedByClearAll = false
        savedAtMs = 0L
    }
}

class YuRunAiWindow : InputWindow.ExtendedInputWindow<YuRunAiWindow>() {

    private val service: FcitxInputMethodService by manager.inputMethodService()
    private val windowManager: InputWindowManager by manager.must()
    private val theme by manager.theme()

    private val repository by lazy { YuRunRepository(context) }
    private var aiJob: Job? = null

    private var replyMode = false
    private var memoryMode = false
    private var preferClipboardInReply = false
    private var activeScreenSnapshot: ChatScreenSnapshot? = null

    private lateinit var tvStatus: TextView
    private lateinit var replyContextBar: LinearLayout
    private lateinit var tvReplyContext: TextView
    private lateinit var btnReplySourcePrimary: TextView
    private lateinit var btnReplySourceSecondary: TextView
    private lateinit var personaGrid: GridLayout
    private lateinit var suggestionsScroll: ScrollView
    private lateinit var suggestionsContainer: LinearLayout
    private lateinit var bottomBar: LinearLayout
    private lateinit var btnUndo: TextView
    private lateinit var btnRegen: TextView
    private lateinit var btnShorter: TextView
    private lateinit var btnSofter: TextView
    private var btnModeSwitch: TextView? = null

    override val title: String = "✦ 语润 AI"

    override fun onCreateBarExtension(): View {
        return LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, 0, context.dp(6), 0)

            val modeBtn = createBarPill(if (replyMode) "润色模式" else "帮我回", filled = true) {
                memoryMode = false
                replyMode = !replyMode
                preferClipboardInReply = false
                updateModeUi()
            }
            btnModeSwitch = modeBtn
            addView(modeBtn)

            val btnMemory = createBarPill("记忆", filled = false) {
                memoryMode = !memoryMode
                if (memoryMode) {
                    replyMode = false
                    renderMemoryPhrases()
                } else {
                    updateModeUi()
                }
            }
            (btnMemory.layoutParams as LinearLayout.LayoutParams).marginStart = context.dp(5)
            addView(btnMemory)

            val btnSettings = createBarPill("设置", filled = false) {
                val intent = Intent(context, YuRunHomeActivity::class.java).apply {
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    putExtra(YuRunHomeActivity.EXTRA_TAB, YuRunHomeActivity.TAB_AI)
                }
                context.startActivity(intent)
            }
            (btnSettings.layoutParams as LinearLayout.LayoutParams).marginStart = context.dp(5)
            addView(btnSettings)
        }
    }

    override fun onCreateView(): View {
        val root = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(theme.keyboardColor)
            setPadding(context.dp(10), context.dp(6), context.dp(10), context.dp(8))
        }

        tvStatus = TextView(context).apply {
            setTextColor(theme.altKeyTextColor)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            setPadding(context.dp(4), 0, context.dp(4), context.dp(6))
        }
        root.addView(tvStatus, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))

        // 帮我回模式专属：屏幕聊天上下文卡片（自动读屏 / 一键开启读屏 / 切换剪贴板）
        replyContextBar = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            visibility = View.GONE
            background = roundedBg(theme.keyBackgroundColor, 12f, theme.dividerColor)
            setPadding(context.dp(10), context.dp(6), context.dp(8), context.dp(6))
        }
        tvReplyContext = TextView(context).apply {
            setTextColor(theme.keyTextColor)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f)
            maxLines = 2
            ellipsize = TextUtils.TruncateAt.END
        }
        btnReplySourcePrimary = TextView(context).apply {
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f)
            typeface = Typeface.DEFAULT_BOLD
            gravity = Gravity.CENTER
            setPadding(context.dp(8), context.dp(4), context.dp(8), context.dp(4))
        }
        btnReplySourceSecondary = TextView(context).apply {
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f)
            gravity = Gravity.CENTER
            setPadding(context.dp(7), context.dp(4), context.dp(7), context.dp(4))
        }
        replyContextBar.addView(tvReplyContext, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
            marginEnd = context.dp(6)
        })
        replyContextBar.addView(btnReplySourcePrimary, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        replyContextBar.addView(btnReplySourceSecondary, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
            marginStart = context.dp(4)
        })
        root.addView(replyContextBar, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
            bottomMargin = context.dp(6)
        })

        // 对象 3 列网格
        personaGrid = GridLayout(context).apply {
            columnCount = 3
        }
        val gridScroll = ScrollView(context).apply {
            addView(personaGrid, ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        }
        root.addView(gridScroll, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))

        // 帮我回：3 条候选回复区（默认隐藏）
        suggestionsContainer = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
        }
        suggestionsScroll = ScrollView(context).apply {
            visibility = View.GONE
            addView(suggestionsContainer, ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        }
        root.addView(suggestionsScroll, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))

        // 底部微调按钮栏
        bottomBar = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, context.dp(6), 0, 0)
        }
        btnUndo = createActionButton("撤回原文") {
            aiJob?.cancel()
            val raw = YuRunPolishSession.originalText
            if (raw.isNullOrBlank()) {
                setStatus("暂无可撤回的原文记录")
                return@createActionButton
            }
            replaceInputText(raw)
            YuRunPolishSession.lastPolishedText = null
            setStatus("已撤回原文：${raw.replace("\n", " ").take(20)}")
            btnUndo.isEnabled = false
            btnUndo.alpha = 0.4f
            listOf(btnRegen, btnShorter, btnSofter).forEach {
                it.isEnabled = true
                it.alpha = 1f
            }
        }
        btnRegen = createActionButton("换一版") {
            runModifierPolish(YuRunModifier.REGENERATE)
        }
        btnShorter = createActionButton("更简短") {
            runModifierPolish(YuRunModifier.SHORTER)
        }
        btnSofter = createActionButton("更委婉") {
            runModifierPolish(YuRunModifier.SOFTER)
        }
        listOf(btnUndo, btnRegen, btnShorter, btnSofter).forEachIndexed { idx, btn ->
            val lp = LinearLayout.LayoutParams(0, context.dp(34), 1f).apply {
                if (idx > 0) marginStart = context.dp(6)
            }
            bottomBar.addView(btn, lp)
        }
        root.addView(bottomBar, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))

        return root
    }

    override fun onAttached() {
        replyMode = false
        memoryMode = false
        preferClipboardInReply = false
        // 如果当前输入框已经清空且不是刚刚长按退格一键清空的，则自动重置上次润色历史
        val current = getCurrentInputText().trim()
        val keepClearUndo = YuRunPolishSession.savedByClearAll &&
            (System.currentTimeMillis() - YuRunPolishSession.savedAtMs) <= 120_000L
        if (current.isEmpty() && !keepClearUndo) {
            YuRunPolishSession.clear()
        }
        populatePersonaCards()
        updateModeUi()
        refreshModifierButtons()
    }

    override fun onDetached() {
        aiJob?.cancel()
        btnModeSwitch = null
    }

    private fun populatePersonaCards() {
        personaGrid.removeAllViews()
        val personas = repository.getPersonas()
        personas.forEach { persona ->
            val card = LinearLayout(context).apply {
                orientation = LinearLayout.VERTICAL
                gravity = Gravity.CENTER
                background = roundedBg(theme.keyBackgroundColor, 14f, theme.dividerColor)
                setPadding(context.dp(6), context.dp(9), context.dp(6), context.dp(9))
                setOnClickListener {
                    if (replyMode) {
                        runSuggestReplies(persona)
                    } else {
                        runPolish(persona, YuRunModifier.NONE)
                    }
                }
            }
            val tvIcon = TextView(context).apply {
                text = persona.icon
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 19f)
                gravity = Gravity.CENTER
            }
            val tvName = TextView(context).apply {
                text = persona.name
                setTextColor(theme.keyTextColor)
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
                typeface = Typeface.DEFAULT_BOLD
                maxLines = 1
                ellipsize = TextUtils.TruncateAt.END
                gravity = Gravity.CENTER
            }
            val tvSub = TextView(context).apply {
                text = persona.subtitle
                setTextColor(theme.altKeyTextColor)
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 10f)
                maxLines = 1
                ellipsize = TextUtils.TruncateAt.END
                gravity = Gravity.CENTER
            }
            card.addView(tvIcon)
            card.addView(tvName)
            card.addView(tvSub)

            val lp = GridLayout.LayoutParams().apply {
                width = 0
                height = ViewGroup.LayoutParams.WRAP_CONTENT
                columnSpec = GridLayout.spec(GridLayout.UNDEFINED, 1f)
                val m = context.dp(4)
                setMargins(m, m, m, m)
            }
            personaGrid.addView(card, lp)
        }
    }

    private fun updateModeUi() {
        showSuggestionsView(false)
        if (replyMode) {
            btnModeSwitch?.text = "润色模式"
            replyContextBar.visibility = View.VISIBLE
            bottomBar.visibility = View.GONE
            refreshReplyContextUi()
        } else {
            btnModeSwitch?.text = "帮我回"
            replyContextBar.visibility = View.GONE
            bottomBar.visibility = View.VISIBLE
            val current = getCurrentInputText().trim()
            val hasOrig = !YuRunPolishSession.originalText.isNullOrBlank()
            when {
                current.isBlank() -> setStatus(
                    if (hasOrig) "刚刚清空了内容，点下方「撤回原文」可立即恢复"
                    else "打完大白话点对象一键润色，或点右上角「帮我回 / 记忆」"
                )
                hasOrig && current == YuRunPolishSession.lastPolishedText -> {
                    val pName = YuRunPolishSession.lastPersona?.name ?: "AI"
                    setStatus("当前为「$pName」润色版，可点下方撤回原文或微调")
                }
                else -> setStatus("待润色：${current.replace("\n", " ").take(26)}")
            }
            refreshModifierButtons()
        }
    }

    private fun refreshReplyContextUi() {
        val accessEnabled = YuRunChatReaderService.isServiceEnabled(context)
        val currentDraft = getCurrentInputText().trim()
        activeScreenSnapshot = if (accessEnabled && !preferClipboardInReply) {
            YuRunChatReaderService.captureChatContext(currentDraft)
        } else {
            null
        }
        val snap = activeScreenSnapshot
        val clip = readLatestClipboard()

        if (!accessEnabled) {
            // 未开启无障碍读屏：展示一键开启引导 + 剪贴板兜底
            tvReplyContext.text = if (clip.isNotBlank()) {
                "📋 当前读剪贴板：${clip.replace("\n", " ").take(20)}\n开启读屏后可直接看懂微信聊天记录"
            } else {
                "👁 开启「屏幕读消息」即可直接看懂微信聊天框，无需手动复制"
            }
            btnReplySourcePrimary.text = "开启读屏 ›"
            btnReplySourcePrimary.background = roundedBg(theme.accentKeyBackgroundColor, 10f, 0)
            btnReplySourcePrimary.setTextColor(theme.accentKeyTextColor)
            btnReplySourcePrimary.setOnClickListener {
                YuRunChatReaderService.openAccessibilitySettings(context)
            }
            btnReplySourceSecondary.visibility = View.GONE
            setStatus(
                if (clip.isNotBlank()) "帮我回：点下方对象生成 3 条回复（或点右侧开启自动读屏）"
                else "帮我回：请点「开启读屏」自动识别聊天框，或先复制对方消息"
            )
            return
        }

        if (!preferClipboardInReply && snap != null && snap.messages.isNotEmpty()) {
            val preview = snap.latestIncoming.replace("\n", " ").take(24)
            tvReplyContext.text = "💬 已看懂屏幕对话（${snap.messages.size} 条）\n对方：$preview"
            btnReplySourcePrimary.text = "刷新"
            btnReplySourcePrimary.background = roundedBg(theme.accentKeyBackgroundColor, 10f, 0)
            btnReplySourcePrimary.setTextColor(theme.accentKeyTextColor)
            btnReplySourcePrimary.setOnClickListener {
                preferClipboardInReply = false
                refreshReplyContextUi()
            }
            btnReplySourceSecondary.visibility = View.VISIBLE
            btnReplySourceSecondary.text = "剪贴板"
            btnReplySourceSecondary.background = roundedBg(theme.keyboardColor, 10f, theme.dividerColor)
            btnReplySourceSecondary.setTextColor(theme.altKeyTextColor)
            btnReplySourceSecondary.setOnClickListener {
                preferClipboardInReply = true
                refreshReplyContextUi()
            }
            setStatus("帮我回：已自动读取当前聊天记录，点下方对象生成 3 条回复")
        } else if (preferClipboardInReply) {
            tvReplyContext.text = if (clip.isNotBlank()) {
                "📋 已切至剪贴板：${clip.replace("\n", " ").take(26)}"
            } else {
                "📋 剪贴板为空，可切换回自动读取屏幕对话"
            }
            btnReplySourcePrimary.text = "切回读屏"
            btnReplySourcePrimary.background = roundedBg(theme.accentKeyBackgroundColor, 10f, 0)
            btnReplySourcePrimary.setTextColor(theme.accentKeyTextColor)
            btnReplySourcePrimary.setOnClickListener {
                preferClipboardInReply = false
                refreshReplyContextUi()
            }
            btnReplySourceSecondary.visibility = View.GONE
            setStatus("帮我回（剪贴板模式）：点下方对象生成 3 条回复")
        } else {
            // 无障碍已开启，但当前界面未检测到聊天消息
            tvReplyContext.text = if (clip.isNotBlank()) {
                "未检测到聊天泡，已自动回退剪贴板：${clip.replace("\n", " ").take(20)}"
            } else {
                "未读取到聊天记录，请确认停留在微信聊天页后点「刷新」"
            }
            btnReplySourcePrimary.text = "刷新读屏"
            btnReplySourcePrimary.background = roundedBg(theme.accentKeyBackgroundColor, 10f, 0)
            btnReplySourcePrimary.setTextColor(theme.accentKeyTextColor)
            btnReplySourcePrimary.setOnClickListener {
                preferClipboardInReply = false
                refreshReplyContextUi()
            }
            btnReplySourceSecondary.visibility = View.GONE
            setStatus("帮我回：点「刷新读屏」获取聊天记录，再选对象")
        }
    }

    private fun runModifierPolish(modifier: YuRunModifier) {
        val persona = YuRunPolishSession.lastPersona ?: repository.getPersonas().firstOrNull() ?: return
        runPolish(persona, modifier)
    }

    private fun runPolish(persona: YuRunPersona, modifier: YuRunModifier) {
        val currentInput = getCurrentInputText().trim()
        val raw = if (modifier == YuRunModifier.NONE) {
            if (currentInput.isBlank()) {
                setStatus("当前输入框为空，请先输入大白话")
                return
            }
            // 若用户连续切换不同对象（如先点「领导」不满意，再直接点「同事」），始终保留最初那句原文！
            if (YuRunPolishSession.originalText.isNullOrBlank() ||
                currentInput != YuRunPolishSession.lastPolishedText
            ) {
                YuRunPolishSession.originalText = currentInput
            }
            YuRunPolishSession.originalText!!
        } else {
            val existingOrig = YuRunPolishSession.originalText
            when {
                !existingOrig.isNullOrBlank() -> existingOrig
                currentInput.isNotBlank() -> {
                    YuRunPolishSession.originalText = currentInput
                    currentInput
                }
                else -> {
                    setStatus("当前输入框为空，请先输入内容")
                    return
                }
            }
        }

        val previousResult = if (modifier == YuRunModifier.NONE) {
            null
        } else {
            YuRunPolishSession.lastPolishedText ?: currentInput.takeIf { it != raw }
        }

        YuRunPolishSession.lastPersona = persona
        val cfg = repository.getApiConfig()
        aiJob?.cancel()
        // 开始润色即刻解锁「撤回原文」，随时可打断并还原
        refreshModifierButtons()
        setStatus("正在按「${persona.name}」风格${if (modifier == YuRunModifier.NONE) "润色" else modifier.label}…")

        aiJob = service.lifecycleScope.launch {
            val res = YuRunAiClient.polishStream(
                config = cfg,
                rawText = raw,
                persona = persona,
                modifier = modifier,
                previousResult = previousResult,
                onPartial = { partial ->
                    if (partial.isNotBlank()) {
                        YuRunPolishSession.lastPolishedText = partial
                        replaceInputText(partial)
                        if (!btnUndo.isEnabled) refreshModifierButtons()
                        setStatus("✦ 生成中：${partial.replace("\n", " ").take(22)}…")
                    }
                }
            )
            res.onSuccess { polished ->
                YuRunPolishSession.lastPolishedText = polished
                replaceInputText(polished)
                refreshModifierButtons()
                setStatus("已替换为「${persona.name}」版 · 不满意可点下方撤回或微调")
                if (cfg.autoReturnToKeyboard && modifier == YuRunModifier.NONE) {
                    windowManager.attachWindow(KeyboardWindow)
                }
            }.onFailure { err ->
                refreshModifierButtons()
                setStatus(err.message ?: "润色失败，请检查设置页 API 配置")
            }
        }
    }

    private fun runSuggestReplies(persona: YuRunPersona) {
        val currentDraft = getCurrentInputText().trim()
        val accessEnabled = YuRunChatReaderService.isServiceEnabled(context)
        if (accessEnabled && !preferClipboardInReply) {
            activeScreenSnapshot = YuRunChatReaderService.captureChatContext(currentDraft)
        }
        val screenText = if (!preferClipboardInReply) activeScreenSnapshot?.formattedContext.orEmpty() else ""
        val contextSource = screenText.ifBlank { readLatestClipboard() }

        if (contextSource.isBlank()) {
            setStatus(
                if (accessEnabled) "未读到聊天记录，请点上方「刷新读屏」或复制对方消息"
                else "请点上方「开启读屏」自动识别微信消息，或先复制对方消息"
            )
            return
        }

        val cfg = repository.getApiConfig()
        aiJob?.cancel()
        val sourceLabel = if (screenText.isNotBlank()) "屏幕对话" else "剪贴板"
        setStatus("已读取$sourceLabel，正在为「${persona.name}」生成 3 条高情商回复…")

        aiJob = service.lifecycleScope.launch {
            val res = YuRunAiClient.suggestReplies(cfg, contextSource, persona, currentDraft)
            res.onSuccess { list ->
                renderSuggestions(list, persona)
                setStatus("点选任意一条直接填入输入框")
            }.onFailure { err ->
                setStatus(err.message ?: "生成回复失败，请检查设置")
            }
        }
    }

    private fun renderSuggestions(list: List<YuRunReplySuggestion>, persona: YuRunPersona) {
        suggestionsContainer.removeAllViews()
        list.forEach { item ->
            val card = LinearLayout(context).apply {
                orientation = LinearLayout.VERTICAL
                background = roundedBg(theme.keyBackgroundColor, 14f, theme.dividerColor)
                setPadding(context.dp(12), context.dp(9), context.dp(12), context.dp(9))
                setOnClickListener {
                    val before = getCurrentInputText().trim()
                    if (before.isNotEmpty()) {
                        YuRunPolishSession.originalText = before
                    }
                    YuRunPolishSession.lastPolishedText = item.content
                    YuRunPolishSession.lastPersona = persona
                    replaceInputText(item.content)
                    showSuggestionsView(false)
                    windowManager.attachWindow(KeyboardWindow)
                }
            }
            val tvBadge = TextView(context).apply {
                text = "${item.style}  ·  点击填入 ›"
                setTextColor(theme.accentKeyBackgroundColor)
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f)
                typeface = Typeface.DEFAULT_BOLD
            }
            val tvContent = TextView(context).apply {
                text = item.content
                setTextColor(theme.keyTextColor)
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
                setPadding(0, context.dp(3), 0, 0)
            }
            card.addView(tvBadge)
            card.addView(tvContent)

            val lp = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                bottomMargin = context.dp(6)
            }
            suggestionsContainer.addView(card, lp)
        }
        val btnBackGrid = createActionButton("← 返回重选对象") {
            showSuggestionsView(false)
            refreshReplyContextUi()
        }
        suggestionsContainer.addView(
            btnBackGrid,
            LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, context.dp(34))
        )
        showSuggestionsView(true)
    }

    private fun renderMemoryPhrases() {
        suggestionsContainer.removeAllViews()
        val items = YuRunMemoryManager.getTopPhrases(context, limit = 15)
        if (items.isEmpty()) {
            suggestionsContainer.addView(TextView(context).apply {
                text = "暂无已记忆的高频词句。\n日常使用拼音/语音打字后会自动学习你的常用表达，也可以在「设置 → 输入法记忆」里添加拼音快捷短语。"
                setTextColor(theme.altKeyTextColor)
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f)
                setPadding(context.dp(8), context.dp(16), context.dp(8), context.dp(16))
            })
        } else {
            items.forEach { item ->
                val row = LinearLayout(context).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.CENTER_VERTICAL
                    background = roundedBg(theme.keyBackgroundColor, 12f, theme.dividerColor)
                    setPadding(context.dp(12), context.dp(8), context.dp(10), context.dp(8))
                    setOnClickListener {
                        service.currentInputConnection?.finishComposingText()
                        service.commitText(item.text)
                        YuRunMemoryManager.recordCommittedText(context, item.text)
                        memoryMode = false
                        windowManager.attachWindow(KeyboardWindow)
                    }
                }
                row.addView(TextView(context).apply {
                    text = item.text
                    setTextColor(theme.keyTextColor)
                    setTextSize(TypedValue.COMPLEX_UNIT_SP, 13.5f)
                    maxLines = 1
                    ellipsize = TextUtils.TruncateAt.END
                }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
                row.addView(TextView(context).apply {
                    text = "×${item.count}"
                    setTextColor(theme.altKeyTextColor)
                    setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f)
                    setPadding(context.dp(6), 0, 0, 0)
                })
                suggestionsContainer.addView(
                    row,
                    LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                        bottomMargin = context.dp(5)
                    }
                )
            }
        }
        val btnBack = createActionButton("← 返回润色面板") {
            memoryMode = false
            updateModeUi()
        }
        suggestionsContainer.addView(
            btnBack,
            LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, context.dp(34))
        )
        setStatus("输入法记忆（已记 ${YuRunMemoryManager.getCount(context)} 条 · 点选直接上屏）")
        showSuggestionsView(true)
    }

    private fun showSuggestionsView(show: Boolean) {
        (personaGrid.parent as? View)?.visibility = if (show) View.GONE else View.VISIBLE
        suggestionsScroll.visibility = if (show) View.VISIBLE else View.GONE
        replyContextBar.visibility = if (!show && replyMode) View.VISIBLE else View.GONE
        bottomBar.visibility = if (!show && !replyMode) View.VISIBLE else View.GONE
    }

    private fun getCurrentInputText(): String {
        val ic = service.currentInputConnection ?: return ""
        val before = ic.getTextBeforeCursor(5000, 0)?.toString().orEmpty()
        val after = ic.getTextAfterCursor(5000, 0)?.toString().orEmpty()
        val combined = before + after
        if (combined.isNotEmpty()) return combined
        val extracted = ic.getExtractedText(ExtractedTextRequest(), 0)
        return extracted?.text?.toString().orEmpty()
    }

    private fun replaceInputText(newText: String) {
        val ic = service.currentInputConnection ?: return
        ic.beginBatchEdit()
        try {
            ic.finishComposingText()
            val beforeLen = ic.getTextBeforeCursor(5000, 0)?.length ?: 0
            val afterLen = ic.getTextAfterCursor(5000, 0)?.length ?: 0
            if (beforeLen > 0 || afterLen > 0) {
                ic.deleteSurroundingText(beforeLen, afterLen)
            } else {
                val extracted = ic.getExtractedText(ExtractedTextRequest(), 0)
                if (extracted?.text != null && extracted.text.isNotEmpty()) {
                    ic.setSelection(0, extracted.text.length)
                }
            }
            ic.commitText(newText, 1)
        } finally {
            ic.endBatchEdit()
        }
    }

    private fun readLatestClipboard(): String {
        val fromFcitx = ClipboardManager.lastEntry?.text?.trim().orEmpty()
        if (fromFcitx.isNotBlank()) return fromFcitx
        return try {
            val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as SystemClipboardManager
            cm.primaryClip?.getItemAt(0)?.coerceToText(context)?.toString()?.trim().orEmpty()
        } catch (_: Exception) {
            ""
        }
    }

    private fun createBarPill(label: String, filled: Boolean, onClick: () -> Unit): TextView {
        return TextView(context).apply {
            text = label
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            typeface = Typeface.DEFAULT_BOLD
            gravity = Gravity.CENTER
            setPadding(context.dp(10), context.dp(4), context.dp(10), context.dp(4))
            if (filled) {
                background = roundedBg(theme.accentKeyBackgroundColor, 14f, 0)
                setTextColor(theme.accentKeyTextColor)
            } else {
                background = roundedBg(theme.keyBackgroundColor, 14f, theme.dividerColor)
                setTextColor(theme.keyTextColor)
            }
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, context.dp(28))
            setOnClickListener { onClick() }
        }
    }

    private fun createActionButton(label: String, onClick: () -> Unit): TextView {
        return TextView(context).apply {
            text = label
            gravity = Gravity.CENTER
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            setTextColor(theme.keyTextColor)
            background = roundedBg(theme.keyBackgroundColor, 10f, theme.dividerColor)
            setOnClickListener { onClick() }
        }
    }

    private fun refreshModifierButtons() {
        val current = getCurrentInputText().trim()
        val hasOriginal = !YuRunPolishSession.originalText.isNullOrBlank()
        val canUndo = hasOriginal && current != YuRunPolishSession.originalText
        val canModify = hasOriginal || current.isNotBlank()

        btnUndo.isEnabled = canUndo
        btnUndo.alpha = if (canUndo) 1f else 0.4f
        listOf(btnRegen, btnShorter, btnSofter).forEach {
            it.isEnabled = canModify
            it.alpha = if (canModify) 1f else 0.4f
        }
    }

    private fun roundedBg(fillColor: Int, radiusDp: Float, strokeColor: Int): GradientDrawable {
        return GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = context.dp(radiusDp)
            setColor(fillColor)
            if (strokeColor != 0) setStroke(context.dp(1), strokeColor)
        }
    }

    private fun setStatus(msg: String) {
        tvStatus.text = msg
    }
}
