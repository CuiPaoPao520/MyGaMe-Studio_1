package com.pinyinime

import android.content.Context
import android.util.AttributeSet
import android.view.Gravity
import android.widget.Button
import android.widget.LinearLayout

/**
 * KeyboardView.kt — 极简键盘（文件名沿用交付清单，类名 MinimalKeyboardView，
 * 避免与已 deprecated 的 android.inputmethodservice.KeyboardView 混淆）。
 *
 * 29 键：26 字母 + 空格 + 退格 + 回车；LinearLayout + Button，纯 View，
 * 不用 KeyboardView、不引第三方库。不做 QWERTY 布局优化、符号页、数字页、
 * 长按弹窗、主题（阶段三范围外）。
 *
 * 【约束 2】本 View 由 ImeService.onCreateInputView() 返回，
 * 候选栏由 onCreateCandidatesView() 独立返回并渲染在键盘上方。
 */
class MinimalKeyboardView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null
) : LinearLayout(context, attrs) {

    /** 逻辑键名回调：a-z / space / backspace / enter。 */
    var onKey: ((String) -> Unit)? = null

    companion object {
        private val LETTER_ROWS = listOf("abcdefghij", "klmnopqrs", "tuvwxyz")
    }

    init {
        orientation = VERTICAL
        gravity = Gravity.CENTER
        setPadding(4, 4, 4, 4)

        for (row in LETTER_ROWS) {
            val line = LinearLayout(context).apply {
                orientation = HORIZONTAL
                gravity = Gravity.CENTER
            }
            for (ch in row) {
                line.addView(makeButton(ch.toString(), ch.toString()))
            }
            addView(line, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
        }

        val functionRow = LinearLayout(context).apply {
            orientation = HORIZONTAL
            gravity = Gravity.CENTER
        }
        functionRow.addView(makeButton("空格", ImeSession.KEY_SPACE))
        functionRow.addView(makeButton("退格", ImeSession.KEY_BACKSPACE))
        functionRow.addView(makeButton("回车", ImeSession.KEY_ENTER))
        addView(functionRow, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
    }

    private fun makeButton(label: String, key: String): Button {
        return Button(context).apply {
            text = label
            isAllCaps = false
            textSize = 14f
            setPadding(2, 2, 2, 2)
            setOnClickListener { onKey?.invoke(key) }
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        }
    }
}
