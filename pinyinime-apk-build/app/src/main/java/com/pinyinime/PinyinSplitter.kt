package com.pinyinime

import java.util.concurrent.atomic.AtomicReference

/**
 * PinyinSplitter.kt — 翻译自桌面 core/splitter.py（方案 1：纯 Kotlin 零依赖直译）。
 *
 * 音节表与桌面 core.splitter.SYLLABLES 完全一致（405 个），由构建前脚本从
 * core/splitter.py 导出，保证 Kotlin 与 Python 两侧切分行为一致。
 * SplitPlan.indexKind 决定 Lexicon 查哪套索引：pinyin → 音节串索引，
 * initials → 首字母串索引；两者统一做前缀匹配。
 *
 * 【约束 4 · 输入处理不阻塞 UI 线程】本阶段词库仅 773 条，
 * split + 前缀匹配为微秒级，故在 ImeService.onKey 的 UI 线程同步执行；
 * 不留模糊地带：将来词库扩展到 10 万级时，必须把 split()/lookup() 移到
 * 后台线程（ThreadPool 或 Coroutine），UI 线程只做 render，本类本身线程安全。
 *
 * 【阶段二十四 · 切分缓存】split 结果只由 letters 决定、返回列表只读，
 * 用容量 64 的访问序 LRU 缓存：连续按键/退格/翻页/去抖刷新重复切同一串时
 * 直接命中，DFS、方案排序与去重全部跳过。阶段二十五改 CAS 无锁读，线程安全。
 */
object PinyinSplitter {

    /** 标准拼音音节表（405 个），与 core.splitter.SYLLABLES 一致。 */
    val SYLLABLES: Set<String> = setOf(
        "a", "ai", "an", "ang", "ao", "ba", "bai", "ban", "bang", "bao",
        "bei", "ben", "beng", "bi", "bian", "biao", "bie", "bin", "bing", "bo",
        "bu", "ca", "cai", "can", "cang", "cao", "ce", "cen", "ceng", "cha",
        "chai", "chan", "chang", "chao", "che", "chen", "cheng", "chi", "chong", "chou",
        "chu", "chua", "chuai", "chuan", "chuang", "chui", "chun", "chuo", "ci", "cong",
        "cou", "cu", "cuan", "cui", "cun", "cuo", "da", "dai", "dan", "dang",
        "dao", "de", "dei", "den", "deng", "di", "dia", "dian", "diao", "die",
        "ding", "diu", "dong", "dou", "du", "duan", "dui", "dun", "duo", "e",
        "ei", "en", "eng", "er", "fa", "fan", "fang", "fei", "fen", "feng",
        "fo", "fou", "fu", "ga", "gai", "gan", "gang", "gao", "ge", "gei",
        "gen", "geng", "gong", "gou", "gu", "gua", "guai", "guan", "guang", "gui",
        "gun", "guo", "ha", "hai", "han", "hang", "hao", "he", "hei", "hen",
        "heng", "hong", "hou", "hu", "hua", "huai", "huan", "huang", "hui", "hun",
        "huo", "ji", "jia", "jian", "jiang", "jiao", "jie", "jin", "jing", "jiong",
        "jiu", "ju", "juan", "jue", "jun", "ka", "kai", "kan", "kang", "kao",
        "ke", "kei", "ken", "keng", "kong", "kou", "ku", "kua", "kuai", "kuan",
        "kuang", "kui", "kun", "kuo", "la", "lai", "lan", "lang", "lao", "le",
        "lei", "leng", "li", "lia", "lian", "liang", "liao", "lie", "lin", "ling",
        "liu", "long", "lou", "lu", "luan", "lun", "luo", "lv", "ma", "mai",
        "man", "mang", "mao", "me", "mei", "men", "meng", "mi", "mian", "miao",
        "mie", "min", "ming", "miu", "mo", "mou", "mu", "na", "nai", "nan",
        "nang", "nao", "ne", "nei", "nen", "neng", "ni", "nian", "niang", "niao",
        "nie", "nin", "ning", "niu", "nong", "nou", "nu", "nuan", "nuo", "nv",
        "o", "ou", "pa", "pai", "pan", "pang", "pao", "pei", "pen", "peng",
        "pi", "pian", "piao", "pie", "pin", "ping", "po", "pou", "pu", "qi",
        "qia", "qian", "qiang", "qiao", "qie", "qin", "qing", "qiong", "qiu", "qu",
        "quan", "que", "qun", "ran", "rang", "rao", "re", "ren", "reng", "ri",
        "rong", "rou", "ru", "rua", "ruan", "rui", "run", "ruo", "sa", "sai",
        "san", "sang", "sao", "se", "sen", "seng", "sha", "shai", "shan", "shang",
        "shao", "she", "shen", "sheng", "shi", "shou", "shu", "shua", "shuai", "shuan",
        "shuang", "shui", "shun", "shuo", "si", "song", "sou", "su", "suan", "sui",
        "sun", "suo", "ta", "tai", "tan", "tang", "tao", "te", "teng", "ti",
        "tian", "tiao", "tie", "ting", "tong", "tou", "tu", "tuan", "tui", "tun",
        "tuo", "wa", "wai", "wan", "wang", "wei", "wen", "weng", "wo", "wu",
        "xi", "xia", "xian", "xiang", "xiao", "xie", "xin", "xing", "xiong", "xiu",
        "xu", "xuan", "xue", "xun", "ya", "yan", "yang", "yao", "ye", "yi",
        "yin", "ying", "yo", "yong", "you", "yu", "yuan", "yue", "yun", "za",
        "zai", "zan", "zang", "zao", "ze", "zei", "zen", "zeng", "zha", "zhai",
        "zhan", "zhang", "zhao", "zhe", "zhen", "zheng", "zhi", "zhong", "zhou", "zhu",
        "zhua", "zhuai", "zhuan", "zhuang", "zhui", "zhun", "zhuo", "zi", "zong", "zou",
        "zu", "zuan", "zui", "zun", "zuo"
    )

    /** 所有「某音节的真前缀」，用于判定末段是否为未完成音节（nih → ni/h）。 */
    private val STRICT_PREFIXES: Set<String> = buildSet {
        for (s in SYLLABLES) {
            for (i in 1 until s.length) add(s.substring(0, i))
        }
    }

    /** 所有可作末前缀的段：真前缀 ∪ 完整音节（完整音节也可能有更长同前缀音节，如 ni→nian）。 */
    private val PREFIXABLE: Set<String> = STRICT_PREFIXES + SYLLABLES

    /**
     * 一种切分方案。
     * syllables: 音节序列或首字母序列
     * isAbbrev: 是否简拼方案（等价于 indexKind == "initials"）
     * lastIsPrefix: 末段是否为未完成音节前缀（影响 Lexicon 前缀边界规则）
     * indexKind: "pinyin" 走音节串索引 / "initials" 走首字母串索引
     */
    data class SplitPlan(
        val syllables: List<String>,
        val isAbbrev: Boolean,
        val lastIsPrefix: Boolean,
        val indexKind: String
    ) {
        /** '/' 连接各段，供 Lexicon 前缀匹配，如 ni/hao、n/h。 */
        fun key(): String = syllables.joinToString("/")
    }

    /** 仅允许非空纯小写 a-z 串。 */
    fun isLegalLetters(letters: String): Boolean {
        if (letters.isEmpty()) return false
        return letters.all { it in 'a'..'z' }
    }

    /** 返回按方案优先序排列的切分列表；非法/空输入返回空表。 */
    /**
     * 阶段二十五：切分方案缓存改 **copy-on-write 无锁读**（AtomicReference 指向
     * 不可变 LinkedHashMap 快照，容量 64）。后台分片回调与按键线程并发访问时
     * 不再争用旧版同步锁；写路径才拷贝小表并 CAS 替换。
     */
    private val planCacheRef = AtomicReference<Map<String, List<SplitPlan>>>(emptyMap())

    /** CAS 写入访问序 LRU 快照（命中/写入移到表尾，超限淘汰表头）。 */
    private fun cachePlans(letters: String, plans: List<SplitPlan>) {
        while (true) {
            val old = planCacheRef.get()
            val next = LinkedHashMap(old)
            next.remove(letters)
            next[letters] = plans
            while (next.size > 64) next.remove(next.keys.iterator().next())
            if (planCacheRef.compareAndSet(old, next)) return
        }
    }

    fun split(letters: String): List<SplitPlan> {
        if (!isLegalLetters(letters)) return emptyList()
        planCacheRef.get()[letters]?.let { return it }
        val plans = mutableListOf<SplitPlan>()
        // 1) 全拼方案：DFS 逐段切合法音节，允许末段为未完成前缀
        dfs(letters, 0, emptyList(), plans)
        // 2) 简拼方案：每个字母视为一个音节首字母；末段同样可继续延伸
        plans.add(SplitPlan(letters.map { it.toString() }, true, true, "initials"))
        // 方案优先序：全拼 > 简拼；完整切分 > 末前缀；段数少 > 段数多
        val sorted = plans.sortedWith(
            compareBy<SplitPlan>(
                { if (it.indexKind == "pinyin") 0 else 1 },
                { if (!it.lastIsPrefix) 0 else 1 },
                { it.syllables.size }
            )
        )
        // 去重（保序）
        val seen = HashSet<SplitPlan>()
        val unique = mutableListOf<SplitPlan>()
        for (p in sorted) {
            if (seen.add(p)) unique.add(p)
        }
        cachePlans(letters, unique)
        return unique
    }

    /** 回溯切分：非末段必须是完整音节；末段可为音节前缀。 */
    private fun dfs(s: String, i: Int, parts: List<String>, out: MutableList<SplitPlan>) {
        if (i == s.length) {
            if (parts.isNotEmpty()) out.add(SplitPlan(parts, false, false, "pinyin"))
            return
        }
        for (j in (i + 1)..s.length) {
            val seg = s.substring(i, j)
            if (SYLLABLES.contains(seg)) {
                dfs(s, j, parts + seg, out)
            }
            if (j == s.length && PREFIXABLE.contains(seg)) {
                // 末段是未完成音节前缀，例如 nih → ("ni", "h")
                out.add(SplitPlan(parts + seg, false, true, "pinyin"))
            }
        }
    }
}
