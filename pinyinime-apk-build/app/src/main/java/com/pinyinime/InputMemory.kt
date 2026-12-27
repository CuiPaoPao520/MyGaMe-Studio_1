package com.pinyinime

import android.content.Context
import kotlin.collections.ArrayList
import kotlin.collections.HashMap
import kotlin.collections.HashSet

/**
 * InputMemory.kt — 阶段二十三：输入记忆 / 自身词库扩充 / 自适应输入体验。
 *
 * 与阶段八 UserLexicon（只记「词 → 选词次数」）不同，本模块记录三件更有用的事：
 *  1. **拼音维度习惯**：`p|<拼音>|<词> → 次数`，知道"这个拼音下你常打哪个词"；
 *     词库里没有、但你原样上屏/从剪贴板/语音上屏过的短语也会进来，
 *     下次打同样拼音时由 adapt() 追加为候选 —— **自身词库不断扩充**。
 *  2. **上下文接龙**：`b|<上一个词>|<词> → 次数`，刚上屏"你好"再打 "ya"，
 *     "呀"会被稳定提权，这就是自适应输入体验。
 *  3. **最近学习词目录**：recent 供剪贴板页第二行横排「输入记忆」目录展示与
 *     逐条 forget()（与剪贴板精准删除一致，不做一刀切清空）。
 *
 * 设计边界（重要）：
 *  - 只在会话层做「lookup 之后的稳定提权 + 尾部追加」，**不改 Lexicon.lookup
 *    的 ③ 合并规则、不改切分、不改百万分片词库文件**；
 *  - 全部内存小表 + SharedPreferences.apply() 异步落盘，按键路径 O(候选数)；
 *  - 学习词频上限 MAX_LEARNED_FREQ=90000，恒低于基线最小词频 92279，
 *    「你好/测试」等高频候选的既有排序不被挤掉；
 *  - 稳定排序：有权重的词按分数降序（同分按原索引），零权重词保持原相对顺序，
 *    语义与阶段八 boostByUserFreq 一致，不外推任何新排序规则。
 *
 * 纯平台 API，零第三方库。【沙盒不可验证：所有 Android 相关，需本地 Android Studio 验证】
 */
class InputMemory(context: Context) {

    companion object {
        const val PREFS = "pinyinime_input_memory"
        private const val P_PREFIX = "p|"
        private const val B_PREFIX = "b|"
        private const val KEY_RECENT = "__recent__"
        private const val KEY_SEQ = "__seq__"
        private const val GAIN_PY = 1
        private const val GAIN_BI = 1
        private const val MAX_SCORE = 999
        private const val MAX_ENTRIES = 2000
        private const val MAX_RECENT = 24
        private const val MAX_WORD_CHARS = 24
        private const val MAX_LEARNED_PER_PINYIN = 32
        /** 学习词追加候选时的词频上限，恒低于基线最小词频 92279。 */
        private const val MAX_LEARNED_FREQ = 90000
        /** adapt 权重：拼音习惯 3 分/次，上下文接龙 2 分/次（接龙略轻）。 */
        private const val W_PY = 3
        private const val W_BI = 2
    }

    private val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
    private val py = HashMap<String, Int>()
    private val bi = HashMap<String, Int>()
    private val recent = ArrayList<String>()
    private var lastWord = ""
    private var seq = 0

    init {
        for ((key, value) in prefs.all) {
            if (value !is Int) continue
            when {
                key.startsWith(P_PREFIX) && value > 0 -> py[key] = value
                key.startsWith(B_PREFIX) && value > 0 -> bi[key] = value
                key == KEY_SEQ -> seq = value
            }
        }
        val saved = prefs.getString(KEY_RECENT, "") ?: ""
        if (saved.isNotEmpty()) {
            for (w in saved.split("\t")) if (w.isNotEmpty() && w !in recent) recent.add(w)
        }
    }

    /** 内存中的学习条目总数（诊断/自检用）。 */
    fun size(): Int = py.size + bi.size

    /** 最近学习词目录（最近在前），供横排「输入记忆」展示。 */
    fun recentWords(limit: Int = MAX_RECENT): List<String> =
        if (limit <= 0) emptyList() else recent.take(limit)

    private fun pyKey(pinyin: String, word: String) = "$P_PREFIX$pinyin|$word"
    private fun biKey(prev: String, word: String) = "$B_PREFIX$prev|$word"

    /** 归一：去掉 tab/换行（recent 用 '\t' 分隔），并限制长度避免长文本入表。 */
    private fun norm(word: String): String {
        val clean = word.replace('\t', ' ').replace('\n', ' ').replace('\r', ' ').trim()
        return if (clean.length > MAX_WORD_CHARS) clean.substring(0, MAX_WORD_CHARS) else clean
    }

    /**
     * 上屏后调用：记录拼音习惯 + 上下文接龙 + 最近词目录。
     * pinyin 为空表示「非拼音上屏」（剪贴板/语音/文字整理/英文），
     * 此时仍更新接龙与最近词，让后续自适应生效，但不记拼音维度。
     */
    fun record(word: String, pinyin: String = "") {
        val w = norm(word)
        if (w.isEmpty()) return
        val editor = prefs.edit()
        if (pinyin.isNotEmpty()) {
            val k = pyKey(pinyin, w)
            val v = minOf(MAX_SCORE, (py[k] ?: 0) + GAIN_PY)
            py[k] = v
            editor.putInt(k, v)
        }
        if (lastWord.isNotEmpty() && lastWord != w) {
            val k = biKey(lastWord, w)
            val v = minOf(MAX_SCORE, (bi[k] ?: 0) + GAIN_BI)
            bi[k] = v
            editor.putInt(k, v)
        }
        lastWord = w
        recent.remove(w)
        recent.add(0, w)
        while (recent.size > MAX_RECENT) recent.removeAt(recent.size - 1)
        seq++
        editor.putString(KEY_RECENT, recent.joinToString("\t"))
        editor.putInt(KEY_SEQ, seq)
        editor.apply()                              // 异步落盘，不卡 UI 线程
        if (py.size + bi.size > MAX_ENTRIES) trim()
    }

    /** 超限保护：淘汰频率最低的一批条目（小表同步做，量级 2000，毫秒内）。 */
    private fun trim() {
        val victimPy = py.entries.sortedWith(compareBy<Map.Entry<String, Int>>({ it.value }, { it.key }))
            .take(MAX_ENTRIES / 5).map { it.key }
        val victimBi = bi.entries.sortedWith(compareBy<Map.Entry<String, Int>>({ it.value }, { it.key }))
            .take(MAX_ENTRIES / 10).map { it.key }
        val editor = prefs.edit()
        for (k in victimPy) { py.remove(k); editor.remove(k) }
        for (k in victimBi) { bi.remove(k); editor.remove(k) }
        editor.apply()
    }

    /** 该拼音下用户学过的词（次数降序、词字典序稳定），含词库没有的自造词。 */
    fun learned(pinyin: String): List<Pair<String, Int>> {
        if (pinyin.isEmpty()) return emptyList()
        val prefix = "$P_PREFIX$pinyin|"
        val found = ArrayList<Pair<String, Int>>()
        for ((k, v) in py) {
            if (k.startsWith(prefix)) found.add(k.substring(prefix.length) to v)
        }
        found.sortWith(compareBy<Pair<String, Int>>({ -it.second }, { it.first }))
        return if (found.size > MAX_LEARNED_PER_PINYIN) found.take(MAX_LEARNED_PER_PINYIN) else found
    }

    /** 逐条遗忘某个词（与剪贴板精准删除一致），不波及其它记忆。 */
    fun forget(word: String) {
        val w = norm(word)
        if (w.isEmpty()) return
        val editor = prefs.edit()
        val pyVictims = py.keys.filter { it.endsWith("|$w") }
        for (k in pyVictims) { py.remove(k); editor.remove(k) }
        val biVictims = bi.keys.filter {
            it.startsWith("$B_PREFIX$w|") || it.endsWith("|$w")
        }
        for (k in biVictims) { bi.remove(k); editor.remove(k) }
        recent.remove(w)
        editor.putString(KEY_RECENT, recent.joinToString("\t"))
        editor.apply()
    }

    /** 清空全部输入记忆（设置页显式入口）。 */
    fun clear() {
        py.clear(); bi.clear(); recent.clear(); lastWord = ""
        prefs.edit().clear().apply()
    }

    /**
     * 会话层自适应（lookup 与 ③ 合并规则**之后**调用）：
     * 1) 把该拼音下学过、但本次候选里没有的词以低频追加到尾部 —— 自身词库扩充；
     * 2) 有拼音习惯分 / 上下文接龙分的词做**稳定提权**（同分保持原索引），
     *    零权重词保持 ③ 合并规则给出的原相对顺序。
     */
    fun adapt(buffer: String, entries: List<Entry>): List<Entry> {
        if (buffer.isEmpty()) return entries
        val result = ArrayList<Entry>(entries)
        val seen = HashSet<String>()
        for (e in entries) seen.add(e.word)
        // 1) 追加学习词（不改原有候选顺序，追加词频恒低于基线高频）
        for ((word, count) in learned(buffer)) {
            if (seen.add(word)) {
                val freq = (50 + count * 8).coerceAtMost(MAX_LEARNED_FREQ)
                result.add(Entry(buffer, word, freq))
            }
        }
        // 2) 稳定提权：分数 = 拼音习惯 * 3 + 上下文接龙 * 2
        val scored = ArrayList<Pair<Int, Int>>()       // (score, 原索引)
        for (i in result.indices) {
            val w = result[i].word
            val s = (py[pyKey(buffer, w)] ?: 0) * W_PY +
                    (bi[biKey(lastWord, w)] ?: 0) * W_BI
            if (s > 0) scored.add(s to i)
        }
        if (scored.isEmpty()) return result
        // 同分按原索引，保证稳定；零权重词整体留在后段且相对顺序不变
        scored.sortWith(compareBy<Pair<Int, Int>>({ -it.first }, { it.second }))
        val head = ArrayList<Entry>(scored.size)
        for ((_, idx) in scored) head.add(result[idx])
        val headIdx = HashSet(scored.map { it.second })
        for (i in result.indices) if (i !in headIdx) head.add(result[i])
        return head
    }
}
