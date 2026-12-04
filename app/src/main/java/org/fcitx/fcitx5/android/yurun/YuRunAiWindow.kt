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

class YuRunAiWindow : InputWindow.ExtendedInputWindow<YuRunAiWindow>() {

    private val service: FcitxInputMethodService by manager.inputMethodService()
    private val windowManager: InputWindowManager by manager.must()
    private val theme by manager.theme()

    private val repository by lazy { YuRunRepository(context) }
    private var aiJob: Job? = null

    private var replyMode = false
    private var lastRawText: String? = null
    private var lastPolishedText: String? = null
    private var lastPersona: YuRunPersona? = null

    private lateinit var tvStatus: TextView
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
                replyMode = !replyMode
                updateModeUi()
            }
            btnModeSwitch = modeBtn
            addView(modeBtn)

            val btnSettings = createBarPill("设置", filled = false) {
                val intent = Intent(context, YuRunHomeActivity::class.java).apply {
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    putExtra(YuRunHomeActivity.EXTRA_TAB, YuRunHomeActivity.TAB_AI)
                }
                context.startActivity(intent)
            }
            (btnSettings.layoutParams as LinearLayout.LayoutParams).marginStart = context.dp(6)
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
            val raw = lastRawText ?: return@createActionButton
            replaceInputText(raw)
            setStatus("已撤回原文")
            setModifiersEnabled(undo = false, regen = lastPersona != null)
        }
        btnRegen = createActionButton("换一版") {
            lastPersona?.let { runPolish(it, YuRunModifier.REGENERATE) }
        }
        btnShorter = createActionButton("更简短") {
            lastPersona?.let { runPolish(it, YuRunModifier.SHORTER) }
        }
        btnSofter = createActionButton("更委婉") {
            lastPersona?.let { runPolish(it, YuRunModifier.SOFTER) }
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
        setModifiersEnabled(undo = false, regen = false)
        populatePersonaCards()
        updateModeUi()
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
                setPadding(context.dp(6), context.dp(10), context.dp(6), context.dp(10))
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
            val clip = readLatestClipboard()
            if (clip.isBlank()) {
                setStatus("帮回模式：先复制对方微信消息，再点下方对象生成 3 条回复")
            } else {
                setStatus("帮回剪贴板：${clip.replace("\n", " ").take(24)}")
            }
        } else {
            btnModeSwitch?.text = "帮我回"
            val current = getCurrentInputText()
            if (current.isBlank()) {
                setStatus("打完大白话点对象一键替换，或点右上角「帮我回」")
            } else {
                setStatus("待润色：${current.replace("\n", " ").take(26)}")
            }
        }
    }

    private fun runPolish(persona: YuRunPersona, modifier: YuRunModifier) {
        val raw = if (modifier == YuRunModifier.NONE) {
            val current = getCurrentInputText().trim()
            if (current.isBlank()) {
                setStatus("当前输入框为空，请先输入大白话")
                return
            }
            lastRawText = current
            lastPolishedText = null
            current
        } else {
            lastRawText ?: getCurrentInputText().trim()
        }

        lastPersona = persona
        val cfg = repository.getApiConfig()
        aiJob?.cancel()
        setStatus("正在按「${persona.name}」风格${if (modifier == YuRunModifier.NONE) "润色" else modifier.label}…")

        aiJob = service.lifecycleScope.launch {
            val res = YuRunAiClient.polishStream(
                config = cfg,
                rawText = raw,
                persona = persona,
                modifier = modifier,
                previousResult = if (modifier == YuRunModifier.NONE) null else lastPolishedText,
                onPartial = { partial ->
                    if (partial.isNotBlank()) {
                        replaceInputText(partial)
                        setStatus("✦ 生成中：${partial.replace("\n", " ").take(22)}…")
                    }
                }
            )
            res.onSuccess { polished ->
                lastPolishedText = polished
                replaceInputText(polished)
                setModifiersEnabled(undo = !lastRawText.isNullOrBlank(), regen = true)
                setStatus("已替换为「${persona.name}」版本（可撤回或微调）")
                if (cfg.autoReturnToKeyboard && modifier == YuRunModifier.NONE) {
                    windowManager.attachWindow(KeyboardWindow)
                }
            }.onFailure { err ->
                setStatus(err.message ?: "润色失败，请检查设置页 API 配置")
            }
        }
    }

    private fun runSuggestReplies(persona: YuRunPersona) {
        val clip = readLatestClipboard()
        if (clip.isBlank()) {
            setStatus("请先长按复制对方发来的微信消息，再点对象")
            return
        }
        val intentHint = getCurrentInputText().trim()
        val cfg = repository.getApiConfig()
        aiJob?.cancel()
        setStatus("正在为「${persona.name}」生成 3 条高情商回复…")

        aiJob = service.lifecycleScope.launch {
            val res = YuRunAiClient.suggestReplies(cfg, clip, persona, intentHint)
            res.onSuccess { list ->
                renderSuggestions(list)
                setStatus("点选任意一条直接填入输入框")
            }.onFailure { err ->
                setStatus(err.message ?: "生成回复失败，请检查设置")
            }
        }
    }

    private fun renderSuggestions(list: List<YuRunReplySuggestion>) {
        suggestionsContainer.removeAllViews()
        list.forEach { item ->
            val card = LinearLayout(context).apply {
                orientation = LinearLayout.VERTICAL
                background = roundedBg(theme.keyBackgroundColor, 14f, theme.dividerColor)
                setPadding(context.dp(12), context.dp(9), context.dp(12), context.dp(9))
                setOnClickListener {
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
        }
        suggestionsContainer.addView(
            btnBackGrid,
            LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, context.dp(34))
        )
        showSuggestionsView(true)
    }

    private fun showSuggestionsView(show: Boolean) {
        (personaGrid.parent as? View)?.visibility = if (show) View.GONE else View.VISIBLE
        suggestionsScroll.visibility = if (show) View.VISIBLE else View.GONE
        bottomBar.visibility = if (show) View.GONE else View.VISIBLE
    }

    private fun getCurrentInputText(): String {
        val ic = service.currentInputConnection ?: return ""
        val extracted = ic.getExtractedText(ExtractedTextRequest(), 0)
        if (extracted?.text != null) return extracted.text.toString()
        val before = ic.getTextBeforeCursor(5000, 0)?.toString().orEmpty()
        val after = ic.getTextAfterCursor(5000, 0)?.toString().orEmpty()
        return before + after
    }

    private fun replaceInputText(newText: String) {
        val ic = service.currentInputConnection ?: return
        ic.beginBatchEdit()
        try {
            val extracted = ic.getExtractedText(ExtractedTextRequest(), 0)
            if (extracted?.text != null) {
                ic.setSelection(0, extracted.text.length)
                ic.commitText(newText, 1)
            } else {
                val beforeLen = ic.getTextBeforeCursor(5000, 0)?.length ?: 0
                val afterLen = ic.getTextAfterCursor(5000, 0)?.length ?: 0
                if (beforeLen > 0 || afterLen > 0) {
                    ic.deleteSurroundingText(beforeLen, afterLen)
                } else {
                    ic.performContextMenuAction(android.R.id.selectAll)
                }
                ic.commitText(newText, 1)
            }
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

    private fun setModifiersEnabled(undo: Boolean, regen: Boolean) {
        btnUndo.isEnabled = undo
        btnUndo.alpha = if (undo) 1f else 0.4f
        listOf(btnRegen, btnShorter, btnSofter).forEach {
            it.isEnabled = regen
            it.alpha = if (regen) 1f else 0.4f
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
