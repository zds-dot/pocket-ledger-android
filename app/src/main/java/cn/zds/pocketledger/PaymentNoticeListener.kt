package cn.zds.pocketledger

import android.app.Notification
import android.content.Context
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification
import kotlinx.coroutines.*
import java.time.Instant
import java.time.ZoneId

internal const val WECHAT = "com.tencent.mm"
internal const val ALIPAY = "com.eg.android.AlipayGphone"
internal fun captureSettings(context: Context) =
    context.getSharedPreferences("payment-notices", Context.MODE_PRIVATE)

private val success = mapOf(
    "支付成功" to Kind.EXPENSE, "付款成功" to Kind.EXPENSE, "消费成功" to Kind.EXPENSE,
    "收款成功" to Kind.INCOME, "退款成功" to Kind.REFUND, "退款到账" to Kind.REFUND,
    "转账成功" to Kind.TRANSFER, "转账已到账" to Kind.TRANSFER, "转账已收款" to Kind.TRANSFER
)
private val amountPattern = Regex("[¥￥]\\s*([0-9]+(?:\\.[0-9]{1,2})?)(?![0-9.,])|(?<![0-9.,-])([0-9]+(?:\\.[0-9]{1,2})?)\\s*元")
private val reference = Regex("(?:交易单号|订单编号|交易号)[：:\\s]*([0-9A-Za-z_-]{8,64})")

internal fun noticeEntry(source: String, title: String, text: String, eventKey: String, time: Long): Entry? {
    val channel = when (source) { WECHAT -> "微信支付"; ALIPAY -> "支付宝"; else -> return null }
    val content = text.trim()
    if (listOf("失败", "取消", "验证码", "待支付", "免密", "待收款", "等待收款", "待确认", "等待确认", "未领取", "已退回").any(content::contains)) return null
    val normalizedTitle = title.trim()
    val kind = success[normalizedTitle] ?: when (normalizedTitle) {
        channel, "交易提醒", "账单通知", "转账通知", "转账提醒" -> success.entries.firstOrNull { content.startsWith(it.key) }?.value
        else -> null
    } ?: return null
    if ("转账" in content && kind != Kind.TRANSFER) return null
    val amounts = amountPattern.findAll(content).mapNotNull {
        cents(it.groupValues[1].ifEmpty { it.groupValues[2] })
    }.toList()
    val amount = amounts.singleOrNull() ?: return null
    val order = reference.find(content)?.groupValues?.get(1)
    val id = paymentId(source, kind, order ?: eventKey)
    val zone = ZoneId.systemDefault()
    return Entry(id = id, title = "$channel${kind.label}", cents = amount, kind = kind,
        category = category("", kind), date = Instant.ofEpochMilli(time).atZone(zone).toLocalDate().toString(),
        note = "支付通知自动入账", zone = zone.id)
}

class PaymentNoticeListener : NotificationListenerService() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    override fun onNotificationPosted(sbn: StatusBarNotification) {
        val source = sbn.packageName
        if (source !in setOf(WECHAT, ALIPAY) || !captureSettings(this).getBoolean(source, false)) return
        if (sbn.notification.flags and Notification.FLAG_GROUP_SUMMARY != 0) return
        val extras = sbn.notification.extras
        val title = extras.getCharSequence(Notification.EXTRA_TITLE)?.toString().orEmpty()
        val text = extras.getCharSequence(Notification.EXTRA_BIG_TEXT)?.toString()
            ?: extras.getCharSequence(Notification.EXTRA_TEXT)?.toString().orEmpty()
        val time = sbn.notification.`when`.takeIf { it > 0 } ?: sbn.postTime
        val entry = noticeEntry(source, title, text, "${sbn.key}|$time", time) ?: return
        scope.launch {
            try {
                if (captureSettings(applicationContext).getBoolean(source, false)) {
                    LedgerDb.open(applicationContext).entries().insertNew(entry)
                }
            } catch (e: android.database.SQLException) {
                android.util.Log.w("PaymentNoticeListener", "Unable to save payment event")
            }
        }
    }

    override fun onDestroy() {
        scope.cancel()
        super.onDestroy()
    }
}
