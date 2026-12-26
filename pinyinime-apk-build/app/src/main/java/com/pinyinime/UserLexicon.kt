package com.pinyinime

import android.content.Context

/**
 * UserLexicon.kt — 阶段八：用户词频学习（对标微信输入法「越用越准」）。
 *
 * 用 SharedPreferences 持久化「词 → 选词次数」，与桌面
 * core/user_lexicon.py 的「选词记录 + 同词 freq 累加」思路一致，
 * 但 Android 端不存拼音串：只在会话层给已选过的词加权提权，
 * **不改词库文件、不改 Lexicon.lookup 的 ③ 合并规则、不改切分结果**。
 *
 * 数据极小（用户实际选过的词量级），snapshot() 在每次 refreshCandidates
 * 读取一次内存 Map；record() 用 apply() 异步落盘，不阻塞 UI 线程。
 * 纯平台 API，零第三方库。【沙盒不可验证，需本地 Android Studio 验证】
 */
class UserLexicon(context: Context) {

    companion object {
        const val PREFS = "pinyinime_user_lexicon"
        private const val GAIN = 8              // 每次选词累加
        private const val MAX_FREQ = 999        // 单一词累计上限，避免无限膨胀
    }

    private val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    /** 全部用户词频的只读快照；key 非法的历史数据一律跳过。 */
    fun snapshot(): Map<String, Int> {
        val out = HashMap<String, Int>()
        for ((key, value) in prefs.all) {
            if (key.isEmpty() || value !is Int) continue
            if (value > 0) out[key] = value
        }
        return out
    }

    /** 选词上屏后调用：同词累加、钳制上限、异步落盘。 */
    fun record(word: String) {
        if (word.isEmpty()) return
        val cur = prefs.getInt(word, 0)
        prefs.edit().putInt(word, minOf(MAX_FREQ, cur + GAIN)).apply()
    }

    /** 清空用户词频（供设置页/后续扩展调用）。 */
    fun clear() {
        prefs.edit().clear().apply()
    }
}
