package org.fcitx.fcitx5.android.yurun

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject

class YuRunRepository(context: Context) {

    private val prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    fun getApiConfig(): YuRunApiConfig {
        return YuRunApiConfig(
            baseUrl = prefs.getString(KEY_BASE_URL, "https://api.siliconflow.cn/v1") ?: "https://api.siliconflow.cn/v1",
            apiKey = prefs.getString(KEY_API_KEY, "") ?: "",
            model = prefs.getString(KEY_MODEL, "Qwen/Qwen2.5-7B-Instruct") ?: "Qwen/Qwen2.5-7B-Instruct",
            autoReturnToKeyboard = prefs.getBoolean(KEY_AUTO_RETURN, false)
        )
    }

    fun saveApiConfig(config: YuRunApiConfig) {
        prefs.edit()
            .putString(KEY_BASE_URL, config.baseUrl.trim())
            .putString(KEY_API_KEY, config.apiKey.trim())
            .putString(KEY_MODEL, config.model.trim())
            .putBoolean(KEY_AUTO_RETURN, config.autoReturnToKeyboard)
            .apply()
    }

    fun getVoiceConfig(): YuRunVoiceConfig {
        return YuRunVoiceConfig(
            useAiAsr = prefs.getBoolean(KEY_VOICE_USE_AI, true),
            baseUrl = prefs.getString(KEY_VOICE_BASE_URL, "") ?: "",
            apiKey = prefs.getString(KEY_VOICE_API_KEY, "") ?: "",
            model = prefs.getString(KEY_VOICE_MODEL, "FunAudioLLM/SenseVoiceSmall")
                ?.ifBlank { "FunAudioLLM/SenseVoiceSmall" } ?: "FunAudioLLM/SenseVoiceSmall"
        )
    }

    fun saveVoiceConfig(config: YuRunVoiceConfig) {
        prefs.edit()
            .putBoolean(KEY_VOICE_USE_AI, config.useAiAsr)
            .putString(KEY_VOICE_BASE_URL, config.baseUrl.trim())
            .putString(KEY_VOICE_API_KEY, config.apiKey.trim())
            .putString(KEY_VOICE_MODEL, config.model.trim().ifBlank { "FunAudioLLM/SenseVoiceSmall" })
            .apply()
    }

    fun getPersonas(): List<YuRunPersona> {
        val raw = prefs.getString(KEY_PERSONAS, null)
        if (!raw.isNullOrBlank()) {
            val parsed = parsePersonas(raw)
            if (parsed.isNotEmpty()) return parsed
        }
        return YuRunDefaultPersonas.ALL
    }

    fun savePersonas(list: List<YuRunPersona>) {
        val arr = JSONArray()
        list.forEach { p ->
            arr.put(
                JSONObject().apply {
                    put("id", p.id)
                    put("name", p.name)
                    put("icon", p.icon)
                    put("subtitle", p.subtitle)
                    put("systemPrompt", p.systemPrompt)
                }
            )
        }
        prefs.edit().putString(KEY_PERSONAS, arr.toString()).apply()
    }

    fun resetPersonas(): List<YuRunPersona> {
        prefs.edit().remove(KEY_PERSONAS).apply()
        return YuRunDefaultPersonas.ALL
    }

    fun importPersonasJson(json: String): List<YuRunPersona> {
        val parsed = parsePersonas(json)
        if (parsed.isNotEmpty()) savePersonas(parsed)
        return parsed
    }

    fun getGithubRepo(): String = prefs.getString(KEY_REPO, YuRunUpdater.DEFAULT_REPO)
        ?.ifBlank { YuRunUpdater.DEFAULT_REPO } ?: YuRunUpdater.DEFAULT_REPO

    fun getCustomProxy(): String = prefs.getString(KEY_PROXY, "") ?: ""

    fun isCnMirrorEnabled(): Boolean = prefs.getBoolean(KEY_CN_MIRROR, true)

    fun isAutoCheckUpdate(): Boolean = prefs.getBoolean(KEY_AUTO_UPDATE, true)

    fun saveUpdateConfig(repo: String, proxy: String, cnMirror: Boolean, autoUpdate: Boolean) {
        prefs.edit()
            .putString(KEY_REPO, repo.trim().ifBlank { YuRunUpdater.DEFAULT_REPO })
            .putString(KEY_PROXY, proxy.trim())
            .putBoolean(KEY_CN_MIRROR, cnMirror)
            .putBoolean(KEY_AUTO_UPDATE, autoUpdate)
            .apply()
    }

    private fun parsePersonas(json: String): List<YuRunPersona> {
        return try {
            val arr = JSONArray(json)
            buildList {
                for (i in 0 until arr.length()) {
                    val o = arr.getJSONObject(i)
                    add(
                        YuRunPersona(
                            id = o.optString("id", "custom_$i"),
                            name = o.optString("name", "未命名"),
                            icon = o.optString("icon", "✨"),
                            subtitle = o.optString("subtitle", ""),
                            systemPrompt = o.optString("systemPrompt", "")
                        )
                    )
                }
            }
        } catch (_: Exception) {
            emptyList()
        }
    }

    companion object {
        private const val PREFS_NAME = "yurun_fcitx5_prefs"
        private const val KEY_BASE_URL = "api_base_url"
        private const val KEY_API_KEY = "api_key"
        private const val KEY_MODEL = "api_model"
        private const val KEY_AUTO_RETURN = "auto_return_keyboard"
        private const val KEY_PERSONAS = "personas_json"
        private const val KEY_REPO = "github_repo"
        private const val KEY_PROXY = "github_proxy"
        private const val KEY_CN_MIRROR = "cn_mirror_enabled"
        private const val KEY_AUTO_UPDATE = "auto_check_update"
        private const val KEY_VOICE_USE_AI = "voice_use_ai_asr"
        private const val KEY_VOICE_BASE_URL = "voice_base_url"
        private const val KEY_VOICE_API_KEY = "voice_api_key"
        private const val KEY_VOICE_MODEL = "voice_model"
    }
}
