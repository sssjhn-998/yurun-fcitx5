package org.fcitx.fcitx5.android.yurun

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.DashPathEffect
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PointF
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.util.TypedValue
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.ExtractedTextRequest
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import org.fcitx.fcitx5.android.core.FcitxKeyMapping
import org.fcitx.fcitx5.android.core.KeyStates
import org.fcitx.fcitx5.android.core.KeySym
import org.fcitx.fcitx5.android.input.FcitxInputMethodService
import org.fcitx.fcitx5.android.input.dependency.inputMethodService
import org.fcitx.fcitx5.android.input.dependency.theme
import org.fcitx.fcitx5.android.input.keyboard.KeyboardWindow
import org.fcitx.fcitx5.android.input.wm.InputWindow
import org.fcitx.fcitx5.android.input.wm.InputWindowManager
import org.mechdancer.dependency.manager.must
import splitties.dimensions.dp

/**
 * 键盘内原生中文手写面板（100% 离线、零延迟、苹果极简画布 + 顶部 12 字候选条）
 */
class YuRunHandwritingWindow : InputWindow.ExtendedInputWindow<YuRunHandwritingWindow>() {

    private val service: FcitxInputMethodService by manager.inputMethodService()
    private val windowManager: InputWindowManager by manager.must()
    private val theme by manager.theme()

    private lateinit var candidateRow: LinearLayout
    private lateinit var candidateScroll: HorizontalScrollView
    private lateinit var canvasView: HandwritingCanvasView
    private var recognizeJob: Job? = null

    override val title: String = "✍ 语润手写"

    override fun onCreateBarExtension(): View {
        return LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, 0, context.dp(6), 0)

            val btnClear = createBarPill("重写", filled = false) {
                clearCanvasAndCandidates()
            }
            addView(btnClear)

            val btnBack = createBarPill("26键", filled = true) {
                windowManager.attachWindow(KeyboardWindow)
            }
            (btnBack.layoutParams as LinearLayout.LayoutParams).marginStart = context.dp(6)
            addView(btnBack)
        }
    }

    override fun onCreateView(): View {
        val root = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(theme.keyboardColor)
            setPadding(context.dp(8), context.dp(4), context.dp(8), context.dp(6))
        }

        // 顶部手写候选词横条
        candidateRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        candidateScroll = HorizontalScrollView(context).apply {
            isHorizontalScrollBarEnabled = false
            background = roundedBg(theme.keyBackgroundColor, 10f, theme.dividerColor)
            setPadding(context.dp(6), 0, context.dp(6), 0)
            addView(candidateRow, ViewGroup.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.MATCH_PARENT))
        }
        root.addView(candidateScroll, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, context.dp(40)).apply {
            bottomMargin = context.dp(6)
        })

        // 中间全宽苹果风田字格手写画布
        canvasView = HandwritingCanvasView(
            ctx = context,
            inkColor = theme.keyTextColor,
            guideColor = theme.dividerColor,
            bgColor = theme.keyBackgroundColor
        ) { strokes ->
            triggerRecognition(strokes)
        }
        root.addView(canvasView, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))

        // 底部快捷操作栏：撤销一笔 | 重写 | ， | 。 | 退格（长按清空）
        val bottomBar = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, context.dp(6), 0, 0)
        }
        val btnUndoStroke = createBottomBtn("撤销一笔") {
            canvasView.undoLastStroke()
            val remaining = canvasView.currentStrokes()
            if (remaining.isEmpty()) {
                showPlaceholderCandidates("在上方田字格手写中文汉字（支持离线秒识别）")
            } else {
                triggerRecognition(remaining)
            }
        }
        val btnClear = createBottomBtn("重写") {
            clearCanvasAndCandidates()
        }
        val btnComma = createBottomBtn("，") {
            commitChar("，")
        }
        val btnPeriod = createBottomBtn("。") {
            commitChar("。")
        }
        val btnBackspace = createBottomBtn("⌫").apply {
            setOnClickListener {
                service.postFcitxJob {
                    sendKey(KeySym(FcitxKeyMapping.FcitxKey_BackSpace), KeyStates.Virtual)
                }
            }
            setOnLongClickListener {
                clearEntireInputBox()
                true
            }
        }

        bottomBar.addView(btnUndoStroke, LinearLayout.LayoutParams(0, context.dp(34), 1.35f))
        bottomBar.addView(btnClear, LinearLayout.LayoutParams(0, context.dp(34), 1f).apply { marginStart = context.dp(6) })
        bottomBar.addView(btnComma, LinearLayout.LayoutParams(0, context.dp(34), 0.75f).apply { marginStart = context.dp(6) })
        bottomBar.addView(btnPeriod, LinearLayout.LayoutParams(0, context.dp(34), 0.75f).apply { marginStart = context.dp(6) })
        bottomBar.addView(btnBackspace, LinearLayout.LayoutParams(0, context.dp(34), 1f).apply { marginStart = context.dp(6) })
        root.addView(bottomBar, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))

        return root
    }

    override fun onAttached() {
        showPlaceholderCandidates("在上方田字格手写中文汉字（离线 9,500+ 字秒识别）")
        service.lifecycleScope.launch {
            YuRunHandwritingRecognizer.ensureLoaded(context)
        }
    }

    override fun onDetached() {
        recognizeJob?.cancel()
    }

    private fun triggerRecognition(strokes: List<List<PointF>>) {
        recognizeJob?.cancel()
        recognizeJob = service.lifecycleScope.launch {
            val candidates = YuRunHandwritingRecognizer.recognize(context, strokes, limit = 12)
            if (candidates.isEmpty()) {
                showPlaceholderCandidates("继续书写或点「重写」")
            } else {
                renderCandidates(candidates)
            }
        }
    }

    private fun renderCandidates(list: List<String>) {
        candidateRow.removeAllViews()
        list.forEachIndexed { idx, ch ->
            val tv = TextView(context).apply {
                text = ch
                gravity = Gravity.CENTER
                setTextSize(TypedValue.COMPLEX_UNIT_SP, if (idx == 0) 20f else 18f)
                typeface = if (idx == 0) Typeface.DEFAULT_BOLD else Typeface.DEFAULT
                setTextColor(if (idx == 0) theme.accentKeyBackgroundColor else theme.keyTextColor)
                setPadding(context.dp(12), 0, context.dp(12), 0)
                setOnClickListener {
                    commitChar(ch)
                    clearCanvasAndCandidates()
                }
            }
            candidateRow.addView(tv, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.MATCH_PARENT))
            if (idx < list.lastIndex) {
                val sep = View(context).apply { setBackgroundColor(theme.dividerColor) }
                candidateRow.addView(sep, LinearLayout.LayoutParams(context.dp(1), context.dp(18)))
            }
        }
        candidateScroll.scrollTo(0, 0)
    }

    private fun showPlaceholderCandidates(hint: String) {
        candidateRow.removeAllViews()
        candidateRow.addView(TextView(context).apply {
            text = hint
            setTextColor(theme.altKeyTextColor)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f)
            gravity = Gravity.CENTER_VERTICAL
            setPadding(context.dp(6), 0, context.dp(6), 0)
        }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.MATCH_PARENT))
    }

    private fun clearCanvasAndCandidates() {
        recognizeJob?.cancel()
        canvasView.clear()
        showPlaceholderCandidates("在上方田字格手写中文汉字（支持连续书写）")
    }

    private fun commitChar(text: String) {
        service.currentInputConnection?.finishComposingText()
        service.commitText(text)
    }

    private fun clearEntireInputBox() {
        val ic = service.currentInputConnection ?: return
        val before = ic.getTextBeforeCursor(5000, 0)?.toString().orEmpty()
        val after = ic.getTextAfterCursor(5000, 0)?.toString().orEmpty()
        val fullText = (before + after).ifEmpty {
            ic.getExtractedText(ExtractedTextRequest(), 0)?.text?.toString().orEmpty()
        }
        if (fullText.isNotEmpty()) {
            YuRunPolishSession.markSavedFromClearAll(fullText)
            ic.beginBatchEdit()
            try {
                ic.finishComposingText()
                if (before.isNotEmpty() || after.isNotEmpty()) {
                    ic.deleteSurroundingText(before.length, after.length)
                } else {
                    ic.setSelection(0, fullText.length)
                    ic.commitText("", 1)
                }
            } finally {
                ic.endBatchEdit()
            }
            Toast.makeText(context, "已一键清空（点 AI✦ 可撤回原文）", Toast.LENGTH_SHORT).show()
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

    private fun createBottomBtn(label: String, onClick: () -> Unit = {}): TextView {
        return TextView(context).apply {
            text = label
            gravity = Gravity.CENTER
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f)
            setTextColor(theme.keyTextColor)
            background = roundedBg(theme.keyBackgroundColor, 10f, theme.dividerColor)
            setOnClickListener { onClick() }
        }
    }

    private fun roundedBg(fillColor: Int, radiusDp: Float, strokeColor: Int) = GradientDrawable().apply {
        shape = GradientDrawable.RECTANGLE
        cornerRadius = context.dp(radiusDp)
        setColor(fillColor)
        if (strokeColor != 0) setStroke(context.dp(1), strokeColor)
    }

    /**
     * 流畅二次贝塞尔曲线手写画布（带极淡田字格参考线）
     */
    private class HandwritingCanvasView(
        ctx: Context,
        inkColor: Int,
        guideColor: Int,
        bgColor: Int,
        private val onStrokeFinished: (List<List<PointF>>) -> Unit
    ) : View(ctx) {

        private val strokes = mutableListOf<MutableList<PointF>>()
        private val paths = mutableListOf<Path>()
        private var currentPath: Path? = null
        private var currentPoints: MutableList<PointF>? = null
        private var lastX = 0f
        private var lastY = 0f

        private val inkPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = inkColor
            style = Paint.Style.STROKE
            strokeWidth = ctx.dp(4.6f)
            strokeCap = Paint.Cap.ROUND
            strokeJoin = Paint.Join.ROUND
        }

        private val guidePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = guideColor
            alpha = 95
            style = Paint.Style.STROKE
            strokeWidth = ctx.dp(1f)
            pathEffect = DashPathEffect(floatArrayOf(ctx.dp(5f), ctx.dp(5f)), 0f)
        }

        init {
            background = GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                cornerRadius = ctx.dp(14f)
                setColor(bgColor)
                setStroke(ctx.dp(1), guideColor)
            }
        }

        override fun onDraw(canvas: Canvas) {
            super.onDraw(canvas)
            val w = width.toFloat()
            val h = height.toFloat()
            // 极简田字格十字参考线
            canvas.drawLine(w * 0.5f, dp(10f), w * 0.5f, h - dp(10f), guidePaint)
            canvas.drawLine(dp(12f), h * 0.5f, w - dp(12f), h * 0.5f, guidePaint)

            for (p in paths) {
                canvas.drawPath(p, inkPaint)
            }
            currentPath?.let { canvas.drawPath(it, inkPaint) }
        }

        @SuppressLint("ClickableViewAccessibility")
        override fun onTouchEvent(event: MotionEvent): Boolean {
            val x = event.x
            val y = event.y
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    parent?.requestDisallowInterceptTouchEvent(true)
                    val path = Path().apply { moveTo(x, y) }
                    val pts = mutableListOf(PointF(x, y))
                    currentPath = path
                    currentPoints = pts
                    lastX = x
                    lastY = y
                    invalidate()
                    return true
                }
                MotionEvent.ACTION_MOVE -> {
                    val path = currentPath ?: return true
                    val pts = currentPoints ?: return true
                    val dx = x - lastX
                    val dy = y - lastY
                    if (dx * dx + dy * dy >= 6f) {
                        val midX = (x + lastX) * 0.5f
                        val midY = (y + lastY) * 0.5f
                        path.quadTo(lastX, lastY, midX, midY)
                        pts.add(PointF(x, y))
                        lastX = x
                        lastY = y
                        invalidate()
                    }
                    return true
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    val path = currentPath
                    val pts = currentPoints
                    if (path != null && pts != null) {
                        path.lineTo(x, y)
                        pts.add(PointF(x, y))
                        paths.add(path)
                        strokes.add(pts)
                    }
                    currentPath = null
                    currentPoints = null
                    invalidate()
                    onStrokeFinished(strokes.map { it.toList() })
                    return true
                }
            }
            return super.onTouchEvent(event)
        }

        fun undoLastStroke() {
            if (strokes.isNotEmpty()) strokes.removeAt(strokes.lastIndex)
            if (paths.isNotEmpty()) paths.removeAt(paths.lastIndex)
            invalidate()
        }

        fun clear() {
            strokes.clear()
            paths.clear()
            currentPath = null
            currentPoints = null
            invalidate()
        }

        fun currentStrokes(): List<List<PointF>> = strokes.map { it.toList() }
    }
}
