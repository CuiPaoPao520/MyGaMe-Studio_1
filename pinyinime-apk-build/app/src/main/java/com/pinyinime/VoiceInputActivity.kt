package com.pinyinime

import android.Manifest
import android.app.Activity
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Bundle
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import android.widget.Toast

/**
 * VoiceInputActivity.kt — 阶段十八：长按空格麦克风真正的语音输入。
 *
 * 之前空格键中央只有麦克风装饰、长按空格是「切换输入法」，用户反馈
 * 「麦克风不能语音输入」。本 Activity 用 Android 平台 `SpeechRecognizer`
 * （系统语音识别服务，零第三方库、不需 Chaquopy/Python 运行时）补齐链路：
 *
 *  长按空格 → ImeService.startVoiceInput() → 本透明 Activity（NEW_TASK）
 *   → 检查/申请 RECORD_AUDIO → SpeechRecognizer.startListening(RecognizerIntent)
 *   → RecognitionListener.onResults 取首选文本 → VoiceBridge.deliver?.invoke(text)
 *   → ImeService 把识别结果 commitText 上屏 → finish() 回到原输入框。
 *
 * 用透明 Activity 而不是在 ImeService 里直接请求权限：Service 没有
 * requestPermissions()，且 IME 窗口弹起时申请权限会破坏输入体验。
 * 权限被拒 / 设备无语音服务 / 识别失败均明确提示并安全收尾，不留空实现。
 *
 * 【沙盒不可验证，需本地 Android Studio 验证】：系统是否装有语音识别服务
 * （Google 语音服务 / 厂商语音引擎）由真机决定。
 */
class VoiceInputActivity : Activity(), RecognitionListener {

    private var recognizer: SpeechRecognizer? = null
    private var finished = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // 无界面透明 Activity：不 setContentView，仅承载权限申请与识别回调。
        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO)
            != PackageManager.PERMISSION_GRANTED
        ) {
            requestPermissions(arrayOf(Manifest.permission.RECORD_AUDIO), REQ_PERMISSION)
            return
        }
        startListening()
    }

    private fun startListening() {
        if (!SpeechRecognizer.isRecognitionAvailable(this)) {
            Toast.makeText(this, "当前设备没有可用的语音识别服务", Toast.LENGTH_SHORT).show()
            safeFinish()
            return
        }
        recognizer = SpeechRecognizer.createSpeechRecognizer(this).apply {
            setRecognitionListener(this@VoiceInputActivity)
        }
        val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
            putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL,
                RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
            putExtra(RecognizerIntent.EXTRA_LANGUAGE, "zh-CN")
            putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 3)
            putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
        }
        try {
            recognizer?.startListening(intent)
            Toast.makeText(this, "请开始说话…", Toast.LENGTH_SHORT).show()
        } catch (e: Exception) {
            Toast.makeText(this, "语音识别启动失败: ${e.message}", Toast.LENGTH_SHORT).show()
            safeFinish()
        }
    }

    override fun onRequestPermissionsResult(
        requestCode: Int, permissions: Array<out String>, grantResults: IntArray
    ) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode != REQ_PERMISSION) { safeFinish(); return }
        if (grantResults.isNotEmpty() && grantResults[0] == PackageManager.PERMISSION_GRANTED) {
            startListening()
        } else {
            Toast.makeText(this, "需要麦克风权限才能语音输入", Toast.LENGTH_SHORT).show()
            safeFinish()
        }
    }

    // ---------- RecognitionListener 全量实现（无空实现） ----------

    override fun onReadyForSpeech(params: Bundle?) {
        VoiceBridge.onListeningStateChanged?.invoke(true)
    }

    override fun onBeginningOfSpeech() {
        VoiceBridge.onListeningStateChanged?.invoke(true)
    }

    override fun onRmsChanged(rmsdB: Float) {
        // 音量变化只用于系统 UI，不需要额外处理，保持空实现之外的显式注释
    }

    override fun onBufferReceived(buffer: ByteArray?) {
        // 原始音频不落盘、不上传，平台默认行为即可
    }

    override fun onEndOfSpeech() {
        VoiceBridge.onListeningStateChanged?.invoke(false)
    }

    override fun onError(error: Int) {
        VoiceBridge.onListeningStateChanged?.invoke(false)
        val msg = when (error) {
            SpeechRecognizer.ERROR_NO_MATCH -> "没有听清，请再试一次"
            SpeechRecognizer.ERROR_SPEECH_TIMEOUT -> "没有检测到语音"
            SpeechRecognizer.ERROR_NETWORK, SpeechRecognizer.ERROR_NETWORK_TIMEOUT ->
                "语音识别网络异常，请检查网络"
            SpeechRecognizer.ERROR_RECOGNIZER_BUSY -> "语音识别服务忙，请稍后再试"
            SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS -> "缺少麦克风权限"
            else -> "语音识别失败（$error）"
        }
        Toast.makeText(this, msg, Toast.LENGTH_SHORT).show()
        safeFinish()
    }

    override fun onResults(results: Bundle?) {
        VoiceBridge.onListeningStateChanged?.invoke(false)
        val list = results?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
        val text = list?.firstOrNull()?.trim().orEmpty()
        if (text.isNotEmpty()) {
            VoiceBridge.deliver?.invoke(text)
            Toast.makeText(this, "已识别：$text", Toast.LENGTH_SHORT).show()
        } else {
            Toast.makeText(this, "没有识别到文字", Toast.LENGTH_SHORT).show()
        }
        safeFinish()
    }

    override fun onPartialResults(partialResults: Bundle?) {
        // 部分结果仅用于更灵敏的体验：把首选文本暂存，最终以 onResults 为准
        val list = partialResults?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
        VoiceBridge.onPartialText?.invoke(list?.firstOrNull().orEmpty())
    }

    override fun onEvent(eventType: Int, params: Bundle?) {
        // 平台保留事件，无业务含义
    }

    private fun safeFinish() {
        if (finished) return
        finished = true
        VoiceBridge.onListeningStateChanged?.invoke(false)
        finish()
    }

    override fun onDestroy() {
        try {
            recognizer?.destroy()
        } catch (ignored: Exception) {
            // 服务已释放时静默
        }
        recognizer = null
        super.onDestroy()
    }

    companion object {
        private const val REQ_PERMISSION = 4201
    }
}

/**
 * VoiceBridge — ImeService 与透明识别 Activity 的同进程回调桥。
 *
 * 用可空函数引用而非强引用 Activity/Service，避免 IME 长期驻留导致泄漏；
 * ImeService.onDestroy 会清空全部回调。pendingText 用于识别完成时
 * InputConnection 尚未恢复（Activity 抢占焦点）的兜底：onStartInputView 消费。
 */
object VoiceBridge {
    var deliver: ((String) -> Unit)? = null
    var onListeningStateChanged: ((Boolean) -> Unit)? = null
    var onPartialText: ((String) -> Unit)? = null
    var pendingText: String? = null

    fun clear() {
        deliver = null
        onListeningStateChanged = null
        onPartialText = null
        pendingText = null
    }
}
