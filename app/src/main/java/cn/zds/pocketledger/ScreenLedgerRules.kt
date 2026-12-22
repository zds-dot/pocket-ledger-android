package cn.zds.pocketledger

import java.time.LocalDate
import java.time.LocalTime

internal const val WECHAT = "com.tencent.mm"
internal const val ALIPAY = "com.eg.android.AlipayGphone"

internal data class ScreenDraft(
    val entry: Entry,
    val product: String?,
    val merchant: String?,
    val paymentChannel: String?,
    val fundingMethod: String?,
    val transactionTime: String?
)

private val states = mapOf(
    Kind.REFUND to listOf("退款成功", "退款到账"),
    Kind.TRANSFER to listOf("转账成功", "转账已收款", "转账已到账"),
    Kind.INCOME to listOf("收款成功", "收款到账"),
    Kind.EXPENSE to listOf("支付成功", "付款成功", "支付完成", "交易成功")
)
private val amountNumber = "[0-9]{1,3}(?:,[0-9]{3})+(?:\\.[0-9]{1,2})?|[0-9]+(?:\\.[0-9]{1,2})?"
private val exactAmount = Regex("^[+＋−-]?\\s*[¥￥]?\\s*($amountNumber)\\s*元?$")
private val shownAmount = Regex("^[+＋−-]?\\s*(?:[¥￥]\\s*($amountNumber)|([0-9]+\\.[0-9]{2}))\\s*元?$")
private val dateTime = Regex("(?<![0-9])([0-9]{4})\\s*[-/.年]\\s*([0-9]{1,2})\\s*[-/.月]\\s*([0-9]{1,2})\\s*日?(?:\\s+([0-9]{1,2})[:：]([0-9]{2})(?:[:：]([0-9]{2}))?)?(?![0-9])")
private val referenceLabels = listOf("微信支付单号", "交易订单号", "支付宝交易号", "转账单号", "交易单号", "交易号")
private val productLabels = listOf("商品名称", "商品说明", "商品描述", "商品信息", "商品", "订单标题")
private val merchantLabels = listOf("商家名称", "商户全称", "商户简称", "商户名称", "交易对方", "收款方", "商户", "商家")
private val timeLabels = listOf("支付时间", "付款时间", "交易时间", "转账时间", "到账时间", "退款时间", "收款时间")
private val channelLabels = listOf("支付机构", "支付渠道", "支付平台")
private val methodLabels = listOf("支付方式", "付款方式", "扣款账户", "付款账户")
private val actualLabels = listOf("实付金额", "实付", "实际支付", "支付金额", "付款金额", "退款金额", "转账金额", "到账金额", "收款金额", "交易金额")
private val otherLabels = listOf("订单金额", "订单原价", "优惠", "服务费", "手续费", "余额", "商户订单号", "订单编号")
private val allLabels = (referenceLabels + productLabels + merchantLabels + timeLabels + methodLabels +
    actualLabels + otherLabels + channelLabels).sortedByDescending(String::length)

private fun labelOf(line: String): String? = allLabels.firstOrNull { label ->
    line.startsWith(label) && (line.length == label.length || line[label.length].let { it.isWhitespace() || it in ":：¥￥+−-0123456789" })
}

private class ScreenFields(private val lines: List<String>) {
    fun values(labels: List<String>): List<String> = lines.mapIndexedNotNull { index, line ->
        val label = labelOf(line)?.takeIf { it in labels } ?: return@mapIndexedNotNull null
        val same = line.removePrefix(label).trimStart(' ', '\t', ':', '：')
        val next = lines.getOrNull(index + 1)?.takeUnless { labelOf(it) != null }
        same.ifBlank { next.orEmpty() }.trim().takeIf(String::isNotEmpty)
    }.distinct()

    fun one(labels: List<String>): String? = values(labels).singleOrNull()?.take(100)

    fun amounts(): List<Long> {
        val labeled = values(actualLabels).mapNotNull { exactAmount.matchEntire(it)?.groupValues?.get(1)?.replace(",", "")?.let(::cents) }
        if (labeled.isNotEmpty()) return labeled.distinct()
        return lines.mapIndexedNotNull { index, line ->
            if (index > 0 && labelOf(lines[index - 1]) in otherLabels) return@mapIndexedNotNull null
            val match = shownAmount.matchEntire(line) ?: return@mapIndexedNotNull null
            cents(match.groupValues[1].ifEmpty { match.groupValues[2] }.replace(",", ""))
        }.distinct()
    }
}

internal fun recognizeScreen(text: String, today: LocalDate): ScreenDraft? {
    val lines = text.lineSequence().map { it.trim().replace('\u00a0', ' ') }.filter(String::isNotEmpty).toList()
    val compact = lines.map { it.filterNot(Char::isWhitespace) }
    if (compact.any { line ->
        listOf("待收款", "待支付", "支付失败", "转账失败", "付款失败", "已取消", "已退回", "请输入支付密码").any(line::contains)
    }) return null
    val fields = ScreenFields(lines)
    val transferPage = compact.any { it in listOf("转账详情", "微信转账", "支付宝转账") }
    val receivedTransfer = transferPage && compact.any { it in listOf("已收款", "对方已收款", "已到账") }
    val matched = states.filterValues { labels -> compact.any { line ->
        labels.any { label -> line == label || line.startsWith("$label：") || line.startsWith("$label:") }
    } }.keys
    val kind = when {
        transferPage && (receivedTransfer || matched == setOf(Kind.EXPENSE)) -> Kind.TRANSFER
        else -> matched.singleOrNull() ?: return null
    }
    val amount = fields.amounts().singleOrNull() ?: return null
    val institution = fields.one(channelLabels)
    val channel = when {
        institution?.contains("财付通") == true || institution?.contains("微信支付") == true -> WECHAT
        institution?.contains("支付宝") == true -> ALIPAY
        compact.any { "微信支付" in it || "财付通" in it || it == "微信转账" } &&
            compact.none { it == "支付宝" || it == "支付宝转账" } -> WECHAT
        compact.any { it == "支付宝" || it == "支付宝转账" || it.startsWith("支付宝交易号") } -> ALIPAY
        else -> null
    }
    val paymentChannel = institution ?: when (channel) { WECHAT -> "微信支付"; ALIPAY -> "支付宝"; else -> null }
    val product = fields.one(productLabels)
    val merchant = fields.one(merchantLabels)
    val method = fields.one(methodLabels)
    val times = fields.values(timeLabels)
    val found = (times.takeIf(List<String>::isNotEmpty) ?: lines).flatMap { dateTime.findAll(it).toList() }
    val parsed = found.mapNotNull { match ->
        runCatching {
            val groups = match.groupValues
            val date = LocalDate.of(groups[1].toInt(), groups[2].toInt(), groups[3].toInt())
            val time = groups[4].takeIf(String::isNotBlank)?.let {
                LocalTime.of(it.toInt(), groups[5].toInt(), groups[6].toIntOrNull() ?: 0)
            }
            date to time
        }.getOrNull()
    }.distinct()
    val date = parsed.map { it.first }.distinct().singleOrNull()
    val timestamp = parsed.filter { it.first == date }.mapNotNull { it.second }.distinct().singleOrNull()
    val transactionTime = date?.let { if (timestamp == null) it.toString() else "$it $timestamp" }
    val title = product ?: merchant ?: (paymentChannel.orEmpty() + kind.label)
    val note = listOfNotNull(
        merchant?.takeUnless { it == title }?.let { "商户 $it" },
        paymentChannel?.let { "支付渠道 $it" },
        method?.let { "支付方式 $it" },
        transactionTime?.let { "交易时间 $it" }
    ).joinToString(" · ").ifEmpty { "识屏确认入账" }
    val entry = Entry(title = title, cents = amount, kind = kind, category = category(title, kind),
        date = (date ?: today).toString(), note = note)
    val ref = fields.one(referenceLabels)?.filterNot(Char::isWhitespace)?.takeIf {
        it.matches(Regex("[0-9A-Za-z_-]{8,64}"))
    }
    val unique = if (channel != null && ref != null) entry.copy(id = paymentId(channel, kind, ref)) else entry
    return ScreenDraft(unique, product, merchant, paymentChannel, method, transactionTime)
}
