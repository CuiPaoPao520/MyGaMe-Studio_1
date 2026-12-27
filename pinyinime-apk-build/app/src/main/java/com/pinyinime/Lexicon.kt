package com.pinyinime

import android.content.Context
import java.io.BufferedReader
import java.io.InputStreamReader
import kotlin.collections.ArrayList
import kotlin.collections.HashMap
import kotlin.collections.LinkedHashMap

/**
 * Lexicon.kt — 翻译自桌面 core/lexicon.py。
 *
 * 词库格式与桌面完全一致："拼音 词 词频"，拼音用 '/' 分隔音节
 * （如 `ni/hao 你好 10000`），'#' 注释行忽略；简拼键由音节首字母自动派生
 * （ni/hao → n/h）。assets/lexicon.txt 直接复制自桌面 data/lexicon.txt。
 *
 * 【约束 3 · 加载时机】本类只负责解析与索引，不自己决定何时加载；
 * 由 ImeService 在首次 onStartInputView 用后台线程调用 load()，
 * 加载完成前走降级（无候选但不崩溃）。
 * 【约束 4 / 阶段十】12 万条规模下仍同步查表：前缀扫描收集全部命中后
 * 按词频排序、取 MAX_HITS_PER_PLAN=240 条，成本上界为
 * O(log n + 命中数·log 命中数 + 240)，且**保证不漏高频词**。
 * 旧版按字典序截断会漏掉字典序靠后的高频词（阶段十已修）。
 * 词库继续扩到更大规模时，仍需把 split/lookup 移到后台，
 * UI 线程只做 render（见 ImeService 约束 4 注释）。
 */

/** 词条：与桌面 core.lexicon.Entry 一一对应。 */
data class Entry(val pinyin: String, val word: String, val freq: Int) {
    /** 派生简拼键，如 ni/hao → "n/h"。 */
    val initials: String
        get() = pinyin.split("/").filter { it.isNotEmpty() }
            .joinToString("/") { it[0].toString() }
}

class Lexicon(private val entries: List<Entry>) {

    private val pinyinIndex: MutableMap<String, MutableList<Entry>> = HashMap()
    private val initialsIndex: MutableMap<String, MutableList<Entry>> = HashMap()
    /** 有序键表，配合二分做前缀范围扫描。 */
    private val sortedKeys: Map<String, List<String>>

    val size: Int get() = entries.size
    val allEntries: List<Entry> get() = entries.toList()

    init {
        for (e in entries) {
            pinyinIndex.getOrPut(e.pinyin) { ArrayList() }.add(e)
            initialsIndex.getOrPut(e.initials) { ArrayList() }.add(e)
        }
        sortedKeys = LinkedHashMap<String, List<String>>().apply {
            put("pinyin", pinyinIndex.keys.sorted())
            put("initials", initialsIndex.keys.sorted())
        }
    }

    companion object {
        /** 阶段八：单方案命中上限，给 8 万词库下 UI 线程同步查表设成本上界。 */
        private const val MAX_HITS_PER_PLAN = 240

        /** 从 assets 读 '拼音 词 词频' 文本；忽略空行与 '#' 注释行。 */
        fun load(context: Context, assetPath: String = "lexicon.txt"): Lexicon {
            val entries = ArrayList<Entry>()
            val reader = BufferedReader(
                InputStreamReader(context.assets.open(assetPath), Charsets.UTF_8)
            )
            reader.use { r ->
                while (true) {
                    val raw = r.readLine() ?: break
                    val line = raw.trim()
                    if (line.isEmpty() || line.startsWith("#")) continue
                    val parts = line.split(Regex("\\s+"))
                    if (parts.size != 3) continue
                    val freq = parts[2].toIntOrNull() ?: continue
                    // 阶段十：单行损坏不应拖垮整个词库，跳过非法行继续加载
                    if (freq < 0 || parts[0].isEmpty() || parts[1].isEmpty()) continue
                    if (parts[0].split("/").any { it.isEmpty() }) continue
                    entries.add(Entry(parts[0], parts[1], freq))
                }
            }
            return Lexicon(entries)
        }
    }

    /**
     * 精确拼音串命中的词条（freq 降序、word 字典序稳定），供 Composer 组句 DP 使用。
     * 与 matchPlan 的前缀匹配不同：key 必须完全相等，不做前缀扩展。
     * 只读查询，不改变 lookup 的既有合并规则。
     */
    fun exactMatches(pinyin: String): List<Entry> {
        val hits = ArrayList(pinyinIndex[pinyin] ?: return emptyList())
        hits.sortWith(compareBy<Entry>({ -it.freq }, { it.word }))
        return hits
    }

    /**
     * ③ 合并规则（与桌面 core.lexicon.lookup 的 docstring 完全一致）：
     * 1. 方案优先：plans 中靠前的方案整体先于靠后的方案；
     * 2. 同方案内：命中词条按 freq 降序（freq 相同按 word 字典序保证稳定）；
     * 3. 跨方案按 plan 顺序拼接：依次把每个方案的命中列表拼到结果尾部，
     *    同一 word 去重并保留首次出现（即方案优先）。
     * limit 仅截断最终列表，不改变上述顺序。
     */
    fun lookup(plans: List<PinyinSplitter.SplitPlan>, limit: Int? = null): List<Entry> {
        val result = ArrayList<Entry>()
        val seen = HashSet<String>()
        for (plan in plans) {
            for (e in matchPlan(plan)) {
                if (seen.add(e.word)) result.add(e)
            }
        }
        return if (limit == null) result else result.subList(0, minOf(limit, result.size))
    }

    /** 单方案命中：统一前缀匹配，结果按 freq 降序、word 字典序稳定排序。 */
    private fun matchPlan(plan: PinyinSplitter.SplitPlan): List<Entry> {
        val index = if (plan.indexKind == "pinyin") pinyinIndex else initialsIndex
        val keys = sortedKeys[plan.indexKind] ?: return emptyList()
        val prefix = plan.key()
        val hits = ArrayList<Entry>()
        var k = lowerBound(keys, prefix)
        while (k < keys.size) {
            val key = keys[k]
            if (!key.startsWith(prefix)) break
            // lastIsPrefix=false 时要求音节边界（完全相等或下一字符是 '/'）；
            // true 时允许末段内部前缀，如 ni/h → ni/hao、n → ni/hao
            if (!plan.lastIsPrefix && !(key == prefix || key.startsWith("$prefix/"))) {
                k++
                continue
            }
            index[key]?.let { hits.addAll(it) }
            k++
        }
        // 【阶段十 · 质量修复】旧实现按 sortedKeys 字典序扫到 240 条就 break，
        // 字典序靠后的高频词会被永久漏掉（如宽前缀 "a" 下 "ai/..." 之后的高频词），
        // 直接表现为「明明词库里有却打不出来」。改为收集全部命中、按词频降序
        // 取 topN：候选质量由 freq 决定，与字典序无关。12 万词库下最宽前缀
        // 命中量为千级，一次排序约 1-3ms，仍在 UI 线程同步查表预算内；
        // 词库若继续扩到 10 万以上高频宽前缀，需按类注释把 lookup 移后台。
        hits.sortWith(compareBy<Entry>({ -it.freq }, { it.word }))
        return if (hits.size > MAX_HITS_PER_PLAN) hits.take(MAX_HITS_PER_PLAN) else hits
    }

    /** 等价 bisect_left：第一个 >= target 的下标。 */
    private fun lowerBound(keys: List<String>, target: String): Int {
        var lo = 0
        var hi = keys.size
        while (lo < hi) {
            val mid = (lo + hi) ushr 1
            if (keys[mid] < target) lo = mid + 1 else hi = mid
        }
        return lo
    }
}
