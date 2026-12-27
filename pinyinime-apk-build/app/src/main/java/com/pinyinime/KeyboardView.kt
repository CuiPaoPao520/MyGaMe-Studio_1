package com.pinyinime

import android.content.Context
import android.media.AudioManager
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.LayerDrawable
import android.graphics.drawable.StateListDrawable
import android.os.Handler
import android.os.Looper
import android.text.SpannableString
import android.text.Spanned
import android.text.style.RelativeSizeSpan
import android.util.AttributeSet
import android.view.Gravity
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.View
import android.widget.HorizontalScrollView
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.PopupWindow
import android.widget.TextView

/**
 * KeyboardView.kt — 现代移动端键盘（文件名沿用交付清单，类名 MinimalKeyboardView，
 * 避免与已 deprecated 的 android.inputmethodservice.KeyboardView 混淆）。
 *
 * 纯 View（LinearLayout + TextView 作按键），无 XML 布局、无第三方库、
 * 不用 KeyboardView。视觉用代码构造 GradientDrawable + StateListDrawable：
 * 白圆角键 + 按压变深、功能键浅灰、动作键微信绿、键盘底柔和浅灰。
 * 【阶段十三 · 视觉精修】10dp 圆角 + 1px 浅描边 + 轻微 elevation、中黑体字母、
 * 候选栏与键盘同色系分层、动作键与候选首项统一微信绿；4 行结构与窗口高度不变。
 *
 * 【阶段六 · 键盘/中英/符号切换深度打磨，对标微信输入法】
 *  - 三页状态：LETTERS（4 行 QWERTY）/ SYMBOLS（数字 + 中文标点 + 常用符号）
 *    / MORE（括号、数学、货币、全角符号）；`?123` → SYMBOLS，`更多` → MORE，
 *    `常用`/`ABC` → 返回，切页只重建行、**总高度恒定 4 行**，不触发窗口 resize。
 *  - 中英切换：字母页与符号页功能行都有「中/英」键，双向同步到 ImeService；
 *    切英文自动首字母大写（shiftOn=true），切中文复位小写并解除大写锁定；
 *    切换只刷新文字/大小写，不重建整页，避免键盘闪烁。
 *  - Shift：单击一次性大写；300ms 内双击进入大写锁定（蓝底常亮），再点解除。
 *  - 长按字母弹字符选择 PopupWindow（数字/符号，非 focusable，不抢 IME 焦点）；
 *  - 长按空格回调 onSwitchKeyboard → 系统输入法选择器（键盘切换）；
 *  - ⌫ 长按 400ms 后每 70ms 连删；回车文字由 ImeService 依 EditorInfo 注入。
 *
 * 【阶段九 · 截图复刻】功能行 123 / 😀 表情弹窗 / ，/ 空格 / 中英 / 动作键；
 * 总权重 10、4 行高度恒定不变。
 * 【阶段十一 · 精细打磨】字母键默认小写、Shift 激活才大写；第三行左键统一为
 * 标准 ⇧/⇪ Shift（单击切大小写、双击锁大写、激活高亮），「词」入口收敛到候选栏 ∨；
 * 动作键文案随 EditorInfo 动态变化；无语音实现故隐藏空格上的麦克风图标。
 * 【阶段十二 · 剪贴板】Page 增加 CLIPBOARD：3 行 × 3 键（8 条历史 + 清空）
 * + 同一功能行，📋 独立入口；点击条目经 onClipboardItem 上屏，
 * 历史由 ImeService 的 ClipboardBoard 经 clipboardProvider 提供。
 * 4 行高度与总权重 10 恒定，输入框不跳动。
 * 【阶段十四 · 体验精修】所有按键统一走 KeyTextView.performClick 触发可开关的
 * 按键音/振动反馈（跟随系统触觉、AudioManager 标准音效），无需在每个监听器里手写；
 * 长按字母/emoji 弹窗改同色系面板 + 描边 + 白圆角胶囊按压态。
 * 4 行结构、权重、窗口高度、核心算法均不变。
 * 【阶段十六 · 深度还原】行高 50→54dp、圆角 10→11dp，白键更接近截图的
 * 舒展比例；新增 openMorePage() 供顶部 ⋯ 圆标直达 MORE 更多符号页。
 * 4 行结构与各行总权重 10.0 不变，窗口高度一次性变化后仍恒定。
 * 【阶段十七 · 1:1 复刻截图】引入 ImeIcons 自绘线性图标：Shift 上箭头、
 * 退格「⌫」、空格中央灰色麦克风；字母键面默认大写 QWERTY（与截图一致，
 * 设置页可关回小写键面，输入大小写语义不变）；「中/英」改上下两行大小字、
 * 逗号复合键改「· / ，」；行高 54→58dp。4 行结构、权重 10.0、80dp 候选栏
 * 与核心算法全部不变，窗口高度一次性变化后仍恒定。
 *
 * 【阶段八 · 交互补全】空格键动态文案（中文编辑态有候选显示「选词」）、
 * 回车/发送长按直接换行（对齐微信长按发送换行）；两者都只改文字/加回调，
 * 不改布局高度，切页重建行时状态自动恢复。
 *
 * 【阶段七 · 体验微调】行高 48→50dp、圆角 7→8dp、字母字号 19→20sp、
 * 功能键 15→16sp、底部留白加大，按键更舒展、误触更少；三页切换仍恒定 4 行。
 *
 * 【阶段五保持】本 View 挂进 ImeService 的 InputView 根容器，与候选栏同窗口，
 * 高度恒定，应用输入框不会被二次 resize 遮挡。
 * 【沙盒不可验证，需本地 Android Studio 验证】
 */
class MinimalKeyboardView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null
) : LinearLayout(context, attrs) {

    /** 字母回调：参数已经过 Shift 处理（可能是大写）；中文模式由 ImeService 转小写入引擎。 */
    var onLetter: ((String) -> Unit)? = null
    /** 符号/数字/长按扩展字符：直接上屏。 */
    var onText: ((String) -> Unit)? = null
    var onSpace: (() -> Unit)? = null
    /** 退格一次（长按时由本 View 重复调用，实现连删）。 */
    var onBackspace: (() -> Unit)? = null
    var onEnter: (() -> Unit)? = null
    /** 中/英切换：true=中文拼音模式，false=英文直出模式。 */
    var onModeChanged: ((Boolean) -> Unit)? = null
    /** 长按空格：切系统输入法（对齐微信长按空格/地球键）。 */
    var onSwitchKeyboard: (() -> Unit)? = null
    /** 阶段十八：长按空格 → 真正的语音输入（回调到 ImeService.startVoiceInput）。 */
    var onVoiceInput: (() -> Unit)? = null
    /** 阶段十八：键盘页变化 → 顶部工具栏同步高亮对应圆标（传 Page.name）。 */
    var onPageChanged: ((String) -> Unit)? = null
    /** 阶段八：长按回车/发送 → 直接换行（对齐微信长按发送换行）。 */
    var onEnterLongPress: (() -> Unit)? = null
    /** 阶段十二：剪贴板页点击某条历史文本 → 交给 ImeService 上屏。 */
    var onClipboardItem: ((String) -> Unit)? = null
    /** 阶段二十三：按目录位置精准删除一条剪贴板历史（不是一刀切清空）。 */
    var onClipboardRemove: ((Int) -> Unit)? = null
    /** 阶段十二：剪贴板页「清空」按钮 → 清空历史并刷新页。 */
    var onClipboardClear: (() -> Unit)? = null
    /** 阶段十二：剪贴板历史快照（由 ImeService 的 ClipboardBoard 提供）。 */
    var clipboardProvider: (() -> List<String>)? = null
    /** 阶段二十三：第二行「输入记忆」横排目录的数据/点击/逐条遗忘。 */
    var memoryWordsProvider: (() -> List<String>)? = null
    var onMemoryItem: ((String) -> Unit)? = null
    var onMemoryRemove: ((String) -> Unit)? = null
    /**
     * 阶段十三：长按退格键继续**上滑** → 清空当前输入框全部内容
     * （ImeService 走 deleteSurroundingText，失败兜底 selectAll + commitText("")）。
     * 只在一次手势里触发一次，且触发后停止连删、不再补一次普通删除。
     */
    var onClearAllInput: (() -> Unit)? = null

    companion object {
        private const val ROW1 = "qwertyuiop"
        private const val ROW2 = "asdfghjkl"
        private const val ROW3 = "zxcvbnm"

        /** 长按字母的字符选择项（弹窗内可选，不止一个字符）。 */
        private val LONG_EXTRA: Map<Char, List<String>> = mapOf(
            'q' to listOf("1", "！"), 'w' to listOf("2", "？"), 'e' to listOf("3", "～"),
            'r' to listOf("4", "¥"), 't' to listOf("5", "€"), 'y' to listOf("6", "°"),
            'u' to listOf("7", "·"), 'i' to listOf("8", "…"), 'o' to listOf("9", "—"),
            'p' to listOf("0", "、"),
            'a' to listOf("@", "【"), 's' to listOf("#", "】"), 'd' to listOf("￥", "《"),
            'f' to listOf("%", "》"), 'g' to listOf("&", "「"), 'h' to listOf("*", "」"),
            'j' to listOf("-", "＋"), 'k' to listOf("+", "＝"), 'l' to listOf("=", "÷"),
            'z' to listOf("，", "。"), 'x' to listOf("。", "？"), 'c' to listOf("？", "！"),
            'v' to listOf("！", "、"), 'b' to listOf("、", "："), 'n' to listOf("：", "；"),
            'm' to listOf("；", "“")
        )

        private val SYM_ROW1 = listOf("1", "2", "3", "4", "5", "6", "7", "8", "9", "0")
        private val SYM_ROW2 = listOf("，", "。", "？", "！", "、", "：", "；", "“", "”", "…")
        private val SYM_ROW3 = listOf("@", "#", "%", "&", "*", "(", ")")

        private val MORE_ROW1 = listOf("【", "】", "《", "》", "「", "」", "（", "）", "[", "]")
        private val MORE_ROW2 = listOf("＋", "－", "×", "÷", "＝", "￥", "＄", "€", "°", "·")
        private val MORE_ROW3 = listOf("~", "^", "_", "|", "\\", "<", ">")

        /** 阶段九：表情键弹窗的常用 emoji（截图复刻的 😀 键）。 */
        private val EMOJIS = listOf("😀", "😂", "🤣", "😊", "😍", "👍", "🎉", "🙏", "😭", "😅")

        /* 阶段十三 · 视觉打磨配色：候选栏 #F5F6F8 / 键盘 #E9ECF2 形成柔和层次，
         * 字母键纯白 + 1px 浅描边模拟 iOS 轻微立体感，功能键降饱和浅灰，
         * 动作键改用与候选首项呼应的微信绿，整体更干净通透。 */
        /* 阶段十五：按真机截图复刻 —— 键盘底 #E8EAF1（浅灰紫）、功能键 #C6CBD8
         * 偏灰蓝、白键带描边与轻阴影，整体更接近截图里的 iOS/微信观感。 */
        private const val COLOR_BG = "#E8EAF1"
        private const val COLOR_KEY = "#FFFFFF"
        private const val COLOR_KEY_PRESSED = "#E1E6EF"
        private const val COLOR_FUNC = "#C6CBD8"
        private const val COLOR_FUNC_PRESSED = "#AEB6C6"
        private const val COLOR_ACCENT = "#07C160"
        private const val COLOR_ACCENT_PRESSED = "#059B4E"
        private const val COLOR_TEXT = "#1C1C1E"
        private const val COLOR_HINT = "#8A8F98"
        private const val COLOR_ACCENT_TEXT = "#FFFFFF"
        private const val COLOR_KEY_STROKE = "#E3E7EE"
        private const val COLOR_DIVIDER = "#DDE2EA"
        private const val COLOR_PANEL = "#F5F6F8"
        private const val COLOR_PANEL_STROKE = "#E3E7EE"
        private const val CORNER_DP = 11
        /* 阶段十三：退格键上滑手势阈值（dp）。HINT 起显示提示气泡，CLEAR 触发清空。 */
        /* 阶段十八 · 速度优化：提示/清空阈值下调、连删初始延迟缩短、
         * 间隔随按住时长分段加速（80ms → 32ms），清空后气泡快速收起。 */
        private const val SWIPE_HINT_DP = 12
        private const val SWIPE_CLEAR_DP = 32
        private const val REPEAT_INITIAL_MS = 280L
        private const val REPEAT_START_MS = 80L
        private const val REPEAT_MIN_MS = 32L
        private const val REPEAT_STEP_MS = 12L
        private const val SWIPE_HINT_DISMISS_MS = 400L
    }

    /** 阶段十二：CLIPBOARD 为剪贴板历史页，仍是同一套 4 行结构，窗口高度不变。 */
    private enum class Page { LETTERS, SYMBOLS, MORE, CLIPBOARD }
    private enum class Face { LETTER, FUNCTION, ACCENT }

    private var chineseMode = true
    private var shiftOn = false
    private var shiftLocked = false
    private var page = Page.LETTERS
    /** 阶段十一：动作键由 EditorInfo 动态决定（发送/搜索/前往/换行），不再固定「确定」。
     *  阶段十五：无 action 时默认「换行」，对齐截图右下角。 */
    private var enterLabel = "换行"
    /** 阶段八：空格键动态文案（中文编辑态有候选时显示「选词」）。切页重建后仍保留。 */
    private var spaceLabel = "空格"

    /** 字母键引用，用于 Shift 切换时刷新大小写。 */
    private val letterKeys = ArrayList<Pair<TextView, Char>>()
    private var shiftKey: KeyImageView? = null
    /** 阶段十七：1:1 复刻截图的大写键面；可在设置页关掉回到小写键面。
     *  只影响「显示」，中文态送引擎始终小写，英文态输出仍由 Shift 决定。 */
    private var keyFaceUpper = true
    private var modeKey: TextView? = null
    private var enterKey: TextView? = null
    private var spaceKey: TextView? = null
    /** 阶段十八：语音聆听态（麦克风图标变绿、空格文案变「聆听中…」）。 */
    private var voiceActive = false
    private var micDrawable: android.graphics.drawable.Drawable? = null
    /** 阶段十五：工具栏 😀 圆按钮复用功能行 emoji 键作弹窗锚点。 */
    private var emojiAnchor: TextView? = null

    private val repeatHandler = Handler(Looper.getMainLooper())
    private var repeatRunnable: Runnable? = null
    private var longPopup: PopupWindow? = null
    private var swipePopup: PopupWindow? = null
    private var lastShiftClickMs = 0L
    /** 阶段十三：一次手势内的状态，按下时复位。 */
    private var backspaceDownY = 0f
    private var swipeHintShown = false
    private var swipeFired = false
    /** 阶段十四：按键音/振动开关，由 ImeService 从设置页 SharedPreferences 注入。 */
    private var soundEnabled = false
    private var hapticEnabled = true

    init {
        orientation = VERTICAL
        setBackgroundColor(Color.parseColor(COLOR_BG))
        // 阶段七：行高 48→50dp、底部留白 6→8dp，按键更舒展、不误触
        setPadding(dp(3), dp(7), dp(3), dp(8))
        buildRows()
    }

    // ---------- 对外接口 ----------

    /** 阶段十五：顶部工具栏圆按钮的公开动作，全部复用已有页/弹窗/模式逻辑，无空入口。 */
    fun openSymbolsPage() { page = Page.SYMBOLS; buildRows() }
    /** 阶段十六：顶部工具栏 ⋯ 直接进入 MORE 更多符号页（与符号页「更多」同路径）。 */
    fun openMorePage() { page = Page.MORE; buildRows() }
    fun openClipboardPage() { page = Page.CLIPBOARD; buildRows() }
    fun showEmojiPicker() { emojiAnchor?.let { showLongPopup(it, EMOJIS) } }
    /** 复用「中/英」键的点击链路，保证 onModeChanged 与 ImeService 双向同步。 */
    fun toggleChineseMode() { modeKey?.performClick() }

    /** 由 ImeService.onStartInput 依 EditorInfo.imeOptions 注入回车/发送/搜索等文字。 */
    fun setEnterLabel(label: String) {
        enterLabel = if (label.isEmpty()) "换行" else label
        enterKey?.text = enterLabel
    }

    /**
     * 阶段八：空格键动态文案。中文编辑态且有候选 → 「选词」，其余「空格」。
     * 只改文字不改布局，切页重建行时由 spaceLabel 自动恢复。
     */
    fun setSpaceLabel(label: String) {
        val next = if (label.isEmpty()) "空格" else label
        if (spaceLabel == next) return           // 阶段二十七：同文案不重复 setText
        spaceLabel = next
        if (!voiceActive) spaceKey?.text = spaceLabel   // 聆听态文案优先
    }

    /** 外部（ImeService 装配/恢复状态）强制设定中英模式，不触发回调。 */
    fun setChineseMode(cn: Boolean) {
        chineseMode = cn
        if (!cn) {
            shiftOn = true                 // 英文首字母自动大写
        } else {
            shiftOn = false
            shiftLocked = false
        }
        buildRows()
    }

    fun isChineseMode(): Boolean = chineseMode

    // ---------- 布局构建 ----------

    private fun dp(v: Int): Int = (v * resources.displayMetrics.density + 0.5f).toInt()

    private fun newRow(): LinearLayout = LinearLayout(context).apply {
        orientation = HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        layoutParams = LayoutParams(LayoutParams.MATCH_PARENT, dp(58))
    }

    /** 切页只重建 4 行，总高度恒定，不触发 IME 窗口高度变化。 */
    private fun buildRows() {
        dismissLongPopup()
        removeAllViews()
        letterKeys.clear()
        shiftKey = null
        modeKey = null
        enterKey = null
        spaceKey = null
        when (page) {
            Page.LETTERS -> buildLetterRows()
            Page.SYMBOLS -> buildSymbolRows()
            Page.MORE -> buildMoreRows()
            Page.CLIPBOARD -> buildClipboardRows()
        }
        refreshShift()
        refreshMode()
        onPageChanged?.invoke(page.name)
    }

    private fun addRow(build: (LinearLayout) -> Unit) {
        val row = newRow()
        build(row)
        addView(row)
    }

    private fun spacer(row: LinearLayout, weight: Float) {
        row.addView(View(context).apply {
            layoutParams = LayoutParams(0, LayoutParams.MATCH_PARENT, weight)
        })
    }

    private fun keyDrawable(face: Face): StateListDrawable {
        val (normal, pressed) = when (face) {
            Face.LETTER -> COLOR_KEY to COLOR_KEY_PRESSED
            Face.FUNCTION -> COLOR_FUNC to COLOR_FUNC_PRESSED
            Face.ACCENT -> COLOR_ACCENT to COLOR_ACCENT_PRESSED
        }
        fun gd(color: String) = GradientDrawable().apply {
            setColor(Color.parseColor(color))
            cornerRadius = dp(CORNER_DP).toFloat()
            // 字母键用 1px 浅描边替代生硬阴影，浅色下更有「悬浮白键」质感
            if (face == Face.LETTER) setStroke(1, Color.parseColor(COLOR_KEY_STROKE))
        }
        return StateListDrawable().apply {
            addState(intArrayOf(android.R.attr.state_pressed), gd(pressed))
            addState(intArrayOf(), gd(normal))
        }
    }

    /**
     * 阶段十四：所有按键统一用 KeyTextView —— 覆写 performClick() 触发反馈，
     * 不必在每个 setOnClickListener 里手写，也不与退格键的 OnTouchListener 冲突。
     * 跟随系统触觉开关；音量走 AudioManager 系统音效，不引资源文件、不改窗口高度。
     */
    private inner class KeyTextView(ctx: Context) : TextView(ctx) {
        override fun performClick(): Boolean {
            keyFeedback(this)
            return super.performClick()
        }
    }

    /** 阶段十七：图标键也统一触发反馈，与 KeyTextView 行为一致。 */
    private inner class KeyImageView(ctx: Context) : ImageView(ctx) {
        override fun performClick(): Boolean {
            keyFeedback(this)
            return super.performClick()
        }
    }

    /** 阶段十七：自绘线性图标键（Shift 箭头 / 退格 ⌫），替代字符 glyph。 */
    private fun makeIconKey(kind: ImeIcons.Kind, weight: Float, face: Face): KeyImageView {
        return KeyImageView(context).apply {
            scaleType = ImageView.ScaleType.FIT_CENTER
            setPadding(dp(13), dp(13), dp(13), dp(13))
            isClickable = true
            isFocusable = false
            setImageDrawable(ImeIcons.drawable(kind, Color.parseColor(COLOR_TEXT)))
            background = keyDrawable(face)
            elevation = dp(1).toFloat()
            layoutParams = LayoutParams(0, LayoutParams.MATCH_PARENT, weight).apply {
                setMargins(dp(2), dp(3), dp(2), dp(3))
            }
        }
    }

    /**
     * 阶段十八：语音聆听态热更新 —— 麦克风图标变微信绿、空格文案变「聆听中…」，
     * 结束时恢复「选词/空格」。只刷 drawable 与文字，不重建行、不改窗口高度。
     */
    fun setVoiceActive(active: Boolean) {
        voiceActive = active
        spaceKey?.let { v ->
            val layer = v.background as? LayerDrawable
            if (layer != null && layer.numberOfLayers >= 2) {
                layer.setDrawable(1, ImeIcons.drawable(ImeIcons.Kind.MIC,
                    Color.parseColor(if (active) COLOR_ACCENT else COLOR_HINT)))
            }
            v.text = if (active) "聆听中…" else spaceLabel
        }
    }

    /** 阶段十八：设置页「大写键面」开关热更新（默认 true = 截图风格）。 */
    fun setKeyFaceUpper(upper: Boolean) {
        keyFaceUpper = upper
        refreshShift()
    }

    /** 由 ImeService 注入设置页开关（按键音 / 振动）。 */
    fun setFeedback(sound: Boolean, haptic: Boolean) {
        soundEnabled = sound
        hapticEnabled = haptic
    }

    /** 单次按键反馈：触觉 + 系统标准按键音，失败静默，绝不影响输入。 */
    private fun keyFeedback(view: View) {
        if (hapticEnabled) {
            try {
                view.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)
            } catch (ignored: Exception) {
                // 部分 ROM 无振动器，静默降级
            }
        }
        if (soundEnabled) {
            try {
                val am = context.getSystemService(Context.AUDIO_SERVICE) as? AudioManager
                am?.playSoundEffect(AudioManager.FX_KEYPRESS_STANDARD, 0.6f)
            } catch (ignored: Exception) {
                // 静音/无音频服务时跳过
            }
        }
    }

    /** 建立一个按键；weight 为本行权重，总权重统一为 10 以对齐各行。 */
    private fun makeKey(label: String, weight: Float, face: Face, size: Float = 20f): TextView {
        return KeyTextView(context).apply {
            text = label
            textSize = size
            gravity = Gravity.CENTER
            isClickable = true
            isFocusable = false
            setTextColor(Color.parseColor(when (face) {
                Face.ACCENT -> COLOR_ACCENT_TEXT
                else -> COLOR_TEXT
            }))
            // 阶段十三：字母键中黑体、动作键粗体，功能键常规；键面层次更精致
            typeface = when (face) {
                Face.LETTER -> Typeface.create("sans-serif-medium", Typeface.NORMAL)
                Face.ACCENT -> Typeface.create("sans-serif-medium", Typeface.BOLD)
                else -> Typeface.create("sans-serif", Typeface.NORMAL)
            }
            letterSpacing = 0.01f
            background = keyDrawable(face)
            // 轻微 elevation 让白键在浅灰底上更立体；描边 drawable 保证无 ROM 阴影差异
            elevation = dp(1).toFloat()
            layoutParams = LayoutParams(0, LayoutParams.MATCH_PARENT, weight).apply {
                setMargins(dp(2), dp(3), dp(2), dp(3))
            }
        }
    }

    private fun letterKey(ch: Char, weight: Float = 1f): TextView {
        val v = makeKey(ch.toString(), weight, Face.LETTER)
        v.setOnClickListener {
            // 阶段十一：键面大小写由 refreshShift() 按 Shift 状态统一刷新，
            // 所见即所得；中文态送引擎必须小写（拼音引擎只收 a-z），
            // 英文态按 Shift 结果输出大小写。
            onLetter?.invoke(if (chineseMode) ch.toString()
                else if (effectiveShift()) ch.uppercase() else ch.toString())
            if (shiftOn && !shiftLocked) {      // 一次性 Shift，按完自动复位
                shiftOn = false
                refreshShift()
            }
        }
        val extras = LONG_EXTRA[ch]
        if (extras != null) {
            v.isLongClickable = true
            v.setOnLongClickListener {
                showLongPopup(v, extras)          // 基础版长按弹窗：可选数字/符号
                true                              // 消费长按，避免抬起时再触发字母 click
            }
        }
        letterKeys.add(v to ch)
        return v
    }

    private fun effectiveShift(): Boolean = shiftOn || shiftLocked

    private fun textKey(label: String, weight: Float = 1f): TextView {
        val v = makeKey(label, weight, Face.LETTER)
        v.setOnClickListener { onText?.invoke(label) }
        return v
    }

    private fun buildLetterRows() {
        addRow { row ->
            for (ch in ROW1) row.addView(letterKey(ch))
        }
        addRow { row ->
            spacer(row, 0.5f)              // 左右各缩进半键宽
            for (ch in ROW2) row.addView(letterKey(ch))
            spacer(row, 0.5f)
        }
        addRow { row ->
            // 阶段十一：第三行左键统一为标准 Shift（⇧ / 锁定 ⇪），
            // 单击切大小写、双击锁大写、激活态 ACCENT 高亮；不再叫「词」。
            // 「展开更多候选」入口已收敛到候选栏的 ∨ 按钮。
            val shift = makeIconKey(ImeIcons.Kind.SHIFT, 1.5f, Face.FUNCTION)
            shift.contentDescription = "Shift，单击切换大小写，双击锁定大写"
            shift.setOnClickListener { onShiftClick() }
            shiftKey = shift
            row.addView(shift)
            for (ch in ROW3) row.addView(letterKey(ch))
            row.addView(backspaceKey(1.5f))
        }
        buildFunctionRow(pageSwitchLabel = "123", pageSwitch = { page = Page.SYMBOLS })
    }

    private fun buildSymbolRows() {
        addRow { row -> for (s in SYM_ROW1) row.addView(textKey(s)) }
        addRow { row -> for (s in SYM_ROW2) row.addView(textKey(s)) }
        addRow { row ->
            val more = makeKey("更多", 1.5f, Face.FUNCTION, 16f)
            more.setOnClickListener { page = Page.MORE; buildRows() }
            row.addView(more)
            for (s in SYM_ROW3) row.addView(textKey(s))
            row.addView(backspaceKey(1.5f))
        }
        buildFunctionRow(pageSwitchLabel = "ABC", pageSwitch = { page = Page.LETTERS })
    }

    private fun buildMoreRows() {
        addRow { row -> for (s in MORE_ROW1) row.addView(textKey(s)) }
        addRow { row -> for (s in MORE_ROW2) row.addView(textKey(s)) }
        addRow { row ->
            val back = makeKey("常用", 1.5f, Face.FUNCTION, 16f)
            back.setOnClickListener { page = Page.SYMBOLS; buildRows() }
            row.addView(back)
            for (s in MORE_ROW3) row.addView(textKey(s))
            row.addView(backspaceKey(1.5f))
        }
        buildFunctionRow(pageSwitchLabel = "ABC", pageSwitch = { page = Page.LETTERS })
    }

    /**
     * 阶段十二 · 剪贴板历史页：3 行 × 3 键 = 8 条最近复制 + 1 个「清空」，
     * 第 4 行仍是统一功能行。行数/总权重与其余三页完全一致，
     * 因此切页**不改变 IME 窗口高度**，输入框不会被二次 resize 遮挡。
     * 键面为截断显示（8 字 + …），点击回调传完整文本，上屏语义由 ImeService.onText 处理。
     */
    /**
     * 阶段二十三：一条**横排目录**（类目录/标签栏，可左右滑动）。
     * 每张卡片 = 序号 + 缩略文本 + × 精准删除；点击卡片上屏/挑选，
     * 点击 × 只删这一条，其余条目与顺序完全不动。
     */
    private fun directoryBar(
        title: String,
        labels: List<String>,
        onPick: (Int) -> Unit,
        onDelete: (Int) -> Unit
    ): HorizontalScrollView {
        val strip = LinearLayout(context).apply {
            orientation = HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        val tag = TextView(context).apply {
            text = title
            textSize = 11f
            gravity = Gravity.CENTER
            setTextColor(Color.parseColor(COLOR_HINT))
            setPadding(dp(6), 0, dp(4), 0)
        }
        strip.addView(tag, LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.MATCH_PARENT))
        if (labels.isEmpty()) {
            val empty = TextView(context).apply {
                text = "${title}暂无内容"
                textSize = 13f
                setTextColor(Color.parseColor(COLOR_HINT))
                setPadding(dp(10), 0, dp(10), 0)
            }
            strip.addView(empty, LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.MATCH_PARENT))
        }
        for (i in labels.indices) {
            val label = labels[i]
            val short = if (label.length > 10) label.substring(0, 10) + "…" else label
            val card = LinearLayout(context).apply {
                orientation = HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(dp(7), 0, dp(3), 0)
                background = keyDrawable(Face.LETTER)
                isClickable = true
                contentDescription = "${title}第 ${i + 1} 条：$label"
                setOnClickListener { onPick(i) }
            }
            val num = TextView(context).apply {
                text = "${i + 1}"
                textSize = 11f
                setTextColor(Color.parseColor(COLOR_HINT))
                setPadding(0, 0, dp(5), 0)
            }
            card.addView(num, LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT))
            val body = TextView(context).apply {
                text = short
                textSize = 14f
                setTextColor(Color.parseColor(COLOR_TEXT))
                maxLines = 1
            }
            card.addView(body, LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT))
            val del = TextView(context).apply {
                text = "×"
                textSize = 18f
                gravity = Gravity.CENTER
                setTextColor(Color.parseColor(COLOR_HINT))
                setPadding(dp(6), 0, dp(2), 0)
                isClickable = true
                contentDescription = "删除${title}第 ${i + 1} 条：$label"
                setOnClickListener { onDelete(i) }
            }
            card.addView(del, LinearLayout.LayoutParams(
                dp(26), LinearLayout.LayoutParams.MATCH_PARENT))
            strip.addView(card, LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.MATCH_PARENT).apply {
                setMargins(dp(2), dp(6), dp(2), dp(6))
            })
        }
        return HorizontalScrollView(context).apply {
            isHorizontalScrollBarEnabled = false
            isFillViewport = false
            addView(strip)
        }
    }

    /**
     * 阶段二十三 · 剪贴板页重排：3 行内容 + 统一功能行，总高仍 4 行 × 58dp。
     *  - 第 1 行：剪贴板**横排目录**（序号卡片 + × 精准删除单条）；
     *  - 第 2 行：输入记忆**横排目录**（最近学习的词，同样可逐条遗忘）；
     *  - 第 3 行：显式「清空全部」+「返回 ABC」+ 目录说明；
     *  - 第 4 行：与所有页面共用的功能行。
     * 「清空」不再等于唯一删除方式：逐条 × 与清空全部语义分离。
     */
    private fun buildClipboardRows() {
        val items = clipboardProvider?.invoke() ?: emptyList()
        addRow { row ->
            row.addView(directoryBar(
                title = "剪贴板",
                labels = items,
                onPick = { i -> onClipboardItem?.invoke(items[i]) },
                onDelete = { i -> onClipboardRemove?.invoke(i); refreshClipboard() }
            ), LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
        }
        val words = memoryWordsProvider?.invoke() ?: emptyList()
        addRow { row ->
            row.addView(directoryBar(
                title = "输入记忆",
                labels = words,
                onPick = { i -> onMemoryItem?.invoke(words[i]) },
                onDelete = { i -> onMemoryRemove?.invoke(words[i]); refreshClipboard() }
            ), LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
        }
        addRow { row ->
            val clearAll = makeKey("清空全部", 4f, Face.FUNCTION, 15f)
            clearAll.contentDescription = "清空全部剪贴板历史与输入记忆目录"
            clearAll.setOnClickListener {
                onClipboardClear?.invoke()
                refreshClipboard()
            }
            row.addView(clearAll)
            val back = makeKey("返回 ABC", 3f, Face.FUNCTION, 15f)
            back.contentDescription = "返回字母键盘"
            back.setOnClickListener { page = Page.LETTERS; buildRows() }
            row.addView(back)
            val tip = makeKey("× 单条删除", 3f, Face.LETTER, 13f)
            tip.contentDescription = "目录卡片右侧 × 可精准删除单条"
            tip.isEnabled = false
            tip.alpha = 0.7f
            row.addView(tip)
        }
        buildFunctionRow(pageSwitchLabel = "ABC", pageSwitch = { page = Page.LETTERS })
    }

    /**
     * 阶段十二：外部（剪贴板监听 / 清空）调用；仅当前处于剪贴板页时重建行，
     * 其它页不做任何 UI 操作，避免输入过程中键盘闪烁。
     */
    fun refreshClipboard() {
        if (page == Page.CLIPBOARD) buildRows()
    }

    /**
     * 阶段九 · 截图复刻功能行（三页共用、总权重仍为 10、窗口高度不变）：
     * 阶段十五 · 按截图复刻为 6 键：123 / 😀 / 逗号复合键 / 宽空格 / 中英复合键 /
     * 动作键（默认「换行」，依 EditorInfo 动态变发送·搜索·前往）。
     * 📋 剪贴板入口上移到顶部圆形工具栏，功能行不再占位。
     * 总权重 1.4+1.1+1.1+3.4+1.4+1.6 = 10.0，与其余各行一致，窗口高度恒定。
     */
    private fun buildFunctionRow(pageSwitchLabel: String, pageSwitch: () -> Unit) {
        addRow { row ->
            val sym = makeKey(pageSwitchLabel, 1.4f, Face.FUNCTION, 17f)
            sym.setOnClickListener { pageSwitch(); buildRows() }
            row.addView(sym)

            val emoji = makeKey("😀", 1.1f, Face.FUNCTION, 18f)
            emoji.contentDescription = "表情，弹出常用 emoji"
            emoji.setOnClickListener { showLongPopup(emoji, EMOJIS) }
            emojiAnchor = emoji                 // 工具栏 😀 圆按钮复用此锚点
            row.addView(emoji)

            // 阶段十七 · 1:1 复刻截图第 4 行「，」复合键：上方小圆点、下方逗号，
            // 点击出中文逗号，长按弹「，/。」选择。
            val comma = makeKey("·\n，", 1.1f, Face.LETTER, 15f)
            comma.contentDescription = "中文逗号，长按选择句号"
            comma.setOnClickListener { onText?.invoke("，") }
            comma.isLongClickable = true
            comma.setOnLongClickListener { showLongPopup(comma, listOf("，", "。")); true }
            row.addView(comma)

            // 阶段十八 · 麦克风不再只是装饰：宽空格键中央的线稿图标
            // 在语音聆听时变微信绿，底部保留动态「选词/空格/聆听中…」小字。
            // 整个空格键仍是单一可点区域：点击出空格/选词，长按启动语音输入；
            // 切换输入法入口收敛到顶部工具栏的 ⌨ 圆标。
            val space = makeKey(spaceLabel, 3.4f, Face.LETTER, 13f).apply {
                gravity = Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL
                setPadding(0, 0, 0, dp(4))
                micDrawable = ImeIcons.drawable(ImeIcons.Kind.MIC,
                    Color.parseColor(if (voiceActive) COLOR_ACCENT else COLOR_HINT))
                background = LayerDrawable(arrayOf(
                    keyDrawable(Face.LETTER), micDrawable
                )).apply {
                    setLayerGravity(1, Gravity.CENTER)
                    setLayerWidth(1, dp(22))
                    setLayerHeight(1, dp(22))
                    setLayerInsetBottom(1, dp(9))
                }
            }
            space.setOnClickListener { onSpace?.invoke() }
            space.isLongClickable = true
            space.setOnLongClickListener { onVoiceInput?.invoke(); true }
            space.contentDescription = "空格，编辑态选词，长按语音输入"
            spaceKey = space
            row.addView(space)

            row.addView(modeKey(1.4f))

            val enter = makeKey(enterLabel, 1.6f, Face.FUNCTION, 16f)
            enter.setOnClickListener { onEnter?.invoke() }
            enter.isLongClickable = true
            enter.setOnLongClickListener { onEnterLongPress?.invoke(); true }
            enterKey = enter
            row.addView(enter)
        }
    }

    /** 阶段十七 · 1:1 复刻：截图里的「中/英」键是**上下两行**，
     * 当前模式大字在上、另一模式灰色小字在下（此前横排并排不够像）。 */
    private fun modeLabel(): SpannableString {
        val big = if (chineseMode) "中" else "英"
        val small = if (chineseMode) "英" else "中"
        val s = SpannableString("$big\n$small")
        s.setSpan(RelativeSizeSpan(0.5f), 2, 3, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        s.setSpan(android.text.style.ForegroundColorSpan(Color.parseColor(COLOR_HINT)),
            2, 3, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        return s
    }

    /** 中/英键：只刷新文字与大小写，不重建整页，避免键盘闪烁。 */
    private fun modeKey(weight: Float = 1.5f): TextView {
        val v = makeKey(modeLabel().toString(), weight, Face.LETTER, 18f).apply {
            text = modeLabel()
        }
        v.setOnClickListener {
            chineseMode = !chineseMode
            if (!chineseMode) {
                shiftOn = true              // 英文首字母自动大写
            } else {
                shiftOn = false
                shiftLocked = false
            }
            refreshShift()
            refreshMode()
            onModeChanged?.invoke(chineseMode)
        }
        modeKey = v
        return v
    }

    /** 单击一次性大写；300ms 内双击进入大写锁定，再点解除。 */
    private fun onShiftClick() {
        val now = System.currentTimeMillis()
        if (now - lastShiftClickMs < 300L) {
            shiftLocked = true
            shiftOn = true
        } else if (shiftLocked) {
            shiftLocked = false
            shiftOn = false
        } else {
            shiftOn = !shiftOn
        }
        lastShiftClickMs = now
        refreshShift()
    }

    /**
     * 阶段十四：长按字母/emoji 的字符选择弹窗视觉精修 —— 与键盘同色系面板、
     * 浅描边 + 轻微 elevation，子项改白圆角胶囊 + 按压反馈 + 间距。
     * 仍是非 focusable 的 PopupWindow，不抢 IME 焦点，不改 IME 窗口高度。
     */
    private fun showLongPopup(anchor: View, items: List<String>) {
        dismissLongPopup()
        val row = LinearLayout(context).apply {
            orientation = HORIZONTAL
            background = GradientDrawable().apply {
                setColor(Color.parseColor(COLOR_PANEL))
                cornerRadius = dp(8).toFloat()
                setStroke(1, Color.parseColor(COLOR_PANEL_STROKE))
            }
            elevation = dp(2).toFloat()
            setPadding(dp(6), dp(5), dp(6), dp(5))
        }
        for (s in items) {
            val item = TextView(context).apply {
                text = s
                textSize = 20f
                gravity = Gravity.CENTER
                setTextColor(Color.parseColor(COLOR_TEXT))
                background = keyDrawable(Face.LETTER)
                isClickable = true
                layoutParams = LayoutParams(dp(44), dp(46)).apply {
                    setMargins(dp(2), 0, dp(2), 0)
                }
                setOnClickListener {
                    keyFeedback(this)
                    onText?.invoke(s)
                    dismissLongPopup()
                }
            }
            row.addView(item)
        }
        val popup = PopupWindow(
            row, LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT, false
        ).apply {
            isOutsideTouchable = true
            setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
        }
        popup.showAsDropDown(anchor, 0, -dp(56))
        longPopup = popup
    }

    private fun dismissLongPopup() {
        longPopup?.dismiss()
        longPopup = null
    }

    /**
     * 阶段十三 · 退格键三态交互：
     *  - 按下：立即删一次，400ms 后每 70ms 连删（原行为完整保留）；
     *  - 长按期间**上滑** ≥ 16dp：键上方浮出「↑ 上滑清空」提示气泡，
     *    继续上滑 ≥ 40dp：立即停止连删、触发 onClearAllInput 清空整个输入框，
     *    气泡变「已清空」，一次手势只触发一次；
     *  - 抬起/取消：停止连删、收起提示；已触发清空时不再补一次普通删除。
     */
    private fun backspaceKey(weight: Float): KeyImageView {
        val v = makeIconKey(ImeIcons.Kind.BACKSPACE, weight, Face.FUNCTION)
        v.contentDescription = "退格，长按连续删除，上滑清空输入框"
        v.setOnTouchListener { view, event ->
            when (event.action) {
                MotionEvent.ACTION_DOWN -> {
                    backspaceDownY = event.y
                    swipeHintShown = false
                    swipeFired = false
                    view.isPressed = true
                    onBackspace?.invoke()
                    // 阶段十八：连删从 80ms 起按每次 -12ms 加速到 32ms，
                    // 长按越久删得越快；上滑触发清空后立即停，不补一次普通删除。
                    val r = object : Runnable {
                        private var step = 0
                        override fun run() {
                            if (!swipeFired) {
                                onBackspace?.invoke()
                                step += 1
                                val delay = (REPEAT_START_MS - step * REPEAT_STEP_MS)
                                    .coerceAtLeast(REPEAT_MIN_MS)
                                repeatHandler.postDelayed(this, delay)
                            }
                        }
                    }
                    repeatRunnable = r
                    repeatHandler.postDelayed(r, REPEAT_INITIAL_MS)
                }
                MotionEvent.ACTION_MOVE -> {
                    val up = backspaceDownY - event.y
                    if (!swipeFired && up >= dp(SWIPE_HINT_DP) && !swipeHintShown) {
                        swipeHintShown = true
                        showSwipeHint(view, "↑ 上滑清空")
                    }
                    if (!swipeFired && up >= dp(SWIPE_CLEAR_DP)) {
                        swipeFired = true
                        stopRepeat()
                        view.isPressed = false
                        showSwipeHint(view, "已清空")
                        onClearAllInput?.invoke()
                        dismissSwipeHintSoon()
                    }
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    stopRepeat()
                    view.isPressed = false
                    dismissSwipeHintSoon()
                    if (event.action == MotionEvent.ACTION_UP && !swipeFired) view.performClick()
                }
            }
            true
        }
        return v
    }

    /** 阶段十三：退格键上方的圆角深灰提示气泡，非 focusable，不抢 IME 焦点。 */
    private fun showSwipeHint(anchor: View, text: String) {
        val existing = swipePopup
        if (existing != null) {
            val tv = existing.contentView as? TextView
            tv?.text = text
            return
        }
        val bubble = TextView(context).apply {
            this.text = text
            textSize = 13f
            gravity = Gravity.CENTER
            setTextColor(Color.parseColor(COLOR_ACCENT_TEXT))
            setPadding(dp(12), dp(7), dp(12), dp(7))
            background = GradientDrawable().apply {
                setColor(Color.parseColor("#3C4149"))
                cornerRadius = dp(CORNER_DP).toFloat()
            }
        }
        val popup = PopupWindow(
            bubble, LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT, false
        ).apply {
            isOutsideTouchable = false
            setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
        }
        popup.showAsDropDown(anchor, 0, -dp(58))
        swipePopup = popup
    }

    /** 阶段十三：抬手/触发后给一点时间看清提示，再收起气泡。 */
    private fun dismissSwipeHintSoon() {
        val popup = swipePopup ?: return
        repeatHandler.postDelayed({
            popup.dismiss()
            if (swipePopup == popup) swipePopup = null
        }, SWIPE_HINT_DISMISS_MS)
    }

    private fun stopRepeat() {
        repeatRunnable?.let { repeatHandler.removeCallbacks(it) }
        repeatRunnable = null
    }

    private fun refreshShift() {
        // 阶段十七 · 1:1 复刻：默认大写键面（Q W E R...，与截图一致）；
        // 设置页可关闭回到小写键面（阶段十一要求）。**键面只影响显示**：
        // 中文态送引擎始终小写，英文态 commitText 大小写仍由 effectiveShift() 决定。
        val upperFace = keyFaceUpper || effectiveShift()
        for ((v, ch) in letterKeys) {
            v.text = if (upperFace) ch.uppercase() else ch.toString()
        }
        // Shift 激活态用蓝底白箭头 + 自绘上箭头图标表达，⇪ 锁定态同样高亮
        val active = effectiveShift()
        shiftKey?.background = keyDrawable(if (active) Face.ACCENT else Face.FUNCTION)
        shiftKey?.setImageDrawable(ImeIcons.drawable(
            ImeIcons.Kind.SHIFT,
            Color.parseColor(if (active) COLOR_ACCENT_TEXT else COLOR_TEXT)
        ))
    }

    private fun refreshMode() {
        modeKey?.text = modeLabel()   // 阶段十五：当前模式大字、另一模式小字
    }

    override fun onDetachedFromWindow() {
        stopRepeat()
        dismissLongPopup()
        swipePopup?.dismiss()
        swipePopup = null
        super.onDetachedFromWindow()
    }
}
