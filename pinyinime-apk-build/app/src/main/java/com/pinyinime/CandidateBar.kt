package com.pinyinime

import android.content.Context
import android.graphics.Color
import android.graphics.Typeface
import android.util.AttributeSet
import android.view.Gravity
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView

/**
 * CandidateBar.kt — 候选栏薄壳（横排 1-9 候选 + 翻页指示）。
 *
 * 【约束 2 · 候选栏与键盘分离】本 View 由 ImeService.onCreateCandidatesView()
 * 单独返回，Android 会把它渲染在键盘上方；不塞进键盘布局。
 * ImeService 缓存复用本实例，onCreateCandidatesView 可多次调用不重建。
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

    private val candidateButtons = ArrayList<Button>()
    private val pageLabel = TextView(context)
    private val prevButton = Button(context)
    private val nextButton = Button(context)
    private var fontSize = 14f
    private var pageSize = 5

    init {
        orientation = HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        setBackgroundColor(Color.parseColor("#F5F7FA"))
        setPadding(8, 4, 8, 4)

        prevButton.text = "<"
        prevButton.setOnClickListener { onPageClick?.invoke(false) }
        addView(prevButton, LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT))

        buildCandidateButtons(pageSize)

        pageLabel.gravity = Gravity.CENTER
        pageLabel.setTextColor(Color.parseColor("#666666"))
        addView(pageLabel, LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f))

        nextButton.text = ">"
        nextButton.setOnClickListener { onPageClick?.invoke(true) }
        addView(nextButton, LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT))
    }

    /** 设置界面保存后热更新候选数与字号（重建编号按钮）。 */
    fun applyConfig(pageSize: Int, fontSize: Float) {
        this.pageSize = pageSize.coerceIn(1, 9)
        this.fontSize = fontSize.coerceIn(8f, 48f)
        for (b in candidateButtons) removeView(b)
        candidateButtons.clear()
        buildCandidateButtons(this.pageSize)
        pageLabel.textSize = this.fontSize
        prevButton.textSize = this.fontSize
        nextButton.textSize = this.fontSize
    }

    private fun buildCandidateButtons(count: Int) {
        for (i in 0 until count) {
            val b = Button(context)
            b.textSize = fontSize
            b.isAllCaps = false
            b.setPadding(6, 2, 6, 2)
            b.setOnClickListener { onCandidateClick?.invoke(i) }
            candidateButtons.add(b)
            // 插在 prevButton 之后、pageLabel 之前；pageLabel 尚未添加时直接追加
            val insertAt = indexOfChild(pageLabel).let { if (it >= 0) it else childCount }
            addView(b, insertAt, LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f))
        }
    }

    /** 只渲染状态机快照：编号候选 + 高亮 + "< 1/12 >" 分页指示。 */
    fun render(state: SessionState) {
        for (i in candidateButtons.indices) {
            val b = candidateButtons[i]
            if (i < state.candidates.size) {
                b.text = "${i + 1}.${state.candidates[i]}"
                if (i == state.highlight) {
                    b.setBackgroundColor(Color.parseColor("#0057D8"))
                    b.setTextColor(Color.WHITE)
                    b.setTypeface(null, Typeface.BOLD)
                } else {
                    b.setBackgroundColor(Color.TRANSPARENT)
                    b.setTextColor(Color.parseColor("#222222"))
                    b.setTypeface(null, Typeface.NORMAL)
                }
                b.visibility = VISIBLE
            } else {
                b.text = ""
                b.visibility = GONE
            }
        }
        // 显示层 +1，state.page 是 0-based
        pageLabel.text = if (state.pageCount > 0) "${state.page + 1}/${state.pageCount}" else ""
        val paged = state.pageCount > 1
        prevButton.isEnabled = paged
        nextButton.isEnabled = paged
    }
}
