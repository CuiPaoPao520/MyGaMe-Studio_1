package com.pinyinime

import java.util.concurrent.atomic.AtomicReference

/**
 * ImeSession.kt — 翻译自桌面 core/session.py 的输入会话状态机。
 *
 * 纯 Kotlin，无 Android 依赖：字母入缓存 → 切分 → 取候选 → 翻页 →
 * 选词 → 上屏 → 清缓存，全部逻辑在这里，与 UI/系统解耦。
 * feed(key) 返回 FeedResult(state, consumed)：
 *  - 非编辑态：任何键 consumed=false 透传，状态不变；
 *  - 编辑态：字母/数字 1-9/空格/ESC/退格/翻页 consumed=true；
 *  - 编辑态未知符号键（含 '<','>'，留 v2）：先 cancel() 再透传。
 * composing 由 activate()/deactivate() 控制；上屏后 reset() 只清缓存，
 * 保持编辑态可连续输入。
 *
 * 【约束 3】词库由 lexiconProvider 提供；未加载完成时返回 null，
 * 候选为空但输入流程不崩溃（降级）。
 *
 * 【阶段八 · 用户词频】userFreqProvider / onWordSelected 两个可选注入：
 * 选词后记录词频，下次相同拼音的候选做稳定提权（越用越准）。
 * 空注入时与阶段七完全一致；不触碰切分器、词库文件与 ③ 合并规则。
 *
 * 【阶段二十四 · 候选结果缓存】最终 cands 只由 (buffer, 词库状态, 用户词频,
 * 输入记忆, 分片就绪状态) 决定。用容量 48 的访问序 LRU 缓存**完整查表链路**
 * （切分 → lookup → 纠错 → 组句 → 用户词频提权 → 输入记忆自适应）的结果：
 * 去抖刷新、翻页、退格后重复 buffer、收起再弹出等场景直接命中，按键路径
 * 收敛为一次原子引用读取。缓存只在「词库已发布且分片就绪」时写入，绝不缓存
 * 降级空结果；任何影响排序或分片状态的变化由 invalidateCandidateCache() 清掉。
 * 阶段二十五：缓存容器本身改 copy-on-write 无锁读，抗压高并发按键 + 后台刷新。
 *
 * 【阶段二十六 · 候选词闪烁修复】refreshCandidates 末尾旧版无条件
 * page=0 / highlight=0；而后台分片就绪、词库发布、去抖刷新都会调 session.refresh()，
 * 于是用户翻到「2/5」或高亮第 3 候选时，一次后台回调就把候选打回第一页，
 * 肉眼即「候选词闪烁/跳动」。现在区分「buffer 真变化」与「同 buffer 补刷新」：
 * 前者重置页/高亮，后者**原样保留**并只做边界钳制（候选数变少时不越界）。
 * pageSize 变化视为配置变更，显式强制回到第一页。
 *
 * 【阶段二十七 · 候选区文字一闪一闪修复】阶段二十六只挡住「完全相同的刷新」，
 * 但没挡住**分片加载中间态**：每次 buffer 变化（每按一个字母）都会调
 * refreshCandidates()，若新首字母分片尚未就绪，lex.lookup 返回空 →
 * cands=emptyList() → 候选栏全部 GONE（空）；随后高优分片回调又 session.refresh()
 * 填回候选 → 肉眼就是「候选区文字一闪一闪」。冷启动、切冷门首字母时尤其明显。
 * 阶段二十八补注：sticky 分支必须显式调 lex.requestShardFor(buffer) 触发加载，
 * 否则过渡态永远等不到就绪回调（冷启动 qiu 候选栏一直空的回归）。
 *
 * 【阶段二十九 · 深度打磨：sticky 过渡态选词错配 + 加载失败闭环】
 *  过渡期展示的是「上一帧有效候选」，但 buffer 已经是新串。用户在分片加载慢时
 *  继续打了几个字母再点候选，旧版 select() 会 reset() 清掉整个新 buffer、并把
 *  旧词用新拼音记进输入记忆（onWordLearned(chosen, buffer)），既吞掉刚打的字母
 *  又污染学习数据。修复：引入 candidateBuffer 记录候选所对应的拼音串，
 *  选词只消费它的前缀，剩余字母作为新 composing 保留并立即 refresh；
 *  输入记忆一律用 candidateBuffer 而非当前 buffer。
 *
 * 修复：**候选保持（sticky candidates）**——词库未发布 / 分片未就绪时不把已有
 * 候选清成空，保留上一帧有效候选，待分片就绪后一次性平滑替换；只有用户主动
 * reset/cancel/ESC/上屏清空 buffer 时才真正清空。视图层的渲染签名幂等与文本
 * 守卫（阶段二十六）保证这段过渡期候选 TextView 完全不动，拼音串照常更新。
 *
 * 【阶段二十三 · 输入记忆】memoryProvider / onWordLearned 两个可选注入：
 * 选词上屏前把 (词, 当前拼音) 交给 InputMemory 学习；查表末尾由
 * InputMemory.adapt 做「自造词追加 + 拼音习惯/上下文接龙稳定提权」。
 * 都在会话层、③ 合并规则之后；注入为空时与阶段二十二逐字节同行为。
 */

/** 只读快照：候选栏唯一渲染依据（候选列表, 当前页, 高亮索引）。 */
data class SessionState(
    val buffer: String,
    val composing: Boolean,
    val candidates: List<String>,   // 当前页候选词（已排序、已分页）
    val page: Int,                  // 0-based，显示层 +1
    val pageCount: Int,             // 总页数，无候选为 0
    val highlight: Int,             // 页内 0-based
    val displayPinyin: String = "", // 阶段七：分音节显示串（ni'hao'ya），候选栏易读性
    val allCandidates: List<String> = emptyList()  // 阶段九：∨ 展开态的全量候选
)

data class FeedResult(val state: SessionState, val consumed: Boolean)

class ImeSession(
    private val lexiconProvider: () -> Lexicon?,
    private val splitter: PinyinSplitter = PinyinSplitter,
    private val onCommit: (String) -> Unit,
    /** 阶段八：用户词频快照（越用越准），空 Map 时行为与阶段七完全一致。 */
    private val userFreqProvider: () -> Map<String, Int> = { emptyMap() },
    /** 阶段八：选词上屏后回调，供 UserLexicon 累加词频。 */
    private val onWordSelected: (String) -> Unit = {},
    /** 阶段二十三：输入记忆对象（可空），设置页关闭时为 null。 */
    private val memoryProvider: (() -> InputMemory?)? = null,
    /** 阶段二十三：选词上屏回调 (词, 上屏前拼音)，供 InputMemory 学习。 */
    private val onWordLearned: (String, String) -> Unit = { _, _ -> }
) {
    /** 候选数，由设置界面热更新。 */
    /**
     * 阶段二十六：记录上次查表时的 buffer，用于区分「输入变化」与「后台补刷新」。
     * 声明在 pageSize 之前，保证 setter 调用时已初始化。
     */
    private var lastCandidateBuffer = ""
    /** 阶段二十七：当前 buffer 的候选是否为「分片待补齐」的过渡态（调试/自检用）。 */
    private var pendingShardRefresh = false
    /**
     * 阶段二十九：当前 cands 所对应的拼音串。sticky 过渡态保持不变，
     * 用于选词时只消费对应前缀、以及输入记忆按正确拼音记词。
     */
    private var candidateBuffer = ""

    var pageSize: Int = 5
        set(value) {
            val next = if (value in 1..9) value else 5
            if (next == field) return
            field = next
            // 配置变更显式视为一次「变化」，回到第一页且下次 refresh 不误判为补刷新
            lastCandidateBuffer = ""
            pendingShardRefresh = false
            candidateBuffer = ""
            page = 0
            highlight = 0
            refreshCandidates()
        }

    private var buffer = ""
    private var composing = false
    /** 阶段七：与 buffer 同步的分音节显示串，仅渲染用，不参与切分。 */
    private var displayPinyin = ""
    /**
     * 阶段十：cands 的赋值统一走 setter 同步 allWords，避免 state() 每次按键
     * 都把全量候选 map 一遍（旧版已由 lookup(200) 限规模，但仍是无谓分配）。
     */
    private var cands: List<Entry> = emptyList()
        set(value) {
            field = value
            allWords = value.map { it.word }
        }
    /** 与 cands 同步的全量词表，供 ∨ 展开态渲染，结构复用不重复构造。 */
    private var allWords: List<String> = emptyList()
    private var page = 0
    private var highlight = 0

    /**
     * 阶段二十五：候选缓存改 **copy-on-write 无锁读**（AtomicReference 指向不可变
     * 的 LinkedHashMap 快照）。高频按键读只是一次原子引用 get()，不再与后台
     * invalidate 争用 synchronized；写入才拷贝 ≤48 项的小表并 CAS 替换。
     * 访问序 LRU 语义保持：命中/写入把 buffer 移到表尾，超限淘汰表头。
     */
    private val candidateCacheRef = AtomicReference<Map<String, List<Entry>>>(emptyMap())

    /**
     * 阶段二十七：当前候选是否为「分片待补齐」的过渡态。
     * 过渡态沿用上一帧有效候选；ImeService 与自检据此确认不会清空候选区。
     */
    fun isPendingShardRefresh(): Boolean = pendingShardRefresh

    /** 词库/用户词频/输入记忆/配置/分片状态变化后调用，避免读到旧排序。O(1) 换引用。 */
    fun invalidateCandidateCache() {
        candidateCacheRef.set(emptyMap())
    }

    /** CAS 写入小表快照；并发写入读到过期 old 就重试，不丢任何一次学习结果。 */
    private fun cacheCandidates(buffer: String, value: List<Entry>) {
        while (true) {
            val old = candidateCacheRef.get()
            val next = LinkedHashMap(old)
            next.remove(buffer)
            next[buffer] = value
            while (next.size > 48) next.remove(next.keys.iterator().next())
            if (candidateCacheRef.compareAndSet(old, next)) return
        }
    }

    companion object {
        const val KEY_SPACE = "space"
        const val KEY_ESC = "esc"
        const val KEY_BACKSPACE = "backspace"
        const val KEY_NEXT_PAGE = "next_page"
        const val KEY_PREV_PAGE = "prev_page"
        const val KEY_ENTER = "enter"

        // 物理键/别名 → 逻辑键名（翻页键仅 -/= 一对；</> 留 v2）
        private val NORM = mapOf(
            " " to KEY_SPACE,
            KEY_SPACE to KEY_SPACE,
            KEY_ESC to KEY_ESC,
            KEY_BACKSPACE to KEY_BACKSPACE,
            KEY_NEXT_PAGE to KEY_NEXT_PAGE,
            KEY_PREV_PAGE to KEY_PREV_PAGE,
            "-" to KEY_PREV_PAGE,
            "=" to KEY_NEXT_PAGE
        )
    }

    /** 进入中文编辑态；IME 键盘弹出时由 ImeService.onStartInputView 调用。 */
    fun activate(): SessionState {
        composing = true
        return state()
    }

    /** 退出中文编辑态并清缓存（不上屏）；IME 收起时调用。 */
    fun deactivate(): SessionState {
        composing = false
        reset()
        return state()
    }

    /** 唯一按键入口：处理一个逻辑键名，返回 FeedResult(state, consumed)。 */
    fun feed(key: String): FeedResult {
        if (!composing) return FeedResult(state(), false)
        val k = normalize(key)
        when (k) {
            KEY_ESC -> { cancel(); return FeedResult(state(), true) }
            KEY_BACKSPACE -> { backspace(); return FeedResult(state(), true) }
            KEY_NEXT_PAGE -> { nextPage(); return FeedResult(state(), true) }
            KEY_PREV_PAGE -> { prevPage(); return FeedResult(state(), true) }
            KEY_SPACE -> { select(highlight); return FeedResult(state(), true) }
        }
        if (k.length == 1 && k[0] in '1'..'9') {
            select(k[0] - '1')
            return FeedResult(state(), true)
        }
        if (k.length == 1 && k[0] in 'a'..'z') {
            buffer += k
            refreshCandidates()
            return FeedResult(state(), true)
        }
        // 编辑态未知符号键（含 '</>' v2 保留键）：先 cancel 再透传
        cancel()
        return FeedResult(state(), false)
    }

    private fun normalize(key: String): String {
        val lower = key.lowercase()
        return NORM[lower] ?: lower
    }

    /** 返回当前只读快照。 */
    fun state(): SessionState {
        val count = pageCount
        val start = page * pageSize
        val words = if (start < cands.size)
            cands.subList(start, minOf(start + pageSize, cands.size)).map { it.word }
        else emptyList()
        return SessionState(buffer, composing, words, page, count, highlight,
            displayPinyin, allWords)
    }

    val pageCount: Int
        get() = (cands.size + pageSize - 1) / pageSize

    /** 阶段十：复用 allWords 缓存，避免每次访问都重建全量词表。 */
    val allCandidates: List<String>
        get() = allWords

    /**
     * 按 buffer 重新切分 + 双索引前缀匹配 + 词频排序 + 组句/单字降级，重置页与高亮。
     *
     * 阶段六：lookup 的 ③ 合并规则结果优先，随后追加 Composer.compose 的
     * 组句候选（如 nihaoyama → "你好呀吗"）与逐音节单字降级，按 word 去重。
     * 原有候选顺序完全不变，词库没有整词条的长拼音串不再候选空白。
     */
    fun refreshCandidates() {
        // 阶段二十六：buffer 未变 = 后台补刷新，绝不能把翻页/高亮打回第一页。
        val bufferChanged = buffer != lastCandidateBuffer
        lastCandidateBuffer = buffer
        val lex = lexiconProvider()
        val plans = splitter.split(buffer)
        displayPinyin = pinyinDisplay(plans, buffer)
        // 阶段二十四：命中缓存直接复用完整链路结果，跳过切分/查表/纠错/组句/自适应
        val cached = candidateCacheRef.get()[buffer]
        // 阶段二十七：词库未发布 / 分片未就绪 = 过渡态，绝不清空已有候选。
        // 缓存只在分片就绪时写入，命中即就绪。
        val shardReady = lex != null && lex.isShardReady(buffer)
        pendingShardRefresh = cached == null && !shardReady && buffer.isNotEmpty()
        // 阶段二十八：过渡态必须显式触发分片加载请求！sticky 分支不调用 lookup，
        // 而旧版 requestShard 只挂在 lookup→matchPlan→readyShard 里，会把加载
        // 请求一起砍掉，导致冷门首字母永远出不来候选（qiu 无候选词的回归）。
        if (pendingShardRefresh) lex?.requestShardFor(buffer)
        if (cached != null) {
            cands = cached
            candidateBuffer = buffer      // 阶段二十九：缓存按 buffer 索引，命中即对齐
        } else if (pendingShardRefresh) {
            // 候选保持：不赋值 cands，沿用上一帧有效候选；拼音串 displayPinyin
            // 已在上方按新 buffer 更新，视图层只重绘拼音 label，候选文字纹丝不动。
            // 阶段二十八：加载请求已由上方 requestShardFor 发出；就绪回调 →
            // session.refresh() → 下面 else 分支一次性平滑替换，闭环不再断。
            if (buffer.isEmpty()) {
                cands = emptyList()
                candidateBuffer = ""
                pendingShardRefresh = false
            }
        } else if (lex == null) {
            // 词库尚未发布且 buffer 为空：正常清空
            cands = emptyList()
            candidateBuffer = ""
        } else {
            val merged = ArrayList<Entry>()
            val seen = HashSet<String>()
            for (e in lex.lookup(plans, 200)) {
                if (seen.add(e.word)) merged.add(e)
            }
            // 阶段二十 · 卡顿修复：分片未就绪时直接跳过纠错/组句这两条放大链路
            // （此时它们本就查不到候选），避免 UI 线程空跑 48 个变体 + 后台排队风暴；
            // 分片加载完成后 ImeService 去抖调 refresh()，链路自动补齐，语义不回退。
            // 阶段十八：精确候选不足时才启用拼写纠错（错按邻键/漏字母/平翘舌混淆），
            // 保证正常输入不被纠错候选干扰；纠错候选降权，排在精确结果之后。
            if (shardReady && merged.size < 3) {
                for (e in FuzzyCorrector.correct(lex, splitter, plans, buffer)) {
                    if (seen.add(e.word)) merged.add(e)
                }
            }
            if (shardReady) {
                for (e in Composer.compose(lex, plans)) {
                    if (seen.add(e.word)) merged.add(e)
                }
            }
            // 阶段二十三：先按阶段八用户词频稳定提权，再由输入记忆做
            // 「自造词追加 + 拼音习惯/上下文接龙」自适应（不改 ③ 合并规则）。
            val boosted = boostByUserFreq(merged, userFreqProvider())
            val memory = memoryProvider?.invoke()
            cands = if (memory == null) boosted else memory.adapt(buffer, boosted)
            candidateBuffer = buffer      // 阶段二十九：完整链路结果对齐当前 buffer
            // 绝不缓存降级空结果：分片未就绪时补齐后还要重新走完整链路
            if (shardReady) cacheCandidates(buffer, cands)
        }
        // 阶段二十六：只在输入真变化时重置；补刷新保留 page/highlight 并做边界钳制。
        if (bufferChanged) {
            page = 0
            highlight = 0
        } else {
            val count = pageCount
            if (count <= 0) page = 0 else if (page >= count) page = count - 1
            if (highlight >= pageSize) highlight = pageSize - 1
        }
    }

    /**
     * 阶段八：按用户选词次数稳定提权（越用越准）。
     *
     * 只做「同次数保持原有顺序」的稳定重排：索引作为最终 tiebreaker，
     * 保证 ③ 合并规则里的方案优先 / 词频降序在未被用户选过的词之间
     * 完全不被打乱；用户反复选的词才会跨方案提前。空快照时原样返回，
     * 与阶段七逐字节同行为。这是会话层排序，不改 Lexicon.lookup。
     */
    private fun boostByUserFreq(merged: List<Entry>, freq: Map<String, Int>): List<Entry> {
        if (freq.isEmpty() || merged.isEmpty()) return merged
        if (merged.none { (freq[it.word] ?: 0) > 0 }) return merged
        return merged.mapIndexed { index, entry -> index to entry }
            .sortedWith(compareByDescending<Pair<Int, Entry>> { freq[it.second.word] ?: 0 }
                .thenBy { it.first })
            .map { it.second }
    }

    /**
     * 阶段七：把连续字母缓存转成分音节显示串（nihaoya → ni'hao'ya），
     * 取排序最靠前的完整全拼方案；无完整方案时原样返回 buffer。
     * 纯展示用途，不改切分/查表结果，也不触碰桌面 core/session.py。
     */
    private fun pinyinDisplay(plans: List<PinyinSplitter.SplitPlan>, buf: String): String {
        if (buf.isEmpty()) return ""
        val full = plans.firstOrNull { it.indexKind == "pinyin" && !it.lastIsPrefix }
        return if (full != null && full.syllables.isNotEmpty())
            full.syllables.joinToString("'") else buf
    }

    /** 词库异步加载完成后由 ImeService 调用，补一次刷新。 */
    fun refresh(): SessionState {
        refreshCandidates()
        return state()
    }

    /** 下一页，循环到 0；无候选时不变。 */
    fun nextPage(): SessionState {
        if (pageCount > 0) {
            page = (page + 1) % pageCount
            highlight = 0
        }
        return state()
    }

    /** 上一页，循环到末页；无候选时不变。 */
    fun prevPage(): SessionState {
        if (pageCount > 0) {
            page = (page - 1 + pageCount) % pageCount
            highlight = 0
        }
        return state()
    }

    /** 按页内索引选词 → onCommit(word) → reset()。越界则忽略。 */
    fun select(index: Int): SessionState {
        if (index in 0 until pageSize) {
            val pos = page * pageSize + index
            if (pos < cands.size) finishSelection(cands[pos].word)
        }
        return state()
    }
    fun selectGlobal(pos: Int): SessionState {
        if (pos in cands.indices) finishSelection(cands[pos].word)
        return state()
    }

    /**
     * 阶段二十九：统一选词收尾。
     *  1. 输入记忆用 candidateBuffer（候选真正对应的拼音），不再污染学习数据；
     *  2. 若当前 buffer 比 candidateBuffer 长（sticky 过渡期用户又打了字母），
     *     只消费前缀，剩余字母保留为新的 composing 并立即重算候选 —— 不吞刚打的字。
     *  3. 其余情况与旧版一致：reset() 清干净。
     */
    private fun finishSelection(chosen: String) {
        onCommit(chosen)                       // commitText(word,1) 替换 composing 区域
        onWordSelected(chosen)                // 阶段八：累加用户词频
        onWordLearned(chosen, candidateBuffer) // 阶段二十九：按候选对应拼音记词
        val tail = if (candidateBuffer.isNotEmpty() &&
            buffer.length > candidateBuffer.length &&
            buffer.startsWith(candidateBuffer)
        ) buffer.substring(candidateBuffer.length) else ""
        if (tail.isNotEmpty()) {
            buffer = tail
            composing = true
            refreshCandidates()
        } else {
            reset()
        }
    }

    /** 阶段二十九：当前候选对应的拼音串（供自检与诊断）。 */
    fun candidateBuffer(): String = candidateBuffer

    /** ESC：清缓存、退出编辑态，不上屏。 */
    fun cancel(): SessionState {
        composing = false
        reset()
        return state()
    }

    /** 删缓存末位并重算候选；空缓存时不变（仍保持编辑态）。 */
    fun backspace(): SessionState {
        if (buffer.isNotEmpty()) {
            buffer = buffer.dropLast(1)
            refreshCandidates()
        }
        return state()
    }

    /** 清空缓存、候选、页、高亮；不改变 composing。 */
    fun reset(): SessionState {
        buffer = ""
        displayPinyin = ""
        pendingShardRefresh = false
        candidateBuffer = ""
        cands = emptyList()
        page = 0
        highlight = 0
        return state()
    }
}
