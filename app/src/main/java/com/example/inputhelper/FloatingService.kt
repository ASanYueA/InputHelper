package com.example.inputhelper

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.ClipboardManager
import android.content.Intent
import android.content.pm.ServiceInfo
import android.graphics.PixelFormat
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.view.Gravity
import android.view.LayoutInflater
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.view.inputmethod.InputMethodManager
import android.widget.EditText
import android.widget.Toast
import androidx.core.app.NotificationCompat
import kotlin.math.abs

/**
 * 前台服务：负责显示可拖动的悬浮球和文字输入面板。
 */
class FloatingService : Service() {

    companion object {
        private const val ACTION_STOP = "com.example.inputhelper.action.STOP"
        private const val CHANNEL_ID = "floating_window"
        private const val NOTIFICATION_ID = 1001

        @Volatile
        var isRunning: Boolean = false
            private set
    }

    private lateinit var windowManager: WindowManager
    private lateinit var handler: Handler

    private var bubbleView: View? = null
    private var panelView: View? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        windowManager = getSystemService(WINDOW_SERVICE) as WindowManager
        handler = Handler(Looper.getMainLooper())
        isRunning = true

        createNotificationChannel()
        startForegroundCompat()
        showBubble()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            stopSelf()
        }
        return START_STICKY
    }

    override fun onDestroy() {
        isRunning = false
        handler.removeCallbacksAndMessages(null)
        removeBubble()
        hidePanel()
        super.onDestroy()
    }

    // ---------------- 通知 ----------------

    private fun createNotificationChannel() {
        val channel = NotificationChannel(
            CHANNEL_ID,
            "悬浮窗",
            NotificationManager.IMPORTANCE_LOW
        ).apply {
            description = "悬浮球运行状态"
            setShowBadge(false)
        }
        getSystemService(NotificationManager::class.java).createNotificationChannel(channel)
    }

    private fun startForegroundCompat() {
        val notification = buildNotification()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            startForeground(
                NOTIFICATION_ID,
                notification,
                ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE
            )
        } else {
            startForeground(NOTIFICATION_ID, notification)
        }
    }

    private fun buildNotification(): Notification {
        val contentIntent = PendingIntent.getActivity(
            this,
            0,
            Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        val stopIntent = PendingIntent.getService(
            this,
            1,
            Intent(this, FloatingService::class.java).setAction(ACTION_STOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_keyboard)
            .setContentTitle("输入助手正在运行")
            .setContentText("点击悬浮球打开输入框")
            .setOngoing(true)
            .setContentIntent(contentIntent)
            .addAction(0, "关闭悬浮球", stopIntent)
            .build()
    }

    // ---------------- 悬浮球 ----------------

    private fun showBubble() {
        if (bubbleView != null) return

        val size = dp(56)
        val view = LayoutInflater.from(this).inflate(R.layout.view_bubble, null)
        val params = WindowManager.LayoutParams(
            size,
            size,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            x = (resources.displayMetrics.widthPixels - size - dp(16)).coerceAtLeast(0)
            y = resources.displayMetrics.heightPixels / 3
        }

        var downRawX = 0f
        var downRawY = 0f
        var startX = 0
        var startY = 0
        var dragging = false

        view.setOnTouchListener { _, event ->
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    downRawX = event.rawX
                    downRawY = event.rawY
                    startX = params.x
                    startY = params.y
                    dragging = false
                    true
                }

                MotionEvent.ACTION_MOVE -> {
                    val dx = (event.rawX - downRawX).toInt()
                    val dy = (event.rawY - downRawY).toInt()
                    if (abs(dx) > dp(4) || abs(dy) > dp(4)) {
                        dragging = true
                    }
                    val maxX = (resources.displayMetrics.widthPixels - size).coerceAtLeast(0)
                    val maxY = (resources.displayMetrics.heightPixels - size).coerceAtLeast(0)
                    params.x = (startX + dx).coerceIn(0, maxX)
                    params.y = (startY + dy).coerceIn(0, maxY)
                    windowManager.updateViewLayout(view, params)
                    true
                }

                MotionEvent.ACTION_UP -> {
                    if (!dragging) {
                        onBubbleClick()
                    }
                    true
                }

                else -> false
            }
        }

        try {
            windowManager.addView(view, params)
            bubbleView = view
        } catch (_: Exception) {
            toast("悬浮窗添加失败，请检查悬浮窗权限")
            stopSelf()
        }
    }

    private fun removeBubble() {
        bubbleView?.let { view ->
            runCatching { windowManager.removeView(view) }
        }
        bubbleView = null
    }

    private fun onBubbleClick() {
        if (panelView != null) {
            hidePanel()
            return
        }
        val accessibility = InputAccessibilityService.instance
        if (accessibility == null) {
            toast("请先在“输入助手”中开启无障碍服务")
            return
        }
        // 此时面板尚未弹出，记录目标应用当前聚焦的输入框
        accessibility.rememberCurrentFocus()
        showPanel()
    }

    // ---------------- 输入面板 ----------------

    private fun showPanel() {
        if (panelView != null) return

        val width = (resources.displayMetrics.widthPixels - dp(32)).coerceAtLeast(dp(240))
        val view = LayoutInflater.from(this).inflate(R.layout.view_input_panel, null)
        val params = WindowManager.LayoutParams(
            width,
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.CENTER_HORIZONTAL
            y = dp(96)
            softInputMode = WindowManager.LayoutParams.SOFT_INPUT_STATE_VISIBLE
        }

        val editText = view.findViewById<EditText>(R.id.etInput)

        view.findViewById<View>(R.id.tvClose).setOnClickListener { hidePanel() }
        view.findViewById<View>(R.id.btnSend).setOnClickListener { sendText(editText) }

        view.findViewById<View>(R.id.tvPaste).setOnClickListener {
            val clipboard = getSystemService(ClipboardManager::class.java)
            val clipText = clipboard?.primaryClip
                ?.takeIf { it.itemCount > 0 }
                ?.getItemAt(0)
                ?.text
                ?.toString()
            if (clipText.isNullOrEmpty()) {
                toast("剪贴板为空")
            } else {
                editText.setText(clipText)
                editText.setSelection(editText.text.length)
            }
        }

        view.findViewById<View>(R.id.tvClear).setOnClickListener {
            editText.setText("")
        }

        try {
            windowManager.addView(view, params)
            panelView = view
            editText.requestFocus()
            editText.post {
                val imm = getSystemService(INPUT_METHOD_SERVICE) as InputMethodManager
                imm.showSoftInput(editText, InputMethodManager.SHOW_IMPLICIT)
            }
        } catch (_: Exception) {
            toast("输入框显示失败")
        }
    }

    private fun hidePanel() {
        panelView?.let { view ->
            runCatching { windowManager.removeView(view) }
        }
        panelView = null
    }

    private fun sendText(editText: EditText) {
        val text = editText.text.toString()
        if (text.isEmpty()) {
            toast("请先输入或粘贴文字")
            return
        }
        val accessibility = InputAccessibilityService.instance
        if (accessibility == null) {
            toast("请先在“输入助手”中开启无障碍服务")
            return
        }

        // 先移除面板，让目标应用重新获得焦点
        hidePanel()
        handler.postDelayed({
            val success = accessibility.injectText(text)
            toast(if (success) "已输入" else "输入失败，请先点击目标应用的输入框")
        }, 300)
    }

    private fun dp(value: Int): Int {
        return (value * resources.displayMetrics.density).toInt()
    }

    private fun toast(message: String) {
        Toast.makeText(applicationContext, message, Toast.LENGTH_SHORT).show()
    }
}
