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
 * KeyboardModePanel.kt — 阶段二十一：工具栏「键盘模式切换」面板（图二 1:1 复刻）。
 *
 * 左上角 ∧ 白色圆按钮收起；下方白色圆角大卡片里 4+3 共 7 个入口：
 * 九宫格拼音 / 全键盘拼音（当前模式，微信绿高亮 + 白卡选中态）/
 * 手写键盘 / 笔画键盘 / 五笔键盘 / 双拼键盘 / 键盘管理。
 *
 * 真实交互：当前仅实现「全键盘拼音」引擎；其余 5 种布局由
 * ImeService.onModeRequested 明确 Toast 提示「暂未开放」并保持当前模式，
 * 不是点不动的假按钮；「键盘管理」直达设置页。
 *
 * 面板覆盖在键盘区同一 FrameLayout 内、与键盘等高，只切 visibility，
 * **窗口总高度恒定**（阶段五不遮挡输入框约束不破）。纯 View，零第三方库。
 * 【沙盒不可验证：所有 Android 相关，需本地 Android Studio 验证】
 */
class KeyboardModePanel(
    context: Context,
    private val onClose: () -> Unit,
    private val onMode: (String) -> Unit,
    private val onManage: () -> Unit
) : FrameLayout(context) {

    companion object {
        private const val BG = "#E8EAF1"
        private const val CARD = "#F7F8FB"
        private const val WHITE = "#FFFFFF"
        private const val GREEN = "#07C160"
        private const val TEXT = "#3C4149"
        private const val LABEL = "#8A8F98"
        private const val PRESSED = "#E4E7EE"
        /** 当前已实现的键盘模式（唯一选中项）。 */
        const val ACTIVE_MODE = "全键盘拼音"
    }

    private fun dp(v: Int): Int = (v * resources.displayMetrics.density + 0.5f).toInt()

    init {
        setBackgroundColor(Color.parseColor(BG))
        val column = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(8), dp(6), dp(8), dp(8))
        }
        // 左上 ∧ 收起圆按钮
        val close = ImageView(context).apply {
            scaleType = ImageView.ScaleType.FIT_CENTER
            setPadding(dp(9), dp(9), dp(9), dp(9))
            setImageDrawable(ImeIcons.drawable(ImeIcons.Kind.CHEVRON_UP,
                Color.parseColor(TEXT)))
            background = oval(WHITE, PRESSED)
            elevation = dp(2).toFloat()
            contentDescription = "收起键盘模式面板"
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
        val row1 = LinearLayout(context).apply { orientation = LinearLayout.HORIZONTAL }
        val row2 = LinearLayout(context).apply { orientation = LinearLayout.HORIZONTAL }
        card.addView(row1, LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f))
        card.addView(row2, LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f))

        addItem(row1, "九宫格拼音", icon = ImeIcons.Kind.KEYBOARD, label = false)
        addItem(row1, ACTIVE_MODE, icon = ImeIcons.Kind.KEYBOARD, label = true)
        addItem(row1, "手写键盘", glyph = "写")
        addItem(row1, "笔画键盘", glyph = "ㄥ")
        addItem(row2, "五笔键盘", glyph = "五")
        addItem(row2, "双拼键盘", glyph = "双")
        addItem(row2, "键盘管理", icon = ImeIcons.Kind.KEYBOARD, label = false,
            manage = true)
        // 第二行补一个等权占位，保持 4 列网格对齐
        row2.addView(android.view.View(context), LinearLayout.LayoutParams(
            0, LinearLayout.LayoutParams.MATCH_PARENT, 1f))

        column.addView(card, LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f))
        addView(column, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
    }

    private fun oval(normal: String, pressed: String) = StateListDrawable().apply {
        fun one(color: String) = GradientDrawable().apply {
            shape = GradientDrawable.OVAL
            setColor(Color.parseColor(color))
        }
        addState(intArrayOf(android.R.attr.state_pressed), one(pressed))
        addState(intArrayOf(), one(normal))
    }

    private fun addItem(
        row: LinearLayout,
        name: String,
        icon: ImeIcons.Kind? = null,
        glyph: String? = null,
        label: Boolean = false,
        manage: Boolean = false
    ) {
        val tint = if (label) Color.parseColor(GREEN) else Color.parseColor(TEXT)
        val cell = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            setPadding(dp(4), dp(6), dp(4), dp(6))
            background = if (label) GradientDrawable().apply {
                setColor(Color.parseColor(WHITE))
                cornerRadius = dp(16).toFloat()
            } else StateListDrawable().apply {
                addState(intArrayOf(android.R.attr.state_pressed),
                    GradientDrawable().apply {
                        setColor(Color.parseColor(PRESSED))
                        cornerRadius = dp(16).toFloat()
                    })
                addState(intArrayOf(), android.graphics.drawable.ColorDrawable(
                    Color.TRANSPARENT))
            }
            elevation = if (label) dp(2).toFloat() else 0f
            isClickable = true
            contentDescription = name + if (label) "（当前模式）" else ""
            setOnClickListener {
                if (manage) onManage()
                else onMode(name)
            }
        }
        if (icon != null) {
            val iv = ImageView(context).apply {
                scaleType = ImageView.ScaleType.FIT_CENTER
                setImageDrawable(ImeIcons.drawable(icon, tint))
            }
            cell.addView(iv, LinearLayout.LayoutParams(dp(30), dp(30)))
        } else {
            val g = TextView(context).apply {
                text = glyph
                textSize = 27f
                gravity = Gravity.CENTER
                setTextColor(tint)
                setTypeface(android.graphics.Typeface.create("sans-serif-medium",
                    android.graphics.Typeface.NORMAL))
            }
            cell.addView(g, LinearLayout.LayoutParams(dp(34), dp(34)))
        }
        val tv = TextView(context).apply {
            text = name
            textSize = 13f
            gravity = Gravity.CENTER
            setTextColor(if (label) tint else Color.parseColor(LABEL))
        }
        cell.addView(tv, LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.WRAP_CONTENT,
            LinearLayout.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(8) })
        row.addView(cell, LinearLayout.LayoutParams(
            0, LinearLayout.LayoutParams.MATCH_PARENT, 1f))
    }
}
