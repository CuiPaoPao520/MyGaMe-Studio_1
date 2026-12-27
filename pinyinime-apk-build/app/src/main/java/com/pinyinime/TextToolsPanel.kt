package com.pinyinime

import android.content.Context
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.StateListDrawable
import android.view.Gravity
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView

/**
 * TextToolsPanel.kt — 阶段二十一：工具栏「文字整理」面板（与 KeyboardModePanel 同风格）。
 *
 * 六项全部对应真实的 InputConnection / 剪贴板操作，由 ImeService 的
 * performTextAction 执行：全选、复制、剪切、粘贴、清空输入框、换行。
 * 不做点不动的假按钮，也不改 IME 窗口高度：面板覆盖键盘区同一 FrameLayout。
 *
 * 纯 View，零第三方库。【沙盒不可验证：所有 Android 相关，需本地 Android Studio 验证】
 */
class TextToolsPanel(
    context: Context,
    private val onClose: () -> Unit,
    private val onAction: (String) -> Unit
) : FrameLayout(context) {

    companion object {
        private const val BG = "#E8EAF1"
        private const val CARD = "#F7F8FB"
        private const val WHITE = "#FFFFFF"
        private const val GREEN = "#07C160"
        private const val TEXT = "#3C4149"
        private const val PRESSED = "#E4E7EE"
        val ACTIONS = listOf("全选", "复制", "剪切", "粘贴", "清空", "换行")
    }

    private fun dp(v: Int): Int = (v * resources.displayMetrics.density + 0.5f).toInt()

    init {
        setBackgroundColor(Color.parseColor(BG))
        val column = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(8), dp(6), dp(8), dp(8))
        }
        val close = ImageView(context).apply {
            scaleType = ImageView.ScaleType.FIT_CENTER
            setPadding(dp(9), dp(9), dp(9), dp(9))
            setImageDrawable(ImeIcons.drawable(ImeIcons.Kind.CHEVRON_UP,
                Color.parseColor(TEXT)))
            background = StateListDrawable().apply {
                fun one(color: String) = GradientDrawable().apply {
                    shape = GradientDrawable.OVAL
                    setColor(Color.parseColor(color))
                }
                addState(intArrayOf(android.R.attr.state_pressed), one(PRESSED))
                addState(intArrayOf(), one(WHITE))
            }
            elevation = dp(2).toFloat()
            contentDescription = "收起文字整理面板"
            setOnClickListener { onClose() }
        }
        column.addView(close, LinearLayout.LayoutParams(dp(40), dp(40)).apply {
            gravity = Gravity.START
            bottomMargin = dp(8)
        })

        val card = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            background = GradientDrawable().apply {
                setColor(Color.parseColor(CARD))
                cornerRadius = dp(24).toFloat()
            }
            setPadding(dp(8), dp(12), dp(8), dp(12))
        }
        for (start in ACTIONS.indices step 3) {
            val row = LinearLayout(context).apply { orientation = LinearLayout.HORIZONTAL }
            for (name in ACTIONS.subList(start, minOf(start + 3, ACTIONS.size))) {
                row.addView(actionCell(name), LinearLayout.LayoutParams(
                    0, LinearLayout.LayoutParams.MATCH_PARENT, 1f))
            }
            for (i in (ACTIONS.size - start) until 3) {
                row.addView(android.view.View(context), LinearLayout.LayoutParams(
                    0, LinearLayout.LayoutParams.MATCH_PARENT, 1f))
            }
            card.addView(row, LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f))
        }
        column.addView(card, LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f))
        addView(column, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
    }

    private fun actionCell(name: String): LinearLayout = LinearLayout(context).apply {
        orientation = LinearLayout.VERTICAL
        gravity = Gravity.CENTER
        setPadding(dp(4), dp(6), dp(4), dp(6))
        background = StateListDrawable().apply {
            addState(intArrayOf(android.R.attr.state_pressed),
                GradientDrawable().apply {
                    setColor(Color.parseColor(PRESSED))
                    cornerRadius = dp(16).toFloat()
                })
            addState(intArrayOf(), GradientDrawable().apply {
                setColor(Color.parseColor(WHITE))
                cornerRadius = dp(16).toFloat()
            })
        }
        elevation = dp(1).toFloat()
        isClickable = true
        contentDescription = name
        setOnClickListener { onAction(name) }
        val glyph = TextView(context).apply {
            text = when (name) {
                "全选" -> "▣"
                "复制" -> "⧉"
                "剪切" -> "✂"
                "粘贴" -> "▤"
                "清空" -> "⌫"
                else -> "↵"
            }
            textSize = 24f
            gravity = Gravity.CENTER
            setTextColor(Color.parseColor(if (name == "清空") GREEN else TEXT))
        }
        addView(glyph, LinearLayout.LayoutParams(dp(34), dp(34)))
        val label = TextView(context).apply {
            text = name
            textSize = 13f
            gravity = Gravity.CENTER
            setTextColor(Color.parseColor(TEXT))
        }
        addView(label, LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.WRAP_CONTENT,
            LinearLayout.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(6) })
    }
}
