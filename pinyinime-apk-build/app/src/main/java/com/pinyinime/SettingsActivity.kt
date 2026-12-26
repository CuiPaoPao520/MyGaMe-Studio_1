package com.pinyinime

import android.app.Activity
import android.os.Bundle
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast

/**
 * SettingsActivity.kt — IME 设置界面（method.xml 的 android:settingsActivity 指向此处）。
 *
 * 极简纯 View 实现：候选数量、字号两个输入项 + 保存按钮，写入
 * SharedPreferences("pinyinime_prefs")；ImeService 在 onStartInputView /
 * onCreateCandidatesView 时读取并热更新。不做主题、不做符号/数字页。
 * 【沙盒不可验证，需本地 Android Studio 验证】
 */
class SettingsActivity : Activity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val prefs = getSharedPreferences(ImeService.PREFS, MODE_PRIVATE)

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(24, 24, 24, 24)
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
                .apply()
            Toast.makeText(this, "已保存，切换一次输入法即可生效", Toast.LENGTH_SHORT).show()
            finish()
        }

        root.addView(pageSizeLabel)
        root.addView(pageSizeInput)
        root.addView(fontSizeLabel)
        root.addView(fontSizeInput)
        root.addView(saveButton)
        setContentView(root)
    }
}
