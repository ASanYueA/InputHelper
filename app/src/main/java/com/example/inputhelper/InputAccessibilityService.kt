package com.example.inputhelper

import android.accessibilityservice.AccessibilityService
import android.content.ClipData
import android.content.ClipboardManager
import android.os.Bundle
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo

/**
 * 无障碍服务：记录目标输入框，并把文字写入其中。
 */
class InputAccessibilityService : AccessibilityService() {

    companion object {
        @Volatile
        var instance: InputAccessibilityService? = null
            private set
    }

    private var lastTarget: AccessibilityNodeInfo? = null

    override fun onServiceConnected() {
        super.onServiceConnected()
        instance = this
    }

    override fun onDestroy() {
        if (instance === this) {
            instance = null
        }
        super.onDestroy()
    }

    override fun onInterrupt() = Unit

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        if (event == null) return
        if (event.packageName == packageName) return
        if (event.eventType == AccessibilityEvent.TYPE_VIEW_FOCUSED) {
            val source = event.source ?: return
            if (isEditable(source)) {
                lastTarget = source
            }
        }
    }

    /**
     * 记录当前窗口中聚焦的可编辑控件。应在输入面板弹出前调用。
     */
    fun rememberCurrentFocus() {
        val root = rootInActiveWindow ?: return
        val focus = root.findFocus(AccessibilityNodeInfo.FOCUS_INPUT) ?: return
        if (isEditable(focus) && focus.packageName != packageName) {
            lastTarget = focus
        }
    }

    /**
     * 把文字写入目标输入框的光标位置。返回是否成功。
     */
    fun injectText(text: String): Boolean {
        val candidates = ArrayList<AccessibilityNodeInfo>(2)
        lastTarget?.let { candidates.add(it) }
        currentEditableFocus()?.let { candidates.add(it) }

        for (node in candidates) {
            if (insertInto(node, text)) {
                return true
            }
        }
        return false
    }

    private fun currentEditableFocus(): AccessibilityNodeInfo? {
        val root = rootInActiveWindow ?: return null
        val focus = root.findFocus(AccessibilityNodeInfo.FOCUS_INPUT) ?: return null
        return if (isEditable(focus) && focus.packageName != packageName) focus else null
    }

    private fun isEditable(node: AccessibilityNodeInfo): Boolean {
        return runCatching { node.isEditable && node.isEnabled }.getOrDefault(false)
    }

    private fun insertInto(node: AccessibilityNodeInfo, text: String): Boolean {
        if (!runCatching { node.refresh() }.getOrDefault(false)) return false
        if (!node.isEditable || !node.isEnabled) return false

        val existing = node.text?.toString().orEmpty()
        val selectionStart = node.textSelectionStart
        val selectionEnd = node.textSelectionEnd

        var start = if (selectionStart >= 0) selectionStart.coerceAtMost(existing.length) else existing.length
        var end = if (selectionEnd >= 0) selectionEnd.coerceAtMost(existing.length) else existing.length
        if (start > end) {
            val temp = start
            start = end
            end = temp
        }

        val newText = existing.substring(0, start) + text + existing.substring(end)
        val cursor = start + text.length

        // 方案一：ACTION_SET_TEXT，同时把光标放到插入内容之后
        val args = Bundle().apply {
            putCharSequence(
                AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE,
                newText
            )
            putInt(AccessibilityNodeInfo.ACTION_ARGUMENT_SELECTION_START_INT, cursor)
            putInt(AccessibilityNodeInfo.ACTION_ARGUMENT_SELECTION_END_INT, cursor)
        }
        if (node.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args)) {
            return true
        }

        // 方案二：不带选区的 ACTION_SET_TEXT
        val plainArgs = Bundle().apply {
            putCharSequence(
                AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE,
                newText
            )
        }
        if (node.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, plainArgs)) {
            return true
        }

        // 方案三：写入剪贴板后执行粘贴动作
        return runCatching {
            val clipboard = getSystemService(ClipboardManager::class.java) ?: return@runCatching false
            clipboard.setPrimaryClip(ClipData.newPlainText("input", text))
            node.performAction(AccessibilityNodeInfo.ACTION_PASTE)
        }.getOrDefault(false)
    }
}
