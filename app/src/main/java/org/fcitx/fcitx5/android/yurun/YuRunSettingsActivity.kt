package org.fcitx.fcitx5.android.yurun

import android.content.res.ColorStateList
import android.content.res.Configuration
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.text.Editable
import android.text.InputType
import android.text.TextWatcher
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.ArrayAdapter
import android.widget.Button
import android.widget.EditText
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.ListView
import android.widget.ProgressBar
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.activity.enableEdgeToEdge
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.appcompat.widget.SwitchCompat
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.launch
import splitties.dimensions.dp
import java.util.UUID

class YuRunSettingsActivity : AppCompatActivity() {

    private lateinit var repository: YuRunRepository
    private var personas: MutableList<YuRunPersona> = mutableListOf()

    private lateinit var etBaseUrl: EditText
    private lateinit var etApiKey: EditText
    private lateinit var etModel: EditText
    private lateinit var btnFetchModels: Button
    private lateinit var swAutoReturn: SwitchCompat
    private lateinit var tvTestStatus: TextView
    private lateinit var personasContainer: LinearLayout

    private lateinit var etRepo: EditText
    private lateinit var etProxy: EditText
    private lateinit var swCnMirror: SwitchCompat
    private lateinit var swAutoUpdate: SwitchCompat
    private lateinit var progressUpdate: ProgressBar
    private lateinit var tvUpdateStatus: TextView

    private val isNight: Boolean
        get() = (resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) == Configuration.UI_MODE_NIGHT_YES

    private val pageBg get() = if (isNight) Color.parseColor("#000000") else Color.parseColor("#F2F2F7")
    private val cardBg get() = if (isNight) Color.parseColor("#1C1C1E") else Color.parseColor("#FFFFFF")
    private val subtleBg get() = if (isNight) Color.parseColor("#2C2C2E") else Color.parseColor("#E5E5EA")
    private val textPrimary get() = if (isNight) Color.parseColor("#FFFFFF") else Color.parseColor("#1C1C1E")
    private val textSecondary get() = if (isNight) Color.parseColor("#98989D") else Color.parseColor("#8E8E93")
    private val accent get() = if (isNight) Color.parseColor("#0A84FF") else Color.parseColor("#007AFF")
    private val successColor get() = if (isNight) Color.parseColor("#30D158") else Color.parseColor("#34C759")
    private val errorColor get() = if (isNight) Color.parseColor("#FF453A") else Color.parseColor("#FF3B30")

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        repository = YuRunRepository(this)
        personas = repository.getPersonas().toMutableList()

        window.statusBarColor = pageBg
        window.navigationBarColor = pageBg
        supportActionBar?.hide()

        val rootScroll = buildAppleStyleUi()
        setContentView(rootScroll)
        loadSavedValues()

        if (repository.isAutoCheckUpdate()) {
            checkForUpdates(silent = true)
        }
    }

    private fun buildAppleStyleUi(): View {
        val scroll = ScrollView(this).apply {
            setBackgroundColor(pageBg)
        }
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(18), dp(24), dp(18), dp(36))
        }
        ViewCompat.setOnApplyWindowInsetsListener(scroll) { _, insets ->
            val sysBars = insets.getInsets(WindowInsetsCompat.Type.systemBars())
            root.setPadding(dp(18), sysBars.top + dp(14), dp(18), sysBars.bottom + dp(28))
            insets
        }
        scroll.addView(root, ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))

        // 顶部返回 + 苹果风大标题
        val header = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        val tvBack = TextView(this).apply {
            text = "‹ 返回"
            setTextColor(accent)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 16f)
            setPadding(0, dp(4), dp(12), dp(4))
            setOnClickListener { finish() }
        }
        val tvVer = TextView(this).apply {
            text = "v${YuRunUpdater.CURRENT_VERSION}"
            setTextColor(accent)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            typeface = Typeface.DEFAULT_BOLD
            background = pillBg(subtleBg, 12f)
            setPadding(dp(10), dp(4), dp(10), dp(4))
        }
        header.addView(tvBack)
        header.addView(View(this), LinearLayout.LayoutParams(0, 1, 1f))
        header.addView(tvVer)
        root.addView(header)

        root.addView(TextView(this).apply {
            text = "✦ 语润 AI 设置"
            setTextColor(textPrimary)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 28f)
            typeface = Typeface.DEFAULT_BOLD
            setPadding(0, dp(8), 0, dp(4))
        })
        root.addView(TextView(this).apply {
            text = "已原生嵌入 26 键中文输入法顶部工具栏 · 点「✦」一键润色或帮回"
            setTextColor(textSecondary)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
            setPadding(0, 0, 0, dp(16))
        })

        // ==================== 分组 1：通用 OpenAI 接口 ====================
        root.addView(sectionHeader("通用 OPENAI 接口与免费模型预设"))
        val apiCard = appleCard()

        // 横向免费预设胶囊
        val presetScroll = HorizontalScrollView(this).apply { isHorizontalScrollBarEnabled = false }
        val presetRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        YuRunProviderPreset.ALL.forEach { preset ->
            val chip = TextView(this).apply {
                text = preset.label
                setTextColor(accent)
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
                typeface = Typeface.DEFAULT_BOLD
                background = pillBg(subtleBg, 16f)
                setPadding(dp(12), dp(7), dp(12), dp(7))
                setOnClickListener {
                    etBaseUrl.setText(preset.baseUrl)
                    etModel.setText(preset.defaultModel)
                    Toast.makeText(this@YuRunSettingsActivity, "已填入 ${preset.label}", Toast.LENGTH_SHORT).show()
                }
            }
            val lp = LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                marginEnd = dp(8)
            }
            presetRow.addView(chip, lp)
        }
        presetScroll.addView(presetRow)
        apiCard.addView(presetScroll)

        apiCard.addView(fieldLabel("Base URL"))
        etBaseUrl = appleEditText("https://open.bigmodel.cn/api/paas/v4")
        apiCard.addView(etBaseUrl)

        apiCard.addView(fieldLabel("API Key"))
        etApiKey = appleEditText("sk-...").apply {
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
        }
        apiCard.addView(etApiKey)

        apiCard.addView(fieldLabel("模型名称（可自动拉取）"))
        val modelRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        etModel = appleEditText("glm-4-flash-250414")
        btnFetchModels = appleButton("获取模型", filled = false) {
            fetchModelsAndPick()
        }
        modelRow.addView(etModel, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        modelRow.addView(btnFetchModels, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, dp(42)).apply {
            marginStart = dp(8)
        })
        apiCard.addView(modelRow)

        swAutoReturn = appleSwitch("润色替换后自动切回 26 键拼音键盘").apply {
            setPadding(0, dp(12), 0, dp(4))
        }
        apiCard.addView(swAutoReturn)

        val apiBtnRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(0, dp(10), 0, 0)
        }
        val btnSave = appleButton("保存配置", filled = true) {
            repository.saveApiConfig(readApiConfig())
            Toast.makeText(this, "配置已保存", Toast.LENGTH_SHORT).show()
        }
        val btnTest = appleButton("测试连接", filled = false) {
            val cfg = readApiConfig()
            repository.saveApiConfig(cfg)
            tvTestStatus.visibility = View.VISIBLE
            tvTestStatus.setTextColor(textSecondary)
            tvTestStatus.text = "正在测试连接…"
            lifecycleScope.launch {
                val res = YuRunAiClient.testConnection(cfg)
                res.onSuccess { ms ->
                    tvTestStatus.setTextColor(successColor)
                    tvTestStatus.text = "✅ 连接成功！延迟 ${ms}ms"
                }.onFailure { err ->
                    tvTestStatus.setTextColor(errorColor)
                    tvTestStatus.text = "❌ ${err.message}"
                }
            }
        }
        apiBtnRow.addView(btnSave, LinearLayout.LayoutParams(0, dp(44), 1f))
        apiBtnRow.addView(btnTest, LinearLayout.LayoutParams(0, dp(44), 1f).apply { marginStart = dp(10) })
        apiCard.addView(apiBtnRow)

        tvTestStatus = TextView(this).apply {
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            setPadding(0, dp(8), 0, 0)
            visibility = View.GONE
        }
        apiCard.addView(tvTestStatus)
        root.addView(apiCard)

        // ==================== 分组 2：聊天对象模板（SKILL） ====================
        val personaHeaderRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(4), dp(20), 0, dp(8))
        }
        personaHeaderRow.addView(TextView(this).apply {
            text = "聊天对象模板（SKILL）"
            setTextColor(textSecondary)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            typeface = Typeface.DEFAULT_BOLD
        }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))

        val tvReset = TextView(this).apply {
            text = "恢复默认"
            setTextColor(textSecondary)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            setPadding(dp(8), dp(4), dp(12), dp(4))
            setOnClickListener {
                personas = repository.resetPersonas().toMutableList()
                renderPersonasList()
                Toast.makeText(this@YuRunSettingsActivity, "已恢复默认 6 套模板", Toast.LENGTH_SHORT).show()
            }
        }
        val tvAdd = TextView(this).apply {
            text = "+ 新增"
            setTextColor(accent)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            typeface = Typeface.DEFAULT_BOLD
            setPadding(dp(8), dp(4), dp(4), dp(4))
            setOnClickListener { showEditPersonaDialog(null) }
        }
        personaHeaderRow.addView(tvReset)
        personaHeaderRow.addView(tvAdd)
        root.addView(personaHeaderRow)

        val personaCard = appleCard()
        personasContainer = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        personaCard.addView(personasContainer)
        root.addView(personaCard)
        renderPersonasList()

        // ==================== 分组 3：远程高速更新 ====================
        root.addView(sectionHeader("远程自动更新（国内高速多线路）"))
        val updateCard = appleCard()

        swAutoUpdate = appleSwitch("打开设置时自动检查新版本")
        swCnMirror = appleSwitch("启用国内多镜像高速通道（免梯子秒下载）").apply {
            setPadding(0, dp(6), 0, 0)
        }
        updateCard.addView(swAutoUpdate)
        updateCard.addView(swCnMirror)

        updateCard.addView(fieldLabel("GitHub 仓库"))
        etRepo = appleEditText(YuRunUpdater.DEFAULT_REPO)
        updateCard.addView(etRepo)

        updateCard.addView(fieldLabel("自定义加速前缀（留空自动用内置国内线路）"))
        etProxy = appleEditText("例如 https://ghfast.top/")
        updateCard.addView(etProxy)

        val btnCheckUpdate = appleButton("立即检查更新", filled = true) {
            saveUpdateInputs()
            checkForUpdates(silent = false)
        }
        updateCard.addView(btnCheckUpdate, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(44)).apply {
            topMargin = dp(12)
        })

        progressUpdate = ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal).apply {
            max = 100
            visibility = View.GONE
            setPadding(0, dp(8), 0, 0)
        }
        updateCard.addView(progressUpdate)

        tvUpdateStatus = TextView(this).apply {
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            setPadding(0, dp(8), 0, 0)
            visibility = View.GONE
        }
        updateCard.addView(tvUpdateStatus)
        root.addView(updateCard)

        return scroll
    }

    private fun loadSavedValues() {
        val cfg = repository.getApiConfig()
        etBaseUrl.setText(cfg.baseUrl)
        etApiKey.setText(cfg.apiKey)
        etModel.setText(cfg.model)
        swAutoReturn.isChecked = cfg.autoReturnToKeyboard

        etRepo.setText(repository.getGithubRepo())
        etProxy.setText(repository.getCustomProxy())
        swCnMirror.isChecked = repository.isCnMirrorEnabled()
        swAutoUpdate.isChecked = repository.isAutoCheckUpdate()
    }

    private fun readApiConfig() = YuRunApiConfig(
        baseUrl = etBaseUrl.text.toString().trim(),
        apiKey = etApiKey.text.toString().trim(),
        model = etModel.text.toString().trim(),
        autoReturnToKeyboard = swAutoReturn.isChecked
    )

    private fun saveUpdateInputs() {
        repository.saveUpdateConfig(
            repo = etRepo.text.toString().trim(),
            proxy = etProxy.text.toString().trim(),
            cnMirror = swCnMirror.isChecked,
            autoUpdate = swAutoUpdate.isChecked
        )
    }

    private fun fetchModelsAndPick() {
        val baseUrl = etBaseUrl.text.toString().trim()
        val key = etApiKey.text.toString().trim()
        if (baseUrl.isBlank() || key.isBlank()) {
            Toast.makeText(this, "请先填写 Base URL 和 API Key", Toast.LENGTH_SHORT).show()
            return
        }
        btnFetchModels.isEnabled = false
        btnFetchModels.text = "获取中…"
        lifecycleScope.launch {
            val res = YuRunAiClient.fetchModels(baseUrl, key)
            btnFetchModels.isEnabled = true
            btnFetchModels.text = "获取模型"
            res.onSuccess { models ->
                showModelPickerDialog(models)
            }.onFailure { err ->
                tvTestStatus.visibility = View.VISIBLE
                tvTestStatus.setTextColor(errorColor)
                tvTestStatus.text = "❌ ${err.message}"
            }
        }
    }

    private fun showModelPickerDialog(allModels: List<String>) {
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(18), dp(10), dp(18), dp(6))
        }
        val etSearch = appleEditText("搜索模型（如 flash / qwen / deepseek）")
        val displayed = allModels.toMutableList()
        val adapter = ArrayAdapter(this, android.R.layout.simple_list_item_1, displayed)
        val lv = ListView(this).apply {
            this.adapter = adapter
        }
        box.addView(etSearch)
        box.addView(lv, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(300)).apply {
            topMargin = dp(8)
        })

        val dialog = AlertDialog.Builder(this)
            .setTitle("选择模型（共 ${allModels.size} 个）")
            .setView(box)
            .setNegativeButton("取消", null)
            .create()

        etSearch.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {
                val q = s?.toString().orEmpty().trim()
                displayed.clear()
                displayed.addAll(if (q.isBlank()) allModels else allModels.filter { it.contains(q, ignoreCase = true) })
                adapter.notifyDataSetChanged()
            }
            override fun afterTextChanged(s: Editable?) = Unit
        })

        lv.setOnItemClickListener { _, _, position, _ ->
            val picked = displayed[position]
            etModel.setText(picked)
            repository.saveApiConfig(readApiConfig())
            Toast.makeText(this, "已选择：$picked", Toast.LENGTH_SHORT).show()
            dialog.dismiss()
        }
        dialog.show()
    }

    private fun renderPersonasList() {
        personasContainer.removeAllViews()
        personas.forEachIndexed { idx, p ->
            val row = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(0, dp(10), 0, dp(10))
                setOnClickListener { showEditPersonaDialog(p) }
            }
            val tvIcon = TextView(this).apply {
                text = p.icon
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 20f)
                setPadding(0, 0, dp(10), 0)
            }
            val info = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
            info.addView(TextView(this).apply {
                text = p.name
                setTextColor(textPrimary)
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
                typeface = Typeface.DEFAULT_BOLD
            })
            info.addView(TextView(this).apply {
                text = p.subtitle.ifBlank { p.systemPrompt.take(20) }
                setTextColor(textSecondary)
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            })
            val tvEdit = TextView(this).apply {
                text = "编辑 ›"
                setTextColor(accent)
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
            }
            row.addView(tvIcon)
            row.addView(info, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            row.addView(tvEdit)
            personasContainer.addView(row)
            if (idx < personas.lastIndex) {
                personasContainer.addView(View(this).apply {
                    setBackgroundColor(subtleBg)
                }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 1))
            }
        }
    }

    private fun showEditPersonaDialog(existing: YuRunPersona?) {
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(18), dp(12), dp(18), dp(6))
        }
        val etIcon = appleEditText("图标如 💼").apply { setText(existing?.icon ?: "✨") }
        val etName = appleEditText("对象名称（如 领导 / 房东）").apply { setText(existing?.name.orEmpty()) }
        val etSub = appleEditText("简短风格标签").apply { setText(existing?.subtitle.orEmpty()) }
        val etPrompt = appleEditText("提示词（System Prompt）").apply {
            minLines = 4
            maxLines = 8
            setText(existing?.systemPrompt.orEmpty())
        }
        box.addView(fieldLabel("图标"))
        box.addView(etIcon)
        box.addView(fieldLabel("名称"))
        box.addView(etName)
        box.addView(fieldLabel("风格标签"))
        box.addView(etSub)
        box.addView(fieldLabel("提示词"))
        box.addView(etPrompt)

        val builder = AlertDialog.Builder(this)
            .setTitle(if (existing == null) "新增聊天对象" else "编辑「${existing.name}」")
            .setView(box)
            .setNegativeButton("取消", null)
            .setPositiveButton("保存") { _, _ ->
                val name = etName.text.toString().trim()
                val prompt = etPrompt.text.toString().trim()
                if (name.isBlank() || prompt.isBlank()) return@setPositiveButton
                val item = YuRunPersona(
                    id = existing?.id ?: "custom_${UUID.randomUUID().toString().take(8)}",
                    name = name,
                    icon = etIcon.text.toString().trim().ifBlank { "✨" },
                    subtitle = etSub.text.toString().trim(),
                    systemPrompt = prompt
                )
                if (existing == null) {
                    personas.add(item)
                } else {
                    val i = personas.indexOfFirst { it.id == existing.id }
                    if (i >= 0) personas[i] = item
                }
                repository.savePersonas(personas)
                renderPersonasList()
            }
        if (existing != null && personas.size > 1) {
            builder.setNeutralButton("删除") { _, _ ->
                personas.removeAll { it.id == existing.id }
                repository.savePersonas(personas)
                renderPersonasList()
            }
        }
        builder.show()
    }

    private fun checkForUpdates(silent: Boolean) {
        val repo = repository.getGithubRepo()
        val cn = repository.isCnMirrorEnabled()
        val proxy = repository.getCustomProxy()
        if (!silent) {
            tvUpdateStatus.visibility = View.VISIBLE
            tvUpdateStatus.setTextColor(textSecondary)
            tvUpdateStatus.text = "正在高速检查 $repo 最新版本…"
        }
        lifecycleScope.launch {
            val res = YuRunUpdater.checkLatestRelease(repo, cn, proxy)
            res.onSuccess { rel ->
                if (YuRunUpdater.isNewer(rel.versionName)) {
                    tvUpdateStatus.visibility = View.VISIBLE
                    tvUpdateStatus.setTextColor(accent)
                    tvUpdateStatus.text = "发现新版本 ${rel.tagName}！"
                    AlertDialog.Builder(this@YuRunSettingsActivity)
                        .setTitle("发现新版本 ${rel.tagName}")
                        .setMessage("更新说明：\n${rel.releaseNotes}\n\n是否通过国内高速通道一键下载升级？")
                        .setNegativeButton("稍后", null)
                        .setPositiveButton("立即更新") { _, _ -> downloadUpdate(rel) }
                        .show()
                } else if (!silent) {
                    tvUpdateStatus.setTextColor(successColor)
                    tvUpdateStatus.text = "✅ 当前已是最新版本（${rel.tagName}）"
                }
            }.onFailure { err ->
                if (!silent) {
                    tvUpdateStatus.setTextColor(errorColor)
                    tvUpdateStatus.text = "❌ ${err.message}"
                }
            }
        }
    }

    private fun downloadUpdate(rel: YuRunReleaseInfo) {
        progressUpdate.visibility = View.VISIBLE
        progressUpdate.progress = 0
        tvUpdateStatus.visibility = View.VISIBLE
        tvUpdateStatus.setTextColor(accent)
        var route = "国内高速线路"
        lifecycleScope.launch {
            val res = YuRunUpdater.downloadApk(
                context = this@YuRunSettingsActivity,
                downloadUrl = rel.apkDownloadUrl,
                useCnMirrors = repository.isCnMirrorEnabled(),
                customProxy = repository.getCustomProxy(),
                onRoute = { route = it; tvUpdateStatus.text = "[$route] 正在连接…" },
                onProgress = { pct ->
                    progressUpdate.progress = pct
                    tvUpdateStatus.text = "[$route] 正在下载 ${rel.apkFileName} ($pct%)…"
                }
            )
            progressUpdate.visibility = View.GONE
            res.onSuccess { file ->
                tvUpdateStatus.setTextColor(successColor)
                tvUpdateStatus.text = "✅ 下载完成，正在安装…"
                YuRunUpdater.installApk(this@YuRunSettingsActivity, file)
            }.onFailure { err ->
                tvUpdateStatus.setTextColor(errorColor)
                tvUpdateStatus.text = "❌ ${err.message}"
            }
        }
    }

    private fun sectionHeader(title: String) = TextView(this).apply {
        text = title
        setTextColor(textSecondary)
        setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
        typeface = Typeface.DEFAULT_BOLD
        setPadding(dp(4), dp(18), 0, dp(8))
    }

    private fun fieldLabel(label: String) = TextView(this).apply {
        text = label
        setTextColor(textSecondary)
        setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f)
        setPadding(dp(2), dp(10), 0, dp(4))
    }

    private fun appleCard() = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        background = pillBg(cardBg, 20f)
        setPadding(dp(16), dp(14), dp(16), dp(14))
    }

    private fun appleEditText(hintText: String) = EditText(this).apply {
        hint = hintText
        setTextColor(textPrimary)
        setHintTextColor(textSecondary)
        setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
        background = pillBg(subtleBg, 12f)
        setPadding(dp(12), dp(10), dp(12), dp(10))
    }

    private fun appleButton(label: String, filled: Boolean, onClick: () -> Unit) = Button(this).apply {
        text = label
        isAllCaps = false
        setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
        typeface = Typeface.DEFAULT_BOLD
        background = pillBg(if (filled) accent else subtleBg, 22f)
        setTextColor(if (filled) Color.WHITE else accent)
        setOnClickListener { onClick() }
    }

    private fun appleSwitch(label: String) = SwitchCompat(this).apply {
        text = label
        setTextColor(textPrimary)
        setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
        thumbTintList = ColorStateList.valueOf(Color.WHITE)
        trackTintList = ColorStateList(
            arrayOf(intArrayOf(android.R.attr.state_checked), intArrayOf()),
            intArrayOf(successColor, subtleBg)
        )
    }

    private fun pillBg(color: Int, radiusDp: Float) = GradientDrawable().apply {
        shape = GradientDrawable.RECTANGLE
        cornerRadius = dp(radiusDp)
        setColor(color)
    }
}
