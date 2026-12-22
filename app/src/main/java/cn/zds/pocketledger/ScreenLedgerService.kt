package cn.zds.pocketledger

import android.app.*
import android.content.Intent
import android.content.pm.ServiceInfo
import android.graphics.Bitmap
import android.graphics.PixelFormat
import android.graphics.drawable.GradientDrawable
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.media.Image
import android.media.ImageReader
import android.media.projection.MediaProjection
import android.media.projection.MediaProjectionManager
import android.os.*
import android.provider.Settings
import android.view.GestureDetector
import android.view.Gravity
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.ViewConfiguration
import android.view.WindowInsets
import android.view.WindowManager
import android.widget.*
import androidx.core.app.ServiceCompat
import androidx.core.content.IntentCompat
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.text.TextRecognition
import com.google.mlkit.vision.text.chinese.ChineseTextRecognizerOptions
import kotlinx.coroutines.*
import java.nio.ByteBuffer
import java.time.LocalDate
import kotlin.math.roundToInt

class ScreenLedgerService : Service() {
    private val main = Handler(Looper.getMainLooper())
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val windows by lazy { getSystemService(WindowManager::class.java) }
    private val dotPrefs by lazy { getSharedPreferences("capture-dot", MODE_PRIVATE) }
    private var paddle: com.paddle.ocr.PaddleOCR? = null
    private var recognizer: com.google.mlkit.vision.text.TextRecognizer? = null
    private var projection: MediaProjection? = null
    private var display: VirtualDisplay? = null
    private var reader: ImageReader? = null
    private var overlay: LinearLayout? = null
    private var processing = false
    private var captureTicket = 0
    private var width = 1
    private var height = 1
    private var density = 1
    private val expires = Runnable { stopSelf() }
    private val timedOut = Runnable { finishFrame(null) }

    private val projectionCallback = object : MediaProjection.Callback() {
        override fun onStop() { stopSelf() }
        override fun onCapturedContentResize(width: Int, height: Int) {
            val changed = dimensions(width, height)
            if (changed && reader != null) finishFrame(null)
            display?.resize(this@ScreenLedgerService.width, this@ScreenLedgerService.height, density)
        }
    }

    override fun onBind(intent: Intent?) = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == "stop") {
            stopSelf()
            return START_NOT_STICKY
        }
        if (projection != null) return START_NOT_STICKY
        val result = intent?.let { IntentCompat.getParcelableExtra(it, "projection", Intent::class.java) }
        if (result == null || !Settings.canDrawOverlays(this)) {
            toast("请从青账首页授权后启动。")
            stopSelf()
            return START_NOT_STICKY
        }
        try {
            ServiceCompat.startForeground(this, 42, notification(), ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION)
            val manager = getSystemService(MediaProjectionManager::class.java)
            val capture = manager.getMediaProjection(Activity.RESULT_OK, result)
            projection = capture
            capture.registerCallback(projectionCallback, main)
            val metrics = resources.displayMetrics
            density = metrics.densityDpi
            if (Build.VERSION.SDK_INT >= 30) {
                val bounds = windows.maximumWindowMetrics.bounds
                dimensions(bounds.width(), bounds.height())
            } else {
                @Suppress("DEPRECATION")
                val real = android.util.DisplayMetrics().also { windows.defaultDisplay.getRealMetrics(it) }
                dimensions(real.widthPixels, real.heightPixels)
            }
            display = capture.createVirtualDisplay("青账单帧识别", width, height, density,
                DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR, null, null, main)
            check(display != null)
            showButton()
            main.postDelayed(expires, 5 * 60_000L)
        } catch (_: Exception) {
            toast("无法启动识屏，请重新开启悬浮记账并授权。")
            stopSelf()
        }
        return START_NOT_STICKY
    }

    private fun dimensions(w: Int, h: Int): Boolean {
        val scale = minOf(1.0, 2400.0 / maxOf(w, h, 1))
        val newWidth = (w * scale).roundToInt().coerceAtLeast(1)
        val newHeight = (h * scale).roundToInt().coerceAtLeast(1)
        val changed = width != newWidth || height != newHeight
        width = newWidth
        height = newHeight
        return changed
    }

    private fun notification(): Notification {
        val channel = "ledger-screen"
        getSystemService(NotificationManager::class.java).createNotificationChannel(
            NotificationChannel(channel, "青账悬浮记账", NotificationManager.IMPORTANCE_LOW)
        )
        val stop = PendingIntent.getService(this, 0, Intent(this, javaClass).setAction("stop"),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        return Notification.Builder(this, channel)
            .setContentTitle("青账悬浮记账运行中")
            .setContentText("只在点「识屏记账」时抓取一帧")
            .setSmallIcon(android.R.drawable.ic_menu_camera)
            .addAction(Notification.Action.Builder(null, "结束", stop).build())
            .setOngoing(true).build()
    }

    private fun requestFrame() {
        if (processing || display == null) return
        processing = true
        captureTicket++
        showProgress(5, "取得画面")
        main.postDelayed({
            val target = display ?: return@postDelayed
            try {
                val source = ImageReader.newInstance(width, height, PixelFormat.RGBA_8888, 2)
                reader = source
                source.setOnImageAvailableListener({ imageReader ->
                    if (reader !== imageReader) return@setOnImageAvailableListener
                    val bitmap = runCatching { imageReader.acquireLatestImage()?.use(::toBitmap) }.getOrNull()
                    if (bitmap != null) finishFrame(bitmap)
                }, main)
                target.surface = source.surface
                main.postDelayed(timedOut, 3500)
            } catch (_: Exception) {
                finishFrame(null)
            }
        }, 160)
    }

    private fun toBitmap(image: Image): Bitmap {
        val plane = image.planes.single()
        val lineSize = image.width * 4
        val compact = ByteBuffer.allocateDirect(lineSize * image.height)
        val row = ByteArray(lineSize)
        for (y in 0 until image.height) {
            plane.buffer.position(y * plane.rowStride)
            plane.buffer.get(row)
            compact.put(row)
        }
        compact.rewind()
        return Bitmap.createBitmap(image.width, image.height, Bitmap.Config.ARGB_8888).apply {
            copyPixelsFromBuffer(compact)
        }
    }

    private fun detachFrame() {
        main.removeCallbacks(timedOut)
        display?.surface = null
        reader?.setOnImageAvailableListener(null, null)
        reader?.close()
        reader = null
    }

    private fun finishFrame(bitmap: Bitmap?) {
        detachFrame()
        if (bitmap == null) {
            processing = false
            showCaptureError("没有取得画面。页面可能限制截屏，请切到交易详情后重试。")
            return
        }
        showProgress(25, "识别整页文字")
        val ticket = captureTicket
        val timeout = Runnable {
            if (ticket == captureTicket && processing) {
                captureTicket++
                processing = false
                showCaptureError("识别超时，请重试。")
            }
        }
        main.postDelayed(timeout, 15_000L)
        if ("arm64-v8a" in Build.SUPPORTED_ABIS) recognizeWithPaddle(bitmap, ticket, timeout)
        else recognizeWithMlKit(bitmap, ticket, timeout)
    }

    private fun recognizeWithPaddle(bitmap: Bitmap, ticket: Int, timeout: Runnable) {
        scope.launch {
            val result = try {
                val engine = paddle ?: withContext(Dispatchers.IO) {
                    System.loadLibrary("opencv_java4")
                    com.paddle.ocr.PaddleOCR.create(applicationContext)
                }.also { paddle = it }
                val lines = engine.recognize(bitmap).results
                val spans = lines.map { line ->
                    val points = line.box.points
                    val top = points.minOf { it.y }
                    val bottom = points.maxOf { it.y }
                    TextSpan(line.text, points.minOf { it.x }, (top + bottom) / 2, bottom - top)
                }
                groupRows(spans) to lines.joinToString("\n") { it.text }
            } catch (e: CancellationException) {
                bitmap.recycle()
                throw e
            } catch (_: LinkageError) {
                null
            } catch (_: Exception) {
                null
            }
            if (ticket != captureTicket || display == null) {
                bitmap.recycle()
                main.removeCallbacks(timeout)
            } else if (result == null) {
                recognizeWithMlKit(bitmap, ticket, timeout)
            } else {
                bitmap.recycle()
                main.removeCallbacks(timeout)
                processCapturedText(result.first, result.second, ticket)
            }
        }
    }


    private fun recognizeWithMlKit(bitmap: Bitmap, ticket: Int, timeout: Runnable) {
        try {
            val engine = recognizer ?: TextRecognition.getClient(ChineseTextRecognizerOptions.Builder().build())
                .also { recognizer = it }
            engine.process(InputImage.fromBitmap(bitmap, 0)).addOnCompleteListener { task ->
                bitmap.recycle()
                main.removeCallbacks(timeout)
                if (ticket == captureTicket && display != null) {
                    if (!task.isSuccessful) {
                        processing = false
                        showCaptureError("文字识别失败，请重试。")
                    } else {
                        processCapturedText(screenRows(task.result), task.result.text, ticket)
                    }
                }
            }
        } catch (_: RuntimeException) {
            bitmap.recycle()
            main.removeCallbacks(timeout)
            processing = false
            showCaptureError("文字识别无法启动，请重试。")
        }
    }

    private fun showProgress(percent: Int, step: String) = panel(true, Gravity.END or Gravity.BOTTOM) {
        val context = this@ScreenLedgerService
        addView(LinearLayout(context).apply {
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(10), dp(7), dp(10), dp(7))
            if (percent < 100) addView(ProgressBar(context), LinearLayout.LayoutParams(dp(20), dp(20)))
            addView(TextView(context).apply {
                text = "$percent% · $step"
                textSize = 14f
                setTextColor(0xff17263a.toInt())
                setPadding(dp(10), 0, 0, 0)
                accessibilityLiveRegion = android.view.View.ACCESSIBILITY_LIVE_REGION_POLITE
            })
        })
    }

    private fun showCaptureError(message: String) = panel(true) {
        val context = this@ScreenLedgerService
        addView(TextView(context).apply {
            text = message
            textSize = 15f
            setTextColor(0xff17263a.toInt())
            maxWidth = dp(255)
            setPadding(dp(10), dp(8), dp(10), dp(4))
        })
        addView(LinearLayout(context).apply {
            addView(action("收起", ::showButton))
            addView(action("重试", ::requestFrame))
        })
    }

    private fun showButton() = panel(false) {
        val context = this@ScreenLedgerService
        addView(FrameLayout(context).apply {
            layoutParams = LinearLayout.LayoutParams(dp(52), dp(52))
            contentDescription = "识屏记账，长按拖动"
            isClickable = true
            setOnClickListener { requestFrame() }
            setOnLongClickListener { showDotOptions(); true }
            addDotDrag(this)
            addView(android.view.View(context).apply {
                background = GradientDrawable().apply {
                    shape = GradientDrawable.OVAL
                    setColor(0xffd62e3d.toInt())
                    setStroke(dp(2), 0xffffffff.toInt())
                }
                elevation = dp(4).toFloat()
            }, FrameLayout.LayoutParams(dp(22), dp(22), Gravity.CENTER))
        })
    }

    private fun addDotDrag(dot: FrameLayout) {
        val threshold = ViewConfiguration.get(this).scaledTouchSlop
        var dragging = false
        var moved = false
        var startX = 0
        var startY = 0
        var touchX = 0f
        var touchY = 0f
        val gestures = GestureDetector(this, object : GestureDetector.SimpleOnGestureListener() {
            override fun onDown(event: MotionEvent): Boolean {
                dragging = false
                moved = false
                touchX = event.rawX
                touchY = event.rawY
                val params = overlay?.layoutParams as? WindowManager.LayoutParams ?: return false
                startX = params.x
                startY = params.y
                return true
            }

            override fun onSingleTapUp(event: MotionEvent): Boolean = dot.performClick()

            override fun onLongPress(event: MotionEvent) {
                dragging = true
                dot.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
            }
        })

        dot.setOnTouchListener { _, event ->
            gestures.onTouchEvent(event)
            if (dragging && event.actionMasked == MotionEvent.ACTION_MOVE) {
                val deltaX = event.rawX - touchX
                val deltaY = event.rawY - touchY
                if (moved || kotlin.math.hypot(deltaX, deltaY) > threshold) {
                    moved = true
                    val root = overlay
                    val params = root?.layoutParams as? WindowManager.LayoutParams
                    if (root != null && params != null) {
                        val (maxX, maxY) = dotTravel()
                        params.x = (startX + deltaX.roundToInt()).coerceIn(0, maxX)
                        params.y = (startY + deltaY.roundToInt()).coerceIn(0, maxY)
                        windows.updateViewLayout(root, params)
                    }
                }
            }
            if (dragging && (event.actionMasked == MotionEvent.ACTION_UP || event.actionMasked == MotionEvent.ACTION_CANCEL)) {
                dragging = false
                if (moved) rememberDotPosition() else if (event.actionMasked == MotionEvent.ACTION_UP) showDotOptions()
            }
            true
        }
    }

    private fun dotTravel(): Pair<Int, Int> {
        val size = dp(52)
        if (Build.VERSION.SDK_INT >= 30) {
            val metrics = windows.maximumWindowMetrics
            val bars = metrics.windowInsets.getInsetsIgnoringVisibility(
                WindowInsets.Type.systemBars() or WindowInsets.Type.displayCutout()
            )
            return (metrics.bounds.width() - bars.left - bars.right - size).coerceAtLeast(0) to
                (metrics.bounds.height() - bars.top - bars.bottom - size).coerceAtLeast(0)
        }
        val metrics = resources.displayMetrics
        return (metrics.widthPixels - size).coerceAtLeast(0) to (metrics.heightPixels - size).coerceAtLeast(0)
    }

    private fun rememberDotPosition() {
        val params = overlay?.layoutParams as? WindowManager.LayoutParams ?: return
        val (maxX, maxY) = dotTravel()
        dotPrefs.edit()
            .putFloat("x", params.x.toFloat() / maxX.coerceAtLeast(1))
            .putFloat("y", params.y.toFloat() / maxY.coerceAtLeast(1))
            .apply()
    }

    private fun showDotOptions() = panel(true) {
        addView(LinearLayout(this@ScreenLedgerService).apply {
            addView(action("返回红点", ::showButton))
            addView(action("关闭悬浮") { stopSelf() })
        })
    }

    private data class TextSpan(val text: String, val left: Float, val centerY: Float, val height: Float)

    private fun screenRows(text: com.google.mlkit.vision.text.Text): String = groupRows(
        text.textBlocks.flatMap { block ->
            block.lines.mapNotNull { line ->
                line.boundingBox?.let { box ->
                    TextSpan(line.text, box.left.toFloat(), box.exactCenterY(), box.height().toFloat())
                }
            }
        }
    ).ifBlank { text.text }

    private fun groupRows(spans: List<TextSpan>): String {
        val rows = mutableListOf<MutableList<TextSpan>>()
        for (span in spans.sortedBy(TextSpan::centerY)) {
            val row = rows.lastOrNull()
            val anchor = row?.first()
            if (row != null && anchor != null &&
                kotlin.math.abs(anchor.centerY - span.centerY) <= minOf(anchor.height, span.height) / 2
            ) row.add(span)
            else rows.add(mutableListOf(span))
        }
        return rows.joinToString("\n") { row -> row.sortedBy(TextSpan::left).joinToString(" ", transform = TextSpan::text) }
    }

    private fun processCapturedText(groupedText: String, fullText: String, ticket: Int) {
        showProgress(65, "整理账单")
        scope.launch {
            val today = LocalDate.now()
            val (grouped, original) = withContext(Dispatchers.Default) {
                readScreen(groupedText, today) to readScreen(fullText, today)
            }
            if (ticket != captureTicket || display == null) return@launch
            val candidates = listOfNotNull((grouped as? ScreenRead.Ready)?.draft, (original as? ScreenRead.Ready)?.draft)
            val ready = candidates.maxByOrNull { (if (it.product != null) 8 else 0) + listOfNotNull(it.platform, it.transactionTime).size }
            val conflict = candidates.map { Triple(it.entry.cents, it.entry.kind, it.flow) }.distinct().size > 1
            val key = ready?.let(::captureKey)
            val reason = when {
                conflict -> "金额或收支方向有冲突。"
                ready == null -> (grouped as ScreenRead.Uncertain).reason
                ready.platform == null -> "没有识别到平台。"
                ready.product == null && ready.entry.kind == Kind.EXPENSE -> "没有识别到商品或服务。"
                key == null -> "缺少交易单号或完整时间，无法排除重复。"
                else -> null
            }
            val source = fullText.ifBlank { groupedText }
            if (reason != null) {
                processing = false
                CaptureInbox.put(source, reason)
                showCaptureError(if (source.isBlank()) reason else reason + "已放入青账待处理。")
                return@launch
            }
            val entry = requireNotNull(ready).confirmed("其他").copy(id = requireNotNull(key))
            showProgress(85, "写入流水")
            try {
                val saved = withContext(Dispatchers.IO) {
                    LedgerDb.open(applicationContext).entries().insertNew(listOf(entry)).single() != -1L
                }
                processing = false
                showProgress(100, if (saved) "已入账 " + money(entry.cents) else "这笔已经入账")
                main.postDelayed({ if (display != null && !processing && ticket == captureTicket) showButton() }, 1800)
            } catch (_: android.database.SQLException) {
                processing = false
                CaptureInbox.put(source, "写入失败。")
                showCaptureError("写入失败，已放入青账待处理。")
            }
        }
    }

    private fun panel(vertical: Boolean, position: Int = Gravity.END or Gravity.CENTER_VERTICAL, content: LinearLayout.() -> Unit) {
        if (display == null || !Settings.canDrawOverlays(this)) { stopSelf(); return }
        clearOverlay()
        val view = LinearLayout(this).apply {
            orientation = if (vertical) LinearLayout.VERTICAL else LinearLayout.HORIZONTAL
            if (vertical) background = GradientDrawable().apply {
                setColor(0xfff4f8ff.toInt())
                cornerRadius = dp(18).toFloat()
                setStroke(dp(1), 0xff9ab2cf.toInt())
            }
            if (vertical) setPadding(dp(4), dp(3), dp(4), dp(3))
            content()
        }
        val params = WindowManager.LayoutParams(
            -2, -2, WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE,
            PixelFormat.TRANSLUCENT
        ).apply {
            if (vertical) {
                gravity = position
                x = dp(12)
                if (position and Gravity.VERTICAL_GRAVITY_MASK == Gravity.BOTTOM) y = dp(24)
            } else {
                val (maxX, maxY) = dotTravel()
                gravity = Gravity.TOP or Gravity.LEFT
                x = if (dotPrefs.contains("x")) (dotPrefs.getFloat("x", 1f) * maxX).roundToInt() else (maxX - dp(12)).coerceAtLeast(0)
                y = (dotPrefs.getFloat("y", 0.5f) * maxY).roundToInt()
            }
        }
        try {
            windows.addView(view, params)
            overlay = view
        } catch (_: SecurityException) {
            stopSelf()
        }
    }

    private fun action(label: String, click: () -> Unit) = Button(this).apply {
        text = label
        isAllCaps = false
        minWidth = 0
        setOnClickListener { click() }
    }

    private fun dp(value: Int) = (resources.displayMetrics.density * value).roundToInt()
    private fun toast(message: String) = Toast.makeText(this, message, Toast.LENGTH_SHORT).show()
    private fun clearOverlay() {
        overlay?.let { windows.removeViewImmediate(it) }
        overlay = null
    }

    override fun onDestroy() {
        main.removeCallbacksAndMessages(null)
        clearOverlay()
        detachFrame()
        display?.release()
        display = null
        projection?.unregisterCallback(projectionCallback)
        projection?.stop()
        projection = null
        recognizer?.close()
        val engine = paddle
        val job = scope.coroutineContext[Job]
        job?.invokeOnCompletion {
            if (engine != null) CoroutineScope(Dispatchers.IO).launch { engine.release() }
        }
        scope.cancel()
        super.onDestroy()
    }
}
