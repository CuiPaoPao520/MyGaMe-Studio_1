package com.pinyinime

import android.content.Context
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.StateListDrawable
import android.os.Handler
import android.os.Looper
import android.util.AttributeSet
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.widget.LinearLayout
import android.widget.TextView

/**
 * KeyboardView.kt — 现代移动端键盘（文件名沿用交付清单，类名 MinimalKeyboardView，
 * 避免与已 deprecated 的 android.inputmethodservice.KeyboardView 混淆）。
 *
 * 阶段四重构：纯 View（LinearLayout + TextView 作按键），无 XML 布局、无第三方库、
 * 不用 KeyboardView。视觉用代码构造 GradientDrawable + StateListDrawable：
 *  - 键盘底 #D1D5DB，字母键白色圆角 8dp 带按压变深，功能键灰，回车/发送蓝色；
 *  - 4 行标准布局：10 键 / 9 键（左右半键缩进）/ Shift+7 字母+⌫ / ?123+中英+空格+回车；
 *  - Shift 一次性大写（英文模式生效），切到英文自动首字母大写；
 *  - 中/英切换回调 onModeChanged(true=中文)；
 *  - ?123 符号数字页：0-9、中文标点、常用符号，带「ABC」返回键；
 *  - ⌫ 长按连续删（400ms 后每 70ms 一次），字母长按输出对应数字/符号（基础版）；
 *  - 回车键文字由 ImeService 依 EditorInfo.imeOptions 通过 setEnterLabel 注入。
 *
 * 【约束 2】本 View 由 ImeService.onCreateInputView() 返回，候选栏由
 * onCreateCandidatesView() 独立返回并渲染在键盘上方。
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

    companion object {
        private const val ROW1 = "qwertyuiop"
        private const val ROW2 = "asdfghjkl"
        private const val ROW3 = "zxcvbnm"

        // 字母长按的扩展字符（基础版：直接上屏，不做弹窗）
        private val LONG_EXTRA = mapOf(
            'q' to "1", 'w' to "2", 'e' to "3", 'r' to "4", 't' to "5",
            'y' to "6", 'u' to "7", 'i' to "8", 'o' to "9", 'p' to "0",
            'a' to "@", 's' to "#", 'd' to "￥", 'f' to "%", 'g' to "&",
            'h' to "*", 'j' to "-", 'k' to "+", 'l' to "=",
            'z' to "，", 'x' to "。", 'c' to "？", 'v' to "！",
            'b' to "、", 'n' to "：", 'm' to "；"
        )

        private val SYM_ROW1 = listOf("1", "2", "3", "4", "5", "6", "7", "8", "9", "0")
        private val SYM_ROW2 = listOf("，", "。", "？", "！", "、", "：", "；", "“", "”", "…")
        private val SYM_ROW3 = listOf("@", "#", "%", "&", "*", "(", ")")

        private const val COLOR_BG = "#D1D5DB"
        private const val COLOR_KEY = "#FFFFFF"
        private const val COLOR_KEY_PRESSED = "#D9DDE4"
        private const val COLOR_FUNC = "#ADB4BF"
        private const val COLOR_FUNC_PRESSED = "#8E97A5"
        private const val COLOR_ACCENT = "#007AFF"
        private const val COLOR_ACCENT_PRESSED = "#0057C2"
        private const val COLOR_TEXT = "#1C1C1E"
        private const val COLOR_ACCENT_TEXT = "#FFFFFF"
    }

    private enum class Face { LETTER, FUNCTION, ACCENT }

    private var chineseMode = true
    private var shiftOn = false
    private var symbolPage = false
    private var enterLabel = "回车"

    /** 字母键引用，用于 Shift 切换时刷新大小写。 */
    private val letterKeys = ArrayList<Pair<TextView, Char>>()
    private var shiftKey: TextView? = null
    private var modeKey: TextView? = null
    private var enterKey: TextView? = null

    private val repeatHandler = Handler(Looper.getMainLooper())
    private var repeatRunnable: Runnable? = null

    init {
        orientation = VERTICAL
        setBackgroundColor(Color.parseColor(COLOR_BG))
        setPadding(dp(3), dp(6), dp(3), dp(6))
        buildRows()
    }

    // ---------- 对外接口 ----------

    /** 由 ImeService.onStartInput 依 EditorInfo.imeOptions 注入回车/发送/搜索等文字。 */
    fun setEnterLabel(label: String) {
        enterLabel = if (label.isEmpty()) "回车" else label
        enterKey?.text = enterLabel
    }

    /** 外部（设置/恢复状态）强制设定中英模式，不触发回调。 */
    fun setChineseMode(cn: Boolean) {
        chineseMode = cn
        if (!cn) shiftOn = true            // 英文首字母自动大写
        buildRows()
    }

    fun isChineseMode(): Boolean = chineseMode

    // ---------- 布局构建 ----------

    private fun dp(v: Int): Int = (v * resources.displayMetrics.density + 0.5f).toInt()

    private fun newRow(): LinearLayout = LinearLayout(context).apply {
        orientation = HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        layoutParams = LayoutParams(LayoutParams.MATCH_PARENT, dp(48))
    }

    private fun buildRows() {
        removeAllViews()
        letterKeys.clear()
        shiftKey = null
        modeKey = null
        enterKey = null
        if (symbolPage) buildSymbolRows() else buildLetterRows()
        refreshShift()
        refreshMode()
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
            cornerRadius = dp(7).toFloat()
        }
        return StateListDrawable().apply {
            addState(intArrayOf(android.R.attr.state_pressed), gd(pressed))
            addState(intArrayOf(), gd(normal))
        }
    }

    /** 建立一个按键；weight 为本行权重，总权重统一为 10 以对齐各行。 */
    private fun makeKey(label: String, weight: Float, face: Face, size: Float = 19f): TextView {
        return TextView(context).apply {
            text = label
            textSize = size
            gravity = Gravity.CENTER
            isClickable = true
            isFocusable = false
            setTextColor(Color.parseColor(if (face == Face.ACCENT) COLOR_ACCENT_TEXT else COLOR_TEXT))
            background = keyDrawable(face)
            layoutParams = LayoutParams(0, LayoutParams.MATCH_PARENT, weight).apply {
                setMargins(dp(2), dp(3), dp(2), dp(3))
            }
        }
    }

    private fun letterKey(ch: Char, weight: Float = 1f): TextView {
        val v = makeKey(ch.toString(), weight, Face.LETTER)
        v.setOnClickListener {
            onLetter?.invoke(if (shiftOn) ch.uppercase() else ch.toString())
            if (shiftOn) {                 // 一次性 Shift，按完自动复位
                shiftOn = false
                refreshShift()
            }
        }
        val extra = LONG_EXTRA[ch]
        if (extra != null) {
            v.isLongClickable = true
            v.setOnLongClickListener {
                onText?.invoke(extra)      // 基础版长按：直接上屏扩展字符
                if (shiftOn) { shiftOn = false; refreshShift() }
                true                       // 消费长按，避免抬起时再触发字母 click
            }
        }
        letterKeys.add(v to ch)
        return v
    }

    private fun textKey(label: String, weight: Float = 1f, face: Face = Face.LETTER): TextView {
        val v = makeKey(label, weight, face, if (label.length > 2) 15f else 19f)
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
            val shift = makeKey("⇧", 1.5f, Face.FUNCTION, 22f)
            shift.setOnClickListener {
                shiftOn = !shiftOn
                refreshShift()
            }
            shiftKey = shift
            row.addView(shift)
            for (ch in ROW3) row.addView(letterKey(ch))
            row.addView(backspaceKey(1.5f))
        }
        addRow { row ->
            val sym = makeKey("?123", 1.5f, Face.FUNCTION, 15f)
            sym.setOnClickListener { symbolPage = true; buildRows() }
            row.addView(sym)

            val mode = makeKey("中", 1.5f, Face.FUNCTION, 17f)
            mode.setOnClickListener {
                chineseMode = !chineseMode
                if (!chineseMode) shiftOn = true   // 英文首字母自动大写
                refreshMode()
                onModeChanged?.invoke(chineseMode)
            }
            modeKey = mode
            row.addView(mode)

            val space = makeKey("空格", 4.5f, Face.LETTER, 16f)
            space.setOnClickListener { onSpace?.invoke() }
            row.addView(space)

            val enter = makeKey(enterLabel, 2.5f, Face.ACCENT, 16f)
            enter.setOnClickListener { onEnter?.invoke() }
            enterKey = enter
            row.addView(enter)
        }
    }

    private fun buildSymbolRows() {
        addRow { row ->
            for (s in SYM_ROW1) row.addView(textKey(s))
        }
        addRow { row ->
            for (s in SYM_ROW2) row.addView(textKey(s))
        }
        addRow { row ->
            val back = makeKey("ABC", 1.5f, Face.FUNCTION, 15f)
            back.setOnClickListener { symbolPage = false; buildRows() }
            row.addView(back)
            for (s in SYM_ROW3) row.addView(textKey(s))
            row.addView(backspaceKey(1.5f))
        }
        addRow { row ->
            val mode = makeKey(if (chineseMode) "中" else "英", 1.5f, Face.FUNCTION, 17f)
            mode.setOnClickListener {
                chineseMode = !chineseMode
                if (!chineseMode) shiftOn = true
                refreshMode()
                onModeChanged?.invoke(chineseMode)
            }
            modeKey = mode
            row.addView(mode)

            val space = makeKey("空格", 6f, Face.LETTER, 16f)
            space.setOnClickListener { onSpace?.invoke() }
            row.addView(space)

            val enter = makeKey(enterLabel, 2.5f, Face.ACCENT, 16f)
            enter.setOnClickListener { onEnter?.invoke() }
            enterKey = enter
            row.addView(enter)
        }
    }

    /** 退格键：按下立即删一次，400ms 后每 70ms 连删，抬起/取消停止。 */
    private fun backspaceKey(weight: Float): TextView {
        val v = makeKey("⌫", weight, Face.FUNCTION, 22f)
        v.setOnTouchListener { view, event ->
            when (event.action) {
                MotionEvent.ACTION_DOWN -> {
                    view.isPressed = true
                    onBackspace?.invoke()
                    val r = object : Runnable {
                        override fun run() {
                            onBackspace?.invoke()
                            repeatHandler.postDelayed(this, 70L)
                        }
                    }
                    repeatRunnable = r
                    repeatHandler.postDelayed(r, 400L)
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    stopRepeat()
                    view.isPressed = false
                    if (event.action == MotionEvent.ACTION_UP) view.performClick()
                }
            }
            true
        }
        return v
    }

    private fun stopRepeat() {
        repeatRunnable?.let { repeatHandler.removeCallbacks(it) }
        repeatRunnable = null
    }

    private fun refreshShift() {
        for ((v, ch) in letterKeys) {
            v.text = if (shiftOn) ch.uppercase() else ch.toString()
        }
        shiftKey?.background = keyDrawable(if (shiftOn) Face.ACCENT else Face.FUNCTION)
        shiftKey?.setTextColor(
            Color.parseColor(if (shiftOn) COLOR_ACCENT_TEXT else COLOR_TEXT)
        )
    }

    private fun refreshMode() {
        modeKey?.text = if (chineseMode) "中" else "英"
    }

    override fun onDetachedFromWindow() {
        stopRepeat()
        super.onDetachedFromWindow()
    }
}
