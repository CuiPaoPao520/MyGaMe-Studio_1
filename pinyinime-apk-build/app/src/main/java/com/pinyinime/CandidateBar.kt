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
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.TextView

/**
 * CandidateBar.kt — 候选栏薄壳（阶段七 · 用户体验优先重做）。
 *
 * 【阶段五 · 与键盘同窗口】本 View 由 ImeService 挂进 onCreateInputView()
 * 返回的垂直 LinearLayout 根容器顶部；系统候选栏通道
 * (onCreateCandidatesView) 返回 null 已关闭。候选栏与键盘同属一个 IME
 * 窗口，总高度恒定，应用输入框不会被二次 resize 遮挡。
 *
 * 关键约束：**高度恒定 44dp 且常驻 VISIBLE**，无候选 / 英文模式只换文案，
 * 绝不 GONE 或改 LayoutParams，否则 IME 窗口高度变化会让输入框跳动。
 *
 * 【阶段七 · 体验优化】
 *  - 候选区放进 HorizontalScrollView：候选多时可横向滑动（对齐微信），
 *    不再被固定 1-9 个格子挤成小字；候选项有最小宽度与左右内边距，
 *    点按区域更大，按下有 StateListDrawable 变深反馈；
 *  - 候选项之间 1dp 竖分隔线，首项蓝底白字圆角高亮；
 *  - 左侧显示分音节拼音（ni'hao'ya，来自 SessionState.displayPinyin），
 *    点击即清空，比连续字母更易读；空态显示「拼音 / 英文」模式提示；
 *  - 右侧「< 1/7 >」翻页 +「✕」清空 +「⌄」收起键盘（requestHideSelf）；
 *  - 字号/候选数仍由 SharedPreferences 经 applyConfig 热更新。
 *
 * 只渲染 SessionState 的 (候选列表, 当前页, 高亮索引)，不算候选；
 * 点击回调交给 ImeSession 处理，与桌面 ui/candidate_window.py 同构。
 */
class CandidateBar @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null
) : LinearLayout(context, attrs) {

    /** 点击第 index 个候选（页内 0-based）。 */
    var onCandidateClick: ((Int) -> Unit)? = null
    /** 翻页：true=下一页，false=上一页。 */
    var onPageClick: ((Boolean) -> Unit)? = null
    /** 清空当前拼音缓存。 */
    var onClear: (() -> Unit)? = null
    /** 收起键盘（ImeService.requestHideSelf）。 */
    var onHide: (() -> Unit)? = null

    private val bufferLabel = TextView(context)
    private val candidateRow = LinearLayout(context)
    private val candidateLabels = ArrayList<TextView>()
    private val dividers = ArrayList<View>()
    private lateinit var prevButton: TextView
    private lateinit var pageLabel: TextView
    private lateinit var nextButton: TextView
    private lateinit var clearButton: TextView
    private lateinit var hideButton: TextView
    private var fontSize = 16f
    private var pageSize = 5
    private var chineseMode = true

    companion object {
        private const val COLOR_BG = "#F7F8FA"
        private const val COLOR_TEXT = "#1C1C1E"
        private const val COLOR_HINT = "#8A8F98"
        private const val COLOR_ACCENT = "#007AFF"
        private const val COLOR_ACCENT_PRESSED = "#0057C2"
        private const val COLOR_PRESSED = "#E8EAF0"
        private const val COLOR_DIVIDER = "#E3E6EB"
    }

    private fun dp(v: Int): Int = (v * resources.displayMetrics.density + 0.5f).toInt()

    init {
        orientation = HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        visibility = VISIBLE
        minimumHeight = dp(44)                 // 防止父容器把候选栏压成 0 高
        setBackgroundColor(Color.parseColor(COLOR_BG))
        setPadding(dp(6), 0, dp(4), 0)

        // 左侧：分音节拼音 / 空态模式提示，点击清空
        bufferLabel.apply {
            textSize = 12f
            setTextColor(Color.parseColor(COLOR_HINT))
            gravity = Gravity.CENTER_VERTICAL
            isSingleLine = true
            isClickable = true
            isFocusable = false
            ellipsize = TextUtils.TruncateAt.END
            setOnClickListener { onClear?.invoke() }
        }
        addView(bufferLabel, LayoutParams(dp(68), LayoutParams.MATCH_PARENT))

        // 中间：可横向滑动的候选区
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
        addView(scroller, LayoutParams(0, LayoutParams.MATCH_PARENT, 1f))

        // 右侧控制区
        prevButton = control("<", COLOR_ACCENT, 15f)
        pageLabel = control("", COLOR_HINT, 11f)
        nextButton = control(">", COLOR_ACCENT, 15f)
        clearButton = control("✕", COLOR_HINT, 14f)
        hideButton = control("⌄", COLOR_HINT, 18f)
        addView(prevButton, LayoutParams(dp(24), LayoutParams.MATCH_PARENT))
        addView(pageLabel, LayoutParams(dp(30), LayoutParams.MATCH_PARENT))
        addView(nextButton, LayoutParams(dp(24), LayoutParams.MATCH_PARENT))
        addView(clearButton, LayoutParams(dp(24), LayoutParams.MATCH_PARENT))
        addView(hideButton, LayoutParams(dp(24), LayoutParams.MATCH_PARENT))

        buildCandidateViews(pageSize)

        prevButton.setOnClickListener { onPageClick?.invoke(false) }
        nextButton.setOnClickListener { onPageClick?.invoke(true) }
        clearButton.setOnClickListener { onClear?.invoke() }
        hideButton.setOnClickListener { onHide?.invoke() }
    }

    /** 小控件工厂：统一字号/居中/可点击/文字色。 */
    private fun control(text: String, color: String, size: Float): TextView {
        return TextView(context).apply {
            this.text = text
            textSize = size
            gravity = Gravity.CENTER
            isClickable = true
            isFocusable = false
            setTextColor(Color.parseColor(color))
            background = pressedBackground(false)
        }
    }

    /** 候选项 / 控件按压反馈：按下变深，保持圆角。 */
    private fun pressedBackground(highlight: Boolean): StateListDrawable {
        fun gd(color: String) = GradientDrawable().apply {
            setColor(Color.parseColor(color))
            cornerRadius = dp(6).toFloat()
        }
        val normal = if (highlight) COLOR_ACCENT else "#00000000"
        val pressed = if (highlight) COLOR_ACCENT_PRESSED else COLOR_PRESSED
        return StateListDrawable().apply {
            addState(intArrayOf(android.R.attr.state_pressed), gd(pressed))
            addState(intArrayOf(), gd(normal))
        }
    }

    /** 设置界面保存后热更新候选数与字号（重建编号控件）。 */
    fun applyConfig(pageSize: Int, fontSize: Float) {
        this.pageSize = pageSize.coerceIn(1, 9)
        this.fontSize = fontSize.coerceIn(8f, 48f)
        candidateRow.removeAllViews()
        candidateLabels.clear()
        dividers.clear()
        buildCandidateViews(this.pageSize)
        bufferLabel.textSize = (this.fontSize - 4f).coerceAtLeast(10f)
        pageLabel.textSize = (this.fontSize - 5f).coerceAtLeast(10f)
    }

    private fun buildCandidateViews(count: Int) {
        for (i in 0 until count) {
            val v = TextView(context).apply {
                textSize = fontSize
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
                    setMargins(0, dp(12), 0, dp(12))
                })
            }
        }
    }

    /** 中/英模式切换：只影响空态提示文案，不改高度/可见性。 */
    fun setChineseMode(cn: Boolean) {
        chineseMode = cn
        val current = bufferLabel.text.toString()
        if (current.isEmpty() || current == "拼音" || current == "英文") {
            bufferLabel.text = if (cn) "拼音" else "英文"
        }
    }

    /**
     * 只渲染状态机快照：编号候选 + 首项/高亮 + "< 1/12 >" 分页 + 分音节拼音。
     * 高度与 visibility 恒定：无输入时左侧显示「拼音 / 英文」提示，候选位留空，
     * 保证 IME 窗口总高度不随输入状态波动。
     */
    fun render(state: SessionState) {
        bufferLabel.text = when {
            state.buffer.isEmpty() -> if (chineseMode) "拼音" else "英文"
            state.displayPinyin.isNotEmpty() -> state.displayPinyin
            else -> state.buffer
        }
        for (i in candidateLabels.indices) {
            val v = candidateLabels[i]
            val divider = dividers.getOrNull(i)
            if (i < state.candidates.size) {
                v.text = "${i + 1}.${state.candidates[i]}"
                val hot = i == state.highlight
                v.background = pressedBackground(hot)
                v.setTextColor(if (hot) Color.WHITE else Color.parseColor(COLOR_TEXT))
                v.setTypeface(null, if (hot) Typeface.BOLD else Typeface.NORMAL)
                v.visibility = VISIBLE
                divider?.visibility = if (i < state.candidates.size - 1) VISIBLE else GONE
            } else {
                v.text = ""
                v.visibility = GONE
                divider?.visibility = GONE
            }
        }
        // 显示层 +1，state.page 是 0-based
        pageLabel.text = if (state.pageCount > 0) "${state.page + 1}/${state.pageCount}" else ""
        val paged = state.pageCount > 1
        prevButton.isEnabled = paged
        nextButton.isEnabled = paged
    }
}
