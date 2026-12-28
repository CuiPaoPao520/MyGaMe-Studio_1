package com.pinyinime

import android.content.Context
import java.io.BufferedReader
import java.io.InputStreamReader
import java.util.PriorityQueue
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference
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
 * 【约束 4】UI 线程的单次按键成本收敛为「只读快照 + 单片前缀二分 + 有界 topK」，
 * 分片解析完全移出 UI 线程；MAX_HITS_PER_PLAN=240 仍给同步查表设上界。
 *
 * 【阶段二十四 · 百万词库响应速度再提升】
 *  1. 分片解析去掉**每行构造 Regex**：旧版 `line.split(Regex("\s+"))` 在
 *     5 万行/片的循环里新建 5 万个 Regex 对象，是冷门首字母候选等待的主因；
 *     改为手动三列切分（零正则、零中间 List），单片解析显著提速。
 *  2. buildShardIndex 内联一次算简拼键（StringBuilder），不再每词条走
 *     Entry.initials getter 的 split + joinToString 分配。
 *  3. matchPlan 由「收集全部命中 → 全量排序 → take(240)」改为**有界 top-K**
 *     （容量 240 的反向优先队列），宽前缀如单字母 "a" 命中数万条时从
 *     O(n log n) 降到 O(n log 240)，结果与旧版按 (-freq, word) 排序取前 240
 *     **逐项一致**（语义不变，质量不回退）。
 *
 * 【阶段二十五 · 高并发抗压（百万词库极速匹配）】
 *  1. 快照写由「旧版 synchronized 串行锁块」改为 **AtomicReference + CAS
 *     无锁循环**：多个分片并行加载时不再排队等同一把锁，读到旧的 old 就重试；
 *     读侧仍是一次原子引用读取，零锁、零分配。
 *  2. 分片请求限流由「先查 size 再 add」的 check-then-act 竞态改为
 *     **ConcurrentHashMap.newKeySet.add 原子 claim + AtomicInteger 原子配额**：
 *     并发按键/后台预热同时请求同一片只有一个线程能提交，配额超限原子回滚。
 *  3. lookup 增加**单次查表内前缀结果复用**：相同 (indexKind, lastIsPrefix, key)
 *     的方案只扫一次分片前缀索引，方案数再多也不会重复二分与堆排序。
 *  4. 阶段二十九：releaseShardRequest() 由 loadShardSync 的 finally 统一归还
 *     （quotaHeld 区分动态请求与 prefetch），异常也不漏计数、任何执行器都安全。
 *  ③ 合并规则（方案优先 / 跨方案拼接去重）一字未改。
 *
 * 【阶段二十八 · 修复 sticky 过渡态把分片加载请求一起砍掉的回归】
 *  阶段二十七的候选保持（sticky candidates）在分片未就绪时不再调用
 *  lex.lookup()，而 requestShard() 原本只在 readyShard()（由 lookup→matchPlan）
 *  里触发。结果：冷启动打一个不在预热的字母（如 qiu 的 q）时，过渡态**永远
 *  发不出 q 分片加载请求**，候选栏一直空 —— 真机截图「qiu 有拼音串但无候选词」
 *  就是这个回归。修复：暴露 requestShardFor(prefix) 供会话层在过渡态显式触发；
 *  再加 @Volatile activeLetter 保护「当前正在输入的分片」不被 LRU 动态槽淘汰，
 *  避免连续切首字母时刚加载的分片被挤掉、造成二次空窗。
 *
 * 【阶段二十九 · 深度打磨：分片加载失败闭环 + 原子配额统一归还】
 *  1. loadShardSync 旧版解析异常时 requested.remove + return，既不装分片也不触发
 *     onShardLoaded → 会话层 sticky 过渡态永远等不到回调，且每次 refresh 都重复
 *     提交同一个失败分片，形成后台重试风暴。现在装入**空 ShardIndex** 作为降级：
 *     isShardReady 变 true，候选链路正常走完（结果为空），sticky 自然结束并触发
 *     一次就绪回调；失败字母记入 failed 集合供 UI 提示一次，不再无限重试。
 *  2. 原子配额 pending 旧版只在 priority 执行器包装的 finally 里归还，若回退到
 *     shardExecutor 通道就会泄漏 3 次配额、此后所有动态分片请求被永久拒绝。
 *     改为 quotaHeld 标记 + loadShardSync 的 finally 统一归还；归还发生在
 *     **后台解析真正结束时**，限流统计的仍是「正在解析的分片数」而非提交数。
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
    /** 阶段二十五：动态分片请求的原子配额，取代 requested.size 的竞态检查。 */
    private val pending = AtomicInteger(0)
    /**
     * 阶段二十八：当前正在输入的分片首字母。CAS 淘汰动态槽时跳过它，
     * 保证「正在打 qiu」时 q 分片不会被别的首字母分片挤出常驻集合。
     */
    @Volatile var activeLetter: Char? = null
    /** 阶段二十九：加载失败已降级为空分片的首字母，避免无限重试风暴。 */
    private val failed = ConcurrentHashMap.newKeySet<String>()
    /**
     * 阶段二十九：确实占用了原子配额的动态请求。loadShardSync 结束时据此归还，
     * 保证限流统计的是「正在后台解析的分片数」而不是「提交中的任务数」；
     * prefetch 不入集合，因此不会被误减。
     */
    private val quotaHeld = ConcurrentHashMap.newKeySet<String>()

    /** 阶段二十九：已降级为空分片的字母集合（供 UI 提示一次，只读）。 */
    fun failedLetters(): Set<String> = failed.toSet()

    /**
     * 阶段二十五：不可变快照的原子引用。UI 线程只读 get()（零锁）；
     * 多个后台线程并行加载分片时用 CAS 循环替换，不再争用 buildLock。
     */
    private val snapshotRef: AtomicReference<Snapshot> = AtomicReference(
        Snapshot(
            LinkedHashMap<String, ShardIndex>().apply {
                if (shardContext == null) put("all", buildShardIndex(initialEntries))
            },
            if (shardContext == null) setOf("all") else PINNED
        )
    )
    /** 无锁读快照（阶段二十五：AtomicReference 替代 volatile + buildLock 串行写）。 */
    private val snapshot: Snapshot get() = snapshotRef.get()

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
            // 阶段二十四：内联一次算简拼（ni/hao → n/h），避免 getter 的
            // split + joinToString 在 5 万词条上各分配一次
            ii.getOrPut(initialsKey(e.pinyin)) { ArrayList() }.add(e)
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
        // 阶段二十九：无论成功/失败/异常，都释放原子配额并清除 requested 标记，
        // 任何执行器通道都不会泄漏配额，也不会把失败分片永久卡在 requested 里。
        try {
            runLoadShardSync(name)
        } finally {
            requested.remove(name)
            if (quotaHeld.remove(name)) releaseShardRequest()
        }
    }

    private fun runLoadShardSync(name: String) {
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
                    // 阶段二十四：手动三列切分，零正则、零中间 List（旧版每行
                    // 新建 Regex 对象，5 万行/片是分片加载的主要耗时）
                    val p1 = firstWs(line)
                    if (p1 < 0) continue
                    val py = line.substring(0, p1)
                    val rest = line.substring(p1).trimStart()
                    val p2 = firstWs(rest)
                    if (p2 < 0) continue
                    val word = rest.substring(0, p2)
                    val freqText = rest.substring(p2).trim()
                    if (freqText.indexOfFirst { it.isWhitespace() } >= 0) continue
                    val freq = freqText.toIntOrNull() ?: continue
                    // 阶段十：单行损坏不应拖垮整个词库，跳过非法行继续加载
                    if (freq < 0 || py.isEmpty() || word.isEmpty()) continue
                    if (py.startsWith("/") || py.endsWith("/") || py.contains("//")) continue
                    parsed.add(Entry(py, word, freq))
                }
            }
        } catch (e: Exception) {
            // 阶段二十九：单片损坏只影响该字母的候选，其余分片照常可用。
            // 装入空分片作为降级（不再 return），让 sticky 过渡态有确定的终态、
            // 就绪回调照常触发；failed 集合阻止后续无限重试风暴。
            failed.add(name)
        }
        // 只排序这一片的 ~2 万键，不再重建/排序全量索引
        // 失败时 parsed 为空 → 空索引，其余链路完全不变
        val index = buildShardIndex(parsed)
        // 阶段二十五：CAS 无锁替换。并发加载同一批分片时，读到的 old 过期就重试，
        // 重试时重新计算淘汰目标，保证常驻上限与 pinned 语义在并发下依旧成立。
        while (true) {
            val old = snapshotRef.get()
            val next = LinkedHashMap(old.shards)
            // pinned 常驻；动态槽满时只淘汰最旧的动态片，避免高频首字母反复重加载
            // 阶段二十八：活跃分片（当前输入首字母）不参与淘汰，最多多驻留 1 片
            val active = activeLetter?.toString()
            val dynamic = next.keys.filter { it !in old.pinned && it != active }.toList()
            if (!next.containsKey(name) &&
                dynamic.size >= MAX_RESIDENT_SHARDS - old.pinned.size && dynamic.isNotEmpty()
            ) {
                next.remove(dynamic[0])
            }
            next[name] = index
            if (snapshotRef.compareAndSet(old, Snapshot(next, old.pinned))) break
        }
        onShardLoaded?.invoke()
    }

    /** 非阻塞：分片未就绪时只登记一次后台加载请求。
     *  阶段二十五：原子 claim + 原子配额，消除 check-then-act 竞态；
     *  待加载队列上限避免纠错/组句多变体一次性排队 26 片抢后台 CPU。 */
    private fun requestShard(c: Char) {
        val name = c.toString()
        val ctx = shardContext ?: return
        if (snapshot.shards.containsKey(name)) return
        // ConcurrentHashMap.newKeySet.add 是原子的：并发请求同一片只有一个线程成功
        if (!requested.add(name)) return
        if (pending.incrementAndGet() > MAX_PENDING_SHARDS) {
            pending.decrementAndGet()
            requested.remove(name)
            return
        }
        val ex = priorityExecutor ?: shardExecutor
        if (ex == null) {
            requested.remove(name)
            releaseShardRequest()
            return
        }
        quotaHeld.add(name)
        try {
            ex(name)
        } catch (e: Exception) {
            // 执行器提交失败也要归还，否则配额永久泄漏
            requested.remove(name)
            if (quotaHeld.remove(name)) releaseShardRequest()
        }
    }

    /** 阶段二十五：任务包装层 finally 归还配额（prefetch 不占配额，也不调它）。 */
    fun releaseShardRequest() {
        pending.decrementAndGet()
    }

    /**
     * 阶段二十八：供会话层在 sticky 过渡态显式触发该首字母分片的后台加载请求。
     * 返回 true 表示分片已常驻（调用方可以直接走完整查表链路）；false 表示已提交
     * 高优加载请求或配额已满，调用方应继续沿用上一帧候选，等待就绪回调补齐。
     * 绝不解析 assets、绝不阻塞调用线程。
     */
    fun requestShardFor(prefix: String): Boolean {
        if (shardContext == null) return true          // 单文件词库无需分片
        val c = prefix.firstOrNull()?.lowercaseChar() ?: return false
        if (c !in 'a'..'z') return false
        if (snapshot.shards.containsKey(c.toString())) return true
        // 已降级为空分片：不再重复提交后台加载（等下次冷启动/显式重试）
        if (failed.contains(c.toString())) return true
        requestShard(c)
        return false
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
        /** 旧版「全量排序取前 240」的比较器：freq 降序、word 字典序稳定。 */
        private val BEST_FIRST = compareBy<Entry>({ -it.freq }, { it.word })
        /** 堆顶放「最差」：freq 小的优先；freq 相同则 word 字典序大的优先。 */
        private val WORST_FIRST = compareBy<Entry> { e -> e.freq }
            .thenByDescending { e -> e.word }
        private val BETTER: (Entry, Entry) -> Boolean = { a, b -> BEST_FIRST.compare(a, b) < 0 }

        /** 第一个空白字符下标；无空白返回 -1（阶段二十四：零正则三列切分）。 */
        private fun firstWs(s: String): Int {
            for (i in s.indices) if (s[i].isWhitespace()) return i
            return -1
        }

        /** ni/hao → n/h；与 Entry.initials 语义一致，但一次 StringBuilder 完成。 */
        private fun initialsKey(pinyin: String): String {
            val sb = StringBuilder(pinyin.length)
            var start = 0
            while (start < pinyin.length) {
                val slash = pinyin.indexOf('/', start)
                val end = if (slash < 0) pinyin.length else slash
                if (end > start) {
                    if (sb.isNotEmpty()) sb.append('/')
                    sb.append(pinyin[start])
                }
                if (slash < 0) break
                start = slash + 1
            }
            return sb.toString()
        }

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
        // 阶段二十五：同次查表内复用相同前缀方案的命中结果，方案数再多也只扫一次
        val planHits = HashMap<String, List<Entry>>()
        for (plan in plans) {
            val ck = plan.indexKind + "|" +
                    (if (plan.lastIsPrefix) "1" else "0") + "|" + plan.key()
            val hits = planHits.getOrPut(ck) { matchPlan(plan) }
            for (e in hits) {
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
        // 阶段二十四：有界 top-K（容量 240）。堆顶 = 当前入选里「最差」的一条
        // （freq 最小；freq 相同则 word 字典序最大），来一条更好的就替换堆顶。
        // 结果再按 (-freq, word) 排序，与旧版「全量收集→排序→take(240)」逐项一致，
        // 但宽前缀命中数万条时复杂度由 O(n log n) 降为 O(n log 240)。
        val heap = PriorityQueue<Entry>(MAX_HITS_PER_PLAN + 1, WORST_FIRST)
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
            index[key]?.let { list ->
                for (e in list) {
                    if (heap.size < MAX_HITS_PER_PLAN) heap.add(e)
                    else if (BETTER(e, heap.peek()!!)) { heap.poll(); heap.add(e) }
                }
            }
            k++
        }
        val hits = ArrayList<Entry>(heap)
        hits.sortWith(compareBy<Entry>({ -it.freq }, { it.word }))
        return hits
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
