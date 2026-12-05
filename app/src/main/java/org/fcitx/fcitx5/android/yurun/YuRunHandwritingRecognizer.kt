package org.fcitx.fcitx5.android.yurun

import android.content.Context
import android.graphics.PointF
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.DataInputStream
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * 语润离线中文手写识别引擎（基于 MakeMeAHanzi 9,500+ 汉字笔画库）
 * - 零网络、零 API Key、单次识别耗时 <10ms
 * - 保持长宽比归一化 + 5 点弧长均匀采样 + 顺序/倒笔顺混合打分 + 连笔/拆笔容错 + 常用汉字高频加权
 */
object YuRunHandwritingRecognizer {

    private const val SAMPLES = 5
    private const val ASSET_NAME = "yurun_handwrite.bin"

    private class CharTemplate(
        val char: Char,
        val strokeCount: Int,
        val points: ByteArray, // strokeCount * 5 bytes, each byte = (x<<4)|y (0..15)
        val commonBoost: Float
    )

    @Volatile
    private var loaded = false

    @Volatile
    private var buckets: Array<List<CharTemplate>> = Array(33) { emptyList() }

    suspend fun ensureLoaded(context: Context): Boolean = withContext(Dispatchers.IO) {
        if (loaded) return@withContext true
        synchronized(this) {
            if (loaded) return@withContext true
            try {
                val temp = Array(33) { mutableListOf<CharTemplate>() }
                context.assets.open(ASSET_NAME).buffered().use { raw ->
                    val dis = DataInputStream(raw)
                    val m0 = dis.readByte().toInt()
                    val m1 = dis.readByte().toInt()
                    val m2 = dis.readByte().toInt()
                    val m3 = dis.readByte().toInt()
                    if (m0 != 'Y'.code || m1 != 'R'.code || m2 != 'H'.code || m3 != 'W'.code) {
                        return@withContext false
                    }
                    val version = dis.readUnsignedByte()
                    if (version != 1) return@withContext false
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
                loaded = true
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
        if (!loaded) {
            val ok = ensureLoaded(context)
            if (!ok) return@withContext emptyList()
        }

        val drawnCount = strokes.size.coerceAtMost(32)
        val inputBytes = normalizeAndQuantize(strokes.take(drawnCount)) ?: return@withContext emptyList()

        // 优先匹配相同笔画数，并容忍 ±1 笔的连笔/拆笔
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
        scored.take(limit).map { it.first.toString() }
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
        // 起点到终点的方向向量加权（精准区分 人/入、土/士、一/丨、撇/捺）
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

        // 倒笔顺容错：贪心最近邻双向平均匹配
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

    // 现代汉语超高频常用字（避免生僻异体字排在常见字前面）
    private val TOP_COMMON_CHARS: Set<Char> = (
        "的一是不了人我在有他这为之大来以个中上们到说国和地也子时道出而要于就下得可你年生自会那后能对着事其里所去行过家十用发天如然作方成者多日都三小军二无同么经法当起与好看学进种将还分此心前面又定见只主没公从" +
        "知民样现分将外但因由从把此实回二理美点月明其种声全工己话儿者向情部正名定女问力机给等几很业最间新什打便位因重被走电四第门相次东政海口使教西再平真听世气信北少关并内加化由却代军产入先山五太水万市眼体别处总才场师书比住员九笑性通目报立马命张活难神数件安表原车白应路期叫死常提感金何更反合放做系计或司利受光王果亲界及今京务制解各任至清物台象记边共风战干接它许八特觉望直服毛林题建南度统色字请交爱让认算论百吃义科思声单变条战" +
        "早晚饭钱吃喝玩乐买快慢高低长短冷热男女老少爸妈哥姐弟妹朋友同事领导老师微信手机电脑明天今天昨天周末上班下班加班回家公司谢谢你好再见抱歉麻烦没关系可以不行好的行吧嗯哦哈呀呢啦吗吧"
        ).toSet()

    private val SECONDARY_COMMON_CHARS: Set<Char> = (
        "请帮写改发回看听说想做找拿送寄给带留等约聊谈问回答复确认安排通知联系沟通处理解决完成进度项目方案报告会议资料文件图片视频语音消息提醒时间地点价格费用折扣优惠快递外卖酒店机票火车高铁地铁公交打车开车停车加油" +
        "开心快乐难过生气着急担心紧张累困饿渴疼病医院药休息睡觉起床洗澡运动跑步健身游泳旅游电影音乐游戏咖啡奶茶火锅烧烤水果蔬菜鸡蛋牛奶面包米饭面条饺子包子"
        ).toSet()
}
