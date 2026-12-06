package org.fcitx.fcitx5.android.yurun

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PointF
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import timber.log.Timber
import java.io.DataInputStream
import java.nio.charset.StandardCharsets
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * 语润离线中文手写识别引擎（双引擎融合）
 * 1. 主引擎：CASIA HWDB1.1 MobileNetV2 (NCNN INT8, 4.1MB, 3755 常用汉字)
 *    - 图像级深度卷积识别，完全不受连笔、潦草、倒笔顺、少笔/多笔影响
 *    - Top-1 95.47%, Top-10 99.58%，移动端单次推理约 2~5 ms
 * 2. 补充/回退引擎：MakeMeAHanzi 9,500+ 汉字笔画库
 *    - 当 CNN 置信度较低或书写生僻字/繁体字时，自动补充罕见字候选
 */
object YuRunHandwritingRecognizer {

    private const val HCCR_PARAM_ASSET = "hccr/model.ncnn.param"
    private const val HCCR_BIN_ASSET = "hccr/model.ncnn.bin"
    private const val HCCR_CHARSET_ASSET = "hccr/charset.json"
    private const val RENDER_SIZE = 360
    private const val RENDER_PAD = 28f
    private const val RENDER_STROKE_WIDTH = 15.5f

    private const val SAMPLES = 5
    private const val STROKE_ASSET_NAME = "yurun_handwrite.bin"

    // NCNN CNN state
    @Volatile
    private var cnnAttempted = false

    @Volatile
    private var cnnHandle: Long = 0L

    @Volatile
    private var cnnCharset: Array<String> = emptyArray()

    // Fallback MakeMeAHanzi stroke state
    private class CharTemplate(
        val char: Char,
        val strokeCount: Int,
        val points: ByteArray,
        val commonBoost: Float
    )

    @Volatile
    private var strokeLoaded = false

    @Volatile
    private var buckets: Array<List<CharTemplate>> = Array(33) { emptyList() }

    private val loadLock = Any()
    private val cnnLock = Any()

    suspend fun ensureLoaded(context: Context): Boolean = withContext(Dispatchers.IO) {
        val cnnOk = ensureCnnLoaded(context)
        val strokeOk = ensureStrokeLoaded(context)
        cnnOk || strokeOk
    }

    private fun ensureCnnLoaded(context: Context): Boolean {
        if (cnnHandle != 0L && cnnCharset.isNotEmpty()) return true
        if (cnnAttempted) return false
        synchronized(loadLock) {
            if (cnnHandle != 0L && cnnCharset.isNotEmpty()) return true
            if (cnnAttempted) return false
            cnnAttempted = true
            try {
                if (!YuRunHccrNative.ensureLibraryLoaded()) {
                    Timber.w("YuRunHandwriting: libhccr_jni.so unavailable, falling back to stroke DB")
                    return false
                }
                val assets = context.assets
                val handle = YuRunHccrNative.nativeInit(assets, HCCR_PARAM_ASSET, HCCR_BIN_ASSET)
                if (handle == 0L) {
                    Timber.w("YuRunHandwriting: NCNN model init failed")
                    return false
                }
                val charset = assets.open(HCCR_CHARSET_ASSET).use { stream ->
                    val json = JSONObject(String(stream.readBytes(), StandardCharsets.UTF_8))
                    val numClasses = json.getInt("num_classes")
                    val arr = Array(numClasses) { "" }
                    val map = json.getJSONObject("char_to_idx")
                    val it = map.keys()
                    while (it.hasNext()) {
                        val ch = it.next()
                        val idx = map.getInt(ch)
                        if (idx in 0 until numClasses) {
                            arr[idx] = ch
                        }
                    }
                    arr
                }
                cnnCharset = charset
                cnnHandle = handle
                Timber.i("YuRunHandwriting: NCNN MobileNetV2 loaded (%d classes)", charset.size)
                return true
            } catch (e: Exception) {
                Timber.w(e, "YuRunHandwriting: failed to load NCNN model")
                return false
            }
        }
    }

    private fun ensureStrokeLoaded(context: Context): Boolean {
        if (strokeLoaded) return true
        synchronized(loadLock) {
            if (strokeLoaded) return true
            return try {
                val temp = Array(33) { mutableListOf<CharTemplate>() }
                context.assets.open(STROKE_ASSET_NAME).buffered().use { raw ->
                    val dis = DataInputStream(raw)
                    val m0 = dis.readByte().toInt()
                    val m1 = dis.readByte().toInt()
                    val m2 = dis.readByte().toInt()
                    val m3 = dis.readByte().toInt()
                    if (m0 != 'Y'.code || m1 != 'R'.code || m2 != 'H'.code || m3 != 'W'.code) {
                        return false
                    }
                    val version = dis.readUnsignedByte()
                    if (version != 1) return false
                    val count = dis.readUnsignedShort()
                    for (i in 0 until count) {
                        val cp = dis.readUnsignedShort()
                        val sc = dis.readUnsignedByte()
                        val data = ByteArray(sc * SAMPLES)
                        dis.readFully(data)
                        if (sc in 1..32) {
                            val ch = cp.toChar()
                            val boost = when {
                                TOP_COMMON_CHARS.contains(ch) -> -1.35f
                                SECONDARY_COMMON_CHARS.contains(ch) -> -0.65f
                                else -> 0f
                            }
                            temp[sc].add(CharTemplate(ch, sc, data, boost))
                        }
                    }
                }
                buckets = Array(33) { temp[it] }
                strokeLoaded = true
                true
            } catch (_: Exception) {
                false
            }
        }
    }

    suspend fun recognize(
        context: Context,
        strokes: List<List<PointF>>,
        limit: Int = 12
    ): List<String> = withContext(Dispatchers.Default) {
        if (strokes.isEmpty()) return@withContext emptyList()
        if (!cnnAttempted) {
            ensureLoaded(context)
        }

        // 1. 优先使用 NCNN MobileNetV2（抗潦草/连笔/倒笔顺）
        if (cnnHandle != 0L && cnnCharset.isNotEmpty()) {
            val cnnResults = recognizeWithCnn(strokes, limit)
            if (cnnResults.isNotEmpty()) {
                val topProb = cnnResults[0].second
                val merged = LinkedHashSet<String>(limit)
                // 置信度不足时（例如生僻字/繁体字不在 3755 常用字表内），保留前 8 个 CNN 候选并补充笔画库候选
                val cnnKeep = if (topProb < 0.72f && strokeLoaded) min(8, limit) else limit
                for (i in 0 until min(cnnKeep, cnnResults.size)) {
                    val ch = cnnResults[i].first
                    if (ch.isNotEmpty()) merged.add(ch)
                }
                if (merged.size < limit && strokeLoaded) {
                    val fallback = recognizeWithStrokeDb(strokes, limit)
                    for (ch in fallback) {
                        merged.add(ch)
                        if (merged.size >= limit) break
                    }
                }
                if (merged.size < limit) {
                    for (item in cnnResults) {
                        if (item.first.isNotEmpty()) merged.add(item.first)
                        if (merged.size >= limit) break
                    }
                }
                return@withContext merged.toList()
            }
        }

        // 2. 纯回退：MakeMeAHanzi 笔画模板库
        if (!strokeLoaded) {
            if (!ensureStrokeLoaded(context)) return@withContext emptyList()
        }
        recognizeWithStrokeDb(strokes, limit)
    }

    /**
     * 将矢量笔画渲染到 360x360 白底黑字二值图，调用与训练一致的 C PIL-bilinear 预处理
     * 并执行 NCNN INT8 MobileNetV2 推理。
     */
    private fun recognizeWithCnn(
        strokes: List<List<PointF>>,
        limit: Int
    ): List<Pair<String, Float>> {
        val handle = cnnHandle
        val charset = cnnCharset
        if (handle == 0L || charset.isEmpty()) return emptyList()

        val gray = renderStrokesToGray(strokes) ?: return emptyList()
        val input = FloatArray(64 * 64)
        val ok = YuRunHccrNative.nativePreprocess(gray, RENDER_SIZE, RENDER_SIZE, input)
        if (!ok) return emptyList()

        val indices = IntArray(limit)
        val probs = FloatArray(limit)
        val count = synchronized(cnnLock) {
            if (cnnHandle == 0L) 0
            else YuRunHccrNative.nativePredict(cnnHandle, input, indices, probs, limit)
        }
        if (count <= 0) return emptyList()

        val out = ArrayList<Pair<String, Float>>(count)
        for (i in 0 until count) {
            val idx = indices[i]
            if (idx in charset.indices) {
                val ch = charset[idx]
                if (ch.isNotEmpty()) {
                    out.add(ch to probs[i])
                }
            }
        }
        return out
    }

    /**
     * 自适应笔画渲染到 360x360 灰度缓冲（255=白底, 0=黑笔画）
     * - 保持原始长宽比，将字形缩放到约 304px 内容区（四周留白 28px）
     * - 无论用户在全屏画布上写大字还是小字，缩放到 64x64 后笔画粗细始终与 CASIA HWDB1.1 分布对齐
     * - 关闭抗锯齿 + 直线段绘制（与 PIL.ImageDraw.line + preprocess.c 严格一致）
     */
    private fun renderStrokesToGray(strokes: List<List<PointF>>): ByteArray? {
        var minX = Float.MAX_VALUE
        var maxX = -Float.MAX_VALUE
        var minY = Float.MAX_VALUE
        var maxY = -Float.MAX_VALUE
        var hasPts = false
        for (s in strokes) {
            for (p in s) {
                if (p.x < minX) minX = p.x
                if (p.x > maxX) maxX = p.x
                if (p.y < minY) minY = p.y
                if (p.y > maxY) maxY = p.y
                hasPts = true
            }
        }
        if (!hasPts) return null

        val w = maxX - minX
        val h = maxY - minY
        val side = max(max(w, h), 1f)
        val content = RENDER_SIZE - RENDER_PAD * 2f
        val scale = content / side
        val offX = RENDER_PAD + (content - w * scale) * 0.5f
        val offY = RENDER_PAD + (content - h * scale) * 0.5f

        val bmp = Bitmap.createBitmap(RENDER_SIZE, RENDER_SIZE, Bitmap.Config.ARGB_8888)
        return try {
            val canvas = Canvas(bmp)
            canvas.drawColor(Color.WHITE)

            val paint = Paint().apply {
                color = Color.BLACK
                isAntiAlias = false
                style = Paint.Style.STROKE
                strokeWidth = RENDER_STROKE_WIDTH
                strokeCap = Paint.Cap.BUTT
                strokeJoin = Paint.Join.ROUND
            }
            val dotPaint = Paint().apply {
                color = Color.BLACK
                isAntiAlias = false
                style = Paint.Style.FILL
            }

            val path = Path()
            for (s in strokes) {
                if (s.isEmpty()) continue
                val x0 = (s[0].x - minX) * scale + offX
                val y0 = (s[0].y - minY) * scale + offY
                if (s.size == 1) {
                    canvas.drawCircle(x0, y0, RENDER_STROKE_WIDTH * 0.5f, dotPaint)
                } else {
                    path.reset()
                    path.moveTo(x0, y0)
                    var moved = false
                    for (i in 1 until s.size) {
                        val xi = (s[i].x - minX) * scale + offX
                        val yi = (s[i].y - minY) * scale + offY
                        if (abs(xi - x0) > 0.5f || abs(yi - y0) > 0.5f) moved = true
                        path.lineTo(xi, yi)
                    }
                    if (!moved) {
                        canvas.drawCircle(x0, y0, RENDER_STROKE_WIDTH * 0.5f, dotPaint)
                    } else {
                        canvas.drawPath(path, paint)
                    }
                }
            }

            val total = RENDER_SIZE * RENDER_SIZE
            val argb = IntArray(total)
            bmp.getPixels(argb, 0, RENDER_SIZE, 0, 0, RENDER_SIZE, RENDER_SIZE)
            val gray = ByteArray(total)
            for (i in 0 until total) {
                // 画面为纯黑/纯白，直接取蓝色通道即可（255=白, 0=黑）
                gray[i] = (argb[i] and 0xFF).toByte()
            }
            gray
        } finally {
            bmp.recycle()
        }
    }

    // ==================== Fallback: MakeMeAHanzi Stroke Matcher ====================

    private fun recognizeWithStrokeDb(
        strokes: List<List<PointF>>,
        limit: Int
    ): List<String> {
        val drawnCount = strokes.size.coerceAtMost(32)
        val inputBytes = normalizeAndQuantize(strokes.take(drawnCount)) ?: return emptyList()

        val candidateBuckets = buildList {
            add(drawnCount to 0f)
            if (drawnCount + 1 <= 32) add((drawnCount + 1) to 2.4f)
            if (drawnCount - 1 >= 1) add((drawnCount - 1) to 2.7f)
        }

        val scored = ArrayList<Pair<Char, Float>>(256)
        for ((sc, strokePenalty) in candidateBuckets) {
            val list = buckets[sc]
            for (tmpl in list) {
                val dist = if (sc == drawnCount) {
                    scoreSameStrokeCount(inputBytes, tmpl.points, sc)
                } else {
                    scoreDifferentStrokeCount(inputBytes, drawnCount, tmpl.points, sc)
                }
                val total = dist + strokePenalty + tmpl.commonBoost
                scored.add(tmpl.char to total)
            }
        }

        scored.sortBy { it.second }
        return scored.take(limit).map { it.first.toString() }
    }

    private fun normalizeAndQuantize(strokes: List<List<PointF>>): ByteArray? {
        var minX = Float.MAX_VALUE
        var maxX = -Float.MAX_VALUE
        var minY = Float.MAX_VALUE
        var maxY = -Float.MAX_VALUE
        var hasPts = false
        for (s in strokes) {
            for (p in s) {
                if (p.x < minX) minX = p.x
                if (p.x > maxX) maxX = p.x
                if (p.y < minY) minY = p.y
                if (p.y > maxY) maxY = p.y
                hasPts = true
            }
        }
        if (!hasPts) return null
        val w = maxX - minX
        val h = maxY - minY
        val side = max(max(w, h), 1f)
        val offX = (side - w) * 0.5f
        val offY = (side - h) * 0.5f

        val out = ByteArray(strokes.size * SAMPLES)
        var offset = 0
        for (s in strokes) {
            val resampled = resampleStroke(s, SAMPLES)
            for (p in resampled) {
                val nx = ((p.x - minX + offX) / side).coerceIn(0f, 1f)
                val ny = ((p.y - minY + offY) / side).coerceIn(0f, 1f)
                val qx = (nx * 15f).roundToInt().coerceIn(0, 15)
                val qy = (ny * 15f).roundToInt().coerceIn(0, 15)
                out[offset++] = ((qx shl 4) or qy).toByte()
            }
        }
        return out
    }

    private fun resampleStroke(pts: List<PointF>, n: Int): Array<PointF> {
        if (pts.isEmpty()) return Array(n) { PointF(0f, 0f) }
        if (pts.size == 1) return Array(n) { PointF(pts[0].x, pts[0].y) }
        val dists = FloatArray(pts.size)
        for (i in 1 until pts.size) {
            dists[i] = dists[i - 1] + hypot(pts[i].x - pts[i - 1].x, pts[i].y - pts[i - 1].y)
        }
        val total = dists[pts.size - 1]
        if (total <= 1e-4f) return Array(n) { PointF(pts[0].x, pts[0].y) }

        val out = Array(n) { PointF() }
        var seg = 0
        for (k in 0 until n) {
            val target = total * k / (n - 1)
            while (seg + 1 < pts.size - 1 && dists[seg + 1] < target) {
                seg++
            }
            val span = dists[seg + 1] - dists[seg]
            val t = if (span <= 1e-4f) 0f else (target - dists[seg]) / span
            out[k].set(
                pts[seg].x + (pts[seg + 1].x - pts[seg].x) * t,
                pts[seg].y + (pts[seg + 1].y - pts[seg].y) * t
            )
        }
        return out
    }

    private fun strokeDistance(a: ByteArray, aIdx: Int, b: ByteArray, bIdx: Int): Float {
        val aOff = aIdx * SAMPLES
        val bOff = bIdx * SAMPLES
        var sum = 0f
        for (k in 0 until SAMPLES) {
            val pa = a[aOff + k].toInt() and 0xFF
            val pb = b[bOff + k].toInt() and 0xFF
            val ax = pa ushr 4
            val ay = pa and 0x0F
            val bx = pb ushr 4
            val by = pb and 0x0F
            sum += abs(ax - bx) + abs(ay - by)
        }
        val aStart = a[aOff].toInt() and 0xFF
        val aEnd = a[aOff + SAMPLES - 1].toInt() and 0xFF
        val bStart = b[bOff].toInt() and 0xFF
        val bEnd = b[bOff + SAMPLES - 1].toInt() and 0xFF
        val adx = (aEnd ushr 4) - (aStart ushr 4)
        val ady = (aEnd and 0x0F) - (aStart and 0x0F)
        val bdx = (bEnd ushr 4) - (bStart ushr 4)
        val bdy = (bEnd and 0x0F) - (bStart and 0x0F)
        val dirDiff = (abs(adx - bdx) + abs(ady - bdy)) * 0.45f
        return (sum / SAMPLES) + dirDiff
    }

    private fun scoreSameStrokeCount(input: ByteArray, tmpl: ByteArray, sc: Int): Float {
        var ordered = 0f
        for (i in 0 until sc) {
            ordered += strokeDistance(input, i, tmpl, i)
        }
        ordered /= sc
        if (sc <= 1 || sc > 12) return ordered

        val used = BooleanArray(sc)
        var freeOrder = 0f
        for (i in 0 until sc) {
            var bestJ = -1
            var bestD = Float.MAX_VALUE
            for (j in 0 until sc) {
                if (used[j]) continue
                val d = strokeDistance(input, i, tmpl, j)
                if (d < bestD) {
                    bestD = d
                    bestJ = j
                }
            }
            if (bestJ >= 0) {
                used[bestJ] = true
                freeOrder += bestD
            }
        }
        freeOrder /= sc
        return ordered * 0.62f + freeOrder * 0.38f
    }

    private fun scoreDifferentStrokeCount(input: ByteArray, inCount: Int, tmpl: ByteArray, tmplCount: Int): Float {
        val m = min(inCount, tmplCount)
        var sum = 0f
        for (i in 0 until m) {
            val j = (i * tmplCount) / inCount
            val best = min(
                strokeDistance(input, i, tmpl, j.coerceIn(0, tmplCount - 1)),
                strokeDistance(input, i, tmpl, (j + 1).coerceIn(0, tmplCount - 1))
            )
            sum += best
        }
        return sum / m
    }

    private val TOP_COMMON_CHARS: Set<Char> = (
        "的一是不了人我在有他这为之大来以个中上们到说国和地也子时道出而要于就下得可你年生自会那后能对着事其里所去行过家十用发天如然作方成者多日都三小军二无同么经法当起与好看学进种将还分此心前面又定见只主没公从" +
        "知民样现分将外但因由从把此实回二理美点月明其种声全工己话儿者向情部正名定女问力机给等几很业最间新什打便位因重被走电四第门相次东政海口使教西再平真听世气信北少关并内加化由却代军产入先山五太水万市眼体别处总才场师书比住员九笑性通目报立马命张活难神数件安表原车白应路期叫死常提感金何更反合放做系计或司利受光王果亲界及今京务制解各任至清物台象记边共风战干接它许八特觉望直服毛林题建南度统色字请交爱让认算论百吃义科思声单变条战" +
        "早晚饭钱吃喝玩乐买快慢高低长短冷热男女老少爸妈哥姐弟妹爷奶朋友同事领导老师微信手机电脑明天今天昨天周末上班下班加班回家公司谢谢你好再见抱歉麻烦没关系可以不行好的行吧嗯哦哈呀呢啦吗吧"
        ).toSet()

    private val SECONDARY_COMMON_CHARS: Set<Char> = (
        "请帮写改发回看听说想做找拿送寄给带留等约聊谈问回答复确认安排通知联系沟通处理解决完成进度项目方案报告会议资料文件图片视频语音消息提醒时间地点价格费用折扣优惠快递外卖酒店机票火车高铁地铁公交打车开车停车加油" +
        "开心快乐难过生气着急担心紧张累困饿渴疼病医院药休息睡觉起床洗澡运动跑步健身游泳旅游电影音乐游戏咖啡奶茶火锅烧烤水果蔬菜鸡蛋牛奶面包米饭面条饺子包子"
        ).toSet()
}
