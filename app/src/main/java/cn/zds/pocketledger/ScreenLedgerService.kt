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
import android.view.Gravity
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
        showProgress("1/2 正在截取")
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
        showProgress("2/2 正在识别")
        val ticket = captureTicket
        val timeout = Runnable {
            if (ticket == captureTicket && processing) {
                captureTicket++
                processing = false
                showCaptureError("识别超时，请重试。")
            }
        }
        try {
            val engine = recognizer ?: TextRecognition.getClient(ChineseTextRecognizerOptions.Builder().build())
                .also { recognizer = it }
            main.postDelayed(timeout, 15_000L)
            engine.process(InputImage.fromBitmap(bitmap, 0)).addOnCompleteListener { task ->
                bitmap.recycle()
                main.removeCallbacks(timeout)
                if (ticket == captureTicket && display != null) {
                    processing = false
                    if (!task.isSuccessful) {
                        showCaptureError("文字识别失败，请重试。")
                    } else {
                        val today = LocalDate.now()
                        val grouped = readScreen(screenRows(task.result), today)
                        val original = readScreen(task.result.text, today)
                        if (grouped is ScreenRead.Ready && original is ScreenRead.Ready &&
                            (grouped.draft.entry.cents != original.draft.entry.cents ||
                                grouped.draft.entry.kind != original.draft.entry.kind)
                        ) {
                            showCaptureError("金额或收支方向有冲突，暂不入账。请打开完整交易详情。")
                        } else {
                            val ready = listOfNotNull((grouped as? ScreenRead.Ready)?.draft, (original as? ScreenRead.Ready)?.draft)
                                .maxByOrNull { (if (it.product != null) 8 else 0) + listOfNotNull(it.orderPlatform, it.merchant, it.transactionTime, it.paymentChannel, it.fundingMethod).size }
                            if (ready != null) showReview(ready)
                            else showCaptureError((grouped as ScreenRead.Uncertain).reason)
                        }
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

    private fun showProgress(step: String) = panel(true, Gravity.END or Gravity.BOTTOM) {
        val context = this@ScreenLedgerService
        addView(LinearLayout(context).apply {
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(10), dp(7), dp(10), dp(7))
            addView(ProgressBar(context), LinearLayout.LayoutParams(dp(20), dp(20)))
            addView(TextView(context).apply {
                text = step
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
            contentDescription = "识屏记账，长按关闭"
            isClickable = true
            setOnClickListener { requestFrame() }
            setOnLongClickListener { stopSelf(); true }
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

    private fun screenRows(text: com.google.mlkit.vision.text.Text): String {
        val lines = text.textBlocks.flatMap { it.lines }.filter { it.boundingBox != null }
            .sortedBy { it.boundingBox!!.centerY() }
        val rows = mutableListOf<MutableList<com.google.mlkit.vision.text.Text.Line>>()
        for (line in lines) {
            val box = line.boundingBox!!
            val last = rows.lastOrNull()
            val anchor = last?.first()?.boundingBox
            if (last != null && anchor != null &&
                kotlin.math.abs(anchor.centerY() - box.centerY()) <= minOf(anchor.height(), box.height()) / 2
            ) last.add(line)
            else rows.add(mutableListOf(line))
        }
        return rows.joinToString("\n") { row ->
            row.sortedBy { it.boundingBox!!.left }.joinToString(" ") { it.text }
        }.ifBlank { text.text }
    }

    private fun showReview(draft: ScreenDraft) = panel(true, editable = true) {
        val entry = draft.entry
        val context = this@ScreenLedgerService
        val details = listOf(
            "${entry.kind.label}  ${money(entry.cents)}",
            draft.merchant?.let { "商户  $it" },
            "交易时间  ${draft.transactionTime ?: "未识别（记到 ${entry.date}）"}",
            draft.paymentChannel?.let { "支付渠道  $it" },
            draft.fundingMethod?.let { "付款方式  $it" }
        )
        addView(TextView(context).apply {
            text = details.filterNotNull().joinToString("\n")
            textSize = 16f
            maxWidth = dp(300)
            setTextColor(0xff17263a.toInt())
            setPadding(dp(10), dp(8), dp(10), dp(4))
        })
        val platform = EditText(context).apply {
            hint = "平台"
            contentDescription = "平台"
            setSingleLine()
            setText(draft.orderPlatform ?: draft.paymentChannel.orEmpty())
        }
        val subject = EditText(context).apply {
            hint = "商品或服务"
            contentDescription = "商品或服务"
            setSingleLine()
            setText(draft.product ?: when (entry.kind) {
                Kind.TRANSFER, Kind.INCOME -> entry.kind.label
                else -> ""
            })
        }
        val fields = LinearLayout(context).apply {
            gravity = Gravity.CENTER_VERTICAL
            addView(platform, LinearLayout.LayoutParams(dp(96), -2))
            addView(TextView(context).apply { text = " · "; textSize = 18f })
            addView(subject, LinearLayout.LayoutParams(dp(164), -2))
        }
        addView(fields)
        val buttons = LinearLayout(context)
        buttons.addView(action("取消", ::showButton))
        buttons.addView(action("确认入账") {
            val platformName = platform.text.toString().trim().take(40)
            val subjectName = subject.text.toString().trim().take(100)
            if (platformName.isBlank()) {
                platform.error = "请补填平台"
                return@action
            }
            if (subjectName.isBlank()) {
                subject.error = "请补填商品或服务"
                return@action
            }
            val row = draft.confirmed(platformName, subjectName)
            val confirmed = row.copy(category = CategoryBook(applicationContext).suggest(subjectName, row.kind))
            for (i in 0 until buttons.childCount) buttons.getChildAt(i).isEnabled = false
            platform.isEnabled = false
            subject.isEnabled = false
            scope.launch {
                try {
                    val stored = withContext(Dispatchers.IO) {
                        LedgerDb.open(applicationContext).entries().insertNew(listOf(confirmed)).single() != -1L
                    }
                    toast(if (stored) "已加入青账流水" else "这笔交易已经入账")
                    if (display != null) showButton()
                } catch (_: android.database.SQLException) {
                    for (i in 0 until buttons.childCount) buttons.getChildAt(i).isEnabled = true
                    platform.isEnabled = true
                    subject.isEnabled = true
                    toast("保存失败，请重试。")
                }
            }
        })
        addView(buttons)
    }

    private fun panel(vertical: Boolean, position: Int = Gravity.END or Gravity.CENTER_VERTICAL,
        editable: Boolean = false, content: LinearLayout.() -> Unit
    ) {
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
            if (editable) {
                isFocusableInTouchMode = true
                descendantFocusability = android.view.ViewGroup.FOCUS_BEFORE_DESCENDANTS
                requestFocus()
            }
            content()
        }
        val params = WindowManager.LayoutParams(
            -2, -2, WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            if (editable) WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL else WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE,
            PixelFormat.TRANSLUCENT
        ).apply {
            if (editable) softInputMode = WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE or WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_HIDDEN
            gravity = position
            x = dp(12)
            if (position and Gravity.VERTICAL_GRAVITY_MASK == Gravity.BOTTOM) y = dp(24)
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
        scope.cancel()
        super.onDestroy()
    }
}
