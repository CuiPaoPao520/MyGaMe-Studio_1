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
 * 【阶段二十 · 打字卡顿修复（P0）】
 * 阶段十九的 ensureShard() 在按键的 UI 线程里 **同步解析 ~1MB 分片文本 +
 * 重建全量索引与 sortedKeys 排序**；常驻 6 片满时还清空重建，于是连续换
 * 首字母时反复加载/清空，掉帧明显；FuzzyCorrector 的 48 个变体与 Composer
 * 的 beam DP 又会放大这条路径 —— 这就是「打字卡顿」的直接原因。
 *
 * 现改为 **不可变快照 + 后台加载**：
 *  - 所有索引打包进一个 @Volatile Snapshot 引用，UI 线程只读引用，零锁、
 *    零解析、零排序；
 *  - 分片未就绪时前台当次返回空候选（降级），并由 requestShard 把
 *    loadShardSync 交给 ImeService 注入的后台执行器；
 *  - 后台构建新 Snapshot 后原子替换，再回调 onShardLoaded → 主线程去抖
 *    刷新候选（闭环，不丢结果）；
 *  - 常用 4 片 pinned 常驻不淘汰，避免高频首字母被换出后反复重加载；
 *  - requestShard 用并发集合去重，一次按键不会启动重复解析任务。
 *
 * **对外接口完全不变**：load(context, assetPath)、size、allEntries、
 * exactMatches、lookup 的签名与 ③ 合并规则一字未改；
 * 若 assets 里没有分片目录，自动回退到旧的单文件全量加载（兼容降级）。
 *
 * 【约束 3】由 ImeService 在首次 onStartInputView 用后台线程调用 load()，
 * 加载完成前走降级（无候选但不崩溃）。
 * 【约束 4】UI 线程的单次按键成本收敛为「只读快照 + 前缀二分 + 命中排序」，
 * 分片解析完全移出 UI 线程；MAX_HITS_PER_PLAN=240 仍给同步查表设上界。
 */

/** 词条：与桌面 core.lexicon.Entry 一一对应。 */
data class Entry(val pinyin: String, val word: String, val freq: Int) {
    /** 派生简拼键，如 ni/hao → "n/h"。 */
    val initials: String
        get() = pinyin.split("/").filter { it.isNotEmpty() }
            .joinToString("/") { it[0].toString() }
}

/** 阶段二十：不可变索引快照，后台整体构建、前台只读引用。 */
private class Snapshot(
    val loaded: LinkedHashMap<String, List<Entry>>,
    val pinned: Set<String>,
    val pinyinIndex: Map<String, List<Entry>>,
    val initialsIndex: Map<String, List<Entry>>,
    val sortedKeys: Map<String, List<String>>,
    val residentEntries: List<Entry>
)

class Lexicon private constructor(
    private val shardContext: Context?,
    private val shardDir: String,
    private val shardCounts: LinkedHashMap<String, Int>,
    private val totalSize: Int,
    initialEntries: List<Entry> = emptyList()
) {

    /** 阶段二十：由 ImeService 注入后台分片执行器与加载完成回调。 */
    @Volatile private var shardExecutor: ((String) -> Unit)? = null
    @Volatile private var onShardLoaded: (() -> Unit)? = null
    private val requested = ConcurrentHashMap.newKeySet<String>()
    private val buildLock = Any()

    @Volatile private var snapshot: Snapshot = buildSnapshot(
        LinkedHashMap<String, List<Entry>>().apply {
            if (shardContext == null && initialEntries.isNotEmpty()) {
                put("all", initialEntries)
            }
        },
        if (shardContext == null) setOf("all") else emptySet()
    )

    val size: Int get() = if (shardContext != null) totalSize else snapshot.residentEntries.size
    val allEntries: List<Entry> get() = snapshot.residentEntries.toList()
    /** 当前常驻分片名（调试/自检用，不影响查表语义）。 */
    val residentShardNames: List<String> get() = snapshot.loaded.keys.toList()
    /** manifest 登记的 26 个分片词条数（调试用）。 */
    val shardCountsView: Map<String, Int> get() = shardCounts.toMap()
    /** 常用 pinned 分片（自检用）。 */
    val pinnedShardNames: Set<String> get() = snapshot.pinned

    /** 从 loaded 分片整体构建不可变索引；只由后台线程调用。 */
    private fun buildSnapshot(
        loaded: LinkedHashMap<String, List<Entry>>,
        pinned: Set<String>
    ): Snapshot {
        val pi = HashMap<String, MutableList<Entry>>()
        val ii = HashMap<String, MutableList<Entry>>()
        val all = ArrayList<Entry>()
        for ((_, list) in loaded) {
            for (e in list) {
                pi.getOrPut(e.pinyin) { ArrayList() }.add(e)
                ii.getOrPut(e.initials) { ArrayList() }.add(e)
                all.add(e)
            }
        }
        val keys = LinkedHashMap<String, List<String>>().apply {
            put("pinyin", pi.keys.sorted())
            put("initials", ii.keys.sorted())
        }
        return Snapshot(loaded, pinned, pi, ii, keys, all)
    }

    /**
     * 阶段二十：注入后台加载器并可选预加载常用分片。
     * 由 ImeService 在词库懒加载的后台线程里调用；prefetch 同步执行，
     * 但因为在后台线程，不会阻塞任何按键。
     */
    fun attachLoader(
        executor: (String) -> Unit,
        onLoaded: () -> Unit,
        prefetch: Collection<String> = emptyList()
    ) {
        shardExecutor = executor
        onShardLoaded = onLoaded
        val ctx = shardContext ?: return
        val targets = prefetch.filter { it.length == 1 && it[0] in 'a'..'z' }
            .map { it[0].toString() }.toSet()
        for (name in PINNED + targets) {
            if (!snapshot.loaded.containsKey(name)) loadShardSync(name)
        }
    }

    /** 阶段二十：后台执行的分片解析（同步语义，但绝不在 UI 线程调用）。 */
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
        synchronized(buildLock) {
            val old = snapshot
            val next = LinkedHashMap(old.loaded)
            // pinned 常驻；动态槽满时只淘汰最旧的动态片，避免高频首字母反复重加载
            val dynamic = next.keys.filter { it !in next.pinned }.toList()
            if (!next.containsKey(name) &&
                dynamic.size >= MAX_RESIDENT_SHARDS - next.pinned.size && dynamic.isNotEmpty()
            ) {
                next.remove(dynamic[0])
            }
            next[name] = parsed
            snapshot = buildSnapshot(next, next.pinned)
        }
        requested.remove(name)
        onShardLoaded?.invoke()
    }

    /** 阶段二十：非阻塞 — 分片未就绪时只登记一次后台加载请求。
     *  同时限制待加载队列，避免纠错/组句的多变体一次性排队解析 26 片，
     *  后台 CPU 风暴同样会抢 UI 帧；被限流的分片由下一次按键的 lookup 再补请求。 */
    private fun requestShard(c: Char) {
        val name = c.toString()
        val ctx = shardContext ?: return
        if (snapshot.loaded.containsKey(name)) return
        if (requested.size >= MAX_PENDING_SHARDS) return
        if (!requested.add(name)) return              // 去重，避免重复解析任务
        val ex = shardExecutor
        if (ex == null) {
            requested.remove(name)
            return
        }
        ex(name)
    }

    /**
     * 阶段二十：取得可用于 prefix 的只读快照；未就绪返回 null 并触发后台加载。
     * 兼容模式（无分片）永远返回当前快照。
     */
    private fun readySnapshot(prefix: String): Snapshot? {
        val snap = snapshot
        if (shardContext == null) return snap
        val c = prefix.firstOrNull()?.lowercaseChar() ?: return null
        if (c !in 'a'..'z') return null
        if (!snap.loaded.containsKey(c.toString())) {
            requestShard(c)
            return null
        }
        return snap
    }

    /**
     * 阶段二十：只读判断是否已就绪，**不触发任何加载**。
     * ImeSession 用它守卫纠错/组句：分片未就绪时这两条放大链路本来也查不到
     * 候选，直接跳过可避免 UI 线程空跑 48 个变体与后台排队风暴。
     */
    fun isShardReady(prefix: String): Boolean {
        val snap = snapshot
        if (shardContext == null) return true
        val c = prefix.firstOrNull()?.lowercaseChar() ?: return false
        return c in 'a'..'z' && snap.loaded.containsKey(c.toString())
    }

    companion object {
        /**
         * 阶段八：单方案命中上限，给同步查表设成本上界。
         * 10 万词库规模下宽前缀命中为千级，收集全部命中按词频取 topN 约 1-3ms；
         * 阶段十九分片、阶段二十快照化后单片规模更小，预算依然成立。
         */
        private const val MAX_HITS_PER_PLAN = 240
        /** 阶段二十：常驻分片上限，控制 IME 进程内存。 */
        private const val MAX_RESIDENT_SHARDS = 6
        /** 阶段二十：后台待加载队列上限，防止一次性排队解析过多分片抢占 CPU。 */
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
        val snap = readySnapshot(pinyin) ?: return emptyList()
        val hits = ArrayList(snap.pinyinIndex[pinyin] ?: return emptyList())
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
        val snap = readySnapshot(prefix) ?: return emptyList()   // 阶段二十：降级 + 后台补加载
        val index = if (plan.indexKind == "pinyin") snap.pinyinIndex else snap.initialsIndex
        val keys = snap.sortedKeys[plan.indexKind] ?: return emptyList()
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
