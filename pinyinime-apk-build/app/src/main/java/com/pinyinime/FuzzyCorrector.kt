package com.pinyinime

import kotlin.math.min

/**
 * FuzzyCorrector.kt — 翻译自桌面 core/fuzzy.py：拼写错误自动纠正。
 *
 * 即使用户拼错（错按相邻键、漏字母、相邻字母颠倒、平翘舌/前后鼻音混淆），
 * 也要预测出「本来想打的字」：cesi→测试、nihaoo→你好、zongguo→中国。
 *
 * 三类编辑距离 1 的变体：
 *  1. 音节级模糊音（zh<->z、ch<->c、sh<->s、ing<->in、eng<->en、
 *     ang<->an、l<->n、f<->h、r<->l），替换后必须仍是合法音节；
 *  2. 字符级删除一个字母 / 相邻两字母交换；
 *  3. QWERTY 邻键替换：把某字母换成键盘上相邻的字母（真实误触场景）。
 *
 * 每个变体走 PinyinSplitter.split + Lexicon.lookup 取前若干候选，
 * 按「变体代价（模糊音 0.8 / 编辑 1.0）、-候选词频」排序，同 word 去重；
 * 产出 Entry.freq 钳制到 [50, 80000]（低于基线最小 92279），
 * 保证在 ③ 合并规则与用户词频提权下都不会挤掉精确候选。
 *
 * 由 ImeSession.refreshCandidates() **仅在精确候选不足时**追加，
 * 不改会话方法签名、不改 lookup 合并规则、不改 Composer。
 * 纯 Kotlin，无 Android 依赖。【沙盒不可验证，需本地 Android Studio 验证】
 */
object FuzzyCorrector {

    private val FUZZY_PAIRS = arrayOf(
        "zh" to "z", "ch" to "c", "sh" to "s",
        "ing" to "in", "eng" to "en", "ang" to "an",
        "l" to "n", "f" to "h", "r" to "l"
    )

    /** QWERTY 键盘物理邻接（小写），用于「错按旁边一个键」的纠正。 */
    private val NEIGHBORS = mapOf(
        'q' to "wa", 'w' to "qes", 'e' to "wrd", 'r' to "etf", 't' to "ryg",
        'y' to "tuh", 'u' to "yij", 'i' to "uok", 'o' to "ipl", 'p' to "ol",
        'a' to "qwsz", 's' to "awedxz", 'd' to "serfcx", 'f' to "drtgvc",
        'g' to "ftyhbv", 'h' to "gyujnb", 'j' to "huikmn", 'k' to "jiolm",
        'l' to "kop", 'z' to "asx", 'x' to "zsdc", 'c' to "xdfv",
        'v' to "cfgb", 'b' to "vghn", 'n' to "bhjm", 'm' to "njk"
    )

    private const val FUZZY_COST = 0.8
    private const val EDIT_COST = 1.0
    private const val MAX_VARIANTS = 48
    private const val HITS_PER_VARIANT = 3
    private const val DEFAULT_LIMIT = 8
    private const val FREQ_CAP = 80000

    private data class Variant(val letters: String, val cost: Double)
    private data class Scored(val cost: Double, val freq: Int, val entry: Entry)

    /** 音节级模糊音方案：替换每个音节的某段，结果必须仍是合法音节。 */
    private fun fuzzyPlans(plans: List<PinyinSplitter.SplitPlan>): List<PinyinSplitter.SplitPlan> {
        val out = ArrayList<PinyinSplitter.SplitPlan>()
        val seen = HashSet<String>()
        val pairs = ArrayList<Pair<String, String>>()
        for ((a, b) in FUZZY_PAIRS) {
            pairs.add(a to b)
            pairs.add(b to a)
        }
        for (plan in plans) {
            if (plan.indexKind != "pinyin") continue
            val syls = plan.syllables.toList()
            for (i in syls.indices) {
                for ((a, b) in pairs) {
                    if (!syls[i].contains(a)) continue
                    val ns = syls[i].replaceFirst(a, b)
                    if (ns == syls[i] || !PinyinSplitter.SYLLABLES.contains(ns)) continue
                    val cand = syls.toMutableList().also { it[i] = ns }
                    val key = cand.joinToString("/")
                    if (seen.add(key)) {
                        out.add(PinyinSplitter.SplitPlan(
                            cand, false, plan.lastIsPrefix, "pinyin"
                        ))
                    }
                }
            }
        }
        return out
    }

    /** 字符级编辑距离 1：删除、相邻交换、QWERTY 邻键替换。 */
    private fun editVariants(letters: String): List<Variant> {
        val out = ArrayList<Variant>()
        val seen = HashSet<String>()
        fun add(s: String, cost: Double) {
            if (s.isNotEmpty() && s != letters && seen.add(s)
                && out.size < MAX_VARIANTS) out.add(Variant(s, cost))
        }
        for (i in letters.indices) {
            add(letters.substring(0, i) + letters.substring(i + 1), EDIT_COST)
        }
        for (i in 0 until letters.length - 1) {
            if (letters[i] != letters[i + 1]) {
                add(letters.substring(0, i) + letters[i + 1] + letters[i]
                        + letters.substring(i + 2), EDIT_COST)
            }
        }
        for (i in letters.indices) {
            for (nb in NEIGHBORS[letters[i]].orEmpty()) {
                add(letters.substring(0, i) + nb + letters.substring(i + 1), EDIT_COST)
            }
        }
        return out
    }

    /**
     * 返回纠错候选（降权、去重、按代价与词频排序），由调用方追加在精确候选之后。
     * 只在精确候选不足时调用，见 ImeSession.refreshCandidates()。
     */
    fun correct(
        lex: Lexicon,
        splitter: PinyinSplitter,
        plans: List<PinyinSplitter.SplitPlan>,
        buffer: String,
        limit: Int = DEFAULT_LIMIT
    ): List<Entry> {
        if (buffer.isEmpty() || buffer.length > 20) return emptyList()
        val variants = ArrayList<Pair<List<PinyinSplitter.SplitPlan>, Double>>()
        val fp = fuzzyPlans(plans)
        if (fp.isNotEmpty()) variants.add(fp to FUZZY_COST)
        for (v in editVariants(buffer)) {
            val vp = splitter.split(v.letters)
            if (vp.isNotEmpty()) variants.add(vp to v.cost)
        }

        val scored = ArrayList<Scored>()
        val exactBest = HashMap<String, Double>()
        for ((vp, cost) in variants) {
            for (e in lex.lookup(vp, HITS_PER_VARIANT * 3).take(HITS_PER_VARIANT)) {
                val old = exactBest[e.word]
                if (old != null && old <= cost) continue
                exactBest[e.word] = cost
                scored.add(Scored(cost, e.freq, e))
            }
        }
        scored.sortWith(compareBy<Scored>({ it.cost }, { -it.freq }))

        val result = ArrayList<Entry>()
        val seenWords = HashSet<String>()
        for (s in scored) {
            if (result.size >= limit || !seenWords.add(s.entry.word)) continue
            val freq = (((s.freq * 0.6).toInt() - (s.cost * 500).toInt())
                .coerceAtLeast(50)).coerceAtMost(FREQ_CAP)
            result.add(Entry(s.entry.pinyin, s.entry.word, min(freq, FREQ_CAP)))
        }
        return result
    }
}
