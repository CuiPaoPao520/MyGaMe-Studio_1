package com.pinyinime

import android.content.Context
import java.io.BufferedReader
import java.io.InputStreamReader
import kotlin.collections.ArrayList
import kotlin.collections.HashMap
import kotlin.collections.LinkedHashMap

/**
 * Lexicon.kt — 翻译自桌面 core/lexicon.py，阶段十九升级为**百万词库分片懒加载**。
 *
 * 词库格式与桌面完全一致："拼音 词 词频"，拼音用 '/' 分隔音节
 * （如 `ni/hao 你好 10000`），'#' 注释行忽略；简拼键由音节首字母自动派生
 * （ni/hao → n/h）。
 *
 * 【阶段十九 · 百万词库的运行时可行性】
 * 100 万条若像旧版那样在启动时一次性读进 HashMap，会产生数百万个
 * String/Entry 对象，IME 进程堆直接吃满、冷启卡顿甚至被系统杀掉。
 * 因此构建期脚本 tools/expand_lexicon_million.py 把词库按**拼音首字母**
 * 拆成 26 个分片 assets/lexicon/a.txt..z.txt + manifest.txt：
 *  - 启动时只读几十字节的 manifest，拿分片名与词条数，**不读任何词条**；
 *  - 全拼索引键与简拼索引键的首字母都等于词的首音节首字母，所以一个
 *    plan.key() 的首字母可唯一定位分片；
 *  - matchPlan / exactMatches 首次用到某分片才解析那一片（约 4 万条、
 *    1MB 文本），并把它的条目并入内存索引；
 *  - 常驻分片上限 MAX_RESIDENT_SHARDS=6，超出后清空重建，内存恒定在
 *    几十 MB 量级，不会随词库总规模增长。
 *
 * **对外接口完全不变**：load(context, assetPath)、size、allEntries、
 * exactMatches、lookup 的签名与 ③ 合并规则一字未改；
 * 若 assets 里没有分片目录，自动回退到旧的单文件全量加载（兼容降级）。
 *
 * 【约束 3 · 加载时机】本类只负责解析与索引，不自己决定何时加载；
 * 由 ImeService 在首次 onStartInputView 用后台线程调用 load()，
 * 加载完成前走降级（无候选但不崩溃）。
 * 【约束 4】分片内前缀扫描收集全部命中后按词频排序、取
 * MAX_HITS_PER_PLAN=240 条，成本上界 O(log n + 命中数·log 命中数 + 240)，
 * 且**保证不漏高频词**（阶段十修复）。单片规模远小于全库，同步查表预算安全。
 */

/** 词条：与桌面 core.lexicon.Entry 一一对应。 */
data class Entry(val pinyin: String, val word: String, val freq: Int) {
    /** 派生简拼键，如 ni/hao → "n/h"。 */
    val initials: String
        get() = pinyin.split("/").filter { it.isNotEmpty() }
            .joinToString("/") { it[0].toString() }
}

class Lexicon private constructor(
    private val shardContext: Context?,
    private val shardDir: String,
    private val shardCounts: LinkedHashMap<String, Int>,
    private val totalSize: Int,
    initialEntries: List<Entry> = emptyList()
) {

    private val pinyinIndex: MutableMap<String, MutableList<Entry>> = HashMap()
    private val initialsIndex: MutableMap<String, MutableList<Entry>> = HashMap()
    /** 有序键表，配合二分做前缀范围扫描；每次分片加载后重建。 */
    private var sortedKeys: Map<String, List<String>> = emptyMap()
    /** 已加载分片（插入序，用于常驻上限保护）。 */
    private val loadedShards = LinkedHashMap<String, Boolean>()
    /** 当前常驻的词条，供 allEntries / 兼容模式 size 使用。 */
    private val residentEntries = ArrayList<Entry>()

    val size: Int get() = if (shardContext != null) totalSize else residentEntries.size
    val allEntries: List<Entry> get() = residentEntries.toList()
    /** 当前常驻分片名（调试/自检用，不影响查表语义）。 */
    val residentShardNames: List<String> get() = loadedShards.keys.toList()
    /** manifest 登记的 26 个分片词条数（调试用）。 */
    val shardCountsView: Map<String, Int> get() = shardCounts.toMap()

    init {
        ingest(initialEntries)
        rebuildKeys()
    }

    /** 把一批词条并入两套索引；不改 ③ 合并规则。 */
    private fun ingest(entries: List<Entry>) {
        for (e in entries) {
            pinyinIndex.getOrPut(e.pinyin) { ArrayList() }.add(e)
            initialsIndex.getOrPut(e.initials) { ArrayList() }.add(e)
            residentEntries.add(e)
        }
    }

    private fun rebuildKeys() {
        sortedKeys = LinkedHashMap<String, List<String>>().apply {
            put("pinyin", pinyinIndex.keys.sorted())
            put("initials", initialsIndex.keys.sorted())
        }
    }

    /**
     * 阶段十九：按 prefix 首字母懒加载对应分片。
     * 只在首次命中该字母时解析一个 ~1MB 文本；常驻超过 6 片则清空重建，
     * 保证 IME 进程内存不随百万词库膨胀。
     */
    private fun ensureShard(prefix: String) {
        val ctx = shardContext ?: return                 // 兼容模式：全量已加载
        val c = prefix.firstOrNull()?.lowercaseChar() ?: return
        if (c !in 'a'..'z') return
        val name = c.toString()
        if (loadedShards.containsKey(name)) return
        if (loadedShards.size >= MAX_RESIDENT_SHARDS) {
            pinyinIndex.clear()
            initialsIndex.clear()
            residentEntries.clear()
            loadedShards.clear()
            sortedKeys = emptyMap()
        }
        val parsed = ArrayList<Entry>()
        try {
            BufferedReader(InputStreamReader(
                ctx.assets.open("$shardDir/$name.txt"), Charsets.UTF_8
            )).use { r ->
                while (true) {
                    val raw = r.readLine() ?: break
                    val line = raw.trim()
                    if (line.isEmpty() || line.startsWith("#")) continue
                    val parts = line.split(Regex("\\s+"))
                    if (parts.size != 3) continue
                    val freq = parts[2].toIntOrNull() ?: continue
                    if (freq < 0 || parts[0].isEmpty() || parts[1].isEmpty()) continue
                    if (parts[0].split("/").any { it.isEmpty() }) continue
                    parsed.add(Entry(parts[0], parts[1], freq))
                }
            }
        } catch (e: Exception) {
            // 单片损坏只影响该字母的候选，其余分片照常可用
            return
        }
        ingest(parsed)
        loadedShards[name] = true
        rebuildKeys()
    }

    companion object {
        /**
         * 阶段八：单方案命中上限，给同步查表设成本上界。
         * 10 万词库规模下实测宽前缀命中为千级，收集全部命中再按词频取 topN
         * 约 1-3ms；阶段十九分片后单片规模更小，预算依然成立。
         */
        private const val MAX_HITS_PER_PLAN = 240
        /** 阶段十九：常驻分片上限，控制 IME 进程内存。 */
        private const val MAX_RESIDENT_SHARDS = 6
        private const val SHARD_MANIFEST = "lexicon/manifest.txt"
        private const val SHARD_DIR = "lexicon"

        /**
         * 从 assets 读词库。优先分片清单（百万级，只解析 manifest 不读词条）；
         * 没有分片目录时回退旧的 '拼音 词 词频' 单文件全量加载。
         */
        fun load(context: Context, assetPath: String = "lexicon.txt"): Lexicon {
            val counts = LinkedHashMap<String, Int>()
            var total = 0
            try {
                BufferedReader(InputStreamReader(
                    context.assets.open(SHARD_MANIFEST), Charsets.UTF_8
                )).use { r ->
                    while (true) {
                        val line = r.readLine()?.trim() ?: break
                        if (line.isEmpty() || line.startsWith("#")) continue
                        val parts = line.split(Regex("\\s+"))
                        if (parts.size != 2) continue
                        val n = parts[1].toIntOrNull() ?: continue
                        val name = parts[0]
                        if (name.length != 1 || name[0] !in 'a'..'z') continue
                        counts[name] = n
                        total += n
                    }
                }
                if (counts.isNotEmpty() && total > 0) {
                    return Lexicon(context, SHARD_DIR, counts, total)
                }
            } catch (ignored: Exception) {
                // 无分片清单 → 走下面的兼容单文件加载
            }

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
            return Lexicon(null, "", LinkedHashMap(), entries.size, entries)
        }
    }

    /**
     * 精确拼音串命中的词条（freq 降序、word 字典序稳定），供 Composer 组句 DP 使用。
     * 与 matchPlan 的前缀匹配不同：key 必须完全相等，不做前缀扩展。
     * 只读查询，不改变 lookup 的既有合并规则。
     */
    fun exactMatches(pinyin: String): List<Entry> {
        ensureShard(pinyin)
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
        val prefix = plan.key()
        ensureShard(prefix)
        val index = if (plan.indexKind == "pinyin") pinyinIndex else initialsIndex
        val keys = sortedKeys[plan.indexKind] ?: return emptyList()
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
        // 【阶段十 · 质量修复】收集全部命中、按词频降序取 topN，
        // 旧实现按字典序截断会漏掉字典序靠后的高频词。分片模式下单个
        // 前缀最多命中一个分片内的键，规模受控，同步查表仍然安全。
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
