package org.fcitx.fcitx5.android.yurun

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL

object YuRunAiClient {

    private const val BASE_SYSTEM_PROMPT = """你是用户的私人中文聊天润色助手。你的唯一任务是：将用户输入的口语化大白话，改写为适合发给指定对象的即时通讯消息（微信/QQ/钉钉等场景）。

【铁律】
1. 只输出改写后的最终消息正文，严禁输出任何解释、开场白、引号包裹、Markdown 标题或「好的，帮你改写如下」等废话。
2. 严守原意：不得凭空捏造用户没提到的时间、地点、金额、承诺或事实；如果原文缺少称呼，可按对象规则自然补上得体称呼。
3. 严禁 AI 味：禁用「希望这封消息能找到您」「感谢您的理解与支持」「综上所述」「值得注意的是」「诚挚地」「祝您生活愉快」等生硬翻译腔或客服套话。
4. 适配手机阅读：像真人在手机上打字一样自然分段，不要写成冗长邮件或八股文。"""

    suspend fun fetchModels(baseUrl: String, apiKey: String): Result<List<String>> = withContext(Dispatchers.IO) {
        if (baseUrl.isBlank() || apiKey.isBlank()) {
            return@withContext Result.failure(IllegalArgumentException("请先填写 Base URL 和 API Key"))
        }
        val endpoint = resolveModelsEndpoint(baseUrl)
        try {
            val conn = (URL(endpoint).openConnection() as HttpURLConnection).apply {
                requestMethod = "GET"
                connectTimeout = 12_000
                readTimeout = 20_000
                setRequestProperty("Authorization", "Bearer ${apiKey.trim()}")
                setRequestProperty("Accept", "application/json")
            }
            val code = conn.responseCode
            val body = readResponseBody(conn, code)
            conn.disconnect()
            if (code !in 200..299) {
                val err = extractErrorMessage(body).ifBlank { "HTTP $code" }
                return@withContext Result.failure(IOException("获取模型失败：$err"))
            }
            val models = parseModelIds(body)
            if (models.isEmpty()) {
                Result.failure(IOException("接口未返回可用对话模型"))
            } else {
                Result.success(sortModelsSmartly(models))
            }
        } catch (e: Exception) {
            Result.failure(IOException("获取模型失败：${e.message ?: "请检查网络"}", e))
        }
    }

    suspend fun polish(
        config: YuRunApiConfig,
        rawText: String,
        persona: YuRunPersona,
        modifier: YuRunModifier = YuRunModifier.NONE,
        previousResult: String? = null
    ): Result<String> = withContext(Dispatchers.IO) {
        if (config.apiKey.isBlank()) {
            return@withContext Result.failure(IllegalStateException("请先点击右上角「设置」填写 API Key"))
        }
        if (rawText.isBlank()) {
            return@withContext Result.failure(IllegalArgumentException("当前输入框为空，请先打字"))
        }
        val systemPrompt = "$BASE_SYSTEM_PROMPT\n\n【当前对象人设规范】\n${persona.systemPrompt}"
        val userPrompt = buildString {
            append("请将下面这段大白话润色为发给「").append(persona.name).append("」的消息：\n")
            append(rawText.trim())
            if (modifier != YuRunModifier.NONE) {
                append("\n\n【额外微调要求】\n").append(modifier.instruction)
                if (!previousResult.isNullOrBlank()) {
                    append("\n上一版结果（请按新要求改进）：\n").append(previousResult)
                }
            }
        }
        executeChatWithRetry(
            config = config,
            systemPrompt = systemPrompt,
            userPrompt = userPrompt,
            temperature = if (modifier == YuRunModifier.REGENERATE) 0.9 else 0.7
        )
    }

    suspend fun suggestReplies(
        config: YuRunApiConfig,
        incomingContext: String,
        persona: YuRunPersona,
        userIntent: String = ""
    ): Result<List<YuRunReplySuggestion>> = withContext(Dispatchers.IO) {
        if (config.apiKey.isBlank()) {
            return@withContext Result.failure(IllegalStateException("请先点击右上角「设置」填写 API Key"))
        }
        if (incomingContext.isBlank()) {
            return@withContext Result.failure(IllegalArgumentException("请先复制对方发来的微信消息"))
        }
        val systemPrompt = """你是用户的私人高情商微信回复助手。根据对方发来的消息（以及用户可选提供的简短意图），站在「我」的立场，为发送给「${persona.name}」生成 3 条不同分寸的中文候选回复。

【铁律】
1. 严格符合当前对象的身份、称呼和分寸，像真人在微信自然回复，禁用 AI 腔或套话。
2. 必须只输出严格合法的 JSON 数组（不要加 Markdown 代码块或任何解释）：
[{"style":"稳妥得体","content":"..."},{"style":"简短秒回","content":"..."},{"style":"高情商缓冲","content":"..."}]

【当前对象人设规范】
${persona.systemPrompt}"""

        val userPrompt = buildString {
            append("对方发来的微信消息：\n").append(incomingContext.trim())
            if (userIntent.isNotBlank()) {
                append("\n\n我想表达的意图：\n").append(userIntent.trim())
            }
        }

        executeChatWithRetry(config, systemPrompt, userPrompt, temperature = 0.8).mapCatching { text ->
            val list = parseReplySuggestions(text)
            if (list.isEmpty()) throw IOException("未生成有效候选回复，请重试")
            list
        }
    }

    suspend fun testConnection(config: YuRunApiConfig): Result<Long> = withContext(Dispatchers.IO) {
        if (config.apiKey.isBlank()) {
            return@withContext Result.failure(IllegalStateException("API Key 不能为空"))
        }
        val start = System.currentTimeMillis()
        executeChatWithRetry(config, "Health check.", "Reply OK only.", 0.0, maxTokens = 8)
            .map { System.currentTimeMillis() - start }
    }

    private suspend fun executeChatWithRetry(
        config: YuRunApiConfig,
        systemPrompt: String,
        userPrompt: String,
        temperature: Double,
        maxTokens: Int? = null
    ): Result<String> {
        val delays = listOf(1500L, 3000L)
        var last: Result<String> = Result.failure(IOException("未知错误"))
        for (i in 0..delays.size) {
            val (res, rateLimited) = executeChatOnce(config, systemPrompt, userPrompt, temperature, maxTokens)
            last = res
            if (res.isSuccess || !rateLimited || i >= delays.size) return res
            delay(delays[i])
        }
        return last
    }

    private fun executeChatOnce(
        config: YuRunApiConfig,
        systemPrompt: String,
        userPrompt: String,
        temperature: Double,
        maxTokens: Int?
    ): Pair<Result<String>, Boolean> {
        val endpoint = resolveChatEndpoint(config.baseUrl)
        val payload = JSONObject().apply {
            put("model", config.model.trim())
            put("temperature", temperature)
            if (maxTokens != null) put("max_tokens", maxTokens)
            put(
                "messages",
                JSONArray().apply {
                    put(JSONObject().apply {
                        put("role", "system")
                        put("content", systemPrompt)
                    })
                    put(JSONObject().apply {
                        put("role", "user")
                        put("content", userPrompt)
                    })
                }
            )
        }.toString()

        return try {
            val conn = (URL(endpoint).openConnection() as HttpURLConnection).apply {
                requestMethod = "POST"
                doOutput = true
                connectTimeout = 15_000
                readTimeout = 30_000
                setRequestProperty("Authorization", "Bearer ${config.apiKey.trim()}")
                setRequestProperty("Content-Type", "application/json; charset=utf-8")
            }
            conn.outputStream.use { it.write(payload.toByteArray(Charsets.UTF_8)) }
            val code = conn.responseCode
            val body = readResponseBody(conn, code)
            conn.disconnect()

            if (code !in 200..299) {
                val err = extractErrorMessage(body).ifBlank { "HTTP $code" }
                val rateLimited = code == 429 || body.contains("1302") || err.contains("速率限制")
                val friendlyErr = if (rateLimited) {
                    "该平台免费池当前限流（$err）。建议换用「硅基流动(免费推荐)」或「魔搭(每日免费)」"
                } else {
                    "请求失败：$err"
                }
                return Result.failure<String>(IOException(friendlyErr)) to rateLimited
            }
            val content = extractAssistantContent(body)
            if (content.isBlank()) {
                Result.failure<String>(IOException("模型返回内容为空")) to false
            } else {
                Result.success(cleanText(content)) to false
            }
        } catch (e: Exception) {
            Result.failure<String>(IOException(e.message ?: "网络请求失败", e)) to false
        }
    }

    private fun readResponseBody(conn: HttpURLConnection, code: Int): String {
        val stream = if (code in 200..299) conn.inputStream else conn.errorStream
        return stream?.bufferedReader(Charsets.UTF_8)?.use { it.readText() }.orEmpty()
    }

    private fun resolveChatEndpoint(baseUrl: String): String {
        val t = baseUrl.trim().trimEnd('/')
        return if (t.endsWith("/chat/completions")) t else "$t/chat/completions"
    }

    private fun resolveModelsEndpoint(baseUrl: String): String {
        val t = baseUrl.trim().trimEnd('/')
        return when {
            t.endsWith("/chat/completions") -> t.removeSuffix("/chat/completions") + "/models"
            t.endsWith("/models") -> t
            else -> "$t/models"
        }
    }

    private fun parseModelIds(respText: String): List<String> {
        return try {
            val root = JSONObject(respText)
            val data = root.optJSONArray("data") ?: root.optJSONArray("models") ?: return emptyList()
            val excluded = listOf("embedding", "rerank", "whisper", "tts", "dall-e", "cogview", "cogvideo", "image", "audio")
            buildList {
                for (i in 0 until data.length()) {
                    val item = data.opt(i)
                    val id = when (item) {
                        is JSONObject -> item.optString("id", item.optString("name", "")).trim()
                        is String -> item.trim()
                        else -> ""
                    }
                    if (id.isNotBlank() && excluded.none { id.contains(it, ignoreCase = true) }) {
                        add(id)
                    }
                }
            }.distinct()
        } catch (_: Exception) {
            emptyList()
        }
    }

    private fun sortModelsSmartly(models: List<String>): List<String> {
        fun rank(id: String): Int {
            val l = id.lowercase()
            return when {
                l.contains("flash-250414") || l.contains("4.5-flash") -> 0
                l.contains("flash") || l.contains("free") -> 1
                l.contains("lite") || l.contains("mini") -> 2
                l.contains("qwen2.5-7b") || l.contains("deepseek-chat") -> 3
                l.contains("chat") || l.contains("instruct") -> 4
                else -> 5
            }
        }
        return models.sortedWith(compareBy<String>({ rank(it) }, { it.lowercase() }))
    }

    private fun parseReplySuggestions(raw: String): List<YuRunReplySuggestion> {
        val cleaned = raw.trim().removePrefix("```json").removePrefix("```").removeSuffix("```").trim()
        val s = cleaned.indexOf('[')
        val e = cleaned.lastIndexOf(']')
        if (s >= 0 && e > s) {
            try {
                val arr = JSONArray(cleaned.substring(s, e + 1))
                val list = buildList {
                    for (i in 0 until arr.length()) {
                        val o = arr.optJSONObject(i) ?: continue
                        val content = cleanText(o.optString("content", ""))
                        if (content.isNotBlank()) {
                            add(YuRunReplySuggestion(o.optString("style", "推荐 ${i + 1}").trim(), content))
                        }
                    }
                }
                if (list.isNotEmpty()) return list.take(3)
            } catch (_: Exception) {
            }
        }
        val labels = listOf("稳妥得体", "简短秒回", "高情商版")
        return cleaned.lines()
            .map { it.trim().replace(Regex("^[0-9①②③]+[\\.、\\)\\s]+"), "") }
            .filter { it.length >= 2 }
            .take(3)
            .mapIndexed { idx, line -> YuRunReplySuggestion(labels.getOrElse(idx) { "推荐 ${idx + 1}" }, cleanText(line)) }
    }

    private fun extractAssistantContent(respText: String): String {
        return try {
            val choices = JSONObject(respText).optJSONArray("choices") ?: return ""
            if (choices.length() == 0) return ""
            choices.getJSONObject(0).optJSONObject("message")?.optString("content", "")?.trim().orEmpty()
        } catch (_: Exception) {
            ""
        }
    }

    private fun extractErrorMessage(respText: String): String {
        return try {
            JSONObject(respText).optJSONObject("error")?.optString("message", "").orEmpty()
        } catch (_: Exception) {
            respText.take(100)
        }
    }

    private fun cleanText(text: String): String {
        var r = text.trim()
        if ((r.startsWith("“") && r.endsWith("”")) ||
            (r.startsWith("\"") && r.endsWith("\"")) ||
            (r.startsWith("「") && r.endsWith("」"))
        ) {
            r = r.substring(1, r.length - 1).trim()
        }
        return r
    }
}
