package org.fcitx.fcitx5.android.yurun

import android.content.Context
import android.content.Intent
import android.content.res.ColorStateList
import android.content.res.Configuration
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.provider.Settings
import android.text.Editable
import android.text.InputType
import android.text.TextWatcher
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.InputMethodManager
import android.widget.ArrayAdapter
import android.widget.Button
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.GridLayout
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
import org.fcitx.fcitx5.android.data.InputFeedbacks.InputFeedbackMode
import org.fcitx.fcitx5.android.data.prefs.AppPrefs
import org.fcitx.fcitx5.android.data.theme.Theme
import org.fcitx.fcitx5.android.data.theme.ThemeManager
import org.fcitx.fcitx5.android.data.theme.ThemePreset
import org.fcitx.fcitx5.android.ui.main.MainActivity
import org.fcitx.fcitx5.android.ui.main.settings.SettingsRoute
import org.fcitx.fcitx5.android.ui.setup.SetupActivity
import org.fcitx.fcitx5.android.utils.AppUtil
import splitties.dimensions.dp
import java.util.UUID

class YuRunHomeActivity : AppCompatActivity() {

    private lateinit var repository: YuRunRepository
    private var personas: MutableList<YuRunPersona> = mutableListOf()
    private var currentTab = TAB_HOME
    private var latestRelease: YuRunReleaseInfo? = null

    private lateinit var pageHome: ScrollView
    private lateinit var pageSkin: ScrollView
    private lateinit var pageAi: ScrollView
    private lateinit var pageSettings: ScrollView

    private val tabIconViews = mutableListOf<TextView>()
    private val tabLabelViews = mutableListOf<TextView>()

    // Home dynamic views
    private lateinit var homePreviewSlot: FrameLayout
    private lateinit var tvHomeVersionPill: TextView
    private lateinit var bannerUpdateCard: LinearLayout
    private lateinit var tvBannerTitle: TextView
    private lateinit var tvBannerDesc: TextView
    private lateinit var tvImeStatus: TextView
    private lateinit var etSandbox: EditText

    // Skin dynamic views
    private lateinit var skinPreviewSlot: FrameLayout
    private lateinit var skinGrid: GridLayout
    private lateinit var swKeyBorder: SwitchCompat
    private val cornerBtns = mutableListOf<Pair<Int, Button>>()

    // AI dynamic views
    private lateinit var etBaseUrl: EditText
    private lateinit var etApiKey: EditText
    private lateinit var etModel: EditText
    private lateinit var btnFetchModels: Button
    private lateinit var swAutoReturn: SwitchCompat
    private lateinit var tvTestStatus: TextView
    private lateinit var etVoiceBaseUrl: EditText
    private lateinit var etVoiceApiKey: EditText
    private lateinit var etVoiceModel: EditText
    private lateinit var tvScreenReadStatus: TextView
    private lateinit var btnScreenReadToggle: Button
    private lateinit var personasContainer: LinearLayout

    // Settings dynamic views
    private lateinit var etRepo: EditText
    private lateinit var etProxy: EditText
    private lateinit var swAutoUpdate: SwitchCompat
    private lateinit var swCnMirror: SwitchCompat
    private lateinit var progressUpdate: ProgressBar
    private lateinit var tvUpdateStatus: TextView
    private val hapticBtns = mutableListOf<Pair<Int, Button>>()
    private lateinit var swMemoryEnabled: SwitchCompat
    private lateinit var tvMemoryStats: TextView
    private lateinit var dictsContainer: LinearLayout
    private lateinit var progressDict: ProgressBar
    private lateinit var tvDictStatus: TextView

    private data class AppleSkinItem(
        val theme: Theme.Builtin,
        val title: String,
        val subtitle: String,
        val swatchHex: String
    )

    private val appleSkins = listOf(
        AppleSkinItem(ThemePreset.AppleLight, "苹果浅白", "经典 iOS 极简", "#007AFF"),
        AppleSkinItem(ThemePreset.AppleDark, "苹果暗夜", "优雅深灰质感", "#3A3A3C"),
        AppleSkinItem(ThemePreset.AppleMidnightOLED, "午夜纯黑", "OLED 深邃纯黑", "#0A0A0C"),
        AppleSkinItem(ThemePreset.AppleStarlight, "星光钛金", "温润象牙暖白", "#C5A880"),
        AppleSkinItem(ThemePreset.AppleDesertTitanium, "沙漠钛金", "高级暖棕暗色", "#C89B6E"),
        AppleSkinItem(ThemePreset.AppleAlpineGreen, "苍岭绿", "沉静自然呼吸", "#2E6F5E"),
        AppleSkinItem(ThemePreset.AppleDeepPurple, "暗夜紫", "灵动柔雾深紫", "#9B7BFF"),
        AppleSkinItem(ThemePreset.AppleBlushPink, "樱花粉", "轻盈柔和粉调", "#E15B84")
    )

    private val isNight: Boolean
        get() = (resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) == Configuration.UI_MODE_NIGHT_YES

    private val pageBg get() = if (isNight) Color.parseColor("#000000") else Color.parseColor("#F2F2F7")
    private val cardBg get() = if (isNight) Color.parseColor("#1C1C1E") else Color.parseColor("#FFFFFF")
    private val subtleBg get() = if (isNight) Color.parseColor("#2C2C2E") else Color.parseColor("#E5E5EA")
    private val dividerColor get() = if (isNight) Color.parseColor("#38383A") else Color.parseColor("#E5E5EA")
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

        window.statusBarColor = Color.TRANSPARENT
        window.navigationBarColor = cardBg
        supportActionBar?.hide()

        setContentView(buildRootLayout())
        loadSavedValues()
        refreshKeyboardPreviews()
        refreshSkinCards()
        refreshCornerButtons()
        refreshHapticButtons()
        refreshDictCenterUi()

        val initialTab = intent?.getIntExtra(EXTRA_TAB, TAB_HOME) ?: TAB_HOME
        selectTab(initialTab)

        if (SetupActivity.shouldShowUp()) {
            startActivity(Intent(this, SetupActivity::class.java))
        }

        // 首次启动自动导入随包预置的常用中文词库（网络热词 / 萌娘百科 / 汉语成语词典）
        lifecycleScope.launch {
            val count = YuRunDictCenter.installPrebuiltDictsIfNeeded(this@YuRunHomeActivity)
            if (count > 0) {
                refreshDictCenterUi()
                Toast.makeText(this@YuRunHomeActivity, "已自动装好 $count 套常用中文词库", Toast.LENGTH_SHORT).show()
            }
        }

        if (repository.isAutoCheckUpdate()) {
            checkForUpdates(silent = true)
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        val tab = intent.getIntExtra(EXTRA_TAB, -1)
        if (tab in TAB_HOME..TAB_SETTINGS) selectTab(tab)
    }

    override fun onResume() {
        super.onResume()
        updateImeStatus()
        refreshScreenReadStatus()
        refreshMemoryStatusUi()
        refreshKeyboardPreviews()
        refreshSkinCards()
        refreshCornerButtons()
    }

    private fun buildRootLayout(): View {
        val outer = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(pageBg)
        }

        val contentFrame = FrameLayout(this)
        pageHome = buildHomePage()
        pageSkin = buildSkinPage()
        pageAi = buildAiPage()
        pageSettings = buildSettingsPage()

        contentFrame.addView(pageHome, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        contentFrame.addView(pageSkin, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        contentFrame.addView(pageAi, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        contentFrame.addView(pageSettings, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))

        outer.addView(contentFrame, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))

        // 苹果风底部分隔线 + 四 Tab 导航栏
        outer.addView(View(this).apply { setBackgroundColor(dividerColor) }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 1))

        val tabBar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setBackgroundColor(cardBg)
            gravity = Gravity.CENTER
            setPadding(dp(8), dp(6), dp(8), dp(6))
        }
        val tabDefs = listOf(
            "⌂" to "首页",
            "◐" to "换肤",
            "✦" to "语润 AI",
            "⚙" to "设置"
        )
        tabDefs.forEachIndexed { idx, (icon, label) ->
            val tabItem = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                gravity = Gravity.CENTER
                setPadding(0, dp(4), 0, dp(4))
                setOnClickListener { selectTab(idx) }
            }
            val tvIcon = TextView(this).apply {
                text = icon
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 19f)
                gravity = Gravity.CENTER
            }
            val tvLabel = TextView(this).apply {
                text = label
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f)
                typeface = Typeface.DEFAULT_BOLD
                gravity = Gravity.CENTER
            }
            tabIconViews.add(tvIcon)
            tabLabelViews.add(tvLabel)
            tabItem.addView(tvIcon)
            tabItem.addView(tvLabel)
            tabBar.addView(tabItem, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        }
        outer.addView(tabBar, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))

        ViewCompat.setOnApplyWindowInsetsListener(outer) { _, insets ->
            val sys = insets.getInsets(WindowInsetsCompat.Type.systemBars())
            listOf(pageHome, pageSkin, pageAi, pageSettings).forEach { sc ->
                (sc.getChildAt(0) as? View)?.setPadding(dp(18), sys.top + dp(14), dp(18), dp(24))
            }
            tabBar.setPadding(dp(8), dp(6), dp(8), sys.bottom + dp(6))
            insets
        }
        return outer
    }

    private fun selectTab(tab: Int) {
        currentTab = tab
        pageHome.visibility = if (tab == TAB_HOME) View.VISIBLE else View.GONE
        pageSkin.visibility = if (tab == TAB_SKIN) View.VISIBLE else View.GONE
        pageAi.visibility = if (tab == TAB_AI) View.VISIBLE else View.GONE
        pageSettings.visibility = if (tab == TAB_SETTINGS) View.VISIBLE else View.GONE
        tabIconViews.forEachIndexed { idx, tv ->
            val c = if (idx == tab) accent else textSecondary
            tv.setTextColor(c)
            tabLabelViews[idx].setTextColor(c)
        }
    }

    // ==================== TAB 1: 首页（键盘预览 + 状态 + 体验） ====================

    private fun buildHomePage(): ScrollView {
        val scroll = ScrollView(this).apply { setBackgroundColor(pageBg) }
        val root = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        scroll.addView(root, ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))

        // Apple Large Title + Version Pill
        val topRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        topRow.addView(TextView(this).apply {
            text = "语润输入法"
            setTextColor(textPrimary)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 30f)
            typeface = Typeface.DEFAULT_BOLD
        }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))

        tvHomeVersionPill = TextView(this).apply {
            text = "v${YuRunUpdater.CURRENT_VERSION}"
            setTextColor(accent)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            typeface = Typeface.DEFAULT_BOLD
            background = pillBg(subtleBg, 14f)
            setPadding(dp(12), dp(5), dp(12), dp(5))
            setOnClickListener {
                val rel = latestRelease
                if (rel != null) showUpdateDialog(rel) else {
                    selectTab(TAB_SETTINGS)
                    checkForUpdates(silent = false)
                }
            }
        }
        topRow.addView(tvHomeVersionPill)
        root.addView(topRow)

        root.addView(TextView(this).apply {
            text = "26 键全拼 · 原生内置 AI 润色与帮回"
            setTextColor(textSecondary)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
            setPadding(0, dp(4), 0, dp(12))
        })

        // 自动检查发现新版本横幅
        bannerUpdateCard = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            background = pillBg(accent, 18f)
            setPadding(dp(16), dp(12), dp(14), dp(12))
            visibility = View.GONE
            setOnClickListener { latestRelease?.let { showUpdateDialog(it) } }
        }
        val bannerTextCol = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        tvBannerTitle = TextView(this).apply {
            text = "发现新版本"
            setTextColor(Color.WHITE)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
            typeface = Typeface.DEFAULT_BOLD
        }
        tvBannerDesc = TextView(this).apply {
            text = "点击通过国内高速通道一键升级"
            setTextColor(Color.parseColor("#E6FFFFFF"))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
        }
        bannerTextCol.addView(tvBannerTitle)
        bannerTextCol.addView(tvBannerDesc)
        bannerUpdateCard.addView(bannerTextCol, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        bannerUpdateCard.addView(TextView(this).apply {
            text = "立即更新"
            setTextColor(accent)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            typeface = Typeface.DEFAULT_BOLD
            background = pillBg(Color.WHITE, 14f)
            setPadding(dp(12), dp(6), dp(12), dp(6))
        })
        root.addView(bannerUpdateCard, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
            bottomMargin = dp(12)
        })

        // 核心视觉：首页键盘实时预览
        val previewHeader = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(4), dp(4), dp(4), dp(8))
        }
        previewHeader.addView(TextView(this).apply {
            text = "当前键盘预览"
            setTextColor(textSecondary)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            typeface = Typeface.DEFAULT_BOLD
        }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        previewHeader.addView(TextView(this).apply {
            text = "去换肤 ›"
            setTextColor(accent)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            typeface = Typeface.DEFAULT_BOLD
            setOnClickListener { selectTab(TAB_SKIN) }
        })
        root.addView(previewHeader)

        homePreviewSlot = FrameLayout(this).apply {
            setOnClickListener {
                etSandbox.requestFocus()
                val imm = getSystemService(Context.INPUT_METHOD_SERVICE) as InputMethodManager
                imm.showSoftInput(etSandbox, InputMethodManager.SHOW_IMPLICIT)
            }
        }
        root.addView(homePreviewSlot, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))

        // 输入法启用状态 + 快捷体验区
        root.addView(sectionHeader("快速启用与体验"))
        val statusCard = appleCard()
        tvImeStatus = TextView(this).apply {
            setTextColor(textSecondary)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
        }
        statusCard.addView(tvImeStatus)

        val btnRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(0, dp(12), 0, dp(12))
        }
        btnRow.addView(appleButton("系统启用输入法", filled = true) {
            startActivity(Intent(Settings.ACTION_INPUT_METHOD_SETTINGS))
        }, LinearLayout.LayoutParams(0, dp(42), 1f))
        btnRow.addView(appleButton("切换为语润键盘", filled = false) {
            etSandbox.requestFocus()
            val imm = getSystemService(Context.INPUT_METHOD_SERVICE) as InputMethodManager
            imm.showInputMethodPicker()
        }, LinearLayout.LayoutParams(0, dp(42), 1f).apply { marginStart = dp(10) })
        statusCard.addView(btnRow)

        etSandbox = appleEditText("点击这里弹起键盘试打，再点工具栏「AI✦」体验流式润色").apply {
            minLines = 2
            setText("明天感冒发烧去不了公司了，帮我请个假，手头的事后天补上")
        }
        statusCard.addView(etSandbox)
        root.addView(statusCard)

        // 快捷功能卡片
        root.addView(sectionHeader("快捷入口"))
        val quickCard = appleCard()
        quickCard.addView(appleNavRow("✦ 配置免费 AI 模型与聊天模板", "智谱 / 硅基流动 / 魔搭 · 自动获取模型") {
            selectTab(TAB_AI)
        })
        quickCard.addView(hairline())
        quickCard.addView(appleNavRow("◐ 8 款苹果风键盘皮肤", "实时切换浅白 / 暗夜 / 纯黑 / 钛金 / 苍岭绿") {
            selectTab(TAB_SKIN)
        })
        quickCard.addView(hairline())
        quickCard.addView(appleNavRow("⚙ 键盘手感与远程高速更新", "高度、震动、词库与国内多线路一键升级") {
            selectTab(TAB_SETTINGS)
        })
        root.addView(quickCard)

        return scroll
    }

    // ==================== TAB 2: 换肤页面 ====================

    private fun buildSkinPage(): ScrollView {
        val scroll = ScrollView(this).apply { setBackgroundColor(pageBg) }
        val root = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        scroll.addView(root, ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))

        root.addView(TextView(this).apply {
            text = "换肤"
            setTextColor(textPrimary)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 30f)
            typeface = Typeface.DEFAULT_BOLD
        })
        root.addView(TextView(this).apply {
            text = "点选即刻生效至真实键盘 · 仿图二极简 26 键造型"
            setTextColor(textSecondary)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
            setPadding(0, dp(4), 0, dp(14))
        })

        skinPreviewSlot = FrameLayout(this)
        root.addView(skinPreviewSlot, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))

        root.addView(sectionHeader("精选苹果风皮肤（8 款）"))
        skinGrid = GridLayout(this).apply { columnCount = 2 }
        root.addView(skinGrid, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))

        root.addView(sectionHeader("按键造型微调"))
        val tweakCard = appleCard()
        swKeyBorder = appleSwitch("独立立体按键边框（图二风格）").apply {
            isChecked = ThemeManager.prefs.keyBorder.getValue()
            setOnCheckedChangeListener { _, checked ->
                ThemeManager.prefs.keyBorder.setValue(checked)
                refreshKeyboardPreviews()
            }
        }
        tweakCard.addView(swKeyBorder)

        tweakCard.addView(fieldLabel("按键圆角"))
        val cornerRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(0, dp(4), 0, dp(4))
        }
        listOf(6 to "精巧 6dp", 8 to "经典 8dp", 12 to "圆润 12dp").forEachIndexed { idx, (dpVal, label) ->
            val btn = appleButton(label, filled = false) {
                ThemeManager.prefs.keyRadius.setValue(dpVal)
                refreshCornerButtons()
                refreshKeyboardPreviews()
            }
            cornerBtns.add(dpVal to btn)
            cornerRow.addView(btn, LinearLayout.LayoutParams(0, dp(38), 1f).apply {
                if (idx > 0) marginStart = dp(8)
            })
        }
        tweakCard.addView(cornerRow)

        tweakCard.addView(hairline().apply {
            (layoutParams as? LinearLayout.LayoutParams)?.topMargin = dp(10)
        })
        tweakCard.addView(appleNavRow("自定义壁纸与更多主题", "打开自定义背景图、随系统深浅色切换") {
            AppUtil.launchMainToThemeList(this)
        })
        root.addView(tweakCard)

        return scroll
    }

    // ==================== TAB 3: 语润 AI 配置与模板 ====================

    private fun buildAiPage(): ScrollView {
        val scroll = ScrollView(this).apply { setBackgroundColor(pageBg) }
        val root = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        scroll.addView(root, ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))

        root.addView(TextView(this).apply {
            text = "语润 AI"
            setTextColor(textPrimary)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 30f)
            typeface = Typeface.DEFAULT_BOLD
        })
        root.addView(TextView(this).apply {
            text = "支持 SSE 流式极速润色 · 自动拉取模型 · 3 条高情商帮回"
            setTextColor(textSecondary)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
            setPadding(0, dp(4), 0, dp(12))
        })

        root.addView(sectionHeader("通用 OPENAI 接口与免费模型预设"))
        val apiCard = appleCard()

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
                    Toast.makeText(this@YuRunHomeActivity, "已填入 ${preset.label}", Toast.LENGTH_SHORT).show()
                }
            }
            presetRow.addView(chip, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                marginEnd = dp(8)
            })
        }
        presetScroll.addView(presetRow)
        apiCard.addView(presetScroll)

        apiCard.addView(fieldLabel("Base URL"))
        etBaseUrl = appleEditText("https://api.siliconflow.cn/v1")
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
        etModel = appleEditText("Qwen/Qwen2.5-7B-Instruct")
        btnFetchModels = appleButton("获取模型", filled = false) { fetchModelsAndPick() }
        modelRow.addView(etModel, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        modelRow.addView(btnFetchModels, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, dp(42)).apply {
            marginStart = dp(8)
        })
        apiCard.addView(modelRow)

        swAutoReturn = appleSwitch("润色替换后自动切回 26 键键盘").apply {
            setPadding(0, dp(12), 0, dp(4))
        }
        apiCard.addView(swAutoReturn)

        val apiBtnRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(0, dp(10), 0, 0)
        }
        apiBtnRow.addView(appleButton("保存配置", filled = true) {
            repository.saveApiConfig(readApiConfig())
            Toast.makeText(this, "配置已保存", Toast.LENGTH_SHORT).show()
        }, LinearLayout.LayoutParams(0, dp(44), 1f))
        apiBtnRow.addView(appleButton("测试连接", filled = false) {
            val cfg = readApiConfig()
            repository.saveApiConfig(cfg)
            tvTestStatus.visibility = View.VISIBLE
            tvTestStatus.setTextColor(textSecondary)
            tvTestStatus.text = "正在测试连接…"
            lifecycleScope.launch {
                val res = YuRunAiClient.testConnection(cfg)
                res.onSuccess { ms ->
                    tvTestStatus.setTextColor(successColor)
                    tvTestStatus.text = "✅ 连接成功！响应耗时 ${ms}ms"
                }.onFailure { err ->
                    tvTestStatus.setTextColor(errorColor)
                    tvTestStatus.text = "❌ ${err.message}"
                }
            }
        }, LinearLayout.LayoutParams(0, dp(44), 1f).apply { marginStart = dp(10) })
        apiCard.addView(apiBtnRow)

        tvTestStatus = TextView(this).apply {
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            setPadding(0, dp(8), 0, 0)
            visibility = View.GONE
        }
        apiCard.addView(tvTestStatus)
        root.addView(apiCard)

        // 极速 AI 语音识别设置（长按空格触发 · 仅使用免费高精度 AI 识别）
        root.addView(sectionHeader("极速 AI 语音输入（长按空格键触发）"))
        val voiceCard = appleCard()

        val voicePresetScroll = HorizontalScrollView(this).apply { isHorizontalScrollBarEnabled = false }
        val voicePresetRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        YuRunVoicePreset.ALL.forEach { preset ->
            val chip = TextView(this).apply {
                text = preset.label
                setTextColor(accent)
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
                typeface = Typeface.DEFAULT_BOLD
                background = pillBg(subtleBg, 16f)
                setPadding(dp(12), dp(7), dp(12), dp(7))
                setOnClickListener {
                    etVoiceBaseUrl.setText(preset.baseUrl)
                    etVoiceModel.setText(preset.model)
                    Toast.makeText(this@YuRunHomeActivity, "已填入 ${preset.label}", Toast.LENGTH_SHORT).show()
                }
            }
            voicePresetRow.addView(chip, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                marginEnd = dp(8)
            })
        }
        voicePresetScroll.addView(voicePresetRow)
        voiceCard.addView(voicePresetScroll)

        voiceCard.addView(fieldLabel("语音接口 Base URL（留空则自动复用上方主接口）"))
        etVoiceBaseUrl = appleEditText("留空复用主接口，或填 https://api.siliconflow.cn/v1")
        voiceCard.addView(etVoiceBaseUrl)

        voiceCard.addView(fieldLabel("语音 API Key（留空则自动复用上方主 Key）"))
        etVoiceApiKey = appleEditText("留空复用主 Key，或单独填硅基流动免费 Key").apply {
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
        }
        voiceCard.addView(etVoiceApiKey)

        voiceCard.addView(fieldLabel("语音识别模型"))
        etVoiceModel = appleEditText("FunAudioLLM/SenseVoiceSmall")
        voiceCard.addView(etVoiceModel)

        voiceCard.addView(TextView(this).apply {
            text = "推荐硅基流动免费 SenseVoiceSmall：中文、方言与中英混说自带标点，准确率远超手机系统语音。"
            setTextColor(textSecondary)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f)
            setPadding(0, dp(8), 0, dp(10))
        })

        voiceCard.addView(appleButton("保存语音配置", filled = true) {
            repository.saveVoiceConfig(readVoiceConfig())
            Toast.makeText(this, "语音配置已保存，长按空格即可体验", Toast.LENGTH_SHORT).show()
        }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(42)))
        root.addView(voiceCard)

        // 帮我回 · 屏幕自动读消息（无障碍服务开关）
        root.addView(sectionHeader("帮我回 · 自动读取微信聊天记录"))
        val readCard = appleCard()
        tvScreenReadStatus = TextView(this).apply {
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
            typeface = Typeface.DEFAULT_BOLD
            setPadding(0, 0, 0, dp(4))
        }
        readCard.addView(tvScreenReadStatus)
        readCard.addView(TextView(this).apply {
            text = "开启系统无障碍「语润屏幕读消息」后，点击「帮我回」可直接看懂当前微信/QQ聊天框里的多轮对话，无需再手动复制粘贴。仅在您点击时本地读取，绝不后台上传。"
            setTextColor(textSecondary)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            setPadding(0, 0, 0, dp(10))
        })
        btnScreenReadToggle = appleButton("前往系统无障碍一键开启", filled = true) {
            YuRunChatReaderService.openAccessibilitySettings(this)
        }
        readCard.addView(btnScreenReadToggle, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(42)))
        root.addView(readCard)

        // 聊天对象模板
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
        personaHeaderRow.addView(TextView(this).apply {
            text = "恢复默认"
            setTextColor(textSecondary)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            setPadding(dp(8), dp(4), dp(12), dp(4))
            setOnClickListener {
                personas = repository.resetPersonas().toMutableList()
                renderPersonasList()
                Toast.makeText(this@YuRunHomeActivity, "已恢复默认 6 套模板", Toast.LENGTH_SHORT).show()
            }
        })
        personaHeaderRow.addView(TextView(this).apply {
            text = "+ 新增"
            setTextColor(accent)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            typeface = Typeface.DEFAULT_BOLD
            setPadding(dp(8), dp(4), dp(4), dp(4))
            setOnClickListener { showEditPersonaDialog(null) }
        })
        root.addView(personaHeaderRow)

        val personaCard = appleCard()
        personasContainer = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        personaCard.addView(personasContainer)
        root.addView(personaCard)
        renderPersonasList()

        return scroll
    }

    // ==================== TAB 4: 独立设置页面（iOS Grouped List） ====================

    private fun buildSettingsPage(): ScrollView {
        val scroll = ScrollView(this).apply { setBackgroundColor(pageBg) }
        val root = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        scroll.addView(root, ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))

        root.addView(TextView(this).apply {
            text = "设置"
            setTextColor(textPrimary)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 30f)
            typeface = Typeface.DEFAULT_BOLD
            setPadding(0, 0, 0, dp(8))
        })

        // 分组一：键盘打击感（线性马达）
        root.addView(sectionHeader("键盘打击感（线性马达调校）"))
        val hapticCard = appleCard()
        hapticCard.addView(TextView(this).apply {
            text = "配合微缩放按压回弹动画，一键调节清脆敲击手感"
            setTextColor(textSecondary)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            setPadding(0, 0, 0, dp(10))
        })
        val hapticRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        listOf(
            Triple(0, "关闭", 0),
            Triple(8, "轻盈", 130),
            Triple(12, "清脆", 185),
            Triple(18, "强劲", 240)
        ).forEachIndexed { idx, (ms, label, amp) ->
            val btn = appleButton(label, filled = false) {
                val kp = AppPrefs.getInstance().keyboard
                if (ms == 0) {
                    kp.hapticOnKeyPress.setValue(InputFeedbackMode.Disabled)
                } else {
                    kp.hapticOnKeyPress.setValue(InputFeedbackMode.Enabled)
                    kp.buttonPressVibrationMilliseconds.setValue(ms)
                    kp.buttonPressVibrationAmplitude.setValue(amp)
                }
                refreshHapticButtons()
                Toast.makeText(this, "打击感已切换为「$label」", Toast.LENGTH_SHORT).show()
            }
            hapticBtns.add(ms to btn)
            hapticRow.addView(btn, LinearLayout.LayoutParams(0, dp(38), 1f).apply {
                if (idx > 0) marginStart = dp(6)
            })
        }
        hapticCard.addView(hapticRow)
        root.addView(hapticCard)

        // 分组二：🧠 输入法记忆（词频自学习与常用短语）
        root.addView(sectionHeader("输入法记忆（词频自学习与快捷短语）"))
        val memoryCard = appleCard()
        swMemoryEnabled = appleSwitch("开启输入法智能记忆与拼音联想预测").apply {
            isChecked = YuRunMemoryManager.isEnabled(this@YuRunHomeActivity)
            setOnCheckedChangeListener { _, checked ->
                YuRunMemoryManager.setEnabled(this@YuRunHomeActivity, checked)
                org.fcitx.fcitx5.android.daemon.FcitxDaemon.getFirstConnectionOrNull()?.runIfReady {
                    runCatching {
                        val raw = getAddonConfig("pinyin")
                        val cfg = raw.findByName("cfg")
                        val pred = cfg?.findByName("Prediction")
                        if (cfg != null && pred != null) {
                            pred.value = if (checked) "True" else "False"
                            setAddonConfig("pinyin", cfg)
                        }
                    }
                }
                refreshMemoryStatusUi()
                Toast.makeText(
                    this@YuRunHomeActivity,
                    if (checked) "已开启输入法自学习记忆" else "已暂停记录新词句",
                    Toast.LENGTH_SHORT
                ).show()
            }
        }
        memoryCard.addView(swMemoryEnabled)
        tvMemoryStats = TextView(this).apply {
            setTextColor(textSecondary)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            setPadding(0, dp(4), 0, dp(10))
        }
        memoryCard.addView(tvMemoryStats)

        val memBtnRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        memBtnRow.addView(appleButton("管理记忆词句", filled = false) {
            showMemoryListDialog()
        }, LinearLayout.LayoutParams(0, dp(38), 1f))
        memBtnRow.addView(appleButton("+ 拼音快捷短语", filled = true) {
            showAddPinyinShortcutDialog()
        }, LinearLayout.LayoutParams(0, dp(38), 1f).apply { marginStart = dp(8) })
        memoryCard.addView(memBtnRow)
        root.addView(memoryCard)

        // 分组三：📚 词库中心（常用中文语库一键高速下载）
        root.addView(sectionHeader("常用中文词库中心（国内高速下载）"))
        val dictCard = appleCard()
        dictCard.addView(TextView(this).apply {
            text = "已内置预装网络热词 / 萌娘热词 / 成语词典，下方可一键补充搜狗与维基大词库"
            setTextColor(textSecondary)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            setPadding(0, 0, 0, dp(8))
        })
        progressDict = ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal).apply {
            max = 100
            visibility = View.GONE
            setPadding(0, 0, 0, dp(6))
        }
        tvDictStatus = TextView(this).apply {
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            setPadding(0, 0, 0, dp(8))
            visibility = View.GONE
        }
        dictCard.addView(progressDict)
        dictCard.addView(tvDictStatus)

        dictsContainer = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        dictCard.addView(dictsContainer)
        dictCard.addView(hairline())
        dictCard.addView(appleNavRow("导入本地搜狗 .scel / .dict 词库", "管理全部已装拼音词库与启用状态") {
            launchFcitxRoute(SettingsRoute.PinyinDict())
        })
        root.addView(dictCard)

        // 分组三：键盘与输入法底层设置
        root.addView(sectionHeader("输入法与高级设置"))
        val fcitxCard = appleCard()
        fcitxCard.addView(appleNavRow("输入法与中文词库", "管理全拼 / 双拼、导入搜狗/雾凇词库") {
            launchFcitxRoute(SettingsRoute.InputMethodList)
        })
        fcitxCard.addView(hairline())
        fcitxCard.addView(appleNavRow("虚拟键盘与手感", "调节键盘高度、震动反馈、按键音效") {
            launchFcitxRoute(SettingsRoute.VirtualKeyboard)
        })
        fcitxCard.addView(hairline())
        fcitxCard.addView(appleNavRow("候选词与剪贴板", "候选栏样式、剪贴板历史管理") {
            launchFcitxRoute(SettingsRoute.Clipboard)
        })
        fcitxCard.addView(hairline())
        fcitxCard.addView(appleNavRow("全部高级设置 (Fcitx5)", "全局选项、附加组件、备份与导出") {
            startActivity(Intent(this, MainActivity::class.java))
        })
        root.addView(fcitxCard)

        // 分组二：远程更新与国内高速通道
        root.addView(sectionHeader("软件更新与国内高速通道"))
        val updateCard = appleCard()
        swAutoUpdate = appleSwitch("打开软件时自动检查新版本")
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

        updateCard.addView(appleButton("立即检查更新（当前 v${YuRunUpdater.CURRENT_VERSION}）", filled = true) {
            saveUpdateInputs()
            checkForUpdates(silent = false)
        }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(44)).apply {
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

    // ==================== 1:1 实时键盘预览卡片渲染（仿图二布局） ====================

    private fun refreshKeyboardPreviews() {
        val activeTheme = ThemeManager.activeTheme
        val radiusDp = ThemeManager.prefs.keyRadius.getValue().toFloat()
        val bordered = ThemeManager.prefs.keyBorder.getValue()

        homePreviewSlot.removeAllViews()
        homePreviewSlot.addView(buildKeyboardPreviewView(activeTheme, radiusDp, bordered))

        skinPreviewSlot.removeAllViews()
        skinPreviewSlot.addView(buildKeyboardPreviewView(activeTheme, radiusDp, bordered))
    }

    private fun buildKeyboardPreviewView(theme: Theme, radiusDp: Float, bordered: Boolean): View {
        val wrapper = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                cornerRadius = dp(20f)
                setColor(theme.keyboardColor)
                setStroke(dp(1), theme.dividerColor)
            }
            setPadding(dp(6), dp(8), dp(6), dp(10))
        }

        // 顶部仿图二 6 图标工具栏预览
        val bar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(6), dp(2), dp(6), dp(8))
        }
        val barIcons = listOf("⌄", "☺", "📋", "⌨", "AI✦", "∨")
        barIcons.forEachIndexed { idx, txt ->
            val tv = TextView(this).apply {
                text = txt
                gravity = Gravity.CENTER
                setTextSize(TypedValue.COMPLEX_UNIT_SP, if (idx == 4) 12f else 14f)
                typeface = if (idx == 4) Typeface.DEFAULT_BOLD else Typeface.DEFAULT
                setTextColor(if (idx == 4) theme.accentKeyBackgroundColor else theme.altKeyTextColor)
            }
            bar.addView(tv, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        }
        wrapper.addView(bar)

        val row1 = listOf("Q" to "1", "W" to "2", "E" to "3", "R" to "4", "T" to "5", "Y" to "6", "U" to "7", "I" to "8", "O" to "9", "P" to "0")
        val row2 = listOf("A" to "~", "S" to "!", "D" to "@", "F" to "#", "G" to "%", "H" to "\"", "J" to "'", "K" to "*", "L" to "?")
        val row3 = listOf("Z" to "(", "X" to ")", "C" to "-", "V" to "_", "B" to ":", "N" to ";", "M" to "/")

        wrapper.addView(buildPreviewAlphaRow(row1, theme, radiusDp, bordered, sidePadDp = 0))
        wrapper.addView(buildPreviewAlphaRow(row2, theme, radiusDp, bordered, sidePadDp = 12))

        // 第三排：⇧ + Z~M + ⌫
        val r3 = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(0, dp(4), 0, 0)
        }
        r3.addView(buildPreviewSimpleKey("⇧", theme, radiusDp, bordered, isAlt = true), LinearLayout.LayoutParams(0, dp(36), 1.45f).apply { marginEnd = dp(3) })
        row3.forEach { (main, sub) ->
            r3.addView(buildPreviewKey(main, sub, theme, radiusDp, bordered), LinearLayout.LayoutParams(0, dp(36), 1f).apply {
                marginStart = dp(1.5f).toInt(); marginEnd = dp(1.5f).toInt()
            })
        }
        r3.addView(buildPreviewSimpleKey("⌫", theme, radiusDp, bordered, isAlt = true), LinearLayout.LayoutParams(0, dp(36), 1.45f).apply { marginStart = dp(3) })
        wrapper.addView(r3)

        // 第四排（1:1 仿图二）：符 | 123 | , | 空格 | . | 中/英 | ↵
        val r4 = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(0, dp(5), 0, 0)
        }
        val bottomKeys = listOf(
            Triple("符", 1.15f, true),
            Triple("123", 1.25f, true),
            Triple("，", 1.0f, false),
            Triple("␣ 🎙", 2.85f, false),
            Triple("。", 1.0f, false),
            Triple("中/英", 1.25f, true),
            Triple("↵", 1.45f, true)
        )
        bottomKeys.forEachIndexed { idx, (label, weight, alt) ->
            val k = buildPreviewSimpleKey(label, theme, radiusDp, bordered, isAlt = alt)
            r4.addView(k, LinearLayout.LayoutParams(0, dp(36), weight).apply {
                if (idx > 0) marginStart = dp(3)
            })
        }
        wrapper.addView(r4)

        return wrapper
    }

    private fun buildPreviewAlphaRow(
        keys: List<Pair<String, String>>,
        theme: Theme,
        radiusDp: Float,
        bordered: Boolean,
        sidePadDp: Int
    ): LinearLayout {
        return LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(dp(sidePadDp), dp(4), dp(sidePadDp), 0)
            keys.forEach { (main, sub) ->
                addView(buildPreviewKey(main, sub, theme, radiusDp, bordered), LinearLayout.LayoutParams(0, dp(36), 1f).apply {
                    marginStart = dp(1.5f).toInt()
                    marginEnd = dp(1.5f).toInt()
                })
            }
        }
    }

    private fun buildPreviewKey(main: String, sub: String, theme: Theme, radiusDp: Float, bordered: Boolean): View {
        return LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            background = GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                cornerRadius = dp(radiusDp)
                setColor(if (bordered) theme.keyBackgroundColor else Color.TRANSPARENT)
            }
            addView(TextView(this@YuRunHomeActivity).apply {
                text = sub
                gravity = Gravity.CENTER
                setTextColor(theme.altKeyTextColor)
                alpha = 0.7f
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 8f)
            })
            addView(TextView(this@YuRunHomeActivity).apply {
                text = main
                gravity = Gravity.CENTER
                setTextColor(theme.keyTextColor)
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
            })
        }
    }

    private fun buildPreviewSimpleKey(label: String, theme: Theme, radiusDp: Float, bordered: Boolean, isAlt: Boolean): View {
        return TextView(this).apply {
            text = label
            gravity = Gravity.CENTER
            setTextColor(if (isAlt) theme.altKeyTextColor else theme.keyTextColor)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, if (label.length >= 3) 10f else 12f)
            background = GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                cornerRadius = dp(radiusDp)
                setColor(
                    when {
                        !bordered -> Color.TRANSPARENT
                        isAlt -> theme.altKeyBackgroundColor
                        else -> theme.keyBackgroundColor
                    }
                )
            }
        }
    }

    // ==================== 皮肤卡片与圆角联动 ====================

    private fun refreshSkinCards() {
        skinGrid.removeAllViews()
        val activeName = ThemeManager.activeTheme.name
        appleSkins.forEach { item ->
            val selected = item.theme.name == activeName
            val card = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(dp(12), dp(12), dp(12), dp(12))
                background = GradientDrawable().apply {
                    shape = GradientDrawable.RECTANGLE
                    cornerRadius = dp(18f)
                    setColor(cardBg)
                    setStroke(dp(if (selected) 2 else 1), if (selected) accent else dividerColor)
                }
                setOnClickListener {
                    ThemeManager.prefs.followSystemDayNightTheme.setValue(false)
                    ThemeManager.setNormalModeTheme(item.theme)
                    refreshSkinCards()
                    refreshKeyboardPreviews()
                    Toast.makeText(this@YuRunHomeActivity, "已应用「${item.title}」键盘皮肤", Toast.LENGTH_SHORT).show()
                }
            }
            val swatch = View(this).apply {
                background = GradientDrawable().apply {
                    shape = GradientDrawable.OVAL
                    setColor(Color.parseColor(item.swatchHex))
                    setStroke(dp(1), dividerColor)
                }
            }
            val textCol = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(dp(10), 0, 0, 0)
            }
            textCol.addView(TextView(this).apply {
                text = item.title
                setTextColor(textPrimary)
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
                typeface = Typeface.DEFAULT_BOLD
            })
            textCol.addView(TextView(this).apply {
                text = item.subtitle
                setTextColor(textSecondary)
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 10f)
            })
            card.addView(swatch, LinearLayout.LayoutParams(dp(28), dp(28)))
            card.addView(textCol, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            if (selected) {
                card.addView(TextView(this).apply {
                    text = "✓"
                    setTextColor(accent)
                    setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f)
                    typeface = Typeface.DEFAULT_BOLD
                })
            }

            val lp = GridLayout.LayoutParams().apply {
                width = 0
                height = ViewGroup.LayoutParams.WRAP_CONTENT
                columnSpec = GridLayout.spec(GridLayout.UNDEFINED, 1f)
                val m = dp(5)
                setMargins(m, m, m, m)
            }
            skinGrid.addView(card, lp)
        }
    }

    private fun refreshCornerButtons() {
        val currentDp = ThemeManager.prefs.keyRadius.getValue()
        cornerBtns.forEach { (dpVal, btn) ->
            val selected = dpVal == currentDp
            btn.background = pillBg(if (selected) accent else subtleBg, 18f)
            btn.setTextColor(if (selected) Color.WHITE else accent)
        }
    }

    private fun refreshHapticButtons() {
        val kp = AppPrefs.getInstance().keyboard
        val activeMs = if (kp.hapticOnKeyPress.getValue() == InputFeedbackMode.Disabled) {
            0
        } else {
            kp.buttonPressVibrationMilliseconds.getValue().let { if (it <= 0) 12 else it }
        }
        hapticBtns.forEach { (ms, btn) ->
            val selected = ms == activeMs || (ms == 12 && activeMs !in listOf(0, 8, 12, 18))
            btn.background = pillBg(if (selected) accent else subtleBg, 18f)
            btn.setTextColor(if (selected) Color.WHITE else accent)
        }
    }

    private fun refreshDictCenterUi() {
        dictsContainer.removeAllViews()
        YuRunDictCenter.ONLINE_DICTS.forEachIndexed { idx, item ->
            val installed = YuRunDictCenter.isInstalled(item.fileName)
            val row = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(0, dp(10), 0, dp(10))
            }
            val col = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
            col.addView(TextView(this).apply {
                text = "${item.title}  (${item.sizeLabel})"
                setTextColor(textPrimary)
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
                typeface = Typeface.DEFAULT_BOLD
            })
            col.addView(TextView(this).apply {
                text = item.desc
                setTextColor(textSecondary)
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f)
            })
            row.addView(col, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                marginEnd = dp(8)
            })

            val actionBtn = TextView(this).apply {
                text = if (installed) "已安装" else "下载"
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
                typeface = Typeface.DEFAULT_BOLD
                gravity = Gravity.CENTER
                setPadding(dp(12), dp(6), dp(12), dp(6))
                background = pillBg(if (installed) subtleBg else accent, 14f)
                setTextColor(if (installed) successColor else Color.WHITE)
                setOnClickListener {
                    if (installed) {
                        AlertDialog.Builder(this@YuRunHomeActivity)
                            .setTitle(item.title)
                            .setMessage("该词库已安装并启用。是否移除该词库？")
                            .setNegativeButton("保留", null)
                            .setPositiveButton("删除") { _, _ ->
                                YuRunDictCenter.deleteUserDict(item.fileName)
                                refreshDictCenterUi()
                                Toast.makeText(this@YuRunHomeActivity, "已删除「${item.title}」", Toast.LENGTH_SHORT).show()
                            }
                            .show()
                    } else {
                        downloadDictItem(item)
                    }
                }
            }
            row.addView(actionBtn)
            dictsContainer.addView(row)
            if (idx < YuRunDictCenter.ONLINE_DICTS.lastIndex) {
                dictsContainer.addView(hairline())
            }
        }
    }

    private fun downloadDictItem(item: RemoteDictItem) {
        progressDict.visibility = View.VISIBLE
        progressDict.progress = 0
        tvDictStatus.visibility = View.VISIBLE
        tvDictStatus.setTextColor(accent)
        var route = "国内高速线路"
        lifecycleScope.launch {
            val res = YuRunDictCenter.downloadAndInstall(
                context = this@YuRunHomeActivity,
                item = item,
                useCnMirrors = repository.isCnMirrorEnabled(),
                customProxy = repository.getCustomProxy(),
                onRoute = { route = it; tvDictStatus.text = "[$route] 正在连接 ${item.title}…" },
                onProgress = { pct ->
                    progressDict.progress = pct
                    tvDictStatus.text = "[$route] 正在下载 ${item.title} ($pct%)…"
                }
            )
            progressDict.visibility = View.GONE
            res.onSuccess {
                tvDictStatus.setTextColor(successColor)
                tvDictStatus.text = "✅ 「${item.title}」安装成功并已生效！"
                refreshDictCenterUi()
            }.onFailure { err ->
                tvDictStatus.setTextColor(errorColor)
                tvDictStatus.text = "❌ 下载失败：${err.message}"
            }
        }
    }

    // ==================== 辅助业务逻辑 ====================

    private fun updateImeStatus() {
        val imm = getSystemService(Context.INPUT_METHOD_SERVICE) as InputMethodManager
        val enabled = imm.enabledInputMethodList.any { it.packageName == packageName }
        if (enabled) {
            tvImeStatus.text = "● 已启用「语润输入法」 · 在微信打字后点顶部「AI✦」即可一键流式润色或帮回"
            tvImeStatus.setTextColor(successColor)
        } else {
            tvImeStatus.text = "● 尚未在系统启用，请点击下方按钮开启并切换为「语润输入法」"
            tvImeStatus.setTextColor(textSecondary)
        }
    }

    private fun refreshScreenReadStatus() {
        if (!::tvScreenReadStatus.isInitialized) return
        val enabled = YuRunChatReaderService.isServiceEnabled(this)
        if (enabled) {
            tvScreenReadStatus.text = "● 已开启「语润屏幕读消息」· 帮我回可直接看懂微信聊天框"
            tvScreenReadStatus.setTextColor(successColor)
            btnScreenReadToggle.text = "查看无障碍权限设置"
        } else {
            tvScreenReadStatus.text = "● 未开启屏幕读消息（当前帮我回仅读取剪贴板）"
            tvScreenReadStatus.setTextColor(textSecondary)
            btnScreenReadToggle.text = "前往系统无障碍一键开启"
        }
    }

    private fun refreshMemoryStatusUi() {
        if (!::tvMemoryStats.isInitialized) return
        val enabled = YuRunMemoryManager.isEnabled(this)
        val count = YuRunMemoryManager.getCount(this)
        val topPreview = YuRunMemoryManager.getTopPhrases(this, 3).joinToString(" / ") { it.text }
        tvMemoryStats.text = if (enabled) {
            if (count > 0) "已自动记忆 $count 条高频词句（常用：$topPreview）· 点键盘 AI✦ →「记忆」可一键上屏"
            else "已开启拼音词频学习与联想预测，日常打字会自动记住常用词句"
        } else {
            "记忆功能已关闭（现有 $count 条记录仍保留，可手动管理或清空）"
        }
    }

    private fun showMemoryListDialog() {
        val list = YuRunMemoryManager.getTopPhrases(this, 60)
        if (list.isEmpty()) {
            Toast.makeText(this, "当前暂无记忆词句，正常打字后会自动记录", Toast.LENGTH_SHORT).show()
            return
        }
        val labels = list.map { "${it.text}   (使用 ${it.count} 次)" }.toTypedArray()
        AlertDialog.Builder(this)
            .setTitle("已记忆的高频词句（点击可删除）")
            .setItems(labels) { _, which ->
                val target = list[which]
                YuRunMemoryManager.removePhrase(this, target.text)
                refreshMemoryStatusUi()
                Toast.makeText(this, "已遗忘「${target.text}」", Toast.LENGTH_SHORT).show()
            }
            .setNeutralButton("全部清空") { _, _ ->
                YuRunMemoryManager.clearAll(this)
                refreshMemoryStatusUi()
                Toast.makeText(this, "已清空全部记忆词句", Toast.LENGTH_SHORT).show()
            }
            .setPositiveButton("关闭", null)
            .show()
    }

    private fun showAddPinyinShortcutDialog() {
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(12), dp(20), dp(4))
        }
        val etKey = EditText(this).apply {
            hint = "拼音简码（例如 dz 或 yx，纯英文字母）"
        }
        val etVal = EditText(this).apply {
            hint = "对应记住的内容（例如常用地址、邮箱、口头禅）"
        }
        box.addView(etKey)
        box.addView(etVal)
        AlertDialog.Builder(this)
            .setTitle("添加拼音快捷记忆短语")
            .setView(box)
            .setNegativeButton("取消", null)
            .setPositiveButton("记住") { _, _ ->
                val k = etKey.text.toString().trim()
                val v = etVal.text.toString().trim()
                if (YuRunMemoryManager.addPinyinShortcut(k, v)) {
                    YuRunMemoryManager.recordCommittedText(this, v)
                    refreshMemoryStatusUi()
                    Toast.makeText(this, "已记住！打拼音「$k」即可首选「$v」", Toast.LENGTH_LONG).show()
                } else {
                    Toast.makeText(this, "请填写纯字母拼音码和对应内容", Toast.LENGTH_SHORT).show()
                }
            }
            .show()
    }

    private fun launchFcitxRoute(route: SettingsRoute) {
        val intent = Intent(this, MainActivity::class.java).apply {
            action = Intent.ACTION_RUN
            putExtra(MainActivity.EXTRA_SETTINGS_ROUTE, route)
        }
        startActivity(intent)
    }

    private fun loadSavedValues() {
        val cfg = repository.getApiConfig()
        etBaseUrl.setText(cfg.baseUrl)
        etApiKey.setText(cfg.apiKey)
        etModel.setText(cfg.model)
        swAutoReturn.isChecked = cfg.autoReturnToKeyboard

        val voiceCfg = repository.getVoiceConfig()
        etVoiceBaseUrl.setText(voiceCfg.baseUrl)
        etVoiceApiKey.setText(voiceCfg.apiKey)
        etVoiceModel.setText(voiceCfg.model)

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

    private fun readVoiceConfig() = YuRunVoiceConfig(
        useAiAsr = true,
        baseUrl = etVoiceBaseUrl.text.toString().trim(),
        apiKey = etVoiceApiKey.text.toString().trim(),
        model = etVoiceModel.text.toString().trim().ifBlank { "FunAudioLLM/SenseVoiceSmall" }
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
        val etSearch = appleEditText("搜索模型（如 qwen / flash / deepseek）")
        val displayed = allModels.toMutableList()
        val adapter = ArrayAdapter(this, android.R.layout.simple_list_item_1, displayed)
        val lv = ListView(this).apply { this.adapter = adapter }
        box.addView(etSearch)
        box.addView(lv, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(300)).apply { topMargin = dp(8) })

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
            row.addView(TextView(this).apply {
                text = p.icon
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 20f)
                setPadding(0, 0, dp(10), 0)
            })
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
            row.addView(info, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            row.addView(TextView(this).apply {
                text = "编辑 ›"
                setTextColor(accent)
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
            })
            personasContainer.addView(row)
            if (idx < personas.lastIndex) personasContainer.addView(hairline())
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
            minLines = 4; maxLines = 8; setText(existing?.systemPrompt.orEmpty())
        }
        box.addView(fieldLabel("图标")); box.addView(etIcon)
        box.addView(fieldLabel("名称")); box.addView(etName)
        box.addView(fieldLabel("风格标签")); box.addView(etSub)
        box.addView(fieldLabel("提示词")); box.addView(etPrompt)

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
                if (existing == null) personas.add(item) else {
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
                    latestRelease = rel
                    tvHomeVersionPill.text = "新版本 ${rel.tagName}"
                    bannerUpdateCard.visibility = View.VISIBLE
                    tvBannerTitle.text = "发现新版本 ${rel.tagName}"
                    tvBannerDesc.text = rel.releaseNotes.lineSequence().firstOrNull()?.take(30) ?: "点击高速一键升级"
                    tvUpdateStatus.visibility = View.VISIBLE
                    tvUpdateStatus.setTextColor(accent)
                    tvUpdateStatus.text = "发现新版本 ${rel.tagName}！"
                    showUpdateDialog(rel)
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

    private fun showUpdateDialog(rel: YuRunReleaseInfo) {
        AlertDialog.Builder(this)
            .setTitle("发现新版本 ${rel.tagName}")
            .setMessage("更新说明：\n${rel.releaseNotes}\n\n将自动通过国内高速线路下载并覆盖升级。")
            .setNegativeButton("稍后", null)
            .setPositiveButton("立即更新") { _, _ -> downloadUpdate(rel) }
            .show()
    }

    private fun downloadUpdate(rel: YuRunReleaseInfo) {
        selectTab(TAB_SETTINGS)
        progressUpdate.visibility = View.VISIBLE
        progressUpdate.progress = 0
        tvUpdateStatus.visibility = View.VISIBLE
        tvUpdateStatus.setTextColor(accent)
        var route = "国内高速线路"
        lifecycleScope.launch {
            val res = YuRunUpdater.downloadApk(
                context = this@YuRunHomeActivity,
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
                YuRunUpdater.installApk(this@YuRunHomeActivity, file)
            }.onFailure { err ->
                tvUpdateStatus.setTextColor(errorColor)
                tvUpdateStatus.text = "❌ ${err.message}"
            }
        }
    }

    // ==================== 苹果风通用组件 ====================

    private fun sectionHeader(title: String) = TextView(this).apply {
        text = title
        setTextColor(textSecondary)
        setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
        typeface = Typeface.DEFAULT_BOLD
        setPadding(dp(6), dp(18), 0, dp(8))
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

    private fun appleNavRow(title: String, subtitle: String, onClick: () -> Unit): LinearLayout {
        return LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, dp(10), 0, dp(10))
            setOnClickListener { onClick() }
            val col = LinearLayout(this@YuRunHomeActivity).apply { orientation = LinearLayout.VERTICAL }
            col.addView(TextView(this@YuRunHomeActivity).apply {
                text = title
                setTextColor(textPrimary)
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
                typeface = Typeface.DEFAULT_BOLD
            })
            col.addView(TextView(this@YuRunHomeActivity).apply {
                text = subtitle
                setTextColor(textSecondary)
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            })
            addView(col, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            addView(TextView(this@YuRunHomeActivity).apply {
                text = "›"
                setTextColor(textSecondary)
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 20f)
            })
        }
    }

    private fun hairline() = View(this).apply {
        setBackgroundColor(dividerColor)
        layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 1)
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

    companion object {
        const val EXTRA_TAB = "yurun_tab"
        const val TAB_HOME = 0
        const val TAB_SKIN = 1
        const val TAB_AI = 2
        const val TAB_SETTINGS = 3
    }
}
