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
 * 【约束 2 · 候选栏与键盘分离】本 View 由 ImeService.onCreateCandidatesView()
 * 单独返回，Android 会把它渲染在键盘上方；不塞进键盘布局。
 * ImeService 缓存复用本实例，onCreateCandidatesView 可多次调用不重建。
 *
 * 阶段四修复「候选栏完全不显示」：
 *  - 固定高度 44dp（minimumHeight + 子 View MATCH_PARENT），避免 WRAP_CONTENT
 *    在某些 ROM 上被压成 0；
 *  - 非透明背景、visibility=VISIBLE，保证被 mCandidatesFrame 正常添加；
 *  - 首项高亮蓝底白字，右侧「< 1/12 >」翻页与「✕」清空入口；
 *  - 左侧显示当前拼音 buffer，用户始终看得见输入状态。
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

    /** 只渲染状态机快照：编号候选 + 首项/高亮 + "< 1/12 >" 分页 + buffer。 */
    fun render(state: SessionState) {
        visibility = VISIBLE
        bufferLabel.text = state.buffer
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
