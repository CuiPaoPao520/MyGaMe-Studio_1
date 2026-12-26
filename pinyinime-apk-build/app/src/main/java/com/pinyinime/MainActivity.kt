package com.pinyinime

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.provider.Settings
import android.view.inputmethod.InputMethodManager
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast

/**
 * MainActivity.kt — 启动引导页（桌面图标入口）。
 *
 * 解决「安装了，但切换输入法列表里没有」：Android 的「切换输入法」列表只列出
 * **已启用**的输入法，安装 ≠ 启用。本页用 InputMethodManager.enabledInputMethodList
 * 检测本 IME 是否已启用，并提供三个动作：
 *  1. 「去启用输入法」→ Settings.ACTION_INPUT_METHOD_SETTINGS（管理键盘里勾选）；
 *  2. 「切换输入法」→ showInputMethodPicker()（启用后可直接选中本 IME）；
 *  3. 「输入法设置」→ 本 IME 的 SettingsActivity（候选数/字号）。
 * onResume 会刷新状态文字，用户从系统设置返回时能立刻看到「已启用」。
 *
 * 纯 View，零第三方库。【沙盒不可验证，需本地 Android Studio 验证】
 */
class MainActivity : Activity() {

    private lateinit var statusText: TextView

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(36, 48, 36, 36)
        }

        val title = TextView(this).apply {
            text = getString(R.string.app_name)
            textSize = 24f
        }
        // 阶段七：引导页展示当前版本，方便确认真机装的是哪一版
        val versionText = TextView(this).apply {
            text = getString(R.string.version_label, readVersionName())
            textSize = 12f
            setPadding(0, 8, 0, 0)
        }
        statusText = TextView(this).apply {
            textSize = 16f
            setPadding(0, 24, 0, 32)
        }

        val enableButton = Button(this).apply {
            text = getString(R.string.action_enable_ime)
            setOnClickListener { openInputMethodSettings() }
        }
        val switchButton = Button(this).apply {
            text = getString(R.string.action_switch_ime)
            setOnClickListener { showPicker() }
        }
        val settingsButton = Button(this).apply {
            text = getString(R.string.action_ime_settings)
            setOnClickListener {
                startActivity(Intent(this@MainActivity, SettingsActivity::class.java))
            }
        }
        val hint = TextView(this).apply {
            text = getString(R.string.enable_hint)
            textSize = 13f
            setPadding(0, 32, 0, 0)
        }

        root.addView(title)
        root.addView(versionText)
        root.addView(statusText)
        root.addView(enableButton)
        root.addView(switchButton)
        root.addView(settingsButton)
        root.addView(hint)
        setContentView(root)
    }

    override fun onResume() {
        super.onResume()
        statusText.text = if (isImeEnabled())
            getString(R.string.status_enabled) else getString(R.string.status_disabled)
    }

    /** 从 PackageManager 读当前 versionName，避免版本号在代码里维护两份。 */
    @Suppress("DEPRECATION")
    private fun readVersionName(): String = try {
        packageManager.getPackageInfo(packageName, 0).versionName ?: "-"
    } catch (e: Exception) {
        "-"
    }

    /** 本 IME 是否已在系统「已启用的输入法」列表中。 */
    private fun isImeEnabled(): Boolean {
        val imm = getSystemService(Context.INPUT_METHOD_SERVICE) as InputMethodManager
        return imm.enabledInputMethodList.any { it.packageName == packageName }
    }

    /** 跳到系统「语言和输入法 / 管理键盘」页面去勾选启用。 */
    private fun openInputMethodSettings() {
        try {
            startActivity(Intent(Settings.ACTION_INPUT_METHOD_SETTINGS))
        } catch (e: Exception) {
            // 部分定制 ROM 不暴露该 Action，退化到系统设置首页
            try {
                startActivity(Intent(Settings.ACTION_SETTINGS))
            } catch (e2: Exception) {
                Toast.makeText(this, getString(R.string.open_settings_failed), Toast.LENGTH_SHORT).show()
            }
        }
    }

    /** 弹出系统输入法选择器；未启用时提示先启用。 */
    private fun showPicker() {
        if (!isImeEnabled()) {
            Toast.makeText(this, getString(R.string.enable_first), Toast.LENGTH_LONG).show()
            openInputMethodSettings()
            return
        }
        val imm = getSystemService(Context.INPUT_METHOD_SERVICE) as InputMethodManager
        imm.showInputMethodPicker()
    }
}
