package com.pinyinime

import android.content.Context
import android.graphics.Color
import android.graphics.Typeface
import android.util.AttributeSet
import android.view.Gravity
import android.widget.LinearLayout
import android.widget.TextView

/**
 * CandidateBar.kt — 候选栏薄壳（横排 1-9 候选 + 拼音 buffer + 翻页 + 清空）。
 *
 * 【阶段五 · 与键盘同窗口】本 View 由 ImeService 挂进 onCreateInputView()
 * 返回的垂直 LinearLayout 根容器顶部；系统候选栏通道
 * (onCreateCandidatesView) 返回 null 已关闭。这样候选栏与键盘同属一个 IME
 * 窗口，总高度恒定，应用输入框不会被二次 resize 遮挡（真机修复点）。
 * 本类与键盘仍是两个独立类，ImeService 缓存复用本实例。
 *
 * 关键约束：**高度恒定 44dp 且常驻 VISIBLE**，无候选 / 英文模式只换文案，
 * 绝不 GONE 或改 LayoutParams，否则 IME 窗口高度变化会让输入框跳动。
 *  - 非透明背景，首项高亮蓝底白字，右侧「< 1/12 >」翻页与「✕」清空入口；
 *  - 左侧显示当前拼音 buffer（无输入时显示模式提示）。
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

    private val bufferLabel = TextView(context)
    private val candidateLabels = ArrayList<TextView>()
    private lateinit var prevButton: TextView
    private lateinit var pageLabel: TextView
    private lateinit var nextButton: TextView
    private lateinit var clearButton: TextView
    private var fontSize = 15f
    private var pageSize = 5
    private var chineseMode = true

    companion object {
        private const val COLOR_BG = "#F7F8FA"
        private const val COLOR_TEXT = "#1C1C1E"
        private const val COLOR_HINT = "#8A8F98"
        private const val COLOR_ACCENT = "#007AFF"
        private const val COLOR_HIGHLIGHT = "#007AFF"
    }

    private fun dp(v: Int): Int = (v * resources.displayMetrics.density + 0.5f).toInt()

    init {
        orientation = HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        visibility = VISIBLE
        minimumHeight = dp(44)                 // 防止父容器把候选栏压成 0 高
        setBackgroundColor(Color.parseColor(COLOR_BG))
        setPadding(dp(6), 0, dp(4), 0)

        bufferLabel.apply {
            textSize = 12f
            setTextColor(Color.parseColor(COLOR_HINT))
            gravity = Gravity.CENTER_VERTICAL
            isSingleLine = true
        }
        addView(bufferLabel, LayoutParams(dp(56), LayoutParams.MATCH_PARENT))

        prevButton = control("<", COLOR_ACCENT)
        pageLabel = control("", COLOR_HINT)
        nextButton = control(">", COLOR_ACCENT)
        clearButton = control("✕", COLOR_HINT)
        addView(prevButton, LayoutParams(dp(24), LayoutParams.MATCH_PARENT))
        addView(pageLabel, LayoutParams(dp(34), LayoutParams.MATCH_PARENT))
        addView(nextButton, LayoutParams(dp(24), LayoutParams.MATCH_PARENT))
        addView(clearButton, LayoutParams(dp(26), LayoutParams.MATCH_PARENT))

        // 候选控件插在 bufferLabel 之后、翻页控件之前（此时 prevButton 已入容器）
        buildCandidateLabels(pageSize)

        prevButton.setOnClickListener { onPageClick?.invoke(false) }
        nextButton.setOnClickListener { onPageClick?.invoke(true) }
        clearButton.setOnClickListener { onClear?.invoke() }
    }

    /** 小控件工厂：统一字号/居中/可点击/文字色。 */
    private fun control(text: String, color: String): TextView {
        return TextView(context).apply {
            this.text = text
            textSize = 13f
            gravity = Gravity.CENTER
            isClickable = true
            isFocusable = false
            setTextColor(Color.parseColor(color))
        }
    }

    /** 设置界面保存后热更新候选数与字号（重建编号控件）。 */
    fun applyConfig(pageSize: Int, fontSize: Float) {
        this.pageSize = pageSize.coerceIn(1, 9)
        this.fontSize = fontSize.coerceIn(8f, 48f)
        for (v in candidateLabels) removeView(v)
        candidateLabels.clear()
        buildCandidateLabels(this.pageSize)
        bufferLabel.textSize = (this.fontSize - 2f).coerceAtLeast(10f)
        pageLabel.textSize = (this.fontSize - 2f).coerceAtLeast(10f)
    }

    private fun buildCandidateLabels(count: Int) {
        val insertAt = { indexOfChild(prevButton).let { if (it >= 0) it else childCount } }
        for (i in 0 until count) {
            val v = TextView(context).apply {
                textSize = fontSize
                gravity = Gravity.CENTER
                isSingleLine = true
                isClickable = true
                isFocusable = false
                setTextColor(Color.parseColor(COLOR_TEXT))
                setPadding(dp(3), 0, dp(3), 0)
                setOnClickListener { onCandidateClick?.invoke(i) }
            }
            candidateLabels.add(v)
            addView(v, insertAt(), LayoutParams(0, LayoutParams.MATCH_PARENT, 1f))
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
     * 只渲染状态机快照：编号候选 + 首项/高亮 + "< 1/12 >" 分页 + buffer。
     * 高度与 visibility 恒定：无输入时左侧显示「拼音 / 英文」提示，候选位留空，
     * 保证 IME 窗口总高度不随输入状态波动。
     */
    fun render(state: SessionState) {
        bufferLabel.text = when {
            state.buffer.isNotEmpty() -> state.buffer
            chineseMode -> "拼音"
            else -> "英文"
        }
        for (i in candidateLabels.indices) {
            val v = candidateLabels[i]
            if (i < state.candidates.size) {
                v.text = "${i + 1}.${state.candidates[i]}"
                if (i == state.highlight) {
                    v.setBackgroundColor(Color.parseColor(COLOR_HIGHLIGHT))
                    v.setTextColor(Color.WHITE)
                    v.setTypeface(null, Typeface.BOLD)
                } else {
                    v.setBackgroundColor(Color.TRANSPARENT)
                    v.setTextColor(Color.parseColor(COLOR_TEXT))
                    v.setTypeface(null, Typeface.NORMAL)
                }
                v.visibility = VISIBLE
            } else {
                v.text = ""
                v.visibility = GONE
            }
        }
        // 显示层 +1，state.page 是 0-based
        pageLabel.text = if (state.pageCount > 0) "${state.page + 1}/${state.pageCount}" else ""
        val paged = state.pageCount > 1
        prevButton.isEnabled = paged
        nextButton.isEnabled = paged
    }
}
