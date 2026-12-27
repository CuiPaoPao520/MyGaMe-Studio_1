package com.pinyinime

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context

/**
 * ClipboardBoard.kt — 阶段十二剪贴板 / 阶段二十三深度完善。
 *
 * 职责：把系统剪贴板最近复制的文本收集成一份**内存历史**，供键盘的
 * CLIPBOARD 页横排目录展示与点击上屏；不写文件、不引第三方库、不改 IME 窗口高度。
 *
 * 【阶段二十三 · 精准删除】历史按稳定索引暴露（最近复制在前 = 目录从左到右）：
 *  - removeAt(index) 只删指定一条，其余条目顺序完全不变；
 *  - remove(text) 按文本删一条（去重保证文本唯一）；
 *  - clear() 仍是「清空全部」显式语义，UI 上不再把它当作唯一删除入口。
 * 每次删除都通过 listener 通知 UI 重建横排目录，不动系统剪贴板本身。
 *
 * 合规说明：Android 10+ 仅允许前台应用/默认输入法在前台读剪贴板。
 * 本类只在 ImeService 键盘可见（onStartInputView / OnPrimaryClipChanged）
 * 期间读取 primaryClip，后台不轮询、不常驻监听之外做任何访问。
 *
 * 数据策略：去重（相同文本只保留最新一条）、跳过空白、单条截断 MAX_CHARS、
 * 历史上限 MAX_ITEMS；新条目插到表头。历史是会话内存态，IME 进程重启后
 * 由 start() 的首次 capture() 恢复当前剪贴板内容一条。
 * 【沙盒不可验证：所有 Android 相关，需本地 Android Studio 验证】
 */
class ClipboardBoard(context: Context) {

    companion object {
        const val MAX_ITEMS = 12
        const val MAX_CHARS = 120
    }

    private val manager = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
    private val items = ArrayList<String>()
    private var listener: (() -> Unit)? = null
    private var registered = false

    /** 剪贴板变化回调：IME 前台收到后把新内容并入历史并通知 UI 刷新。 */
    private val clipListener = ClipboardManager.OnPrimaryClipChangedListener {
        capture()
        listener?.invoke()
    }

    /** 历史只读快照（最近复制在前），下标即横排目录的稳定位置。 */
    fun history(): List<String> = items.toList()

    fun size(): Int = items.size

    /**
     * 注册监听并立即采集一次当前剪贴板（此时 IME 已在前台，读剪贴板合规）。
     * onChanged 用于通知 KeyboardView 在 CLIPBOARD 页重建横排目录。
     */
    fun start(onChanged: () -> Unit) {
        listener = onChanged
        val m = manager ?: return
        if (!registered) {
            m.addPrimaryClipChangedListener(clipListener)
            registered = true
        }
        capture()
    }

    fun stop() {
        val m = manager ?: return
        if (registered) {
            m.removePrimaryClipChangedListener(clipListener)
            registered = false
        }
        listener = null
    }

    /**
     * 读取 primaryClip 的第一项文本并入历史；无权限/无内容/非文本时静默跳过，
     * 绝不因剪贴板异常影响输入会话。
     */
    fun capture() {
        val m = manager ?: return
        val clip: ClipData = try {
            m.primaryClip ?: return
        } catch (e: SecurityException) {
            return
        } catch (e: Exception) {
            return
        }
        if (clip.itemCount <= 0) return
        val text = try {
            clip.getItemAt(0).text?.toString()?.trim() ?: return
        } catch (e: Exception) {
            return
        }
        if (text.isEmpty()) return
        add(text)
    }

    /** 手动加入一条（供「复制输入框选中文本」等扩展调用）。 */
    fun add(text: String) {
        val trimmed = text.trim()
        if (trimmed.isEmpty()) return
        val clipped = if (trimmed.length > MAX_CHARS) trimmed.substring(0, MAX_CHARS) else trimmed
        items.remove(clipped)                       // 去重：同文本提到最前
        items.add(0, clipped)
        while (items.size > MAX_ITEMS) items.removeAt(items.size - 1)
    }

    /**
     * 阶段二十三：按目录位置**精准删除一条**，其余条目与顺序完全不动。
     * 越界静默忽略；删除后通知 UI 重建（不动系统剪贴板）。
     */
    fun removeAt(index: Int) {
        if (index !in items.indices) return
        items.removeAt(index)
        listener?.invoke()
    }

    /** 阶段二十三：按文本精准删除一条（去重保证文本唯一）。 */
    fun remove(text: String) {
        val idx = items.indexOf(text)
        if (idx >= 0) removeAt(idx)
    }

    /** 清空全部历史（面板「清空全部」按钮的显式语义），不动系统剪贴板本身。 */
    fun clear() {
        items.clear()
        listener?.invoke()
    }
}
