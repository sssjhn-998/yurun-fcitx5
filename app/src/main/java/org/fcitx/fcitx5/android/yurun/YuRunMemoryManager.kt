package org.fcitx.fcitx5.android.yurun

import android.content.Context
import org.fcitx.fcitx5.android.core.reloadPinyinCustomPhrase
import org.fcitx.fcitx5.android.daemon.FcitxDaemon
import org.fcitx.fcitx5.android.data.pinyin.CustomPhraseManager
import org.fcitx.fcitx5.android.data.pinyin.customphrase.PinyinCustomPhrase
import org.json.JSONArray
import org.json.JSONObject

data class LearnedPhrase(
    val text: String,
    val count: Int,
    val lastUsedMs: Long
)

/**
 * 语润输入法智能记忆管理器：
 * 1. 自动记录用户高频输入的中文词汇/短句（本地隐私存储，自动跳过密码框与纯数字）
 * 2. 联动 Fcitx5 底层拼音联想预测（Prediction）与自定义短语（CustomPhraseManager），
 *    让常用词句、地址、姓名打拼音即刻排首位，也支持在键盘内「常用记忆」一键点选上屏。
 */
object YuRunMemoryManager {

    private const val PREFS_NAME = "yurun_memory_prefs"
    private const val KEY_ENABLED = "memory_enabled"
    private const val KEY_PHRASES = "learned_phrases_json"
    private const val MAX_PHRASES = 180

    @Volatile
    private var cachedMap: LinkedHashMap<String, LearnedPhrase>? = null

    fun isEnabled(context: Context): Boolean {
        return context.applicationContext
            .getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .getBoolean(KEY_ENABLED, true)
    }

    fun setEnabled(context: Context, enabled: Boolean) {
        context.applicationContext
            .getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .putBoolean(KEY_ENABLED, enabled)
            .apply()
    }

    @Synchronized
    fun recordCommittedText(context: Context, rawText: String, isPassword: Boolean = false) {
        if (isPassword || !isEnabled(context)) return
        val text = rawText.trim()
        if (text.length !in 2..36) return
        if (text.contains('\n') || text.startsWith("http://", true) || text.startsWith("https://", true)) return
        // 至少包含一个中文字符或字母，过滤纯数字/纯标点/纯空格
        val hasMeaningfulChar = text.any { it.code in 0x4E00..0x9FFF || it.isLetter() }
        if (!hasMeaningfulChar) return
        // 过滤纯数字+符号或过长乱码
        if (text.all { it.isDigit() || !it.isLetterOrDigit() }) return

        val map = loadMap(context)
        val now = System.currentTimeMillis()
        val prev = map[text]
        val updated = if (prev != null) {
            prev.copy(count = (prev.count + 1).coerceAtMost(9999), lastUsedMs = now)
        } else {
            LearnedPhrase(text = text, count = 1, lastUsedMs = now)
        }
        map[text] = updated

        if (map.size > MAX_PHRASES) {
            // 淘汰频次最低且最久未用的条目
            val victims = map.values
                .sortedWith(compareBy<LearnedPhrase> { it.count }.thenBy { it.lastUsedMs })
                .take(map.size - MAX_PHRASES)
            victims.forEach { map.remove(it.text) }
        }
        saveMap(context, map)
    }

    @Synchronized
    fun getTopPhrases(context: Context, limit: Int = 30): List<LearnedPhrase> {
        val map = loadMap(context)
        val now = System.currentTimeMillis()
        return map.values
            .sortedByDescending { item ->
                val ageDays = ((now - item.lastUsedMs).coerceAtLeast(0L) / 86_400_000.0)
                val recencyBonus = 3.0 / (1.0 + ageDays)
                item.count * 2.0 + recencyBonus
            }
            .take(limit)
    }

    @Synchronized
    fun getCount(context: Context): Int = loadMap(context).size

    @Synchronized
    fun removePhrase(context: Context, text: String) {
        val map = loadMap(context)
        if (map.remove(text) != null) {
            saveMap(context, map)
        }
    }

    @Synchronized
    fun clearAll(context: Context) {
        val map = loadMap(context)
        map.clear()
        saveMap(context, map)
    }

    /**
     * 将自定义记忆短语（例如拼音编码 dz -> 收货地址）直接写入 Fcitx5 原生拼音自定义短语库并热重载
     */
    fun addPinyinShortcut(pinyinKey: String, phrase: String): Boolean {
        val cleanKey = pinyinKey.trim().lowercase().filter { it in 'a'..'z' }
        val cleanPhrase = phrase.trim()
        if (cleanKey.isEmpty() || cleanPhrase.isEmpty()) return false
        return try {
            val existing = CustomPhraseManager.load()?.toMutableList() ?: mutableListOf()
            existing.removeAll { it.key == cleanKey && it.value == cleanPhrase }
            existing.add(0, PinyinCustomPhrase(key = cleanKey, order = 1, value = cleanPhrase))
            CustomPhraseManager.save(existing.toTypedArray())
            FcitxDaemon.getFirstConnectionOrNull()?.runIfReady {
                reloadPinyinCustomPhrase()
            }
            true
        } catch (_: Exception) {
            false
        }
    }

    private fun loadMap(context: Context): LinkedHashMap<String, LearnedPhrase> {
        cachedMap?.let { return it }
        val map = LinkedHashMap<String, LearnedPhrase>()
        val raw = context.applicationContext
            .getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .getString(KEY_PHRASES, null)
        if (!raw.isNullOrBlank()) {
            try {
                val arr = JSONArray(raw)
                for (i in 0 until arr.length()) {
                    val o = arr.optJSONObject(i) ?: continue
                    val t = o.optString("t", "").trim()
                    if (t.isNotEmpty()) {
                        map[t] = LearnedPhrase(
                            text = t,
                            count = o.optInt("c", 1).coerceAtLeast(1),
                            lastUsedMs = o.optLong("u", 0L)
                        )
                    }
                }
            } catch (_: Exception) {
            }
        }
        cachedMap = map
        return map
    }

    private fun saveMap(context: Context, map: LinkedHashMap<String, LearnedPhrase>) {
        val arr = JSONArray()
        map.values.forEach { p ->
            arr.put(JSONObject().apply {
                put("t", p.text)
                put("c", p.count)
                put("u", p.lastUsedMs)
            })
        }
        context.applicationContext
            .getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .putString(KEY_PHRASES, arr.toString())
            .apply()
    }
}
