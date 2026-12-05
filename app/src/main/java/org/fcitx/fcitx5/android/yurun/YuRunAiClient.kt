package org.fcitx.fcitx5.android.yurun

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.BufferedReader
import java.io.ByteArrayOutputStream
import java.io.DataOutputStream
import java.io.File
import java.io.FileInputStream
import java.io.IOException
import java.io.InputStreamReader
import java.net.HttpURLConnection
import java.net.URL

object YuRunAiClient {

    private const val BASE_SYSTEM_PROMPT =
        "你是中文微信聊天润色助手。只输出改写后的最终消息正文，严禁解释、引号或AI套话。严守原意不编造事实，称呼自然、简洁口语、适配手机阅读。"

    suspend fun fetchModels(baseUrl: String, apiKey: String): Result<List<String>> = withContext(Dispatchers.IO) {
        if (baseUrl.isBlank() || apiKey.isBlank()) {
            return@withContext Result.failure(IllegalArgumentException("请先填写 Base URL 和 API Key"))
        }
        val endpoint = resolveModelsEndpoint(baseUrl)
        try {
            val conn = (URL(endpoint).openConnection() as HttpURLConnection).apply {
                requestMethod = "GET"
                connectTimeout = 10_000
                readTimeout = 18_000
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

    /**
     * 流式极速润色：首字 0.4s~0.8s 即可响应，若接口不支持 SSE 自动回退普通 JSON 解析
     */
    suspend fun polishStream(
        config: YuRunApiConfig,
        rawText: String,
        persona: YuRunPersona,
        modifier: YuRunModifier = YuRunModifier.NONE,
        previousResult: String? = null,
        onPartial: (String) -> Unit
    ): Result<String> = withContext(Dispatchers.IO) {
        if (config.apiKey.isBlank()) {
            return@withContext Result.failure(IllegalStateException("请先点击右上角「设置」填写 API Key"))
        }
        if (rawText.isBlank()) {
            return@withContext Result.failure(IllegalArgumentException("当前输入框为空，请先打字"))
        }
        val systemPrompt = "$BASE_SYSTEM_PROMPT\n对象规范：${persona.systemPrompt}"
        val userPrompt = buildString {
            append("改写为发给「").append(persona.name).append("」的消息：\n")
            append(rawText.trim())
            if (modifier != YuRunModifier.NONE) {
                append("\n要求：").append(modifier.instruction)
                if (!previousResult.isNullOrBlank()) {
                    append("\n上一版：").append(previousResult)
                }
            }
        }

        val delays = listOf(1200L, 2500L)
        var last: Result<String> = Result.failure(IOException("未知错误"))
        for (i in 0..delays.size) {
            val (res, rateLimited) = executeStreamOnce(
                config = config,
                systemPrompt = systemPrompt,
                userPrompt = userPrompt,
                temperature = if (modifier == YuRunModifier.REGENERATE) 0.9 else 0.7,
                maxTokens = 280,
                onPartial = onPartial
            )
            last = res
            if (res.isSuccess || !rateLimited || i >= delays.size) return@withContext res
            delay(delays[i])
        }
        last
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
        val systemPrompt = """你是高情商微信回复助手。请仔细阅读聊天记录（可能包含多轮 [对方] 与 [我] 的对话，请重点回复最新一条 [对方] 的消息），站在「我」的立场，针对「${persona.name}」生成 3 条不同分寸的简短中文回复，严禁 AI 套话。
只输出严格合法的 JSON 数组（不要 Markdown 代码块或任何解释）：
[{"style":"稳妥得体","content":"..."},{"style":"简短秒回","content":"..."},{"style":"高情商缓冲","content":"..."}]
对象规范：${persona.systemPrompt}"""

        val userPrompt = buildString {
            append("当前聊天上下文：\n").append(incomingContext.trim())
            if (userIntent.isNotBlank()) {
                append("\n我打算表达的意思：").append(userIntent.trim())
            }
        }

        executeChatWithRetry(config, systemPrompt, userPrompt, temperature = 0.8, maxTokens = 360).mapCatching { text ->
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

    /**
     * 预热语音接口 DNS + TCP + TLS 长连接：在用户开始说话时后台执行，
     * 说话结束提交音频时直接复用 Keep-Alive 连接，省去 300~600ms 握手延迟。
     */
    suspend fun prewarmVoiceConnection(
        apiConfig: YuRunApiConfig,
        voiceConfig: YuRunVoiceConfig
    ) = withContext(Dispatchers.IO) {
        val effectiveBaseUrl = voiceConfig.baseUrl.trim().ifBlank { apiConfig.baseUrl.trim() }
        if (effectiveBaseUrl.isBlank()) return@withContext
        try {
            val endpoint = resolveAudioTranscriptionsEndpoint(effectiveBaseUrl)
            val conn = (URL(endpoint).openConnection() as HttpURLConnection).apply {
                requestMethod = "HEAD"
                connectTimeout = 4_000
                readTimeout = 4_000
                setRequestProperty("Connection", "keep-alive")
            }
            val code = conn.responseCode
            val stream = if (code in 200..299) conn.inputStream else conn.errorStream
            stream?.use { it.readBytes() }
            // 注意：不调用 conn.disconnect()，让 Java HttpURLConnection 连接池保持 TLS Keep-Alive 复用
        } catch (_: Exception) {
        }
    }

    /**
     * 极速纯内存 AI 语音转文字：直接发送内存裁剪后的 16kHz WAV 字节流（零磁盘 I/O + 固定长度单包发送 + Keep-Alive 复用）
     */
    suspend fun transcribeAudioBytes(
        apiConfig: YuRunApiConfig,
        voiceConfig: YuRunVoiceConfig,
        wavBytes: ByteArray
    ): Result<String> = withContext(Dispatchers.IO) {
        if (wavBytes.size <= 44) {
            return@withContext Result.failure(IllegalArgumentException("录音时间太短，请靠近麦克风再说一遍"))
        }
        val effectiveBaseUrl = voiceConfig.baseUrl.trim().ifBlank { apiConfig.baseUrl.trim() }
        val effectiveApiKey = voiceConfig.apiKey.trim().ifBlank { apiConfig.apiKey.trim() }
        if (effectiveBaseUrl.isBlank() || effectiveApiKey.isBlank()) {
            return@withContext Result.failure(
                IllegalStateException("尚未配置免费 API Key，请先在「语润 AI」页填写硅基流动免费 Key")
            )
        }
        val effectiveModel = resolveEffectiveVoiceModel(voiceConfig, effectiveBaseUrl)
        val endpoint = resolveAudioTranscriptionsEndpoint(effectiveBaseUrl)
        val boundary = "----YuRunFastAudio${System.currentTimeMillis()}"
        val lineEnd = "\r\n"

        try {
            // 在内存一次性组装 multipart 请求体，启用固定长度直发，避免 chunked 额外延迟
            val bodyBuf = ByteArrayOutputStream(wavBytes.size + 512)
            DataOutputStream(bodyBuf).use { out ->
                out.writeBytes("--$boundary$lineEnd")
                out.writeBytes("Content-Disposition: form-data; name=\"model\"$lineEnd$lineEnd")
                out.write(effectiveModel.toByteArray(Charsets.UTF_8))
                out.writeBytes(lineEnd)

                if (effectiveModel.contains("whisper", ignoreCase = true)) {
                    out.writeBytes("--$boundary$lineEnd")
                    out.writeBytes("Content-Disposition: form-data; name=\"language\"$lineEnd$lineEnd")
                    out.writeBytes("zh$lineEnd")
                }

                out.writeBytes("--$boundary$lineEnd")
                out.writeBytes("Content-Disposition: form-data; name=\"file\"; filename=\"voice.wav\"$lineEnd")
                out.writeBytes("Content-Type: audio/wav$lineEnd$lineEnd")
                out.write(wavBytes)
                out.writeBytes(lineEnd)
                out.writeBytes("--$boundary--$lineEnd")
                out.flush()
            }
            val payloadBytes = bodyBuf.toByteArray()

            val conn = (URL(endpoint).openConnection() as HttpURLConnection).apply {
                requestMethod = "POST"
                doOutput = true
                doInput = true
                useCaches = false
                connectTimeout = 8_000
                readTimeout = 20_000
                setFixedLengthStreamingMode(payloadBytes.size)
                setRequestProperty("Connection", "keep-alive")
                setRequestProperty("Authorization", "Bearer $effectiveApiKey")
                setRequestProperty("Content-Type", "multipart/form-data; boundary=$boundary")
                setRequestProperty("Accept", "application/json")
            }

            conn.outputStream.use { it.write(payloadBytes) }

            val code = conn.responseCode
            val body = readResponseBody(conn, code)

            if (code !in 200..299) {
                val err = extractErrorMessage(body).ifBlank { "HTTP $code" }
                val hint = if (code == 404 || code == 405 || err.contains("model", ignoreCase = true) || err.contains("not found", ignoreCase = true)) {
                    "当前接口不支持语音转写（$err）。请在「语润 AI → 语音输入」填入免费的硅基流动 Key（SenseVoiceSmall）"
                } else {
                    "语音转写失败：$err"
                }
                return@withContext Result.failure(IOException(hint))
            }

            val parsed = parseTranscriptionText(body)
            if (parsed.isBlank()) {
                Result.failure(IOException("未识别到清晰人声，请重试"))
            } else {
                Result.success(parsed)
            }
        } catch (e: Exception) {
            Result.failure(IOException("语音转写连接失败：${e.message ?: "请检查网络"}", e))
        }
    }

    suspend fun transcribeAudio(
        apiConfig: YuRunApiConfig,
        voiceConfig: YuRunVoiceConfig,
        wavFile: File
    ): Result<String> = withContext(Dispatchers.IO) {
        if (!wavFile.exists() || wavFile.length() <= 44L) {
            return@withContext Result.failure(IllegalArgumentException("录音时间太短，请靠近麦克风再说一遍"))
        }
        val bytes = try {
            FileInputStream(wavFile).use { it.readBytes() }
        } catch (e: Exception) {
            return@withContext Result.failure(IOException("读取音频失败", e))
        }
        transcribeAudioBytes(apiConfig, voiceConfig, bytes)
    }

    private fun resolveEffectiveVoiceModel(voiceConfig: YuRunVoiceConfig, effectiveBaseUrl: String): String {
        val raw = voiceConfig.model.trim()
        val usingMainBase = voiceConfig.baseUrl.isBlank()
        val isDefaultModel = raw.isBlank() || raw == "FunAudioLLM/SenseVoiceSmall"
        if (usingMainBase && isDefaultModel) {
            val lower = effectiveBaseUrl.lowercase()
            return when {
                lower.contains("bigmodel.cn") -> "glm-asr"
                lower.contains("api.openai.com") -> "whisper-1"
                lower.contains("groq.com") -> "whisper-large-v3-turbo"
                else -> "FunAudioLLM/SenseVoiceSmall"
            }
        }
        return raw.ifBlank { "FunAudioLLM/SenseVoiceSmall" }
    }

    private fun resolveAudioTranscriptionsEndpoint(baseUrl: String): String {
        val t = baseUrl.trim().trimEnd('/')
        return when {
            t.endsWith("/audio/transcriptions") -> t
            t.endsWith("/chat/completions") -> t.removeSuffix("/chat/completions") + "/audio/transcriptions"
            else -> "$t/audio/transcriptions"
        }
    }

    private fun parseTranscriptionText(respText: String): String {
        val trimmed = respText.trim()
        val raw = try {
            val obj = JSONObject(trimmed)
            obj.optString("text", obj.optString("transcript", "")).trim()
        } catch (_: Exception) {
            trimmed
        }
        // 清理 SenseVoice 可能残留的 <|zh|> / <|NEUTRAL|> / <|Speech|> 等元标记
        return raw.replace(Regex("<\\|[^|]+\\|>"), "").trim()
    }

    private suspend fun executeStreamOnce(
        config: YuRunApiConfig,
        systemPrompt: String,
        userPrompt: String,
        temperature: Double,
        maxTokens: Int,
        onPartial: (String) -> Unit
    ): Pair<Result<String>, Boolean> {
        val endpoint = resolveChatEndpoint(config.baseUrl)
        val payload = buildChatPayload(config.model, systemPrompt, userPrompt, temperature, maxTokens, stream = true)

        return try {
            val conn = (URL(endpoint).openConnection() as HttpURLConnection).apply {
                requestMethod = "POST"
                doOutput = true
                connectTimeout = 10_000
                readTimeout = 25_000
                setRequestProperty("Authorization", "Bearer ${config.apiKey.trim()}")
                setRequestProperty("Content-Type", "application/json; charset=utf-8")
                setRequestProperty("Accept", "text/event-stream, application/json")
            }
            conn.outputStream.use { it.write(payload.toByteArray(Charsets.UTF_8)) }
            val code = conn.responseCode
            if (code !in 200..299) {
                val body = readResponseBody(conn, code)
                conn.disconnect()
                val err = extractErrorMessage(body).ifBlank { "HTTP $code" }
                val rateLimited = code == 429 || body.contains("1302") || err.contains("速率限制")
                val friendlyErr = if (rateLimited) {
                    "该平台免费池当前限流（$err）。建议换用「硅基流动(免费推荐)」或「魔搭(每日免费)」"
                } else {
                    "请求失败：$err"
                }
                return Result.failure<String>(IOException(friendlyErr)) to rateLimited
            }

            val contentType = conn.contentType.orEmpty().lowercase()
            if (!contentType.contains("event-stream")) {
                val body = readResponseBody(conn, code)
                conn.disconnect()
                val content = extractAssistantContent(body)
                return if (content.isBlank()) {
                    Result.failure<String>(IOException("模型返回内容为空")) to false
                } else {
                    Result.success(cleanText(content)) to false
                }
            }

            val sb = StringBuilder()
            var lastEmit = 0L
            BufferedReader(InputStreamReader(conn.inputStream, Charsets.UTF_8)).use { reader ->
                while (true) {
                    val line = reader.readLine() ?: break
                    val trimmed = line.trim()
                    if (!trimmed.startsWith("data:")) continue
                    val data = trimmed.removePrefix("data:").trim()
                    if (data == "[DONE]" || data.isEmpty()) break
                    try {
                        val choices = JSONObject(data).optJSONArray("choices") ?: continue
                        if (choices.length() == 0) continue
                        val delta = choices.getJSONObject(0).optJSONObject("delta") ?: continue
                        val chunk = delta.optString("content", "")
                        if (chunk.isNotEmpty()) {
                            sb.append(chunk)
                            val now = System.currentTimeMillis()
                            if (now - lastEmit >= 60L) {
                                lastEmit = now
                                val partial = cleanText(sb.toString())
                                withContext(Dispatchers.Main) { onPartial(partial) }
                            }
                        }
                    } catch (_: Exception) {
                        // ignore malformed SSE chunk
                    }
                }
            }
            conn.disconnect()
            val finalContent = cleanText(sb.toString())
            if (finalContent.isBlank()) {
                Result.failure<String>(IOException("模型返回内容为空")) to false
            } else {
                Result.success(finalContent) to false
            }
        } catch (e: Exception) {
            Result.failure<String>(IOException(e.message ?: "网络请求失败", e)) to false
        }
    }

    private suspend fun executeChatWithRetry(
        config: YuRunApiConfig,
        systemPrompt: String,
        userPrompt: String,
        temperature: Double,
        maxTokens: Int? = null
    ): Result<String> {
        val delays = listOf(1200L, 2500L)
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
        val payload = buildChatPayload(config.model, systemPrompt, userPrompt, temperature, maxTokens, stream = false)

        return try {
            val conn = (URL(endpoint).openConnection() as HttpURLConnection).apply {
                requestMethod = "POST"
                doOutput = true
                connectTimeout = 10_000
                readTimeout = 25_000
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

    private fun buildChatPayload(
        model: String,
        systemPrompt: String,
        userPrompt: String,
        temperature: Double,
        maxTokens: Int?,
        stream: Boolean
    ): String {
        val m = model.trim()
        val lower = m.lowercase()
        return JSONObject().apply {
            put("model", m)
            put("temperature", temperature)
            put("stream", stream)
            if (maxTokens != null) put("max_tokens", maxTokens)
            // 对支持关闭思考链的模型自动关闭冗余思考，响应速度提升 3~5 倍
            if (lower.contains("qwen3") || lower.contains("glm-4.5") || lower.contains("thinking")) {
                put("enable_thinking", false)
            }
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
                l.contains("qwen2.5-7b") || l.contains("qwen2.5-14b") -> 0
                l.contains("flash-250414") || l.contains("gemini-2.0-flash") -> 1
                l.contains("flash") || l.contains("free") || l.contains("lite") -> 2
                l.contains("deepseek-chat") || l.contains("mini") -> 3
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
