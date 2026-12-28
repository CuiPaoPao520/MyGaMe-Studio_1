package com.pinyinime

import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.graphics.Color
import android.inputmethodservice.InputMethodService
import android.os.Handler
import android.os.Looper
import android.util.Log
import android.view.KeyEvent
import android.view.View
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.Toast
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicLong

/**
 * ImeService.kt — 路线 A：InputMethodService 子类，系统级真 IME。
 *
 * 【约束 1 · composing text 策略】选「setComposingText + commitText 替换」：
 *  - 每次 feed 后调 setComposingText(state.buffer, 1)，拼音带下划线显示在
 *    当前输入框里，用户打 nihao 到按 1 之前始终有反馈；
 *  - 选词时由 ImeSession.onCommit 回调调 commitText(word, 1) 替换 composing 区域；
 *  - ESC / 取消时 buffer 为空，setComposingText("", 1) 清掉下划线拼音。
 *  不用「只 commitText 不 setComposingText」的哑巴方案。
 *
 * 【阶段五修复 · 候选栏遮挡输入框（真机反馈）】
 * 阶段四用系统 candidates view 通道（onCreateCandidatesView + setCandidatesViewShown）
 * 时，真机上候选栏一出现，framework 就在 IME 窗口里额外挂一层 candidates frame：
 *  - 应用窗口被二次 adjustResize，聊天输入框被顶成屏幕顶部一条白线甚至挤出可视区；
 *  - 候选栏随「有无候选」显示/隐藏，IME 窗口高度来回变化，输入框跟着跳动。
 * 微信输入法等主流输入法不依赖该通道，而是把候选栏与键盘放在同一个 InputView 里。
 * 现改为：onCreateCandidatesView() 返回 null 彻底关闭系统候选通道，
 * onCreateInputView() 返回一个垂直 LinearLayout 根容器，顶部是**固定 44dp 常驻**
 * 的 CandidateBar、下面是 MinimalKeyboardView；候选栏与键盘仍是两个独立类、
 * 候选栏仍是只 render 的薄壳，但同属一个窗口、总高度恒定，应用窗口只被压缩一次，
 * 输入框始终完整可见。所有 setCandidatesViewShown 调用已删除。
 *
 * 【阶段四保留 · onEvaluateFullscreenMode】仍返回 false，禁止 extract 全屏模式；
 * 词库后台加载完成回调 session.refresh() 走同一个 applyComposingAndRender，
 * 自然触发「重新查候选 + 重新 render」，闭环补齐首次快速输入。
 *
 * 【约束 3 · 词库加载时机】后台 Thread + @Volatile 标志位懒加载，首次
 * onStartInputView 触发；加载完成前降级为无候选但不崩溃，完成后主线程补刷新。
 * 【约束 4 · 不阻塞 UI 线程】3 万条规模下 handleKey 同步切分/查表（毫秒级以下）；
 * 注释明确「扩展 10 万词库时必须把 split/lookup 移到后台，UI 线程只做 render」。
 *
 * 【阶段四交互】中/英模式、Shift 大小写、?123 符号页、长按连删、
 * 依 EditorInfo.imeOptions 的回车/发送/搜索文字、候选点击/翻页/清空，
 * 全部在本类装配；ImeSession/PinyinSplitter/Lexicon 核心算法零改动。
 *
 * 【阶段六交互】键盘三页（LETTERS/SYMBOLS/MORE）切换、Shift 双击大写锁定、
 * 长按字母弹字符选择、长按空格调 showInputMethodPicker() 切系统输入法、
 * 中英状态与键盘双向同步；组句/单字降级由 ImeSession.refreshCandidates
 * 追加 Composer.compose 结果，长拼音串（nihaoyama）不再候选空白。
 *
 * 【阶段七 · 体验迭代 v1.0.1】候选栏横滑 + 分隔线 + 按压反馈 + 分音节拼音显示
 * +「⌄」收起键盘；键盘行高/圆角/字号微调；词库 50773 条；
 * 版本按 tools/bump_version.py 每次 +0.0.1（1.0.9 → 1.1.0）。
 *
 * 【阶段八 · v1.0.2 深度优化】词库 80773 条；UserLexicon 用户词频学习
 * （选词累加、稳定提权，越用越准）；中英模式 SharedPreferences 持久化；
 * 空格键动态「选词/空格」文案、回车长按换行；Lexicon 单方案命中上限
 * 保证 8 万词库下 UI 线程查表成本有上界。核心算法与窗口高度约束不变。
 *
 * 【阶段九 · v1.0.3 截图复刻】词库 120773 条；候选栏拆成 20dp 拼音行 +
 * 36dp 横滑候选行（首项微信绿高亮、∨ 展开全量候选、「词」键同义），
 * 键盘功能行复刻 123 / 😀 / ，/ 空格(麦克风) / 中英 / 确定，
 * 中文态键面大写 + 「词」键、英文态保留 ⇧ Shift。总高仍恒定 56dp + 4 行。
 *
 * 【阶段十 · v1.0.4 质量打磨】不堆词库规模，修真实质量隐患：
 *  - Lexicon.matchPlan 由「字典序截断」改为「全部命中按词频取 topN」，
 *    杜绝宽前缀下字典序靠后的高频词被漏掉；
 *  - UserLexicon 内存缓存、ImeSession 缓存 allWords，去掉每按键的
 *    prefs.all 读取与全量候选 map；
 *  - onStartInputView 非 restarting 时清残留 composing，输入框不串台；
 *  - onKeyDown 支持物理键盘 1-9 选词 / DEL 删缓存；
 *  - Lexicon.load 增加单行损坏防御，坏行跳过不拖垮整库。
 * 核心算法、③ 合并规则、窗口高度约束均不变。
 *
 * 【阶段十一 · v1.0.5 精细打磨】按真机截图做小改，不重构、不扩词库：
 * 字母键默认小写、Shift 标准 ⇧/⇪（单击切/双击锁/激活高亮），「词」入口
 * 收敛到候选栏 ∨；动作键按 imeOptions/actionId 动态显示发送/搜索/前往/回车，
 * buffer 非空先上屏候选或原样拼音再执行 action，空则直接 action 并兜底换行；
 * 空格编辑态「选词」/非编辑态「空格」、隐藏无实现的麦克风图标；
 * 候选栏右侧按钮收敛为 X / < 1/5 > / ∨(∧) / 收起，均带语义说明。
 *
 * 【阶段十二 · v1.0.6 剪贴板 + 词库拓展】词库 120773 → 160773 条；
 * 新增 ClipboardBoard（前台监听系统剪贴板、内存历史 12 条、去重/截断/清空），
 * 键盘新增 CLIPBOARD 页与 📋 入口，点击历史条目走 onText 上屏
 * （中文态会先提交未上屏拼音）。4 行高度与 IME 窗口高度均不变。
 *
 * 【阶段十三 · v1.0.7 交互 + 视觉精修】退格键长按上滑触发 onClearAllInput：
 * 先清拼音缓存/composing，再 deleteSurroundingText 清空输入框全部内容，
 * 失败兜底 selectAll + commitText("")；键盘改为 10dp 圆角白键 + 浅描边 +
 * 中黑体字母、微信绿动作键、与候选栏同色系分层，4 行结构/权重/窗口高度不变。
 *
 * 【阶段十四 · v1.0.8 体验精修】按键音/振动反馈走 SharedPreferences 开关
 * （由键盘 KeyTextView.performClick 统一触发）；中文态双击空格出句号「。」
 * （300ms、开关可关、失败不影响输入）；设置页补齐三个开关。
 * 词库、核心算法、composing 策略、窗口高度均不变。
 *
 * 【阶段十五 · v1.0.9 按截图复刻布局风格】顶部圆形工具栏（＋📋😀123 文A ∨）
 * 与拼音行共用 44dp 复合层，候选栏总高 80dp 恒定；键盘功能行改 6 键
 * （123/😀/，。复合/宽空格/中英复合/换行），功能键灰蓝、底色浅灰紫、
 * 中英键大小字复合、动作键默认「换行」。窗口高度一次性变化后恒定，
 * 输入框仍不被遮挡。
 *
 * 【阶段十六 · v1.1.0 深度还原】顶部圆标 6→8（新增 ⋯更多符号页、⌨输入法选择，
 * 均复用已有能力）；候选行空闲态改「常用标点快捷条」复合层，快捷标点走 onText；
 * 键盘行高 50→54dp、圆角 11dp。80dp 候选栏 + 4 行键盘的高度仍一次性恒定。
 *
 * 【阶段十七 · v1.1.1 1:1 复刻截图】顶部 8 枚圆标换自绘线性图标、
 * 键盘 Shift/退格/麦克风换自绘图标、字母键面默认大写 QWERTY、
 * 「中/英」上下两行、逗号复合键「·/，」、行高 58dp；
 * 新增设置开关 KEY_KEY_FACE_UPPER 可回退小写键面。80dp + 4 行高度仍恒定。
 *
 * 配置（候选数、字号）走 SharedPreferences，由 SettingsActivity 写入。
 * 【沙盒不可验证，需本地 Android Studio 验证】
 */
class ImeService : InputMethodService() {

    companion object {
        const val PREFS = "pinyinime_prefs"
        const val KEY_PAGE_SIZE = "page_size"
        const val KEY_FONT_SIZE = "font_size"
        const val KEY_CHINESE_MODE = "chinese_mode"   // 阶段八：中英模式持久化
        /** 阶段十四：设置页开关，由 SettingsActivity 写入。 */
        const val KEY_KEY_SOUND = "key_sound"
        const val KEY_KEY_HAPTIC = "key_haptic"
        const val KEY_DOUBLE_SPACE_PERIOD = "double_space_period"
        /** 阶段十七：1:1 复刻的大写键面开关，默认 true（截图风格）。 */
        const val KEY_KEY_FACE_UPPER = "key_face_upper"
        /** 阶段二十一：繁体输出开关，由工具栏「繁」与设置页共同写入。 */
        const val KEY_TRADITIONAL_MODE = "traditional_mode"
        /** 阶段二十三：输入记忆 / 自适应输入体验开关，设置页写入。 */
        const val KEY_INPUT_MEMORY = "input_memory"
        private const val ASSET = "lexicon.txt"
        /** 阶段十八：上滑清空分批删除的单批字符数与最大轮数（小 IPC、不卡重写）。 */
        private const val CLEAR_CHUNK = 2048
        private const val CLEAR_MAX_ROUNDS = 16
        /** 阶段二十：词库加载后台线程里预热的常用首字母分片（配合 Lexicon 的 pinned）。 */
        private val PREFETCH_LETTERS = listOf("n", "s", "z", "c", "y", "j")
        /** 阶段二十四：分片加载完成后的候选刷新去抖降到 16ms（约一帧），
         *  连续多次 onShardLoaded 仍合并，但候选补齐不再多等 24ms。 */
        private const val SHARD_REFRESH_DEBOUNCE_MS = 16L
    }

    @Volatile private var loadedLexicon: Lexicon? = null
    @Volatile private var lexiconLoaded = false
    private var loadingStarted = false
    private val mainHandler = Handler(Looper.getMainLooper())
    /** 阶段二十：单线程后台执行器，专职解析分片；按键 UI 线程永不解析 assets。 */
    private val shardExecutor = Executors.newSingleThreadExecutor { r ->
        Thread(r, "pinyinime-shard-loader").apply { isDaemon = true }
    }
    /** 阶段二十四：按键触发的分片加载通道扩为 2 线程，连续切换冷门首字母
     *  （如 q→x→r）并行解析，不再排队等前一个分片；snapshot 替换有 buildLock 保护。 */
    private val priorityShardExecutor = Executors.newFixedThreadPool(4) { r ->
        Thread(r, "pinyinime-shard-priority").apply { isDaemon = true }
    }
    /**
     * 阶段二十五：输入序号。高频连打时分片回调可能滞后于当前输入；
     * 回调携带就绪瞬间的序号，刷新时已变号则走去抖合并，不为过期 buffer 全量重算。
     */
    private val typingGen = AtomicLong(0L)
    /** 阶段二十九：已提示过的失败分片，避免每次就绪回调重复弹 Toast。 */
    private val shardFailureNotified = HashSet<String>()
    /** 阶段二十：分片就绪后去抖刷新候选，避免连续加载触发多次全量重算。 */
    private val shardRefresh = Runnable {
        if (lexiconLoaded) {
            // 阶段二十四：分片状态变化 → 候选缓存失效后再补一次（绝不复用降级空结果）
            session.invalidateCandidateCache()
            applyComposingAndRender(session.refresh())
        }
    }

    private lateinit var prefs: SharedPreferences
    /** 阶段八：用户词频（越用越准），SharedPreferences 异步落盘。 */
    private lateinit var userLex: UserLexicon
    /** 阶段十二：剪贴板历史（内存态），IME 前台期间监听系统剪贴板。 */
    private lateinit var clipboard: ClipboardBoard
    /** 阶段二十三：输入记忆（拼音习惯 / 上下文接龙 / 自造词扩充）。 */
    private lateinit var inputMemory: InputMemory
    /**
     * 阶段二十六 · 候选词闪烁修复（服务层）：上次渲染签名。
     * 词库发布、分片就绪、去抖刷新都会走 applyComposingAndRender(session.refresh())，
     * 若画面状态没变（buffer/候选/页码/高亮/模式全同）就整段跳过，
     * 不再重复 setComposingText + render，杜绝「旧候选→空→新候选」的可见闪烁。
     */
    private var lastRenderSignature = ""
    /** 阶段二十六：上次 setComposingText 的 buffer，同值不重绘 composing 区域。 */
    private var lastComposingBuffer: String? = null

    /** 阶段二十六：影响画面的状态签名（含展开态与中英模式）。 */
    private fun renderSignature(state: SessionState): String = buildString {
        append(chineseMode).append('|').append(state.buffer).append('|')
        append(state.composing).append('|').append(state.page).append('|')
        append(state.pageCount).append('|').append(state.highlight).append('|')
        append(state.displayPinyin).append('|')
        append(state.candidates.joinToString("\u0001")).append('|')
        append(state.allCandidates.joinToString("\u0001")).append('|')
        // 阶段三十：逐字态 built 变化必须触发 composing 刷新，否则已选字不显示
        append(state.stepwise).append('|').append(state.built).append('|')
        append(candidateBar?.isExpanded() == true)
    }

    private var candidateBar: CandidateBar? = null
    private var keyboard: MinimalKeyboardView? = null
    /** 阶段五：候选栏 + 键盘的共用根容器，二者处于同一个 InputView 窗口。 */
    private var inputRoot: LinearLayout? = null
    /** 阶段二十一：键盘与两个工具面板共用的等高层，只切 visibility 不改窗口高度。 */
    private var panelFrame: FrameLayout? = null
    private var keyboardModePanel: KeyboardModePanel? = null
    private var textToolsPanel: TextToolsPanel? = null
    private lateinit var session: ImeSession

    /** 中文拼音模式（true）/ 英文直出模式（false），与键盘上的「中/英」键同步。 */
    private var chineseMode = true
    /** 阶段二十一：繁体输出（工具栏「繁」切换，持久化，只影响上屏文本）。 */
    private var traditionalMode = false
    /** 阶段二十三：输入记忆开关，applyConfig 热更新，避免每键读 prefs。 */
    private var memoryEnabled = true
    private var editorInfo: EditorInfo? = null
    /** 阶段十四：中文态双击空格出句号的时间戳；其它路径一律复位避免误判。 */
    private var lastSpaceMs = 0L

    override fun onCreate() {
        super.onCreate()
        prefs = getSharedPreferences(PREFS, MODE_PRIVATE)
        userLex = UserLexicon(this)
        clipboard = ClipboardBoard(this)
        inputMemory = InputMemory(this)
        clipboard.start { mainHandler.post { keyboard?.refreshClipboard() } }
        chineseMode = prefs.getBoolean(KEY_CHINESE_MODE, true)  // 阶段八：记住上次中/英
        traditionalMode = prefs.getBoolean(KEY_TRADITIONAL_MODE, false)  // 阶段二十一
        memoryEnabled = prefs.getBoolean(KEY_INPUT_MEMORY, true)          // 阶段二十三
        session = ImeSession(
            lexiconProvider = { if (lexiconLoaded) loadedLexicon else null },
            onCommit = { word ->
                // 约束 1：commitText(word, 1) 替换 setComposingText 建立的 composing 区域；
                // 阶段二十一：繁体模式下先做逐字转换，候选生成与词库完全不动。
                currentInputConnection?.commitText(maybeTraditional(word), 1)
            },
            userFreqProvider = { userLex.snapshot() },
            onWordSelected = { word ->
                userLex.record(word)
                session.invalidateCandidateCache()   // 阶段二十四：提权变化 → 缓存失效
            },
            // 阶段二十三：选词上屏前记录 (词, 拼音)，供自造词扩充与自适应提权
            memoryProvider = { if (memoryEnabled) inputMemory else null },
            onWordLearned = { word, pinyin ->
                if (memoryEnabled) inputMemory.record(word, pinyin)
                session.invalidateCandidateCache()   // 阶段二十四：自适应分变化 → 缓存失效
            }
        )
        // 阶段十八：语音输入回调桥（同进程，无强引用泄漏）
        VoiceBridge.deliver = { text -> deliverVoiceText(text) }
        VoiceBridge.onListeningStateChanged = { active ->
            mainHandler.post { keyboard?.setVoiceActive(active) }
        }
        VoiceBridge.onPartialText = { _ -> }
        applyConfig()
    }

    /**
     * 阶段四修复点 1：禁止 extract 全屏模式。
     * 全屏模式下 framework 走 ExtractEditText 通道，候选栏不会显示在键盘上方。
     */
    override fun onEvaluateFullscreenMode(): Boolean = false

    /**
     * 阶段五：一次性创建并缓存 候选栏 + 键盘 + 根容器。
     * framework 可能多次回调 onCreateInputView，全部复用同一组实例。
     */
    private fun ensureViews() {
        if (candidateBar == null) {
            // 阶段二十六：新候选栏实例必须强制下一帧完整渲染，签名不能沿用旧实例
            lastRenderSignature = ""
            lastComposingBuffer = null
            candidateBar = CandidateBar(this).apply {
                onCandidateClick = { index ->
                    // 阶段九：∨ 展开态用全量下标，正常态用页内下标
                    applyComposingAndRender(
                        if (candidateBar?.isExpanded() == true) session.selectGlobal(index)
                        else session.select(index)
                    )
                }
                onPageClick = { next ->
                    applyComposingAndRender(if (next) session.nextPage() else session.prevPage())
                }
                onClear = {
                    applyComposingAndRender(session.reset())
                }
                onExpand = { this@ImeService.onExpandCandidates() }
                onHide = { this@ImeService.requestHideSelf(0) }
                // 阶段十五：顶部圆形工具栏 6 入口，全部复用已有能力
                onOpenSettings = { this@ImeService.openSettings() }
                onOpenClipboard = { this@ImeService.keyboard?.openClipboardPage() }
                onOpenEmoji = { this@ImeService.keyboard?.showEmojiPicker() }
                onOpenSymbols = { this@ImeService.keyboard?.openSymbolsPage() }
                onToggleChinese = { this@ImeService.keyboard?.toggleChineseMode() }
                // 阶段十六：补齐 8 圆标 + 空闲态标点快捷条
                onOpenMoreSymbols = { this@ImeService.keyboard?.openMorePage() }
                onSwitchKeyboard = { this@ImeService.onSwitchKeyboard() }
                onQuickText = { text -> this@ImeService.onText(text) }
                // 阶段二十一：文字整理 / 语音转文字 / 键盘模式 / 繁简转换
                onTextTools = { this@ImeService.showTextToolsPanel() }
                onVoiceToText = { this@ImeService.startVoiceInput() }
                onKeyboardMode = { this@ImeService.showKeyboardModePanel() }
                onToggleTraditional = { this@ImeService.toggleTraditionalMode() }
                render(session.state())       // 创建即渲染，避免空白栏
            }
        }
        if (keyboard == null) {
            keyboard = MinimalKeyboardView(this).apply {
                setEnterLabel(this@ImeService.editorActionLabel(editorInfo))
                this.setChineseMode(this@ImeService.chineseMode)
                onLetter = { ch -> this@ImeService.onLetter(ch) }
                onText = { text -> this@ImeService.onText(text) }
                onSpace = { this@ImeService.onSpace() }
                onBackspace = { this@ImeService.onBackspace() }
                onEnter = { this@ImeService.onEnter() }
                onModeChanged = { cn -> this@ImeService.setChineseMode(cn) }
                onSwitchKeyboard = { this@ImeService.onSwitchKeyboard() }
                // 阶段十八：长按空格由「切换输入法」改为真正的语音输入
                onVoiceInput = { this@ImeService.startVoiceInput() }
                // 阶段十八：键盘页变化 → 顶部圆标高亮对应入口
                onPageChanged = { page -> this@ImeService.syncActiveTool(page) }
                onEnterLongPress = { this@ImeService.onEnterLongPress() }
                // 阶段十二：剪贴板页数据/点击上屏/清空
                clipboardProvider = { this@ImeService.clipboard.history() }
                onClipboardItem = { text -> this@ImeService.onText(text) }
                onClipboardClear = { this@ImeService.clipboard.clear() }
                // 阶段二十三：横排目录 × 精准删除单条 + 输入记忆目录
                onClipboardRemove = { index -> this@ImeService.clipboard.removeAt(index) }
                memoryWordsProvider = { this@ImeService.inputMemory.recentWords(12) }
                onMemoryItem = { text -> this@ImeService.onText(text) }
                onMemoryRemove = { word ->
                    this@ImeService.inputMemory.forget(word)
                    this@ImeService.session.invalidateCandidateCache()
                }
                // 阶段十三：退格键上滑清空整个输入框
                onClearAllInput = { this@ImeService.onClearAllInput() }
            }
        }
        if (inputRoot == null) {
            // 阶段十五：高度恒定 候选栏 80dp（工具栏/拼音行 44 + 候选行 36）+ 键盘
            // WRAP_CONTENT（阶段十六 4 行 × 54dp + padding）。顶部复合层只切 visibility，
            // 不随「有无候选 / 展开态 / 工具栏」变化，输入框不会被二次挤没。
            val barHeight = (80 * resources.displayMetrics.density + 0.5f).toInt()
            // 阶段二十一：键盘区固定高度 = 4 行 × 58dp + 上下 padding(7+8)，
            // 两个工具面板同高叠在 FrameLayout 内，切换面板绝不改变窗口总高。
            val keysHeight = (4 * 58 + 7 + 8) * resources.displayMetrics.density + 0.5f
            val frame = FrameLayout(this)
            frame.addView(keyboard, FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT))
            keyboardModePanel = KeyboardModePanel(
                this,
                onClose = { hideToolPanels() },
                onMode = { name -> onModeRequested(name) },
                onManage = { openSettings(); hideToolPanels() }
            ).apply { visibility = View.GONE }
            textToolsPanel = TextToolsPanel(
                this,
                onClose = { hideToolPanels() },
                onAction = { action -> performTextAction(action) }
            ).apply { visibility = View.GONE }
            frame.addView(keyboardModePanel, FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT))
            frame.addView(textToolsPanel, FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT))
            panelFrame = frame
            inputRoot = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                setBackgroundColor(Color.parseColor("#E8EAF1"))
                addView(candidateBar, LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT, barHeight))
                addView(frame, LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT, keysHeight.toInt()))
            }
            applyConfig()
            syncActiveTool("LETTERS")
        }
    }

    /** 阶段五：返回内嵌候选栏的根容器（同一个 IME 窗口）。 */
    override fun onCreateInputView(): View {
        ensureViews()
        return inputRoot!!
    }

    /**
     * 阶段五：关闭系统候选栏通道。
     * 返回 null 后 framework 不再创建 mCandidatesFrame，也就不会在候选出现时
     * 额外抬高 IME 窗口、把应用输入框 resize/pan 出可视区。
     */
    override fun onCreateCandidatesView(): View? = null

    override fun onStartInput(info: EditorInfo?, restarting: Boolean) {
        super.onStartInput(info, restarting)
        editorInfo = info
        ensureLexiconLoaded()
        keyboard?.setEnterLabel(editorActionLabel(info))
        // 某些 ROM 收起再弹出键盘时只回调 onStartInput 而不重发 onStartInputView，
        // 这里维持编辑态，避免字母被当成非编辑态直接透传上屏。
        if (chineseMode) session.activate() else session.cancel()
    }

    override fun onStartInputView(info: EditorInfo?, restarting: Boolean) {
        super.onStartInputView(info, restarting)
        editorInfo = info ?: editorInfo
        applyConfig()
        hideToolPanels()                 // 阶段二十一：切换输入框不残留工具面板
        // 阶段十二：键盘已可见（IME 前台），此时读剪贴板合规，
        // 把用户刚在别处复制的文本并入历史；若正停留在剪贴板页即时刷新。
        clipboard.capture()
        keyboard?.refreshClipboard()
        // 阶段十 · 质量修复：切换到新输入框时清掉上一输入框残留的拼音缓存与
        // composing 文本，避免「在 A 框打到一半、点 B 框后拼音串台」。
        // restarting=true（同一输入框配置变化）时保留正在输入的内容。
        if (!restarting) {
            session.reset()
            currentInputConnection?.setComposingText("", 1)
            lastComposingBuffer = null      // 阶段二十六：清 composing 后允许下次重设
        }
        ensureLexiconLoaded()                 // 约束 3：懒加载，非 onCreate
        keyboard?.setEnterLabel(editorActionLabel(editorInfo))
        if (chineseMode) session.activate() else session.cancel()
        applyComposingAndRender(session.state())
        // 阶段十八：语音识别完成时输入框焦点可能还没回来，InputConnection 为空；
        // 此时 deliverVoiceText 会把文本暂存到 VoiceBridge.pendingText，
        // 等回到输入框的 onStartInputView 在这里补一次上屏，绝不丢结果。
        VoiceBridge.pendingText?.let {
            VoiceBridge.pendingText = null
            deliverVoiceText(it)
        }
    }

    /**
     * 阶段十 · 完整性：外接蓝牙/物理键盘（或模拟器硬键盘）时，数字 1-9
     * 直接选当前页候选、DEL 删拼音缓存，与桌面端「数字选词」语义一致。
     * 只在中文编辑态 + 有候选时拦截 1-9；其余键交回框架，不破坏透传。
     */
    override fun onKeyDown(keyCode: Int, event: KeyEvent): Boolean {
        if (chineseMode && session.state().buffer.isNotEmpty()) {
            if (keyCode in KeyEvent.KEYCODE_1..KeyEvent.KEYCODE_9) {
                val idx = keyCode - KeyEvent.KEYCODE_1
                val st = session.state()
                if (idx < st.candidates.size) {
                    applyComposingAndRender(session.select(idx))
                    return true
                }
            }
            if (keyCode == KeyEvent.KEYCODE_DEL) {
                applyComposingAndRender(session.backspace())
                return true
            }
        }
        return super.onKeyDown(keyCode, event)
    }

    /** 阶段十二：服务销毁时注销剪贴板监听，避免泄漏。 */
    override fun onDestroy() {
        if (::clipboard.isInitialized) clipboard.stop()
        mainHandler.removeCallbacks(shardRefresh)
        shardExecutor.shutdownNow()
        priorityShardExecutor.shutdownNow()
        VoiceBridge.clear()
        super.onDestroy()
    }

    override fun onWindowShown() {
        super.onWindowShown()
        // 键盘窗口可见期间维持中文编辑态：防止 framework 复用 InputView 后
        // composing=false 导致拼音字母串裸奔进输入框。
        if (chineseMode) session.activate()
    }

    override fun onFinishInputView(finishingInput: Boolean) {
        // 收起键盘：清 composing 并退出编辑态，不留残留下划线拼音
        currentInputConnection?.setComposingText("", 1)
        lastComposingBuffer = null          // 阶段二十六：收起键盘后允许下次重设
        session.deactivate()
        hideToolPanels()                 // 阶段二十一：收起键盘时面板一并收起
        super.onFinishInputView(finishingInput)
    }

    /**
     * 约束 3 实现：后台 Thread + @Volatile 标志位。
     * 加载失败时 Toast 提示、loadedLexicon 保持 null，后续输入降级为空候选。
     */
    private fun ensureLexiconLoaded() {
        if (lexiconLoaded || loadingStarted) return
        loadingStarted = true
        Thread({
            val lex = try {
                Lexicon.load(this, ASSET)
            } catch (e: Exception) {
                null
            }
            // 阶段二十二 · P0：先发布，再异步预热。
            // 旧版把 attachLoader(prefetch=6片) 同步放在发布之前，6 片解析 +
            // 每片全量重建排序累计 3~7 秒，期间 lexiconLoaded=false 全程无候选，
            // 正是「打完字候选栏延迟 3~7 秒才出文字」的根因。
            // 现在 load() 只读 manifest（几百字节）即刻返回并发布；预热由
            // attachLoader 异步提交到单线程后台执行器，不阻塞发布也不占 UI 线程。
            loadedLexicon = lex
            lexiconLoaded = true
            if (lex != null) {
                lex.attachLoader(
                    executor = { name -> shardExecutor.execute { lex.loadShardSync(name) } },
                    onLoaded = {
                        val gen = typingGen.get()
                        mainHandler.post { onShardLoadedRefresh(gen) }
                    },
                    prefetch = PREFETCH_LETTERS,
                    // 阶段二十九：原子配额由 Lexicon.requestShard 统一归还，
                    // 执行器包装不再重复 decrement（避免双减）
                    priority = { name -> priorityShardExecutor.execute {
                        lex.loadShardSync(name)
                    } }
                )
            }
            mainHandler.post {
                if (lex == null) {
                    Toast.makeText(this, "assets/lexicon.txt 读取失败，候选不可用", Toast.LENGTH_SHORT).show()
                }
                // 阶段四修复点 4：加载完成走统一渲染路径 → 重新查候选 + 重新 show
                applyComposingAndRender(session.refresh())
            }
        }, "lexicon-loader").start()
    }

    // ---------- 阶段四：键盘交互 ----------

    /** 字母键：中文模式转小写入拼音引擎；英文模式按 Shift 结果直接上屏。 */
    private fun onLetter(ch: String) {
        if (!chineseMode) {
            currentInputConnection?.commitText(ch, 1)
            return
        }
        handleKey(ch.lowercase())
    }

    /** 符号/数字/长按扩展字符：先把未上屏的拼音原样提交，再送符号。 */
    private fun onText(text: String) {
        if (chineseMode && session.state().buffer.isNotEmpty()) commitRawBuffer()
        currentInputConnection?.commitText(maybeTraditional(text), 1)
        // 阶段二十三：剪贴板/表情/文本上屏也进入输入记忆（更新接龙与最近词）
        if (memoryEnabled) inputMemory.record(text)
        session.invalidateCandidateCache()           // 阶段二十四：接龙上下文变化
    }

    /**
     * 阶段十三 · 退格键上滑：清空当前输入框**全部内容**（不只是 composing 拼音）。
     *
     * 顺序：先清掉拼音缓存/composing，避免 deleteSurroundingText 与 composing
     * 区域冲突；再用 InputConnection 的 getTextBeforeCursor/getTextAfterCursor
     * 取光标两侧实际文本长度，deleteSurroundingText(before, after) 一次删净。
     * 部分 App（WebView/自定义 InputConnection）对 deleteSurroundingText 支持不全，
     * 因此空文本或异常时兜底 selectAll + commitText("")，并全程 try/catch 不崩。
     */
    private fun onClearAllInput() {
        if (session.state().buffer.isNotEmpty()) session.reset()
        val ic = currentInputConnection ?: return
        currentInputConnection?.setComposingText("", 1)
        try {
            // 阶段十八 · 速度优化：不再一次性请求 100000 字符（大对象 IPC 会卡住
            // 重写输入的第一帧）。改为每批最多 2048 字循环删除，最多 16 轮，
            // 每轮都是小 IPC；清空后立刻返回，用户即可继续输入。
            var removed = false
            repeat(CLEAR_MAX_ROUNDS) {
                val before = ic.getTextBeforeCursor(CLEAR_CHUNK, 0)?.length ?: 0
                val after = ic.getTextAfterCursor(CLEAR_CHUNK, 0)?.length ?: 0
                if (before + after == 0) return@repeat
                ic.deleteSurroundingText(before, after)
                removed = true
            }
            if (!removed) {
                ic.performContextMenuAction(android.R.id.selectAll)
                ic.commitText("", 1)
            }
        } catch (e: Exception) {
            try {
                ic.performContextMenuAction(android.R.id.selectAll)
                ic.commitText("", 1)
            } catch (ignored: Exception) {
                Log.d("PinyinIME", "清空输入框兜底失败: ${ignored.message}")
            }
        }
        applyComposingAndRender(session.state())
    }

    /** 空格：编辑态且有候选选高亮（默认首项），无候选原样拼音上屏；否则打空格。 */
    /**
     * 阶段十四 · 空格键：
     *  - 中文编辑态有候选 → 选高亮/首候选；无候选 → 原样拼音 + 空格；
     *  - 中文态空拼音 → 300ms 内**双击**把刚打出的空格换成中文句号「。」
     *    （对齐微信/iOS 高频体验，可在设置页关闭）；
     *  - 英文态 → 普通空格。
     * 选词/英文/句号路径都复位 lastSpaceMs，避免跨场景误判。
     */
    private fun onSpace() {
        val state = session.state()
        if (chineseMode && state.buffer.isNotEmpty()) {
            lastSpaceMs = 0L
            if (state.candidates.isNotEmpty()) {
                applyComposingAndRender(session.select(state.highlight))
            } else {
                commitRawBuffer()
                currentInputConnection?.commitText(" ", 1)
            }
            return
        }
        if (!chineseMode) {
            lastSpaceMs = 0L
            currentInputConnection?.commitText(" ", 1)
            return
        }
        val now = System.currentTimeMillis()
        val doublePeriod = prefs.getBoolean(KEY_DOUBLE_SPACE_PERIOD, true)
        if (doublePeriod && now - lastSpaceMs < 300L) {
            // 删掉第一次打出的空格，替换为全角句号
            currentInputConnection?.deleteSurroundingText(1, 0)
            currentInputConnection?.commitText("。", 1)
            lastSpaceMs = 0L
            return
        }
        currentInputConnection?.commitText(" ", 1)
        lastSpaceMs = now
    }

    /** 退格：编辑态删拼音缓存；否则删输入框内容。长按由键盘重复调用实现连删。 */
    private fun onBackspace() {
        val ic = currentInputConnection ?: return
        if (chineseMode && session.state().buffer.isNotEmpty()) {
            applyComposingAndRender(session.backspace())
        } else {
            ic.sendKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_DEL))
            ic.sendKeyEvent(KeyEvent(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_DEL))
        }
    }

    /**
     * 阶段十一 · 动作键行为闭环（对齐微信：先上屏再执行 action）：
     *  - buffer 非空 → 有候选提交高亮/首候选，无候选提交原样拼音，**然后才**执行 action；
     *  - buffer 为空  → 直接执行 action（sendDefaultEditorAction，失败兜底 commitText("\n")）。
     */
    private fun onEnter() {
        val state = session.state()
        // 阶段三十：逐字态回车先把「已选字 + 剩余原样拼音」收尾上屏，
        // 再执行 IME action；不把中途单字误当整句发送。
        if (state.stepwise) {
            applyComposingAndRender(session.finishStepwise())
            executeEditorAction()
            if (chineseMode) applyComposingAndRender(session.activate())
            return
        }
        if (chineseMode && state.buffer.isNotEmpty()) {
            if (state.candidates.isNotEmpty()) {
                applyComposingAndRender(session.select(state.highlight))
            } else {
                commitRawBuffer()
            }
        }
        executeEditorAction()
        if (chineseMode) applyComposingAndRender(session.activate())
    }

    /**
     * 执行输入框声明的 IME action。sendDefaultEditorAction 是 InputMethodService
     * 的方法（非 InputConnection），返回 false 表示 App 没处理，兜底送换行符。
     */
    private fun executeEditorAction() {
        session.cancel()
        currentInputConnection?.setComposingText("", 1)
        if (!sendDefaultEditorAction(true)) {
            currentInputConnection?.commitText("\n", 1)
        }
    }

    /** 中/英切换：切英文时把未上屏拼音原样提交、隐藏候选；切中文恢复编辑态。 */
    private fun setChineseMode(cn: Boolean) {
        if (cn != chineseMode) lastComposingBuffer = null   // 阶段二十六
        chineseMode = cn
        // 阶段十八：中英切换即时同步顶部圆标高亮
        syncActiveTool("LETTERS")
        prefs.edit().putBoolean(KEY_CHINESE_MODE, cn).apply()   // 阶段八：下次弹出保持
        // 阶段六：双向同步；键盘自己触发的回调已切过状态，跳过重建避免闪烁
        if (keyboard?.isChineseMode() != cn) keyboard?.setChineseMode(cn)
        if (!cn) {
            commitRawBuffer()
            session.cancel()
        } else {
            session.activate()
        }
        applyComposingAndRender(session.state())
    }

    /**
     * 阶段六：长按空格 → 系统输入法选择器（对齐微信长按空格/地球键切键盘）。
     * 切换前把未上屏的拼音原样提交，避免 composing 残留在别的输入法里。
     */
    private fun onSwitchKeyboard() {
        commitRawBuffer()
        val imm = getSystemService(Context.INPUT_METHOD_SERVICE) as? InputMethodManager
        imm?.showInputMethodPicker()
    }

    /**
     * 阶段九 / 阶段十一：候选栏 ∨ 展开或收起全量候选（「词」键已改回标准 Shift）。
     * 只替换候选行内容（仍单行横滑），不改 IME 窗口高度，输入框不跳动。
     */
    private fun onExpandCandidates() {
        candidateBar?.setExpanded(candidateBar?.isExpanded() != true)
        candidateBar?.render(session.state())
    }

    /**
     * 阶段八：长按回车/发送键 → 直接换行（对齐微信长按发送换行）。
     * 先原样提交未上屏拼音并清 composing，再送 "\n"，不触发 IME action。
     */
    private fun onEnterLongPress() {
        commitRawBuffer()
        session.cancel()
        currentInputConnection?.setComposingText("", 1)
        currentInputConnection?.commitText("\n", 1)
        if (chineseMode) applyComposingAndRender(session.activate())
    }

    /** 无候选时把拼音原样上屏并清空缓存（保持编辑态/候选栏常驻）。 */
    private fun commitRawBuffer() {
        val buf = session.state().buffer
        if (buf.isNotEmpty()) {
            currentInputConnection?.commitText(maybeTraditional(buf), 1)
            // 阶段二十三：原样拼音上屏 = 用户自造串，记住它下次同拼音可直接选
            if (memoryEnabled) inputMemory.record(buf, buf)
            session.invalidateCandidateCache()       // 阶段二十四：自造词进入记忆
            applyComposingAndRender(session.reset())
        }
    }

    /**
     * 阶段十一 · 依 EditorInfo.imeOptions / actionId 决定动作键文字，不再固定「确定」：
     * 自定义 actionId 优先用 App 提供的 actionLabel；其次按 imeOptions 映射；
     * 默认回落到「换行」（阶段十五对齐截图）。
     */
    /**
     * 阶段二十：分片就绪 → 去抖一次候选刷新。
     * 后台可能连续加载多片（预热的 6 片 + 动态片），若每片都全量重算候选
     * 会造成无谓开销；16ms 内合并为一次 session.refresh()，闭环补上候选；
     * 当前 buffer 的分片就绪时改由 onShardLoadedRefresh() 立即刷新，不去抖。
     */
    private fun scheduleShardRefresh() {
        mainHandler.removeCallbacks(shardRefresh)
        mainHandler.postDelayed(shardRefresh, SHARD_REFRESH_DEBOUNCE_MS)
    }

    /**
     * 阶段二十四 · 首帧候选闭环：分片加载完成回调到达时，若**当前正在输入的
     * buffer 所属分片刚就绪**，立即失效缓存并刷新候选（不等 16ms 去抖）；
     * 其余分片（预热片）仍走去抖合并，避免连续加载触发多次重算。
     * 这是「减少候选词等待时长」的最后一环：用户按键 → 高优通道解析 →
     * 该片就绪 → 同一次回调里候选即上屏。
     */
    @Suppress("UNUSED_PARAMETER")   // gen 保留用于诊断回调滞后，不再参与放行判定
    private fun onShardLoadedRefresh(gen: Long) {
        if (!lexiconLoaded) return
        // 阶段二十八：gen 过期只说明「回调期间用户又打了字母」，但 session.refresh()
        // 用的是**当前** buffer（永远最新，不存在过期重算），所以只要当前 buffer 的
        // 分片已就绪就立即刷新，让候选在回调当帧出现；其余情况才走去抖合并。
        // 旧版无条件 return scheduleShardRefresh 会把就绪闭环推后一层，候选出得更慢。
        val buf = session.state().buffer
        val lex = loadedLexicon
        // 阶段二十九：分片降级为空时明确提示一次（不重复弹、不无限重试）
        val c = buf.firstOrNull()?.lowercaseChar()?.toString()
        if (lex != null && c != null && lex.failedLetters().contains(c) &&
            shardFailureNotified.add(c)
        ) {
            Toast.makeText(this, "词库分片 $c 读取失败，该字母暂无候选", Toast.LENGTH_SHORT).show()
        }
        if (buf.isNotEmpty() && lex != null && lex.isShardReady(buf)) {
            mainHandler.removeCallbacks(shardRefresh)
            session.invalidateCandidateCache()
            applyComposingAndRender(session.refresh())
        } else {
            // 回调滞后或分片仍未就绪：16ms 去抖合并，避免连续回调反复全量重算
            scheduleShardRefresh()
        }
    }

    /**
     * 阶段十八 · 工具栏状态同步：键盘页与中英模式决定哪个圆标染绿。
     * LETTERS 页空闲时高亮品牌 ＋；英文模式优先高亮「文A」提示可切回中文。
     */
    private fun syncActiveTool(page: String) {
        // 阶段二十一：工具栏已重排，状态高亮只落在真实存在的圆标上
        val tool = when {
            traditionalMode -> "TRAD"
            page == "CLIPBOARD" -> "CLIPBOARD"
            else -> "PLUS"
        }
        candidateBar?.setActiveTool(tool)
    }

    /**
     * 阶段十八 · 长按空格 → 语音输入：
     * 起透明 VoiceInputActivity（申请录音权限 + 系统 SpeechRecognizer），
     * 识别结果经 VoiceBridge.deliver 回到 deliverVoiceText 上屏。
     * 起 Activity 前先清掉未上屏拼音，避免语音文本与 composing 区域冲突。
     */
    private fun startVoiceInput() {
        session.reset()
        currentInputConnection?.setComposingText("", 1)
        applyComposingAndRender(session.state())
        try {
            val intent = Intent(this, VoiceInputActivity::class.java)
            intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_NO_ANIMATION)
            startActivity(intent)
        } catch (e: Exception) {
            Log.d("PinyinIME", "语音输入启动失败: ${e.message}")
            Toast.makeText(this, "语音输入不可用", Toast.LENGTH_SHORT).show()
        }
    }

    /** 识别结果上屏；InputConnection 暂不可用时存 pendingText 等下次 onStartInputView。 */
    private fun deliverVoiceText(text: String) {
        val clean = text.trim()
        if (clean.isEmpty()) return
        val ic = currentInputConnection
        if (ic == null) {
            VoiceBridge.pendingText = clean
            return
        }
        session.reset()
        ic.setComposingText("", 1)
        ic.commitText(maybeTraditional(clean), 1)
        if (memoryEnabled) inputMemory.record(clean)   // 阶段二十三：语音结果进入输入记忆
        session.invalidateCandidateCache()           // 阶段二十四：接龙上下文变化
        applyComposingAndRender(session.state())
    }

    // ---------- 阶段二十一：工具栏新入口（文字整理 / 键盘模式 / 繁简） ----------

    /** 上屏前统一做繁体转换；简体模式直接返回原串，英文/标点不受影响。 */
    private fun maybeTraditional(text: String): String =
        if (traditionalMode) TraditionalConverter.convert(text) else text

    /** 「繁」圆标：持久化开关 + 状态高亮 + 明确提示，不改词库与候选生成。 */
    private fun toggleTraditionalMode() {
        traditionalMode = !traditionalMode
        prefs.edit().putBoolean(KEY_TRADITIONAL_MODE, traditionalMode).apply()
        Toast.makeText(this,
            if (traditionalMode) "已开启繁体输出" else "已恢复简体输出",
            Toast.LENGTH_SHORT).show()
        syncActiveTool("LETTERS")
    }

    private fun showKeyboardModePanel() {
        hideToolPanels()
        keyboardModePanel?.visibility = View.VISIBLE
        candidateBar?.setActiveTool("KEYBOARD")
    }

    private fun showTextToolsPanel() {
        // 面板弹出前清空拼音缓存，避免文字整理动作与 composing 区域冲突
        session.reset()
        currentInputConnection?.setComposingText("", 1)
        applyComposingAndRender(session.state())
        hideToolPanels()
        textToolsPanel?.visibility = View.VISIBLE
        candidateBar?.setActiveTool("SPARKLE")
    }

    private fun hideToolPanels() {
        keyboardModePanel?.visibility = View.GONE
        textToolsPanel?.visibility = View.GONE
        syncActiveTool("LETTERS")
    }

    /** 模式面板：当前仅全键盘拼音可用，其余明确提示并保持当前模式（非假按钮）。 */
    private fun onModeRequested(name: String) {
        if (name == KeyboardModePanel.ACTIVE_MODE) {
            hideToolPanels()
            return
        }
        Toast.makeText(this, "$name 暂未开放，当前使用全键盘拼音", Toast.LENGTH_SHORT).show()
        hideToolPanels()
    }

    /** 文字整理：六项全部落到真实的 InputConnection / 剪贴板操作。 */
    private fun performTextAction(action: String) {
        val ic = currentInputConnection
        if (ic == null) {
            Toast.makeText(this, "当前没有可编辑的输入框", Toast.LENGTH_SHORT).show()
            return
        }
        try {
            when (action) {
                "全选" -> ic.performContextMenuAction(android.R.id.selectAll)
                "复制" -> ic.performContextMenuAction(android.R.id.copy)
                "剪切" -> ic.performContextMenuAction(android.R.id.cut)
                "粘贴" -> {
                    if (!ic.performContextMenuAction(android.R.id.paste)) {
                        val text = clipboard.history().firstOrNull()
                        if (text.isNullOrEmpty()) {
                            Toast.makeText(this, "剪贴板暂无内容", Toast.LENGTH_SHORT).show()
                        } else {
                            ic.commitText(maybeTraditional(text), 1)
                            if (memoryEnabled) inputMemory.record(text)
                            session.invalidateCandidateCache()
                        }
                    }
                }
                "清空" -> onClearAllInput()
                "换行" -> ic.commitText("\n", 1)
            }
        } catch (e: Exception) {
            Log.d("PinyinIME", "文字整理操作失败: ${e.message}")
            Toast.makeText(this, "该输入框不支持此操作", Toast.LENGTH_SHORT).show()
        }
        hideToolPanels()
    }

    /** 阶段十五：工具栏 ＋ 打开设置页；从 IME 起 Activity 需 NEW_TASK，失败只记日志。 */
    private fun openSettings() {
        try {
            val intent = Intent(this, SettingsActivity::class.java)
            intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            startActivity(intent)
        } catch (e: Exception) {
            Log.d("PinyinIME", "打开设置失败: ${e.message}")
        }
    }

    private fun editorActionLabel(info: EditorInfo?): String {
        if (info == null) return "换行"
        if (info.actionId != 0 && info.actionId != EditorInfo.IME_ACTION_NONE) {
            val custom = info.actionLabel?.toString()?.trim()
            if (!custom.isNullOrEmpty()) return custom
        }
        return when (info.imeOptions and EditorInfo.IME_MASK_ACTION) {
            EditorInfo.IME_ACTION_SEND -> "发送"
            EditorInfo.IME_ACTION_SEARCH -> "搜索"
            EditorInfo.IME_ACTION_GO -> "前往"
            EditorInfo.IME_ACTION_NEXT -> "下一步"
            EditorInfo.IME_ACTION_DONE -> "完成"
            else -> "换行"   // 阶段十五：无 action 时对齐截图右下角「换行」
        }
    }

    /** 约束 4：同步查表的明确选择，扩展词库时的异步化要求见类注释。 */
    private fun handleKey(key: String) {
        typingGen.incrementAndGet()      // 阶段二十五：标记一次新输入，抑制过期分片回调
        if (key == ImeSession.KEY_ENTER) {
            onEnter()
            return
        }
        // feed 前的最后一道兜底：中文模式键盘可见时必须是编辑态，否则字母会走
        // consumed=false 透传，拼音串直接进输入框而候选栏不出现。
        if (!session.state().composing) session.activate()
        val result = session.feed(key)
        applyComposingAndRender(result.state)
        if (!result.consumed) passthrough(key)
        // feed 内部 cancel()（ESC / 未知符号键）会把 composing 置 false，
        // 立刻恢复编辑态，保证下一次按键仍是拼音输入而非英文直出。
        if (!result.state.composing) applyComposingAndRender(session.activate())
    }

    /** 编辑态未知符号键的透传：把逻辑键名还原成真实输入送到焦点输入框。 */
    private fun passthrough(key: String) {
        val ic = currentInputConnection ?: return
        when (key) {
            ImeSession.KEY_SPACE, " " -> ic.commitText(" ", 1)
            ImeSession.KEY_BACKSPACE -> {
                ic.sendKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_DEL))
                ic.sendKeyEvent(KeyEvent(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_DEL))
            }
            ImeSession.KEY_ESC -> ic.setComposingText("", 1)
            else -> if (key.length == 1) ic.commitText(key, 1)
        }
    }

    /**
     * 约束 1 + 阶段五：每次状态变化只刷新 composing 文本与候选栏内容，
     * **绝不改动 IME 窗口高度**（不调 setCandidatesViewShown、不改 visibility）。
     * 候选栏在根容器里固定 44dp 常驻，无候选/英文模式显示提示文字，
     * 因此输入框位置恒定，不会被反复 resize 遮挡。
     */
    private fun applyComposingAndRender(state: SessionState) {
        // 阶段二十六：同状态后台刷新直接跳过，候选栏零重绘（闪烁修复第一道闸）。
        val sig = renderSignature(state)
        if (sig == lastRenderSignature) return
        lastRenderSignature = sig
        // 阶段二十八：同步「当前正在输入的分片首字母」，Lexicon 的 CAS 淘汰会跳过它
        // 阶段三十：逐字态仍以整串 buffer 首字母为活跃分片（与
        // onShardLoadedRefresh 的 isShardReady(buf) 口径一致），不另起一套
        loadedLexicon?.activeLetter = state.buffer.firstOrNull()?.lowercaseChar()
        // 同 buffer 的补刷新不重复 setComposingText，输入框 composing 区域也不抖。
        // 阶段三十：逐字态 composing = 已选字 + 剩余拼音串（仍带下划线），
        // 选完最后一个音节由 onCommit 的 commitText(word,1) 一次性替换。
        val composingText = if (state.stepwise) state.built + state.displayPinyin
                            else state.buffer
        if (chineseMode && lastComposingBuffer != composingText) {
            currentInputConnection?.setComposingText(composingText, 1)
            lastComposingBuffer = composingText
        }
        candidateBar?.setChineseMode(chineseMode)
        candidateBar?.render(state)
        // 阶段十一：编辑态（buffer 非空）显示「选词」，非编辑态显示「空格」。
        // 只改文字不改布局；无候选时空格行为仍是原样拼音上屏 + 空格（见 onSpace）。
        keyboard?.setSpaceLabel(
            if (chineseMode && state.buffer.isNotEmpty()) "选词" else "空格"
        )
    }

    /** 从 SharedPreferences 热更新候选数与字号（设置界面保存后生效）。 */
    private fun applyConfig() {
        if (!::session.isInitialized) return
        val pageSize = prefs.getInt(KEY_PAGE_SIZE, 5).coerceIn(1, 9)
        val fontSize = prefs.getFloat(KEY_FONT_SIZE, 14f).coerceIn(8f, 48f)
        memoryEnabled = prefs.getBoolean(KEY_INPUT_MEMORY, true)   // 阶段二十三热更新
        session.invalidateCandidateCache()   // 阶段二十四：配置/记忆开关变化 → 缓存失效
        session.pageSize = pageSize
        candidateBar?.applyConfig(pageSize, fontSize)
        candidateBar?.render(session.state())
        lastRenderSignature = ""             // 阶段二十六：配置变化后下一帧完整走一遍
        // 阶段十四：设置页开关热更新（按键音默认关、振动跟随系统触觉开关）
        keyboard?.setFeedback(
            prefs.getBoolean(KEY_KEY_SOUND, false),
            prefs.getBoolean(KEY_KEY_HAPTIC, true)
        )
        // 阶段十七：1:1 复刻默认大写键面，设置页可关回小写键面
        keyboard?.setKeyFaceUpper(prefs.getBoolean(KEY_KEY_FACE_UPPER, true))
    }
}
