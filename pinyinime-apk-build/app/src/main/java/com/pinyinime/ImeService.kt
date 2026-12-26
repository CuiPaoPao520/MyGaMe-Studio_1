package com.pinyinime

import android.content.SharedPreferences
import android.inputmethodservice.InputMethodService
import android.os.Handler
import android.os.Looper
import android.view.KeyEvent
import android.view.View
import android.view.inputmethod.EditorInfo
import android.widget.Toast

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
 * 【约束 2 · 候选栏与键盘分离】onCreateCandidatesView 返回缓存的 CandidateBar
 * （横排 1-9 + 翻页），onCreateInputView 返回缓存的 MinimalKeyboardView；
 * Android 把候选栏渲染在键盘上方，绝不把候选栏塞进键盘布局。
 * 两个 onCreate*View 都缓存复用，系统多次调用不重建。
 *
 * 【约束 3 · 词库加载时机】选「后台 Thread + @Volatile 标志位懒加载」：
 * 首次 onStartInputView 触发 ensureLexiconLoaded()，不在 onCreate 同步加载
 * （避免拖慢首次弹出）；773 条一次性读入内存 HashMap 完全没问题。
 * 加载完成前 lexiconProvider 返回 null，输入走降级（无候选但不崩溃）；
 * 加载完成后主线程回调 session.refresh() 补一次刷新。
 *
 * 【约束 4 · 不阻塞 UI 线程】当前 773 条词库下切分 + 前缀匹配为微秒级，
 * handleKey 中同步执行；不留模糊地带：将来接 10 万词库时必须把
 * PinyinSplitter.split() / Lexicon.lookup() 移到后台，UI 线程只做 render。
 *
 * 配置（候选数、字号）走 SharedPreferences，由 SettingsActivity 写入。
 * 【沙盒不可验证，需本地 Android Studio 验证】
 */
class ImeService : InputMethodService() {

    companion object {
        const val PREFS = "pinyinime_prefs"
        const val KEY_PAGE_SIZE = "page_size"
        const val KEY_FONT_SIZE = "font_size"
        private const val ASSET = "lexicon.txt"
    }

    @Volatile private var loadedLexicon: Lexicon? = null
    @Volatile private var lexiconLoaded = false
    private var loadingStarted = false
    private val mainHandler = Handler(Looper.getMainLooper())

    private lateinit var prefs: SharedPreferences
    private var candidateBar: CandidateBar? = null
    private var keyboard: MinimalKeyboardView? = null
    private lateinit var session: ImeSession

    override fun onCreate() {
        super.onCreate()
        prefs = getSharedPreferences(PREFS, MODE_PRIVATE)
        session = ImeSession(
            lexiconProvider = { if (lexiconLoaded) loadedLexicon else null },
            onCommit = { word ->
                // 约束 1：commitText(word, 1) 替换 setComposingText 建立的 composing 区域
                currentInputConnection?.commitText(word, 1)
            }
        )
        applyConfig()
    }

    /** 约束 2：缓存复用键盘 View。 */
    override fun onCreateInputView(): View {
        if (keyboard == null) {
            keyboard = MinimalKeyboardView(this).apply {
                onKey = { key -> handleKey(key) }
            }
        }
        return keyboard!!
    }

    /** 约束 2：缓存复用候选栏 View，与键盘分离返回。 */
    override fun onCreateCandidatesView(): View {
        if (candidateBar == null) {
            candidateBar = CandidateBar(this).apply {
                onCandidateClick = { index ->
                    applyComposingAndRender(session.select(index))
                }
                onPageClick = { next ->
                    applyComposingAndRender(if (next) session.nextPage() else session.prevPage())
                }
            }
            applyConfig()
        }
        return candidateBar!!
    }

    override fun onStartInput(info: EditorInfo?, restarting: Boolean) {
        super.onStartInput(info, restarting)
        // 某些 ROM 收起再弹出键盘时只回调 onStartInput 而不重发 onStartInputView，
        // 这里也激活编辑态，避免字母被当成非编辑态直接透传上屏。
        ensureLexiconLoaded()
        session.activate()
    }

    override fun onStartInputView(info: EditorInfo?, restarting: Boolean) {
        super.onStartInputView(info, restarting)
        applyConfig()
        ensureLexiconLoaded()                 // 约束 3：懒加载，非 onCreate
        session.activate()
        applyComposingAndRender(session.state())
    }

    override fun onWindowShown() {
        super.onWindowShown()
        // 键盘窗口可见期间恒定维持中文编辑态：防止 framework 复用 InputView 后
        // composing=false 导致拼音字母串裸奔进输入框（如 "jixuyouhua"）。
        session.activate()
    }

    override fun onFinishInputView(finishingInput: Boolean) {
        // 收起键盘：清 composing 并退出编辑态，不留残留下划线拼音
        currentInputConnection?.setComposingText("", 1)
        session.deactivate()
        setCandidatesViewShown(false)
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
            loadedLexicon = lex
            lexiconLoaded = true
            mainHandler.post {
                if (lex == null) {
                    Toast.makeText(this, "assets/lexicon.txt 读取失败，候选不可用", Toast.LENGTH_SHORT).show()
                }
                applyComposingAndRender(session.refresh())
            }
        }, "lexicon-loader").start()
    }

    /** 约束 4：同步查表的明确选择，扩展词库时的异步化要求见类注释。 */
    private fun handleKey(key: String) {
        if (key == ImeSession.KEY_ENTER) {
            session.cancel()
            currentInputConnection?.setComposingText("", 1)
            // sendDefaultEditorAction 是 InputMethodService 的方法（非 InputConnection）：
            // 有 editor action 就执行，没有则由框架发送回车键事件。
            sendDefaultEditorAction(true)
            setCandidatesViewShown(false)
            session.activate()
            return
        }
        // feed 前的最后一道兜底：键盘可见时必须是编辑态，否则字母会走
        // consumed=false 透传，拼音串直接进输入框而候选栏不出现。
        if (!session.state().composing) session.activate()
        val result = session.feed(key)
        applyComposingAndRender(result.state)
        if (!result.consumed) passthrough(key)
        // feed 内部 cancel()（ESC / 未知符号键）会把 composing 置 false，
        // 立刻恢复编辑态，保证下一次按键仍是拼音输入而非英文直出。
        if (!result.state.composing) applyComposingAndRender(session.activate())
    }

    /** 非编辑态 / 未知符号键透传：把逻辑键名还原成真实输入送到焦点输入框。 */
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
     * 约束 1 实现：每次 feed 后 setComposingText(buffer, 1) 显示带下划线的拼音；
     * 选词上屏已在 session.onCommit 里 commitText(word, 1) 完成；
     * ESC/取消后 buffer 为空，等价于 setComposingText("", 1) 清掉。
     * 同时把只读快照交给候选栏薄壳渲染。
     */
    private fun applyComposingAndRender(state: SessionState) {
        currentInputConnection?.setComposingText(state.buffer, 1)
        candidateBar?.render(state)
        setCandidatesViewShown(state.composing && state.candidates.isNotEmpty())
    }

    /** 从 SharedPreferences 热更新候选数与字号（设置界面保存后生效）。 */
    private fun applyConfig() {
        if (!::session.isInitialized) return
        val pageSize = prefs.getInt(KEY_PAGE_SIZE, 5).coerceIn(1, 9)
        val fontSize = prefs.getFloat(KEY_FONT_SIZE, 14f).coerceIn(8f, 48f)
        session.pageSize = pageSize
        candidateBar?.applyConfig(pageSize, fontSize)
    }
}
