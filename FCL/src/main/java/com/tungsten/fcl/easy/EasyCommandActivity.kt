package com.tungsten.fcl.easy

import android.content.ClipboardManager
import android.content.Context
import android.os.Bundle
import android.util.Log
import android.view.View
import android.view.inputmethod.InputMethodManager
import android.widget.Button
import android.widget.EditText
import android.widget.ProgressBar
import android.widget.ScrollView
import android.widget.TextView
import androidx.lifecycle.lifecycleScope
import com.tungsten.fcl.R
import com.tungsten.fcllibrary.component.FCLActivity
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch

/**
 * 「安装新内容」页：群主在群里发一行 `#装 钠`，朋友复制 → 粘贴 → 点「开始安装」。
 *
 * 这一页只负责输入输出：解析交给 [EasyCommandParser]，干事交给 [EasyCommandExecutor]，
 * 页面本身不判断版本、不拼 URL、不碰文件（CONTRACT.md 第 5 节）。
 */
class EasyCommandActivity : FCLActivity() {

    private lateinit var input: EditText
    private lateinit var runButton: Button
    private lateinit var progressBar: ProgressBar
    private lateinit var result: TextView
    private lateinit var resultScroll: ScrollView

    private val resultBuffer = StringBuilder()
    private var running = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_easy_command)

        input = findViewById(R.id.cmdInput)
        runButton = findViewById(R.id.cmdRun)
        progressBar = findViewById(R.id.cmdProgress)
        result = findViewById(R.id.cmdResult)
        resultScroll = findViewById(R.id.cmdResultScroll)

        findViewById<View>(R.id.cmdBack).setOnClickListener { finish() }
        findViewById<View>(R.id.cmdPaste).setOnClickListener { pasteFromClipboard() }
        runButton.setOnClickListener { start() }
    }

    // ------------------------------------------------------------------ 输入

    /** 从剪贴板读群主发的原文，整段塞进输入框（用户不需要会打字） */
    private fun pasteFromClipboard() {
        val clipboard = getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
        val clip = clipboard?.primaryClip
        val text = if (clip == null || clip.itemCount == 0) {
            ""
        } else {
            clip.getItemAt(0)?.coerceToText(this)?.toString().orEmpty()
        }
        if (text.isBlank()) {
            showResult(getString(R.string.easy_cmd_empty))
            return
        }
        input.setText(text)
        input.setSelection(input.text.length)
        hideKeyboard()
    }

    // ------------------------------------------------------------------ 执行

    private fun start() {
        if (running) return
        val text = input.text?.toString().orEmpty().trim()
        if (text.isEmpty()) {
            showResult(getString(R.string.easy_cmd_empty))
            return
        }

        val parsed = EasyCommandParser.parseAll(text)
        val instructions = parsed.instructions
        if (instructions.isEmpty()) {
            showResult(getString(R.string.easy_cmd_empty))
            return
        }

        // 全是解析错误就原地显示，不必进入执行流程
        if (instructions.all { it is Instruction.Invalid }) {
            showResult(instructions.joinToString("\n") { renderError(it) })
            return
        }

        hideKeyboard()
        startRun(instructions)
    }

    private fun startRun(instructions: List<Instruction>) {
        running = true
        runButton.isEnabled = false
        runButton.alpha = 0.5f
        runButton.text = getString(R.string.easy_cmd_running)
        progressBar.visibility = View.VISIBLE
        progressBar.progress = 0
        showResult("")

        val total = instructions.size
        val context = applicationContext

        lifecycleScope.launch(Dispatchers.IO) {
            try {
                EasyCommandExecutor.run(
                    context = context,
                    instructions = instructions,
                    onProgress = { percent, _ ->
                        runOnUiThread {
                            if (isFinishingOrDestroyed()) return@runOnUiThread
                            progressBar.progress = percent.coerceIn(0, 100)
                            runButton.text = getString(R.string.easy_cmd_running) + " " + percent.coerceIn(0, 100) + "%"
                        }
                    },
                    onLine = { position, message ->
                        runOnUiThread {
                            if (isFinishingOrDestroyed()) return@runOnUiThread
                            appendResult(getString(R.string.easy_cmd_line_progress, position, total, message))
                        }
                    }
                )
            } catch (t: Throwable) {
                Log.w(TAG, "指令执行异常", t)
                runOnUiThread {
                    if (isFinishingOrDestroyed()) return@runOnUiThread
                    appendResult(getString(R.string.easy_unknown_error))
                }
            } finally {
                runOnUiThread {
                    if (isFinishingOrDestroyed()) return@runOnUiThread
                    progressBar.progress = 100
                    progressBar.visibility = View.GONE
                    appendResult(getString(R.string.easy_cmd_done))
                    appendResult(getString(R.string.easy_cmd_done_hint))
                    running = false
                    runButton.isEnabled = true
                    runButton.alpha = 1f
                    runButton.text = getString(R.string.easy_cmd_run)
                }
            }
        }
    }

    // ------------------------------------------------------------------ 输出

    private fun renderError(instruction: Instruction): String {
        val invalid = instruction as? Instruction.Invalid ?: return instruction.raw
        return EasyCommandExecutor.invalidMessage(this, invalid)
    }

    private fun showResult(text: String) {
        resultBuffer.setLength(0)
        resultBuffer.append(text)
        result.text = resultBuffer
        scrollToBottom()
    }

    private fun appendResult(text: String) {
        if (text.isEmpty()) return
        if (resultBuffer.isNotEmpty()) resultBuffer.append('\n')
        resultBuffer.append(text)
        result.text = resultBuffer
        scrollToBottom()
    }

    private fun scrollToBottom() {
        resultScroll.post { resultScroll.fullScroll(View.FOCUS_DOWN) }
    }

    private fun hideKeyboard() {
        try {
            val manager = getSystemService(Context.INPUT_METHOD_SERVICE) as? InputMethodManager
            manager?.hideSoftInputFromWindow(input.windowToken, 0)
        } catch (t: Throwable) {
            Log.w(TAG, "收起键盘失败", t)
        }
    }

    private fun isFinishingOrDestroyed(): Boolean = isFinishing || isDestroyed

    private companion object {
        private const val TAG = "EasyCommandActivity"
    }
}
