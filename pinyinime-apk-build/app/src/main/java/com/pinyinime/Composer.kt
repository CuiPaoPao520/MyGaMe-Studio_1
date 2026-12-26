package com.pinyinime

import kotlin.math.log10

/**
 * Composer.kt — 翻译自桌面 core/composer.py：拼音串组句 + 逐音节单字降级。
 *
 * 对标微信输入法的「智能组句」：打 `nihaoya` 这类词库没有整词条的长拼音串时，
 * 不应候选空白，而应给出：
 *  1. 组句：按词库把音节序列切成词序列，拼成候选（ni/hao + ya → "你好呀"）；
 *  2. 单字降级：每个音节给出最高频单字（"你" / "好" / "呀"），可逐字上屏。
 *
 * 不改 ImeSession 的方法签名，也不改 Lexicon.lookup 的 ③ 合并规则；
 * 组句候选由 ImeSession.refreshCandidates() 追加在 lookup 结果之后，
 * 所以「方案优先 / 词频降序」的原有候选永远排在组句候选前面。
 *
 * 算法与 core/composer.py 逐行对应：
 *  - 只处理全拼、完整切分（indexKind=="pinyin" 且 !lastIsPrefix）的方案；
 *  - Beam DP：状态 (pos, cost, words)，每段 1..4 音节，段内精确匹配
 *    (exactMatches，非前缀)，取 freq 最高的 3 个词扩展；
 *    cost = Σ(段惩罚 - log10(freq+1))，段惩罚让少分段/长词更优；
 *    每步保留代价最小的 BEAM_WIDTH 个状态；
 *  - 到达末尾的状态按 cost 升序产出组句候选；
 *  - 再追加每个音节的最高单字作为独立候选；
 *  - 合成 Entry(pinyin=整串, word=拼接词, freq=钳制的组合分)，按 word 去重。
 *
 * 纯 Kotlin，无 Android 依赖。【沙盒不可验证，需本地 Android Studio 验证】
 */
object Composer {

    private const val MAX_SEG = 4
    private const val MAX_HITS_PER_SEG = 3
    private const val BEAM_WIDTH = 8
    private const val MAX_RESULTS = 16
    private const val SEGMENT_PENALTY = 0.7
    private const val COMPOSE_FREQ_CAP = 90000

    /** Beam 状态：已覆盖到 pos 个音节、累计代价、已拼出的词序列。 */
    private data class State(val pos: Int, val cost: Double, val words: List<String>)

    fun compose(lex: Lexicon, plans: List<PinyinSplitter.SplitPlan>, limit: Int = MAX_RESULTS): List<Entry> {
        val result = ArrayList<Entry>()
        val seenWords = HashSet<String>()
        val seenPlans = HashSet<String>()

        fun add(pinyin: String, word: String, score: Double) {
            if (word.isEmpty() || !seenWords.add(word) || result.size >= limit) return
            val freq = (COMPOSE_FREQ_CAP - score * 10000).toInt().coerceIn(1, COMPOSE_FREQ_CAP)
            result.add(Entry(pinyin, word, freq))
        }

        for (plan in plans) {
            if (plan.indexKind != "pinyin" || plan.lastIsPrefix) continue
            val syl = plan.syllables
            if (syl.isEmpty() || !seenPlans.add(plan.key())) continue
            val fullKey = plan.key()

            var states = listOf(State(0, 0.0, emptyList()))
            val finals = ArrayList<Pair<Double, List<String>>>()
            var step = 0
            while (states.isNotEmpty() && step <= syl.size && result.size < limit) {
                step++
                val next = ArrayList<State>()
                for (st in states) {
                    if (st.pos == syl.size) {
                        finals.add(st.cost to st.words)
                        continue
                    }
                    for (j in (st.pos + 1)..minOf(st.pos + MAX_SEG, syl.size)) {
                        val key = syl.subList(st.pos, j).joinToString("/")
                        val hits = lex.exactMatches(key)
                        for (e in hits.take(MAX_HITS_PER_SEG)) {
                            val segCost = SEGMENT_PENALTY - log10(e.freq + 1.0)
                            next.add(State(j, st.cost + segCost, st.words + e.word))
                        }
                    }
                }
                next.sortBy { it.cost }
                val kept = next.take(BEAM_WIDTH)
                finals.addAll(kept.filter { it.pos == syl.size }.map { it.cost to it.words })
                states = kept.filter { it.pos != syl.size }
            }

            finals.sortBy { it.first }
            for ((cost, words) in finals) {
                if (result.size >= limit) break
                add(fullKey, words.joinToString(""), cost)
            }

            // 逐音节单字降级：每个音节给出最高频单字（"三个单独音"）
            for (s in syl) {
                if (result.size >= limit) break
                val best = lex.exactMatches(s).filter { it.word.length == 1 }.maxByOrNull { it.freq }
                if (best != null) {
                    add(s, best.word, SEGMENT_PENALTY - log10(best.freq + 1.0))
                }
            }
        }
        return result.take(limit)
    }
}
