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
 * 极简全屏手写面板（无提示语、无冗余底栏，100% 键盘主体全幅手写画布）
 */
class YuRunHandwritingWindow : InputWindow.ExtendedInputWindow<YuRunHandwritingWindow>() {

    private val service: FcitxInputMethodService by manager.inputMethodService()
    private val windowManager: InputWindowManager by manager.must()
    private val theme by manager.theme()

    private lateinit var candidateRow: LinearLayout
    private lateinit var candidateScroll: HorizontalScrollView
    private lateinit var canvasView: HandwritingCanvasView
    private var recognizeJob: Job? = null

    override val title: String = "手写"

    override fun onCreateBarExtension(): View {
        return LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, 0, context.dp(6), 0)

            val btnUndo = createBarPill("撤笔", filled = false) {
                canvasView.undoLastStroke()
                val remaining = canvasView.currentStrokes()
                if (remaining.isEmpty()) showQuickPunctuation() else triggerRecognition(remaining)
            }
            addView(btnUndo)

            val btnClear = createBarPill("重写", filled = false) {
                clearCanvasAndCandidates()
            }
            (btnClear.layoutParams as LinearLayout.LayoutParams).marginStart = context.dp(5)
            addView(btnClear)

            val btnDel = createBarPill("⌫", filled = false) {
                service.postFcitxJob {
                    sendKey(KeySym(FcitxKeyMapping.FcitxKey_BackSpace), KeyStates.Virtual)
                }
            }.apply {
                setOnLongClickListener {
                    clearEntireInputBox()
                    true
                }
            }
            (btnDel.layoutParams as LinearLayout.LayoutParams).marginStart = context.dp(5)
            addView(btnDel)

            val btnBack = createBarPill("26键", filled = true) {
                windowManager.attachWindow(KeyboardWindow)
            }
            (btnBack.layoutParams as LinearLayout.LayoutParams).marginStart = context.dp(5)
            addView(btnBack)
        }
    }

    override fun onCreateView(): View {
        val root = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(theme.keyboardColor)
        }

        // 极简候选横条（无任何提示语，空画布时显示快捷标点，落笔即出 12 字候选）
        candidateRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        candidateScroll = HorizontalScrollView(context).apply {
            isHorizontalScrollBarEnabled = false
            setBackgroundColor(theme.barColor)
            setPadding(context.dp(4), 0, context.dp(4), 0)
            addView(candidateRow, ViewGroup.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.MATCH_PARENT))
        }
        root.addView(candidateScroll, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, context.dp(38)))

        val divider = View(context).apply { setBackgroundColor(theme.dividerColor) }
        root.addView(divider, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, context.dp(1)))

        // 全屏无遮挡手写画布（100% 占满剩余全部键盘区域）
        canvasView = HandwritingCanvasView(
            ctx = context,
            inkColor = theme.keyTextColor,
            guideColor = theme.dividerColor,
            bgColor = theme.keyboardColor
        ) { strokes ->
            triggerRecognition(strokes)
        }
        root.addView(canvasView, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))

        return root
    }

    override fun onAttached() {
        showQuickPunctuation()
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
                showQuickPunctuation()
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
                setPadding(context.dp(13), 0, context.dp(13), 0)
                setOnClickListener {
                    commitChar(ch)
                    clearCanvasAndCandidates()
                }
            }
            candidateRow.addView(tv, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.MATCH_PARENT))
            if (idx < list.lastIndex) {
                val sep = View(context).apply { setBackgroundColor(theme.dividerColor) }
                candidateRow.addView(sep, LinearLayout.LayoutParams(context.dp(1), context.dp(16)))
            }
        }
        candidateScroll.scrollTo(0, 0)
    }

    private fun showQuickPunctuation() {
        candidateRow.removeAllViews()
        val puncts = listOf("，", "。", "？", "！", "、", "：", "“", "”")
        puncts.forEach { p ->
            val tv = TextView(context).apply {
                text = p
                gravity = Gravity.CENTER
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 17f)
                setTextColor(theme.altKeyTextColor)
                setPadding(context.dp(14), 0, context.dp(14), 0)
                setOnClickListener { commitChar(p) }
            }
            candidateRow.addView(tv, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.MATCH_PARENT))
        }
        candidateScroll.scrollTo(0, 0)
    }

    private fun clearCanvasAndCandidates() {
        recognizeJob?.cancel()
        canvasView.clear()
        showQuickPunctuation()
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
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f)
            typeface = Typeface.DEFAULT_BOLD
            gravity = Gravity.CENTER
            setPadding(context.dp(9), context.dp(3), context.dp(9), context.dp(3))
            if (filled) {
                background = roundedBg(theme.accentKeyBackgroundColor, 13f, 0)
                setTextColor(theme.accentKeyTextColor)
            } else {
                background = roundedBg(theme.keyBackgroundColor, 13f, theme.dividerColor)
                setTextColor(theme.keyTextColor)
            }
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, context.dp(26))
            setOnClickListener { onClick() }
        }
    }

    private fun roundedBg(fillColor: Int, radiusDp: Float, strokeColor: Int) = GradientDrawable().apply {
        shape = GradientDrawable.RECTANGLE
        cornerRadius = context.dp(radiusDp)
        setColor(fillColor)
        if (strokeColor != 0) setStroke(context.dp(1), strokeColor)
    }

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
            strokeWidth = ctx.dp(4.8f)
            strokeCap = Paint.Cap.ROUND
            strokeJoin = Paint.Join.ROUND
        }

        private val guidePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = guideColor
            alpha = 60
            style = Paint.Style.STROKE
            strokeWidth = ctx.dp(1f)
            pathEffect = DashPathEffect(floatArrayOf(ctx.dp(6f), ctx.dp(6f)), 0f)
        }

        init {
            setBackgroundColor(bgColor)
        }

        override fun onDraw(canvas: Canvas) {
            super.onDraw(canvas)
            val w = width.toFloat()
            val h = height.toFloat()
            canvas.drawLine(w * 0.5f, 0f, w * 0.5f, h, guidePaint)
            canvas.drawLine(0f, h * 0.5f, w, h * 0.5f, guidePaint)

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
                    val historySize = event.historySize
                    for (i in 0 until historySize) {
                        val hx = event.getHistoricalX(i)
                        val hy = event.getHistoricalY(i)
                        val hdx = hx - lastX
                        val hdy = hy - lastY
                        if (hdx * hdx + hdy * hdy >= 4f) {
                            val midX = (hx + lastX) * 0.5f
                            val midY = (hy + lastY) * 0.5f
                            path.quadTo(lastX, lastY, midX, midY)
                            pts.add(PointF(hx, hy))
                            lastX = hx
                            lastY = hy
                        }
                    }
                    val dx = x - lastX
                    val dy = y - lastY
                    if (dx * dx + dy * dy >= 4f) {
                        val midX = (x + lastX) * 0.5f
                        val midY = (y + lastY) * 0.5f
                        path.quadTo(lastX, lastY, midX, midY)
                        pts.add(PointF(x, y))
                        lastX = x
                        lastY = y
                    }
                    invalidate()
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
