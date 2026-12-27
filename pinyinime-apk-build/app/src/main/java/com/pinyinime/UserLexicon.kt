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
 * 【阶段十 · 性能修复】旧版 snapshot() 每次按键都读 prefs.all 并新建
 * HashMap（refreshCandidates 每键一次），属于无谓的主线程开销。改为
 * 构造时一次性载入内存 cache，record() 同步更新内存 + apply() 异步落盘，
 * snapshot() 直接返回内存 Map（约定只读，会话层仅用于 boostByUserFreq）。
 * 数据极小（用户实际选过的词量级），不需要三级缓存或后台线程。
 * 纯平台 API，零第三方库。【沙盒不可验证，需本地 Android Studio 验证】
 */
class UserLexicon(context: Context) {

    companion object {
        const val PREFS = "pinyinime_user_lexicon"
        private const val GAIN = 8              // 每次选词累加
        private const val MAX_FREQ = 999        // 单一词累计上限，避免无限膨胀
    }

    private val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    /** 内存快照：构造时载入一次，之后与磁盘保持同步。 */
    private val cache = HashMap<String, Int>()

    init {
        for ((key, value) in prefs.all) {
            if (key.isEmpty() || value !is Int || value <= 0) continue
            cache[key] = value
        }
    }

    /** 全部用户词频的只读快照（约定调用方不修改返回值）。O(1)。 */
    fun snapshot(): Map<String, Int> = cache

    /** 选词上屏后调用：同词累加、钳制上限、内存即时生效 + 异步落盘。 */
    fun record(word: String) {
        if (word.isEmpty()) return
        val cur = cache[word] ?: 0
        val next = minOf(MAX_FREQ, cur + GAIN)
        cache[word] = next
        prefs.edit().putInt(word, next).apply()
    }

    /** 清空用户词频（供设置页/后续扩展调用）。 */
    fun clear() {
        cache.clear()
        prefs.edit().clear().apply()
    }

    /** 已学习的词条数，供引导页/诊断展示。 */
    fun size(): Int = cache.size
}
