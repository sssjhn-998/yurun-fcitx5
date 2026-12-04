package org.fcitx.fcitx5.android.yurun

data class YuRunPersona(
    val id: String,
    val name: String,
    val icon: String,
    val subtitle: String,
    val systemPrompt: String
)

data class YuRunApiConfig(
    val baseUrl: String = "https://api.siliconflow.cn/v1",
    val apiKey: String = "",
    val model: String = "Qwen/Qwen2.5-7B-Instruct",
    val autoReturnToKeyboard: Boolean = false
)

data class YuRunVoiceConfig(
    val useAiAsr: Boolean = true,
    val baseUrl: String = "",
    val apiKey: String = "",
    val model: String = "FunAudioLLM/SenseVoiceSmall"
)

data class YuRunVoicePreset(
    val label: String,
    val baseUrl: String,
    val model: String
) {
    companion object {
        val ALL = listOf(
            YuRunVoicePreset("硅基流动(免费推荐)", "https://api.siliconflow.cn/v1", "FunAudioLLM/SenseVoiceSmall"),
            YuRunVoicePreset("智谱 GLM-ASR", "https://open.bigmodel.cn/api/paas/v4", "glm-asr"),
            YuRunVoicePreset("OpenAI Whisper", "https://api.openai.com/v1", "whisper-1"),
            YuRunVoicePreset("Groq Whisper", "https://api.groq.com/openai/v1", "whisper-large-v3-turbo")
        )
    }
}

enum class YuRunModifier(val label: String, val instruction: String) {
    NONE("标准润色", ""),
    REGENERATE("换一版", "请换一种更自然、不同于上一版的表达方式，保留原意和对象风格。"),
    SHORTER("更简短", "请大幅精简字数，保留核心信息，控制在 1~2 句话内，适合手机秒回。"),
    SOFTER("更委婉", "请让语气更加委婉、柔和、高情商，降低生硬感或压迫感。")
}

data class YuRunReplySuggestion(
    val style: String,
    val content: String
)

data class YuRunProviderPreset(
    val label: String,
    val baseUrl: String,
    val defaultModel: String
) {
    companion object {
        val ALL = listOf(
            YuRunProviderPreset("硅基流动(免费推荐)", "https://api.siliconflow.cn/v1", "Qwen/Qwen2.5-7B-Instruct"),
            YuRunProviderPreset("魔搭(每日免费)", "https://api-inference.modelscope.cn/v1", "Qwen/Qwen2.5-72B-Instruct"),
            YuRunProviderPreset("混元(免费)", "https://api.hunyuan.cloud.tencent.com/v1", "hunyuan-lite"),
            YuRunProviderPreset("智谱(免费)", "https://open.bigmodel.cn/api/paas/v4", "glm-4-flash-250414"),
            YuRunProviderPreset("DeepSeek", "https://api.deepseek.com/v1", "deepseek-chat"),
            YuRunProviderPreset("通义千问", "https://dashscope.aliyuncs.com/compatible-mode/v1", "qwen-plus"),
            YuRunProviderPreset("豆包(火山)", "https://ark.cn-beijing.volces.com/api/v3", "doubao-1-5-pro-32k-250115"),
            YuRunProviderPreset("OpenAI", "https://api.openai.com/v1", "gpt-4o-mini"),
            YuRunProviderPreset("Gemini兼容", "https://generativelanguage.googleapis.com/v1beta/openai", "gemini-2.0-flash")
        )
    }
}

object YuRunDefaultPersonas {
    val ALL = listOf(
        YuRunPersona(
            id = "leader",
            name = "领导",
            icon = "💼",
            subtitle = "简洁汇报·结论先行",
            systemPrompt = "目标对象：职场领导/上级。\n写作要求：\n1. 结论先行、逻辑清晰，把核心结果、进度或需要拍板的事项放在最前面。\n2. 语气礼貌、专业、不卑不亢，如原文未带称呼，可在开头自然加上简短问候（如「领导好，」或直接切入）。\n3. 如果包含多个事项，用简洁的 1、2、3 分点列出，方便领导扫一眼就能回复。\n4. 结尾明确下一步动作或请示，避免含糊其辞，严禁官僚套话。"
        ),
        YuRunPersona(
            id = "teacher",
            name = "老师",
            icon = "🎓",
            subtitle = "尊师谦逊·诉求明确",
            systemPrompt = "目标对象：老师/导师/前辈。\n写作要求：\n1. 语气恭敬谦逊、大方得体，使用「您」，开头自然加上「老师您好」等礼貌称呼。\n2. 简明扼要交代背景和具体诉求，减少老师的阅读和回复成本。\n3. 涉及约时间或请教时，语气留有余地，结尾加上礼貌致谢，保持真诚自然。"
        ),
        YuRunPersona(
            id = "elder",
            name = "长辈",
            icon = "🍵",
            subtitle = "温暖礼貌·通俗好读",
            systemPrompt = "目标对象：家中长辈（父母、叔伯阿姨、爷爷奶奶等）。\n写作要求：\n1. 语气温暖亲切、有礼貌、接地气，像晚辈在身边好好说话。\n2. 用词通俗易懂，句子简短清晰，绝不使用网络热词、缩写或夹杂英文。\n3. 适当融入一句自然的关心或报平安；若是拒绝或提醒长辈，要委婉体贴，先肯定好意再说原因。"
        ),
        YuRunPersona(
            id = "girlfriend",
            name = "女朋友",
            icon = "💕",
            subtitle = "温柔自然·高情绪价值",
            systemPrompt = "目标对象：女朋友/亲密伴侣。\n写作要求：\n1. 语气真诚、温柔、有生活气息和亲密感，优先照顾对方情绪，再沟通具体事情。\n2. 绝对禁止公文味、客服腔、说教感、讲大道理和油腻土味情话。\n3. 适当保留自然的口语语气词（如「呀」「嘛」「啦」），不过度堆砌 emoji。"
        ),
        YuRunPersona(
            id = "friend",
            name = "朋友",
            icon = "🍻",
            subtitle = "轻松口语·松弛自然",
            systemPrompt = "目标对象：熟人/好朋友/同学。\n写作要求：\n1. 保持轻松、自然、接地气的口语风格，像平时微信随手发的一样。\n2. 把凌乱的大白话理顺，去掉语病和歧义，绝不能改得太正式或客套。\n3. 严禁使用「您」「敬请」「感谢理解」等生分词汇。"
        ),
        YuRunPersona(
            id = "colleague",
            name = "同事/客户",
            icon = "🤝",
            subtitle = "专业友善·高效协作",
            systemPrompt = "目标对象：平级同事、跨部门对接人或外部客户。\n写作要求：\n1. 语气专业、友善、有协作感，既客气又不失清晰边界。\n2. 把需要配合的内容、时间节点或对接事项表述清楚，减少来回确认成本。\n3. 催进度或提修改意见时对事不对人，语气平和，像真实职场 IM 沟通一样自然。"
        )
    )
}
