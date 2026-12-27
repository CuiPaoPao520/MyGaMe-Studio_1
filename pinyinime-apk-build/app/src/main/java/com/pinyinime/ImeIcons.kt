package com.pinyinime

import android.graphics.Canvas
import android.graphics.ColorFilter
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PixelFormat
import android.graphics.RectF
import android.graphics.Typeface
import android.graphics.drawable.Drawable

/**
 * ImeIcons.kt — 阶段十七 · 1:1 复刻截图的线性图标。
 *
 * 全部用 Canvas 自绘（24×24 归一化坐标系按 bounds 缩放），不引任何图片资源、
 * 不依赖外部路径、不用 emoji/文字凑数；描边取截图里的深灰，线宽 1.6f、
 * 圆角端点与圆角连接，视觉与 iOS/微信风格一致。
 *
 * 覆盖顶部 8 个圆形按钮图标（＋/剪贴板/图片/文A/键盘/立方体/手势/∨），
 * 以及键盘上的 Shift 箭头、退格「⌫」、空格麦克风线稿。
 *
 * 【沙盒不可验证，需本地 Android Studio 验证】
 */
object ImeIcons {

    enum class Kind {
        PLUS,        // 微信绿「＋」品牌形（粗十字 + 末端小勾）
        CLIPBOARD,   // 两张纸 + 手指点
        IMAGE,       // 图片框 + 山 + 星
        TRANSLATE,   // 「文」+「A」语言切换
        KEYBOARD,    // 点阵键盘
        CUBE,        // 立方体线框
        GESTURE,     // 手势滑动
        CHEVRON,     // ∨ 收起
        SHIFT,       // 上箭头轮廓
        BACKSPACE,   // 左向五边形 + ×
        MIC,         // 麦克风线稿
        SPARKLE,     // 阶段二十一：文字整理（四角星 + 小星）
        EMOJI,       // 阶段二十一：笑脸带星光
        TRAD,        // 阶段二十一：「繁」字（繁简转换）
        CHEVRON_UP   // 阶段二十一：∧ 收起面板
    }

    /** 生成指定图标的可缩放 Drawable；颜色随按键状态由调用方给定。 */
    fun drawable(kind: Kind, color: Int): Drawable = IconDrawable(kind, color)

    private class IconDrawable(
        private val kind: Kind,
        private val tint: Int
    ) : Drawable() {

        private val stroke = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = 1.6f
            strokeCap = Paint.Cap.ROUND
            strokeJoin = Paint.Join.ROUND
            color = tint
        }

        private val fill = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.FILL
            color = tint
        }

        private val text = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = tint
            textSize = 9f
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
        }

        override fun draw(canvas: Canvas) {
            val b = bounds
            if (b.width() <= 0 || b.height() <= 0) return
            canvas.save()
            canvas.translate(b.left.toFloat(), b.top.toFloat())
            canvas.scale(b.width() / 24f, b.height() / 24f)
            when (kind) {
                Kind.PLUS -> drawPlus(canvas)
                Kind.CLIPBOARD -> drawClipboard(canvas)
                Kind.IMAGE -> drawImage(canvas)
                Kind.TRANSLATE -> drawTranslate(canvas)
                Kind.KEYBOARD -> drawKeyboard(canvas)
                Kind.CUBE -> drawCube(canvas)
                Kind.GESTURE -> drawGesture(canvas)
                Kind.CHEVRON -> drawChevron(canvas)
                Kind.SHIFT -> drawShift(canvas)
                Kind.BACKSPACE -> drawBackspace(canvas)
                Kind.MIC -> drawMic(canvas)
                Kind.SPARKLE -> drawSparkle(canvas)
                Kind.EMOJI -> drawEmoji(canvas)
                Kind.TRAD -> drawTrad(canvas)
                Kind.CHEVRON_UP -> drawChevronUp(canvas)
            }
            canvas.restore()
        }

        /** 截图第一枚：微信绿粗十字，右上短勾让「＋」有品牌笔形。 */
        private fun drawPlus(c: Canvas) {
            val p = Paint(stroke).apply { strokeWidth = 3.2f }
            c.drawLine(12f, 4f, 12f, 20f, p)
            c.drawLine(4f, 12f, 20f, 12f, p)
            c.drawLine(12f, 4f, 15.5f, 6f, p)
        }

        /** 两张错位纸 + 右下手指点。 */
        private fun drawClipboard(c: Canvas) {
            c.drawRoundRect(RectF(7f, 2.5f, 19f, 16f), 2f, 2f, stroke)
            c.drawRoundRect(RectF(4f, 6f, 16f, 21f), 2f, 2f, stroke)
            c.drawLine(7f, 11f, 13f, 11f, stroke)
            c.drawLine(7f, 14.5f, 11f, 14.5f, stroke)
            c.drawCircle(17.5f, 18.5f, 2.6f, fill)
        }

        /** 图片框 + 小山 + 右上角星光。 */
        private fun drawImage(c: Canvas) {
            c.drawRoundRect(RectF(3f, 5f, 21f, 19f), 2.5f, 2.5f, stroke)
            c.drawCircle(7.5f, 9.5f, 1.2f, fill)
            val hill = Path().apply {
                moveTo(4f, 16.5f); lineTo(9f, 12f); lineTo(12.5f, 15f)
                lineTo(15.5f, 12.5f); lineTo(20f, 17f)
            }
            c.drawPath(hill, stroke)
            c.drawLine(19f, 2f, 19f, 5f, stroke)
            c.drawLine(17.5f, 3.5f, 20.5f, 3.5f, stroke)
        }

        /** 「文」在左上、「A」在右下，对应截图第 4 枚翻译/语言图标。 */
        private fun drawTranslate(c: Canvas) {
            c.drawText("文", 2.5f, 11f, text)
            c.drawText("A", 12f, 20f, text)
            c.drawLine(3f, 14f, 9f, 14f, stroke)
        }

        /** 4×3 圆点键盘 + 底部空格条。 */
        private fun drawKeyboard(c: Canvas) {
            c.drawRoundRect(RectF(2f, 4f, 22f, 20f), 2.5f, 2.5f, stroke)
            for (r in 0 until 3) {
                for (col in 0 until 4) {
                    c.drawCircle(6f + col * 4f, 8f + r * 3f, 1.05f, fill)
                }
            }
            c.drawLine(8f, 17.5f, 16f, 17.5f, stroke)
        }

        /** 立方体线框：六边形外轮廓 + 三条中心棱。 */
        private fun drawCube(c: Canvas) {
            val outer = Path().apply {
                moveTo(12f, 2.5f); lineTo(20.5f, 7.2f); lineTo(20.5f, 16.8f)
                lineTo(12f, 21.5f); lineTo(3.5f, 16.8f); lineTo(3.5f, 7.2f); close()
            }
            c.drawPath(outer, stroke)
            c.drawLine(12f, 12f, 12f, 21.5f, stroke)
            c.drawLine(12f, 12f, 20.5f, 7.2f, stroke)
            c.drawLine(12f, 12f, 3.5f, 7.2f, stroke)
        }

        /** 手势：三根手指短线 + 上方滑动弧。 */
        private fun drawGesture(c: Canvas) {
            val arc = Path().apply {
                moveTo(4f, 8f); quadTo(11f, 1.5f, 19f, 7f)
            }
            c.drawPath(arc, stroke)
            c.drawLine(6f, 13f, 9f, 10f, stroke)
            c.drawLine(9f, 16f, 12f, 11f, stroke)
            c.drawLine(12.5f, 18f, 15f, 12.5f, stroke)
            c.drawLine(16f, 19f, 18f, 15f, stroke)
        }

        private fun drawChevron(c: Canvas) {
            val p = Paint(stroke).apply { strokeWidth = 2f }
            c.drawLine(6f, 9.5f, 12f, 15.5f, p)
            c.drawLine(12f, 15.5f, 18f, 9.5f, p)
        }

        /** Shift：截图里的空心上箭头轮廓。 */
        private fun drawShift(c: Canvas) {
            val p = Paint(stroke).apply { strokeWidth = 1.9f }
            val arrow = Path().apply {
                moveTo(12f, 3f); lineTo(4.5f, 11f); lineTo(9f, 11f)
                lineTo(9f, 20.5f); lineTo(15f, 20.5f); lineTo(15f, 11f)
                lineTo(19.5f, 11f); close()
            }
            c.drawPath(arrow, p)
        }

        /** 退格：左向五边形 + 内部 ×。 */
        private fun drawBackspace(c: Canvas) {
            val p = Paint(stroke).apply { strokeWidth = 1.8f }
            val shape = Path().apply {
                moveTo(8f, 4.5f); lineTo(20.5f, 4.5f); lineTo(20.5f, 19.5f)
                lineTo(8f, 19.5f); lineTo(2.5f, 12f); close()
            }
            c.drawPath(shape, p)
            c.drawLine(11.5f, 9f, 16.5f, 15f, p)
            c.drawLine(16.5f, 9f, 11.5f, 15f, p)
        }

        /** 麦克风线稿（截图空格键中央的灰色装饰图标）。 */
        private fun drawMic(c: Canvas) {
            val p = Paint(stroke).apply { strokeWidth = 1.7f }
            c.drawRoundRect(RectF(9.5f, 3f, 14.5f, 13f), 2.5f, 2.5f, p)
            val cradle = Path().apply {
                moveTo(6f, 11.5f); quadTo(6f, 17f, 12f, 17f)
                quadTo(18f, 17f, 18f, 11.5f)
            }
            c.drawPath(cradle, p)
            c.drawLine(12f, 17f, 12f, 21f, p)
            c.drawLine(9f, 21f, 15f, 21f, p)
        }

        /** 四角星 + 右上小星：文字整理。 */
        private fun drawSparkle(c: Canvas) {
            val big = Path().apply {
                moveTo(12f, 2.5f); quadTo(13.4f, 9.3f, 20f, 11f)
                quadTo(13.4f, 12.7f, 12f, 19.5f)
                quadTo(10.6f, 12.7f, 4f, 11f)
                quadTo(10.6f, 9.3f, 12f, 2.5f); close()
            }
            c.drawPath(big, stroke)
            val small = Path().apply {
                moveTo(19f, 3f); quadTo(19.6f, 5.4f, 22f, 6f)
                quadTo(19.6f, 6.6f, 19f, 9f)
                quadTo(18.4f, 6.6f, 16f, 6f)
                quadTo(18.4f, 5.4f, 19f, 3f); close()
            }
            c.drawPath(small, fill)
        }

        /** 笑脸 + 左上小星：emoji 表情。 */
        private fun drawEmoji(c: Canvas) {
            c.drawCircle(12f, 13f, 8.3f, stroke)
            c.drawCircle(9.2f, 11f, 1f, fill)
            c.drawCircle(14.8f, 11f, 1f, fill)
            val smile = Path().apply {
                moveTo(8f, 15f); quadTo(12f, 19.2f, 16f, 15f)
            }
            c.drawPath(smile, stroke)
            c.drawCircle(4.6f, 5f, 0.9f, fill)
            c.drawCircle(19.4f, 5.2f, 0.8f, fill)
        }

        /** 「繁」字，用文字画笔居中绘制。 */
        private fun drawTrad(c: Canvas) {
            val p = Paint(text).apply { textSize = 14f }
            val w = p.measureText("繁")
            c.drawText("繁", 12f - w / 2f, 17f, p)
        }

        /** ∧ 收起面板。 */
        private fun drawChevronUp(c: Canvas) {
            val p = Paint(stroke).apply { strokeWidth = 2f }
            c.drawLine(6f, 15f, 12f, 9f, p)
            c.drawLine(12f, 9f, 18f, 15f, p)
        }

        override fun setAlpha(alpha: Int) {
            stroke.alpha = alpha
            fill.alpha = alpha
            text.alpha = alpha
            invalidateSelf()
        }

        override fun setColorFilter(colorFilter: ColorFilter?) {
            stroke.colorFilter = colorFilter
            fill.colorFilter = colorFilter
            text.colorFilter = colorFilter
            invalidateSelf()
        }

        @Suppress("OVERRIDE_DEPRECATION")
        override fun getOpacity(): Int = PixelFormat.TRANSLUCENT
    }
}
