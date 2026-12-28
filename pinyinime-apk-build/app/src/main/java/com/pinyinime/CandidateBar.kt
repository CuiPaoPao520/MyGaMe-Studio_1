package com.pinyinime

import android.content.Context
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.StateListDrawable
import android.text.TextUtils
import android.util.AttributeSet
import android.view.Gravity
import android.view.View
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView

/**
 * CandidateBar.kt — 候选栏薄壳（阶段九 · 按真机截图复刻界面）。
 *
 * 【阶段五 · 与键盘同窗口】本 View 由 ImeService 挂进 onCreateInputView()
 * 返回的垂直 LinearLayout 根容器顶部；系统候选栏通道
 * (onCreateCandidatesView) 返回 null 已关闭。候选栏与键盘同属一个 IME
 * 窗口，总高度恒定，应用输入框不会被二次 resize 遮挡。
 *
 * 关键约束：**高度恒定 80dp 且常驻 VISIBLE**，无候选 / 英文模式只换文案，
 * 绝不 GONE 或改 LayoutParams，否则 IME 窗口高度变化会让输入框跳动。
 *
 * 【阶段九 · 截图复刻】两行结构（阶段十五上段扩高，总高 80dp 恒定）：
 *  - 上段（阶段十五 44dp）拼音行：左侧显示分音节拼音（shi'y'ti'yan'd'g，来自
 *    SessionState.displayPinyin），点击即清空；右侧 "< 1/7 >" 翻页、
 *    「✕」清空、「∨」展开全部候选、「⌄」收起键盘；
 *  - 下段 36dp 候选行：HorizontalScrollView 横滑候选（对齐微信），
 *    候选项最小宽 54dp、1dp 竖分隔线、按下 StateListDrawable 变深；
 *    首项**微信绿粗体 + 浅绿圆角底**高亮（复刻截图「使用体验度高」），
 *    展开态改渲染 state.allCandidates（仍单行横滑，窗口高度不变）。
 *
 * 【阶段十一 · 按钮收敛】右侧只保留 4 类入口，且都带 contentDescription：
 *   X 清空拼音 / "< 1/5 >" 翻页 / "∨"(点后变 "∧") 展开·收起更多候选 /
 *   "收起" 收起键盘。删掉形似 V/v 的混淆箭头，语义与图标说明一一对应。
 *
 * 【阶段十三 · 视觉精修】背景 #F5F6F8 与键盘 #E9ECF2 同色系分层；
 * 首项高亮改 9dp 圆角胶囊 + 浅绿描边、翻页箭头统一微信绿、
 * 拼音串用柔和深灰中黑体；高度与常驻 VISIBLE 不变。
 *
 * 【阶段十五 · 按截图复刻顶部圆形工具栏】上段由 20dp 拼音行扩为 44dp
 * 「工具栏/拼音行」复合层：空闲时显示 6 个白色圆形图标（＋📋😀123 文A ∨，
 * 全部有真实交互），输入拼音时切成拼音串 + 翻页/清空/展开/收起控件；
 * 两层同容器切换 visibility，总高恒定为 80dp（44+36），输入框不跳动。
 * 背景 #EFF1F5 与键盘 #E8EAF1 同色系，圆标纯白 + 按压变灰。
 *
 * 【阶段十六 · 深度还原】顶部圆形工具栏补齐到 **8 个**（新增 ⋯更多符号页、
 * ⌨输入法选择，仍是全部真实交互、无假按钮）；下段 36dp 候选行改
 * 「候选横滑 / 常用标点快捷条」复合层：空闲时显示 ，。？！、：；… 八个可点标点，
 * 输入拼音时显示候选，同容器切 visibility，总高 80dp 恒定。
 *
 * 【阶段十七 · 1:1 复刻】8 枚圆标改用 `ImeIcons` 自绘线性图标
 * （＋/剪贴板/图片/文A/键盘/立方体/手势/∨），顺序与截图完全一致，
 * 直径 36→40dp；仍是每个入口都有真实交互、不放假按钮。
 * 80dp 总高、两层复合切换、不改窗口高度等约束全部保持。
 *
 * 只渲染 SessionState 快照，不算候选；点击回调交给 ImeSession 处理。
 * 字号/候选数仍由 SharedPreferences 经 applyConfig 热更新。
 *
 * 【阶段二十六 · 候选词闪烁修复（视图层）】旧版每次 render 都无条件
 * 给 20 个候选 TextView 新建 StateListDrawable 并 setTextColor/setTypeface/
 * setVisibility，后台一次 refresh 就让整行候选全部失效重绘；applyConfig 更是
 * 每次调用都 removeAllViews 重建按钮（onCreate/onCreateCandidatesView/
 * onStartInputView 都会调到），键盘弹出时整体闪一下。现在三处收敛：
 *  1. render 用「渲染签名」幂等，状态未变直接返回；
 *  2. 文本/可见性/高亮 drawable 只在**真正变化**时才设（lastHot 按索引记忆）；
 *  3. applyConfig 仅在 pageSize/fontSize 真变化时重建，避免无谓销毁重建。
 * 按压反馈不丢：StateListDrawable 不再被每帧替换成 default 态。
 */
class CandidateBar @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null
) : LinearLayout(context, attrs) {

    /** 点击第 index 个候选（页内 0-based；展开态为全量列表下标）。 */
    var onCandidateClick: ((Int) -> Unit)? = null
    /** 翻页：true=下一页，false=上一页。 */
    var onPageClick: ((Boolean) -> Unit)? = null
    /** 清空当前拼音缓存。 */
    var onClear: (() -> Unit)? = null
    /** 收起键盘（ImeService.requestHideSelf）。 */
    var onHide: (() -> Unit)? = null
    /** ∨ 展开/收起全部候选，由 ImeService 切换后重新 render。 */
    var onExpand: (() -> Unit)? = null
    /** 阶段十五：顶部圆形工具栏 6 个入口，全部有真实交互，无空按钮。 */
    var onOpenSettings: (() -> Unit)? = null
    var onOpenClipboard: (() -> Unit)? = null
    var onOpenEmoji: (() -> Unit)? = null
    var onOpenSymbols: (() -> Unit)? = null
    var onToggleChinese: (() -> Unit)? = null
    /** 阶段十六：补齐到 8 个圆标，新增两个同样是真实交互的入口。 */
    var onOpenMoreSymbols: (() -> Unit)? = null
    var onSwitchKeyboard: (() -> Unit)? = null
    /** 阶段十六：候选行空闲态的常用标点快捷条，点击直接上屏。 */
    var onQuickText: ((String) -> Unit)? = null
    /** 阶段二十一：文字整理面板、语音转文字、键盘模式面板、繁简转换。 */
    var onTextTools: (() -> Unit)? = null
    var onVoiceToText: (() -> Unit)? = null
    var onKeyboardMode: (() -> Unit)? = null
    var onToggleTraditional: (() -> Unit)? = null

    private val pinyinLabel = TextView(context)
    /** 顶部 44dp 复合层：输入拼音时显示拼音行，空闲时显示圆形工具栏。 */
    private lateinit var pinyinRow: LinearLayout
    private lateinit var toolRow: LinearLayout
    /** 阶段十六：候选行空闲态的常用标点快捷条，与 scroller 同容器切 visibility。 */
    private lateinit var quickRow: LinearLayout
    /** 阶段十八：工具栏状态同步 —— 记录 kindName→图标，随键盘页/中英态高亮。 */
    private val toolIcons = HashMap<String, ImageView>()
    private var activeTool: String? = null
    /** 阶段十六：候选横滑区引用，render 中与 quickRow 互切 visibility。 */
    private lateinit var scrollerLayer: HorizontalScrollView
    private val candidateRow = LinearLayout(context)
    private val candidateLabels = ArrayList<TextView>()
    private val dividers = ArrayList<View>()
    private lateinit var prevButton: TextView
    private lateinit var pageLabel: TextView
    private lateinit var nextButton: TextView
    private lateinit var clearButton: TextView
    private lateinit var expandButton: TextView
    private lateinit var hideButton: TextView
    private var fontSize = 17f
    private var pageSize = 5
    private var chineseMode = true
    /** 展开态：渲染全量候选而非当前页；只换内容不换高度。 */
    private var expanded = false
    /** 阶段二十六：上次渲染签名（含 expanded/mode），相同状态跳过整次重绘。 */
    private var lastBarSignature = ""
    /** 阶段二十六：每个候选按钮上次的高亮态；只在翻转时才换背景/字色/字重。 */
    private val lastHot = HashMap<Int, Boolean>()

    /** 阶段二十六：可见性守卫，避免同值 setVisibility 触发无谓刷新。 */
    private fun setVis(v: View, show: Boolean) {
        val target = if (show) VISIBLE else GONE
        if (v.visibility != target) v.visibility = target
    }

    /** 阶段二十六：渲染签名。任何影响画面的状态都进签名，含展开态与中英模式。 */
    private fun signature(state: SessionState): String = buildString {
        append(expanded).append('|').append(chineseMode).append('|')
        append(pageSize).append('|').append(fontSize).append('|')
        append(state.buffer).append('|').append(state.displayPinyin).append('|')
        append(state.page).append('|').append(state.pageCount).append('|')
        append(state.highlight).append('|')
        append(state.candidates.joinToString("\u0001")).append('|')
        append(state.allCandidates.joinToString("\u0001"))
        // 阶段三十：逐字态 built 变化与模式位必须进签名，否则已选字不刷新
        append('|').append(state.stepwise).append('|').append(state.built)
    }

    companion object {
        /** 截图复刻：首项微信绿粗体 + 浅绿圆角底，而非蓝底白字。 */
        /* 阶段十三：候选栏 #F5F6F8 + 键盘 #E9ECF2 同色系分层，
         * 翻页箭头/首项/动作键统一微信绿，整体更协调通透。 */
        private const val COLOR_FIRST = "#07C160"
        private const val COLOR_FIRST_BG = "#E8F8EF"
        private const val COLOR_FIRST_BORDER = "#BFEAD2"
        private const val COLOR_FIRST_PRESSED = "#CDEEDD"
        private const val COLOR_BG = "#EFF1F5"
        private const val COLOR_TOOL = "#FFFFFF"
        private const val COLOR_TOOL_PRESSED = "#DCE0E8"
        private const val COLOR_TEXT = "#1C1C1E"
        private const val COLOR_PINYIN = "#4A5058"
        private const val COLOR_HINT = "#8A8F98"
        private const val COLOR_ACCENT = "#07C160"
        private const val COLOR_PRESSED = "#E8EAF0"
        private const val COLOR_DIVIDER = "#E3E7EE"
        /* 阶段十五：按截图复刻顶部圆形图标工具栏行。上段 44dp 是「工具栏 / 拼音行」
         * 复合层（两者同容器切换显示，高度恒定），下段 36dp 候选行不变，总高 80dp。 */
        private const val BAR_HEIGHT_DP = 80
        private const val PINYIN_ROW_DP = 44
        private const val CANDIDATE_ROW_DP = 36
        private const val TOOL_ICON_DP = 40
    }

    private fun dp(v: Int): Int = (v * resources.displayMetrics.density + 0.5f).toInt()

    init {
        orientation = VERTICAL
        visibility = VISIBLE
        minimumHeight = dp(BAR_HEIGHT_DP)          // 防止父容器把候选栏压成 0 高
        setBackgroundColor(Color.parseColor(COLOR_BG))
        setPadding(dp(6), 0, dp(4), 0)

        // ---------- 上段 44dp：圆形工具栏 / 拼音行复合层（截图复刻） ----------
        // 两者叠在同一个固定高度 FrameLayout 内，只切 visibility，绝不改窗口高度。
        val topLayer = FrameLayout(context)
        pinyinRow = LinearLayout(context).apply {
            orientation = HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        toolRow = buildToolRow()
        topLayer.addView(toolRow, FrameLayout.LayoutParams(
            FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT))
        topLayer.addView(pinyinRow, FrameLayout.LayoutParams(
            FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT))
        pinyinLabel.apply {
            textSize = 13f
            setTextColor(Color.parseColor(COLOR_PINYIN))
            setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL))
            gravity = Gravity.CENTER_VERTICAL
            isSingleLine = true
            isClickable = true
            isFocusable = false
            ellipsize = TextUtils.TruncateAt.END
            setOnClickListener { onClear?.invoke() }   // 点拼音串即清空
        }
        pinyinRow.addView(pinyinLabel, LayoutParams(0, LayoutParams.MATCH_PARENT, 1f))
        // 阶段十一 · 右侧按钮收敛：只留 4 类语义明确的入口，不再出现形似 V/v 的
        // 多个箭头堆叠。每个都带 contentDescription（无障碍/长按提示可复用）。
        prevButton = control("<", COLOR_ACCENT, 15f, "上一页")
        pageLabel = control("", COLOR_HINT, 11f, "当前页与总页数")
        nextButton = control(">", COLOR_ACCENT, 15f, "下一页")
        clearButton = control("✕", COLOR_HINT, 14f, "清空拼音")
        // ∨ = 展开更多候选（点击变 ∧ = 收起更多候选），图标含义写在 contentDescription
        expandButton = control("∨", COLOR_HINT, 16f, "展开更多候选")
        // 原来形似小写 v 的「⌄」改成明确的「收起」文字，避免与 ∨/∧ 混淆
        hideButton = control("收起", COLOR_HINT, 11f, "收起键盘")
        for (v in listOf(prevButton, pageLabel, nextButton, clearButton, expandButton)) {
            pinyinRow.addView(v, LayoutParams(dp(24), LayoutParams.MATCH_PARENT))
        }
        pinyinRow.addView(hideButton, LayoutParams(dp(32), LayoutParams.MATCH_PARENT))
        addView(topLayer, LayoutParams(LayoutParams.MATCH_PARENT, dp(PINYIN_ROW_DP)))

        // ---------- 下段 36dp：候选 / 常用标点快捷条复合层（阶段十六） ----------
        // 两层叠在同一个固定高度 FrameLayout，只切 visibility，高度恒定不触发 resize。
        candidateRow.apply {
            orientation = HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        val scroller = HorizontalScrollView(context).apply {
            isHorizontalScrollBarEnabled = false
            isFillViewport = false
            overScrollMode = View.OVER_SCROLL_NEVER
            addView(candidateRow, LayoutParams(
                LayoutParams.WRAP_CONTENT, LayoutParams.MATCH_PARENT))
        }
        val candidateLayer = FrameLayout(context)
        scrollerLayer = scroller
        candidateLayer.addView(scroller, FrameLayout.LayoutParams(
            FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT))
        quickRow = buildQuickRow()
        candidateLayer.addView(quickRow, FrameLayout.LayoutParams(
            FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT))
        addView(candidateLayer, LayoutParams(LayoutParams.MATCH_PARENT, dp(CANDIDATE_ROW_DP)))
        buildCandidateViews(pageSize)

        prevButton.setOnClickListener { onPageClick?.invoke(false) }
        nextButton.setOnClickListener { onPageClick?.invoke(true) }
        clearButton.setOnClickListener { onClear?.invoke() }
        expandButton.setOnClickListener { onExpand?.invoke() }
        hideButton.setOnClickListener { onHide?.invoke() }
    }

    /**
     * 阶段十五：按截图复刻顶部一排**白色圆形图标按钮**（阶段十六补齐 8 个等权重横排）。
     * 每个都有真实交互，未实现的图片/翻译/皮肤入口不放假按钮：
     *  ＋(微信绿)设置 / 📋剪贴板 / 😀表情 / 123符号页 / ⋯更多符号页 /
     *  ⌨输入法选择 / 文A中英切换 / ∨收起键盘。
     * 圆形用 GradientDrawable(OVAL) + StateListDrawable 按压变灰，直径 36dp。
     */
    private fun buildToolRow(): LinearLayout {
        val row = LinearLayout(context).apply {
            orientation = HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        // 阶段二十一：按真机截图重排 8 枚线性图标，顺序为
        // ＋(设置) / 文字整理 / 语音转文字 / emoji / 键盘模式 / 繁简 / 剪贴板 / 收起。
        // 每项都有真实交互；未实现的键盘布局由模式面板明确提示，不放假按钮。
        val tools = listOf(
            Triple("PLUS", "输入法设置", { onOpenSettings?.invoke() }),
            Triple("SPARKLE", "文字整理", { onTextTools?.invoke() }),
            Triple("MIC", "语音转文字", { onVoiceToText?.invoke() }),
            Triple("EMOJI", "emoji 表情", { onOpenEmoji?.invoke() }),
            Triple("KEYBOARD", "键盘模式切换", { onKeyboardMode?.invoke() }),
            Triple("TRAD", "繁简转换", { onToggleTraditional?.invoke() }),
            Triple("CLIPBOARD", "剪贴板", { onOpenClipboard?.invoke() }),
            Triple("CHEVRON", "收起键盘", { onHide?.invoke() })
        )
        for ((kindName, desc, action) in tools) {
            val cell = LinearLayout(context).apply {
                gravity = Gravity.CENTER
                layoutParams = LayoutParams(0, LayoutParams.MATCH_PARENT, 1f)
            }
            val icon = ImageView(context).apply {
                scaleType = ImageView.ScaleType.FIT_CENTER
                setPadding(dp(9), dp(9), dp(9), dp(9))
                isClickable = true
                isFocusable = false
                contentDescription = desc
                val tint = if (kindName == "PLUS") Color.parseColor(COLOR_FIRST)
                           else Color.parseColor(COLOR_TEXT)
                setImageDrawable(ImeIcons.drawable(ImeIcons.Kind.valueOf(kindName), tint))
                background = StateListDrawable().apply {
                    fun oval(color: String) = GradientDrawable().apply {
                        shape = GradientDrawable.OVAL
                        setColor(Color.parseColor(color))
                    }
                    addState(intArrayOf(android.R.attr.state_pressed), oval(COLOR_TOOL_PRESSED))
                    addState(intArrayOf(), oval(COLOR_TOOL))
                }
                elevation = dp(2).toFloat()      // 阶段十八：圆标轻微悬浮感
                setOnClickListener { action() }
            }
            toolIcons[kindName] = icon
            cell.addView(icon, LayoutParams(dp(TOOL_ICON_DP), dp(TOOL_ICON_DP)))
            row.addView(cell)
        }
        return row
    }

    /**
     * 阶段十六：候选行空闲态不再空白 —— 显示一排常用中文标点快捷条
     * （，。？！、：；… 共 8 个，等权重），点击经 onQuickText 直接上屏。
     * 复用与候选一致的按压白键质感，不改 36dp 高度、不阻塞输入会话。
     */
    private fun buildQuickRow(): LinearLayout {
        val row = LinearLayout(context).apply {
            orientation = HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        val puncts = listOf("，", "。", "？", "！", "、", "：", "；", "…")
        for (p in puncts) {
            val item = TextView(context).apply {
                text = p
                textSize = 17f
                gravity = Gravity.CENTER
                isClickable = true
                isFocusable = false
                setTextColor(Color.parseColor(COLOR_TEXT))
                background = StateListDrawable().apply {
                    fun gd(color: String) = GradientDrawable().apply {
                        setColor(Color.parseColor(color))
                        cornerRadius = dp(8).toFloat()
                    }
                    addState(intArrayOf(android.R.attr.state_pressed), gd(COLOR_PRESSED))
                    addState(intArrayOf(), gd("#00000000"))
                }
                contentDescription = "标点$p"
                setOnClickListener { onQuickText?.invoke(p) }
                layoutParams = LayoutParams(0, LayoutParams.MATCH_PARENT, 1f)
            }
            row.addView(item)
        }
        return row
    }

    /**
     * 阶段十八 · 工具栏状态同步：把当前键盘页/中英模式对应的圆标染成微信绿，
     * 其余恢复深灰。只换自绘 Drawable 的颜色，不改 OVAL 背景、按压态、
     * 尺寸与 44dp 高度 —— 窗口高度恒定约束不破。
     */
    fun setActiveTool(kindName: String?) {
        activeTool = kindName
        for ((name, icon) in toolIcons) {
            // 阶段二十一：＋ 品牌标恒定微信绿；其余按当前状态高亮
            val tint = if (name == "PLUS" || name == kindName)
                Color.parseColor(COLOR_FIRST) else Color.parseColor(COLOR_TEXT)
            icon.setImageDrawable(ImeIcons.drawable(ImeIcons.Kind.valueOf(name), tint))
        }
    }

    /** 当前高亮的工具（供状态自检/调试）。 */
    fun activeToolName(): String? = activeTool

    /** 小控件工厂：统一字号/居中/可点击/文字色，并带明确的图标语义说明。 */
    private fun control(text: String, color: String, size: Float, desc: String): TextView {
        return TextView(context).apply {
            this.text = text
            textSize = size
            gravity = Gravity.CENTER
            isClickable = true
            isFocusable = false
            contentDescription = desc
            setTextColor(Color.parseColor(color))
            background = pressedBackground(false)
        }
    }

    /** 候选项 / 控件按压反馈：按下变深，保持圆角。 */
    private fun pressedBackground(first: Boolean): StateListDrawable {
        fun gd(color: String) = GradientDrawable().apply {
            setColor(Color.parseColor(color))
            cornerRadius = dp(9).toFloat()          // 阶段十三：更圆润的胶囊高亮
            if (first) setStroke(1, Color.parseColor(COLOR_FIRST_BORDER))
        }
        val normal = if (first) COLOR_FIRST_BG else "#00000000"
        val pressed = if (first) COLOR_FIRST_PRESSED else COLOR_PRESSED
        return StateListDrawable().apply {
            addState(intArrayOf(android.R.attr.state_pressed), gd(pressed))
            addState(intArrayOf(), gd(normal))
        }
    }

    /** 设置界面保存后热更新候选数与字号（重建编号控件）。 */
    fun applyConfig(pageSize: Int, fontSize: Float) {
        val ps = pageSize.coerceIn(1, 9)
        val fs = fontSize.coerceIn(8f, 48f)
        // 阶段二十六：配置未变直接返回，绝不 removeAllViews 重建（键盘弹出整体闪一下）
        if (ps == this.pageSize && fs == this.fontSize) return
        this.pageSize = ps
        this.fontSize = fs
        candidateRow.removeAllViews()
        candidateLabels.clear()
        dividers.clear()
        lastHot.clear()
        lastBarSignature = ""                 // 重建后强制下次 render 全量刷新
        buildCandidateViews(maxOf(this.pageSize, 20))  // 展开态可横滑查看 20 个候选
        pageLabel.textSize = (this.fontSize - 5f).coerceAtLeast(10f)
    }

    private fun buildCandidateViews(count: Int) {
        for (i in 0 until count) {
            val v = TextView(context).apply {
                textSize = fontSize
                setTypeface(Typeface.create("sans-serif", Typeface.NORMAL))
                gravity = Gravity.CENTER
                isSingleLine = true
                isClickable = true
                isFocusable = false
                minWidth = dp(54)
                setPadding(dp(8), 0, dp(8), 0)
                setOnClickListener { onCandidateClick?.invoke(i) }
            }
            candidateLabels.add(v)
            candidateRow.addView(v, LayoutParams(
                LayoutParams.WRAP_CONTENT, LayoutParams.MATCH_PARENT))
            if (i < count - 1) {
                val line = View(context).apply {
                    background = ColorDrawable(Color.parseColor(COLOR_DIVIDER))
                }
                dividers.add(line)
                candidateRow.addView(line, LayoutParams(dp(1), dp(20)).apply {
                    setMargins(0, dp(8), 0, dp(8))
                })
            }
        }
    }

    /** 中/英模式切换：只影响空态提示文案，不改高度/可见性。 */
    fun setChineseMode(cn: Boolean) {
        if (cn == chineseMode) return        // 阶段二十六：同模式不做任何事
        chineseMode = cn
        lastBarSignature = ""                // 模式文案变化，强制重渲染
        val current = pinyinLabel.text.toString()
        if (current.isEmpty() || current == "拼音" || current == "英文") {
            pinyinLabel.text = if (cn) "拼音" else "英文"
        }
    }

    /** ∨ 展开/收起全部候选；只换渲染内容，窗口高度不变。 */
    fun setExpanded(value: Boolean) {
        expanded = value
        expandButton.text = if (expanded) "∧" else "∨"
        expandButton.contentDescription = if (expanded) "收起更多候选" else "展开更多候选"
    }

    fun isExpanded(): Boolean = expanded

    /**
     * 只渲染状态机快照：拼音行显示分音节串，候选行显示当前页（或展开态全量）
     * 候选 + 首项绿色高亮 + "< 1/12 >" 分页。
     * 高度与 visibility 恒定：无输入时拼音行显示「拼音 / 英文」提示，候选位留空。
     */
    fun render(state: SessionState) {
        // 阶段二十六：幂等。后台分片回调/去抖刷新带来的「同状态」render 直接跳过，
        // 不再让整行候选每帧失效重绘（候选词闪烁的视图层根因）。
        val sig = signature(state)
        if (sig == lastBarSignature) return
        lastBarSignature = sig
        // 阶段十五：顶部复合层只切 visibility，44dp 高度恒定，IME 窗口不 resize。
        val editing = state.buffer.isNotEmpty()
        setVis(pinyinRow, editing)
        setVis(toolRow, !editing)
        val py = when {
            state.buffer.isEmpty() -> if (chineseMode) "拼音" else "英文"
            // 阶段三十：逐字态上排显示「已选字·剩余拼音」，明确当前进度
            state.stepwise && state.built.isNotEmpty() ->
                state.built + "·" + state.displayPinyin
            state.displayPinyin.isNotEmpty() -> state.displayPinyin
            else -> state.buffer
        }
        if (pinyinLabel.text?.toString() != py) pinyinLabel.text = py
        val words = if (expanded) state.allCandidates else state.candidates
        // 阶段十六：空闲态（无 buffer）显示标点快捷条，有拼音时显示候选横滑区；
        // 同容器切 visibility，36dp 高度恒定。
        setVis(scrollerLayer, editing)
        setVis(quickRow, !editing)
        val base = if (expanded) 0 else state.page * pageSize
        for (i in candidateLabels.indices) {
            val v = candidateLabels[i]
            val divider = dividers.getOrNull(i)
            if (i < words.size) {
                val no = base + i + 1
                val newText = if (expanded) words[i] else "$no.${words[i]}"
                if (v.text?.toString() != newText) v.text = newText
                val hot = i == 0 || (!expanded && i == state.highlight)
                // 阶段二十六：只在高亮态翻转时替换 drawable/字色/字重；
                // StateListDrawable 不再每帧被换成 default 态，按压反馈不闪断。
                if (lastHot[i] != hot) {
                    v.background = pressedBackground(hot)
                    v.setTextColor(Color.parseColor(if (hot) COLOR_FIRST else COLOR_TEXT))
                    v.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL),
                        if (hot) Typeface.BOLD else Typeface.NORMAL)
                    lastHot[i] = hot
                }
                setVis(v, true)
                divider?.let { setVis(it, i < words.size - 1) }
            } else {
                if (v.text?.isNotEmpty() == true) v.text = ""
                setVis(v, false)
                divider?.let { setVis(it, false) }
            }
        }
        // 显示层 +1，state.page 是 0-based
        val pl = if (state.pageCount > 0 && !expanded) "${state.page + 1}/${state.pageCount}" else ""
        if (pageLabel.text?.toString() != pl) pageLabel.text = pl
        val paged = state.pageCount > 1
        if (prevButton.isEnabled != paged) {
            prevButton.isEnabled = paged
            nextButton.isEnabled = paged
        }
    }
}
