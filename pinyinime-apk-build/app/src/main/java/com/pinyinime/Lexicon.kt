package com.pinyinime

import android.content.Context
import java.io.BufferedReader
import java.io.InputStreamReader
import java.util.concurrent.ConcurrentHashMap
import kotlin.collections.ArrayList
import kotlin.collections.HashMap
import kotlin.collections.LinkedHashMap

/**
 * Lexicon.kt — 翻译自桌面 core/lexicon.py，百万词库分片懒加载。
 *
 * 词库格式与桌面完全一致："拼音 词 词频"，拼音用 '/' 分隔音节
 * （如 `ni/hao 你好 10000`），'#' 注释行忽略；简拼键由音节首字母自动派生
 * （ni/hao → n/h）。
 *
 * 【阶段二十二 · 候选延迟 3~7 秒修复（P0）】
 * 阶段二十把分片解析移出 UI 线程，但留了两个隐藏瓶颈：
 *  1. attachLoader(prefetch=6片) 在 lexicon-loader 线程**同步**加载 6 片，
 *     且每加载一片就 buildSnapshot 重建**全量**索引并对全部键排序
 *     （累计 24 万键反复 sort）；加载完才 `lexiconLoaded=true`。
 *     于是冷启动后 3~7 秒内 lexiconProvider 返回 null，打字全程无候选——
 *     这正是真机「打完字候选栏延迟 3~7 秒才出文字」的根因。
 *  2. 全局索引让单次查询成本随常驻分片数增长。
 *
 * 现改为 **分片局部索引 + 先发布后预热**：
 *  - 每个分片自带 pinyinIndex / initialsIndex / 两份有序键表，加载时只构建
 *    并排序**这一片**（约 2 万键，几十毫秒），不再全量重建；
 *  - 全拼索引键与简拼索引键的首字母都等于词首音节首字母，所以
 *    plan.key() 的首字母可唯一定位分片：matchPlan / exactMatches 只查那一片，
 *    **查询成本与百万词库总规模完全无关**；
 *  - attachLoader 只装配执行器，prefetch 目标异步提交给后台执行器后立即返回；
 *    ImeService 先 `lexiconLoaded=true` 发布再预热，候选从第一帧就可查；
 *  - 分片未就绪当次降级空候选，加载完成回调 → 主线程 40ms 去抖 refresh 补齐。
 *
 * **对外接口完全不变**：load(context, assetPath)、size、allEntries、
 * attachLoader、loadShardSync、isShardReady、exactMatches、lookup 的签名与
 * ③ 合并规则一字未改；若 assets 里没有分片目录，自动回退单文件全量加载。
 *
 * 【约束 3】由 ImeService 在首次 onStartInputView 用后台线程调用 load()，
 * 加载完成前走降级（无候选但不崩溃）。
 * 【约束 4】UI 线程的单次按键成本收敛为「只读快照 + 单片前缀二分 + 命中排序」，
 * 分片解析完全移出 UI 线程；MAX_HITS_PER_PLAN=240 仍给同步查表设上界。
 */

/** 词条：与桌面 core.lexicon.Entry 一一对应。 */
data class Entry(val pinyin: String, val word: String, val freq: Int) {
    /** 派生简拼键，如 ni/hao → "n/h"。 */
    val initials: String
        get() = pinyin.split("/").filter { it.isNotEmpty() }
            .joinToString("/") { it[0].toString() }
}

/**
 * 阶段二十二：单个分片的**局部**索引。加载时构建一次，之后只读。
 * pinyinKeys / initialsKeys 只含本片键，规模约 2 万，与总词库无关。
 */
private class ShardIndex(
    val entries: List<Entry>,
    val pinyinIndex: Map<String, List<Entry>>,
    val initialsIndex: Map<String, List<Entry>>,
    val pinyinKeys: List<String>,
    val initialsKeys: List<String>
)

/** 不可变快照：后台整体替换引用，前台只读，零锁零解析。 */
private class Snapshot(
    val shards: LinkedHashMap<String, ShardIndex>,
    val pinned: Set<String>
)

class Lexicon private constructor(
    private val shardContext: Context?,
    private val shardDir: String,
    private val shardCounts: LinkedHashMap<String, Int>,
    private val totalSize: Int,
    initialEntries: List<Entry> = emptyList()
) {

    /** 由 ImeService 注入后台分片执行器与加载完成回调。 */
    @Volatile private var shardExecutor: ((String) -> Unit)? = null
    /** 阶段二十二：按键触发的分片加载走独立高优通道，不被 6 片预热队列堵塞。 */
    @Volatile private var priorityExecutor: ((String) -> Unit)? = null
    @Volatile private var onShardLoaded: (() -> Unit)? = null
    private val requested = ConcurrentHashMap.newKeySet<String>()
    private val buildLock = Any()

    @Volatile private var snapshot: Snapshot = Snapshot(
        LinkedHashMap<String, ShardIndex>().apply {
            if (shardContext == null) put("all", buildShardIndex(initialEntries))
        },
        if (shardContext == null) setOf("all") else PINNED
    )

    val size: Int get() = if (shardContext != null) totalSize
                          else (snapshot.shards["all"]?.entries?.size ?: 0)
    val allEntries: List<Entry> get() =
        snapshot.shards.values.flatMap { it.entries }.toList()
    /** 当前常驻分片名（调试/自检用，不影响查表语义）。 */
    val residentShardNames: List<String> get() = snapshot.shards.keys.toList()
    /** manifest 登记的 26 个分片词条数（调试用）。 */
    val shardCountsView: Map<String, Int> get() = shardCounts.toMap()
    /** 常用 pinned 分片（自检用）。 */
    val pinnedShardNames: Set<String> get() = snapshot.pinned

    /** 只构建一片的局部索引；由后台线程调用，不碰其它分片。 */
    private fun buildShardIndex(entries: List<Entry>): ShardIndex {
        val pi = HashMap<String, MutableList<Entry>>()
        val ii = HashMap<String, MutableList<Entry>>()
        for (e in entries) {
            pi.getOrPut(e.pinyin) { ArrayList() }.add(e)
            ii.getOrPut(e.initials) { ArrayList() }.add(e)
        }
        return ShardIndex(entries, pi, ii, pi.keys.sorted(), ii.keys.sorted())
    }

    /**
     * 阶段二十二：装配后台加载器，prefetch **异步**提交后立即返回。
     * 不再在这里同步解析任何分片——发布与预热彻底解耦。
     */
    fun attachLoader(
        executor: (String) -> Unit,
        onLoaded: () -> Unit,
        prefetch: Collection<String> = emptyList(),
        priority: ((String) -> Unit)? = null
    ) {
        shardExecutor = executor
        priorityExecutor = priority
        onShardLoaded = onLoaded
        if (shardContext == null) return
        val targets = prefetch.filter { it.length == 1 && it[0] in 'a'..'z' }
            .map { it[0].toString() }.toSet()
        for (name in PINNED + targets) {
            if (snapshot.shards.containsKey(name)) continue
            if (requested.add(name)) executor(name)   // 排队到后台单线程，不阻塞本线程
        }
    }

    /** 后台执行的分片解析（同步语义，但绝不在 UI 线程 / 发布线程调用）。 */
    fun loadShardSync(name: String) {
        val ctx = shardContext ?: return
        if (name.length != 1 || name[0] !in 'a'..'z') return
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
                    // 阶段十：单行损坏不应拖垮整个词库，跳过非法行继续加载
                    if (freq < 0 || parts[0].isEmpty() || parts[1].isEmpty()) continue
                    if (parts[0].split("/").any { it.isEmpty() }) continue
                    parsed.add(Entry(parts[0], parts[1], freq))
                }
            }
        } catch (e: Exception) {
            // 单片损坏只影响该字母的候选，其余分片照常可用
            requested.remove(name)
            return
        }
        // 只排序这一片的 ~2 万键，不再重建/排序全量索引
        val index = buildShardIndex(parsed)
        synchronized(buildLock) {
            val old = snapshot
            val next = LinkedHashMap(old.shards)
            // pinned 常驻；动态槽满时只淘汰最旧的动态片，避免高频首字母反复重加载
            val dynamic = next.keys.filter { it !in old.pinned }.toList()
            if (!next.containsKey(name) &&
                dynamic.size >= MAX_RESIDENT_SHARDS - old.pinned.size && dynamic.isNotEmpty()
            ) {
                next.remove(dynamic[0])
            }
            next[name] = index
            snapshot = Snapshot(next, old.pinned)   // 原子替换引用，零全量重建
        }
        requested.remove(name)
        onShardLoaded?.invoke()
    }

    /** 非阻塞：分片未就绪时只登记一次后台加载请求。
     *  待加载队列上限避免纠错/组句多变体一次性排队 26 片抢后台 CPU。 */
    private fun requestShard(c: Char) {
        val name = c.toString()
        val ctx = shardContext ?: return
        if (snapshot.shards.containsKey(name)) return
        if (requested.size >= MAX_PENDING_SHARDS) return
        if (!requested.add(name)) return
        val ex = priorityExecutor ?: shardExecutor
        if (ex == null) {
            requested.remove(name)
            return
        }
        ex(name)
    }

    /**
     * 阶段二十二：只读定位 prefix 所属分片的局部索引，**不触发任何重建**；
     * 未就绪返回 null 并触发后台加载。兼容模式（无分片）永远返回 "all"。
     */
    private fun readyShard(prefix: String): ShardIndex? {
        val snap = snapshot
        if (shardContext == null) return snap.shards["all"]
        val c = prefix.firstOrNull()?.lowercaseChar() ?: return null
        if (c !in 'a'..'z') return null
        val shard = snap.shards[c.toString()]
        if (shard == null) {
            requestShard(c)
            return null
        }
        return shard
    }

    /**
     * 只读判断是否已就绪，**不触发任何加载**。
     * ImeSession 用它守卫纠错/组句：分片未就绪时这两条放大链路本来也查不到
     * 候选，直接跳过可避免 UI 线程空跑 48 个变体。
     */
    fun isShardReady(prefix: String): Boolean {
        val snap = snapshot
        if (shardContext == null) return true
        val c = prefix.firstOrNull()?.lowercaseChar() ?: return false
        return c in 'a'..'z' && snap.shards.containsKey(c.toString())
    }

    companion object {
        /**
         * 阶段八：单方案命中上限，给同步查表设成本上界。
         * 10 万词库规模下宽前缀命中为千级，收集全部命中按词频取 topN 约 1-3ms；
         * 阶段二十二分片局部索引后单片规模更小，预算依然成立。
         */
        private const val MAX_HITS_PER_PLAN = 240
        /** 常驻分片上限，控制 IME 进程内存。 */
        private const val MAX_RESIDENT_SHARDS = 6
        /** 后台待加载队列上限（仅约束按键动态请求，prefetch 走独立去重路径）。 */
        private const val MAX_PENDING_SHARDS = 3
        /** 高频首字母，常驻不淘汰，避免打字时反复换片。 */
        private val PINNED = setOf("n", "s", "z", "c")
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
        val shard = readyShard(pinyin) ?: return emptyList()
        val hits = ArrayList(shard.pinyinIndex[pinyin] ?: return emptyList())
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

    /** 单方案命中：只查所属分片的局部索引，结果按 freq 降序、word 字典序稳定排序。 */
    private fun matchPlan(plan: PinyinSplitter.SplitPlan): List<Entry> {
        val prefix = plan.key()
        val shard = readyShard(prefix) ?: return emptyList()   // 降级 + 后台补加载
        val index = if (plan.indexKind == "pinyin") shard.pinyinIndex else shard.initialsIndex
        val keys = if (plan.indexKind == "pinyin") shard.pinyinKeys else shard.initialsKeys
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
        // 旧实现按字典序截断会漏掉字典序靠后的高频词。阶段二十二下只扫单片
        // 局部键表，规模受控，同步查表仍然安全，且成本不随总词库增长。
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
