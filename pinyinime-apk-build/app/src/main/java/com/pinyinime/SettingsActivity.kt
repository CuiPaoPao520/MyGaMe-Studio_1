package com.pinyinime

import android.app.Activity
import android.os.Bundle
import android.widget.Button
import android.widget.CheckBox
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast

/**
 * SettingsActivity.kt — IME 设置界面（method.xml 的 android:settingsActivity 指向此处）。
 *
 * 极简纯 View 实现：候选数量、字号两个输入项 + 三个体验开关 + 保存按钮，
 * 写入 SharedPreferences("pinyinime_prefs")；ImeService 在 onStartInputView /
 * onCreateCandidatesView 时读取并热更新（applyConfig 注入键盘反馈）。
 *
 * 阶段二十三新增：输入记忆开关 + 「清空输入记忆」显式入口，
 * 与剪贴板页目录卡片的「× 单条删除/遗忘」形成两级删除粒度。
 *
 * 阶段十四新增：
 *  - 按键音：走 AudioManager 系统标准音效，不引资源文件，默认关（对齐微信）；
 *  - 按键振动：performHapticFeedback 跟随系统触觉总开关，默认开；
 *  - 中文态双击空格出句号：300ms 内双击把空格换成「。」，默认开。
 *
 * 不做主题、不做符号/数字页。【沙盒不可验证，需本地 Android Studio 验证】
 */
class SettingsActivity : Activity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val prefs = getSharedPreferences(ImeService.PREFS, MODE_PRIVATE)

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(24, 24, 24, 24)
        }

        val title = TextView(this).apply {
            text = "小崔输入法 · 设置"
            textSize = 18f
            setTypeface(android.graphics.Typeface.create("sans-serif-medium",
                android.graphics.Typeface.NORMAL))
        }
        val hint = TextView(this).apply {
            text = "保存后切换一次输入法即可生效"
            textSize = 12f
            setTextColor(android.graphics.Color.parseColor("#8A8F98"))
        }

        val pageSizeLabel = TextView(this).apply { text = "候选数量（1-9）" }
        val pageSizeInput = EditText(this).apply {
            setText(prefs.getInt(ImeService.KEY_PAGE_SIZE, 5).toString())
            inputType = android.text.InputType.TYPE_CLASS_NUMBER
        }
        val fontSizeLabel = TextView(this).apply { text = "字号（8-48）" }
        val fontSizeInput = EditText(this).apply {
            setText(prefs.getFloat(ImeService.KEY_FONT_SIZE, 14f).toString())
            inputType = android.text.InputType.TYPE_CLASS_NUMBER or
                    android.text.InputType.TYPE_NUMBER_FLAG_DECIMAL
        }

        val soundBox = CheckBox(this).apply {
            text = "按键音（跟随系统音量）"
            isChecked = prefs.getBoolean(ImeService.KEY_KEY_SOUND, false)
        }
        val hapticBox = CheckBox(this).apply {
            text = "按键振动（跟随系统触觉开关）"
            isChecked = prefs.getBoolean(ImeService.KEY_KEY_HAPTIC, true)
        }
        val periodBox = CheckBox(this).apply {
            text = "中文态双击空格出句号「。」"
            isChecked = prefs.getBoolean(ImeService.KEY_DOUBLE_SPACE_PERIOD, true)
        }
        val upperFaceBox = CheckBox(this).apply {
            text = "大写字母键面（截图风格，关闭则显示小写）"
            isChecked = prefs.getBoolean(ImeService.KEY_KEY_FACE_UPPER, true)
        }

        val traditionalBox = CheckBox(this).apply {
            text = "繁体输出（工具栏「繁」也可切换）"
            isChecked = prefs.getBoolean(ImeService.KEY_TRADITIONAL_MODE, false)
        }

        val memoryBox = CheckBox(this).apply {
            text = "输入记忆（越用越准、自造词扩充、上下文接龙）"
            isChecked = prefs.getBoolean(ImeService.KEY_INPUT_MEMORY, true)
        }
        // 阶段二十三：显式清空全部输入记忆（与剪贴板「× 单条删除」区分）
        val clearMemoryButton = Button(this).apply { text = "清空输入记忆" }
        clearMemoryButton.setOnClickListener {
            InputMemory(this).clear()
            Toast.makeText(this, "输入记忆已清空", Toast.LENGTH_SHORT).show()
        }

        val saveButton = Button(this).apply { text = "保存" }

        saveButton.setOnClickListener {
            val pageSize = pageSizeInput.text.toString().toIntOrNull()
            val fontSize = fontSizeInput.text.toString().toFloatOrNull()
            if (pageSize == null || pageSize !in 1..9 || fontSize == null || fontSize !in 8f..48f) {
                Toast.makeText(this, "候选数 1-9，字号 8-48", Toast.LENGTH_SHORT).show()
                return@setOnClickListener
            }
            prefs.edit()
                .putInt(ImeService.KEY_PAGE_SIZE, pageSize)
                .putFloat(ImeService.KEY_FONT_SIZE, fontSize)
                .putBoolean(ImeService.KEY_KEY_SOUND, soundBox.isChecked)
                .putBoolean(ImeService.KEY_KEY_HAPTIC, hapticBox.isChecked)
                .putBoolean(ImeService.KEY_DOUBLE_SPACE_PERIOD, periodBox.isChecked)
                .putBoolean(ImeService.KEY_KEY_FACE_UPPER, upperFaceBox.isChecked)
                .putBoolean(ImeService.KEY_TRADITIONAL_MODE, traditionalBox.isChecked)
                .putBoolean(ImeService.KEY_INPUT_MEMORY, memoryBox.isChecked)
                .apply()
            Toast.makeText(this, "已保存，切换一次输入法即可生效", Toast.LENGTH_SHORT).show()
            finish()
        }

        root.addView(title)
        root.addView(hint)
        root.addView(pageSizeLabel)
        root.addView(pageSizeInput)
        root.addView(fontSizeLabel)
        root.addView(fontSizeInput)
        root.addView(soundBox)
        root.addView(hapticBox)
        root.addView(periodBox)
        root.addView(upperFaceBox)
        root.addView(traditionalBox)
        root.addView(memoryBox)
        root.addView(clearMemoryButton)
        root.addView(saveButton)
        setContentView(root)
    }
}
