package cn.zds.pocketledger

import java.time.LocalDate

private val completedScreens = listOf(
    Kind.REFUND to listOf("退款成功", "退款到账"),
    Kind.TRANSFER to listOf("转账成功", "转账已收款", "转账已到账"),
    Kind.INCOME to listOf("收款成功", "收款到账"),
    Kind.EXPENSE to listOf("支付成功", "付款成功", "实付金额", "支付完成")
)
private val screenAmount = Regex("(?:[¥￥]\\s*|^(?:金额|实付金额|支付金额|转账金额|付款金额)[:：]?\\s*)([0-9]+(?:\\.[0-9]{1,2})?)(?![0-9.,])")
private val amountLine = Regex("^[+＋−-]?\\s*([0-9]+\\.[0-9]{2})\\s*(?:元)?$")
private val billDate = Regex("(?<![0-9])([0-9]{4})[-/.年]([0-9]{1,2})[-/.月]([0-9]{1,2})(?![0-9])")
private val billRef = Regex("(?:微信支付单号|交易单号|交易订单号|交易号)[：:\\s]*([0-9A-Za-z_-]{8,64})")

internal fun recognizeScreen(text: String, today: LocalDate): Entry? {
    val lines = text.lines().map(String::trim).filter(String::isNotEmpty)
    val compact = lines.map { it.replace(Regex("\\s+"), "") }
    if (compact.any { line ->
        listOf("待收款", "待支付", "支付失败", "转账失败", "付款失败", "已取消", "已退回", "请输入支付密码")
            .any(line::contains)
    }) return null
    val kinds = completedScreens.filter { (_, labels) -> compact.any { line ->
        labels.any { label -> line == label || line.startsWith("$label：") || line.startsWith("$label:") }
    } }.map { it.first }
    val receivedTransfer = compact.any { it in listOf("转账详情", "微信转账", "支付宝转账") } &&
        compact.any { it in listOf("已收款", "对方已收款", "已到账") }
    val kind = if (kinds.isEmpty() && receivedTransfer) Kind.TRANSFER else kinds.singleOrNull() ?: return null
    val amounts = lines.flatMap { line ->
        val explicit = screenAmount.findAll(line).map { it.groupValues[1] }.toList()
        explicit.ifEmpty { listOfNotNull(amountLine.matchEntire(line)?.groupValues?.get(1)) }
    }.mapNotNull(::cents).distinct()
    val amount = amounts.singleOrNull() ?: return null
    val channel = when {
        compact.any { "微信支付" in it || "财付通" in it } -> WECHAT
        compact.any { "支付宝" in it } -> ALIPAY
        else -> null
    }
    val channelName = when (channel) { WECHAT -> "微信"; ALIPAY -> "支付宝"; else -> "" }
    val dates = billDate.findAll(text).mapNotNull { match ->
        runCatching {
            LocalDate.of(match.groupValues[1].toInt(), match.groupValues[2].toInt(), match.groupValues[3].toInt())
        }.getOrNull()
    }.distinct().toList()
    if (dates.size > 1) return null
    val row = Entry(title = "$channelName${kind.label}", cents = amount, kind = kind,
        category = category("", kind), date = (dates.singleOrNull() ?: today).toString(), note = "识屏确认入账")
    val reference = billRef.find(text)?.groupValues?.get(1)
    return if (channel != null && reference != null) row.copy(id = paymentId(channel, kind, reference)) else row
}
