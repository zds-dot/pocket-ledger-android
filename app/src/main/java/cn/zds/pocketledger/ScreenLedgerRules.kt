package cn.zds.pocketledger

import java.text.Normalizer
import java.time.LocalDate
import java.time.LocalTime

internal const val WECHAT = "com.tencent.mm"
internal const val ALIPAY = "com.eg.android.AlipayGphone"

internal enum class ScreenFlow(val label: String) { RECEIVE("收款"), PAY("付款") }

internal data class ScreenDraft(
    val entry: Entry,
    val flow: ScreenFlow,
    val platform: String?,
    val product: String?,
    val transactionTime: String?,
    val hasReference: Boolean,
    val hasPreciseTime: Boolean
) {
    fun confirmed(category: String): Entry = entry.copy(category = category)
}

internal sealed interface ScreenRead {
    data class Ready(val draft: ScreenDraft) : ScreenRead
    data class Uncertain(val reason: String) : ScreenRead
}

private val refundStates = listOf("退款成功", "退款到账", "已退款")
private val transferStates = listOf("转账成功", "转账已收款", "转账已到账")
private val incomeStates = listOf("收款成功", "收款到账", "实收款")
private val paidStates = listOf("支付成功", "付款成功", "支付完成", "已支付", "已付款", "付款完成")
private val neutralStates = listOf("交易成功", "交易完成", "已完成", "订单已完成")
private val pendingStates = listOf("待收款", "待支付", "支付失败", "转账失败", "付款失败", "已取消", "已退回", "等待付款", "请输入支付密码")
private val amountNumber = "(?:[0-9]{1,3}(?:,[0-9]{3})+|[0-9]+)(?:\\.[0-9]{1,2})?"
private val exactAmount = Regex("^([+−-])?\\s*¥?\\s*($amountNumber)\\s*元?$")
private val shownAmount = Regex("^([+−-])?\\s*(?:¥\\s*($amountNumber)|([0-9]+\\.[0-9]{2})|([0-9]+)\\s*元)\\s*元?$")
private val dateTime = Regex("(?<![0-9])([0-9]{4})\\s*[-/.年]\\s*([0-9]{1,2})\\s*[-/.月]\\s*([0-9]{1,2})\\s*日?(?:\\s+([0-9]{1,2}):([0-9]{2})(?::([0-9]{2}))?)?(?![0-9])")
private val refLabels = listOf("微信支付单号", "交易订单号", "支付宝交易号", "转账单号", "交易单号", "交易号")
private val goodsLabels = listOf("商品名称", "商品说明", "商品描述", "商品信息", "商品详情名称", "商品", "交易商品", "货物名称", "货物", "货品名称", "货品",
    "菜品名称", "菜品", "服务名称", "服务项目", "消费项目", "项目名称", "订单标题", "订单名称", "商品或服务", "消费内容", "项目内容", "货物信息", "购买商品", "购买项目", "费用项目", "商品全称")
private val merchantLabels = listOf("商家名称", "商户全称", "商户简称", "商户名称", "交易对方", "收款方", "商户", "商家", "店铺名称", "门店名称", "门店")
private val payTimeLabels = listOf("支付时间", "付款时间", "转账时间", "到账时间", "退款时间", "收款时间")
private val generalTimeLabels = listOf("交易时间", "完成时间", "下单时间", "订单时间")
private val channelLabels = listOf("支付机构", "支付渠道", "支付平台")
private val methodLabels = listOf("支付方式", "付款方式", "扣款账户", "付款账户")
private val statusLabels = listOf("交易状态", "支付状态", "当前状态", "订单状态", "退款状态", "账单状态")
private val payLabels = listOf("实付金额", "实付", "实际支付", "实际付款", "支付金额", "付款金额", "实付款", "实付款项", "合计实付")
private val incomeLabels = listOf("实收金额", "实收", "到账金额", "收款金额", "实际到账")
private val refundLabels = listOf("退款金额", "实退金额", "退款到账金额")
private val transferLabels = listOf("转账金额", "转出金额", "转入金额", "实转金额")
private val genericAmountLabels = listOf("交易金额", "金额")
private val excludedLabels = listOf("订单金额", "订单原价", "商品金额", "商品总价", "原价", "小计", "合计", "优惠", "平台优惠", "红包",
    "服务费", "配送费", "打包费", "手续费", "余额", "商户订单号", "订单编号")
private val allLabels = (refLabels + goodsLabels + merchantLabels + payTimeLabels + generalTimeLabels + channelLabels + methodLabels +
    statusLabels + payLabels + incomeLabels + refundLabels + transferLabels + genericAmountLabels + excludedLabels).sortedByDescending(String::length)
private val attachedLabels = allLabels.filter { it.length >= 3 && it !in merchantLabels + excludedLabels }.toSet()

private fun normalize(text: String): String = Normalizer.normalize(text, Normalizer.Form.NFKC)
    .replace('\u00a0', ' ').replace("\u200b", "").trim()

private fun labelOf(line: String): String? = allLabels.firstOrNull { label ->
    line.startsWith(label) && (line.length == label.length || label in attachedLabels ||
        line[label.length].let { it.isWhitespace() || it in ":¥+−-0123456789" })
}

private data class SourcedAmount(val cents: Long, val direction: Kind? = null)

private class ScreenFields(private val lines: List<String>) {
    fun values(labels: List<String>): List<String> = lines.mapIndexedNotNull { index, line ->
        val label = labelOf(line)?.takeIf { it in labels } ?: return@mapIndexedNotNull null
        val same = line.removePrefix(label).trimStart(' ', '\t', ':')
        val next = lines.getOrNull(index + 1)?.takeUnless { labelOf(it) != null }
        same.ifBlank { next.orEmpty() }.trim().takeIf(String::isNotEmpty)
    }.distinct()

    fun one(labels: List<String>): String? = values(labels).singleOrNull()?.take(100)

    private fun sourced(match: MatchResult, value: String): SourcedAmount? = cents(value.replace(",", ""))?.let {
        SourcedAmount(it, when (match.groupValues[1]) {
            "+" -> Kind.INCOME
            "-", "−" -> Kind.EXPENSE
            else -> null
        })
    }

    fun labeledAmounts(labels: List<String>): List<SourcedAmount> = values(labels).mapNotNull { value ->
        exactAmount.matchEntire(value)?.let { sourced(it, it.groupValues[2]) }
    }

    fun mainAmounts(): List<SourcedAmount> = lines.mapIndexedNotNull { index, line ->
        if (index > 0 && labelOf(lines[index - 1]) in excludedLabels) return@mapIndexedNotNull null
        val match = shownAmount.matchEntire(line) ?: return@mapIndexedNotNull null
        sourced(match, match.groupValues.drop(2).first(String::isNotEmpty))
    }
}


private val platformNames = linkedMapOf(
    "美团" to listOf("美团外卖", "美团团购", "美团"),
    "饿了么" to listOf("饿了么"),
    "淘宝" to listOf("手机淘宝", "淘宝", "天猫"),
    "京东" to listOf("京东到家", "京东"),
    "拼多多" to listOf("拼多多"),
    "抖音" to listOf("抖音商城", "抖音电商", "抖音"),
    "滴滴" to listOf("滴滴出行", "滴滴"),
    "铁路12306" to listOf("铁路12306", "中国铁路12306")
)
private val detailHeaders = setOf("商品明细", "商品清单", "订单商品", "货物明细", "服务明细",
    "菜品明细", "菜品清单", "商品列表", "购买内容")
private val pageHeaders = setOf("账单详情", "交易详情", "订单详情", "订单明细", "支付详情",
    "转账详情", "退款详情", "订单信息", "订单状态", "展开详情", "更多", "完成", "返回", "查看订单", "联系客服")
private val titleSeparator = Regex("^\\s*[·•・|:—–]\\s*")
private val namedQuantity = Regex("^(.{2,55}?)\\s*(?:[×xX*]\\s*[0-9]{1,3})(?:\\s+.*)?$")
private val uiAction = Regex("^(查看|联系|申请|退款|确认|返回|评价|再来|进入|点击|复制|展开|收起|配送|推荐|开具|问题|常见|订单号|订单编号|配送|送达).*$")

internal fun screenTitle(platform: String?, subject: String?, kind: Kind): String {
    val left = platform?.trim().orEmpty()
    val right = subject?.trim().orEmpty()
    return when {
        left.isEmpty() -> right.ifEmpty { kind.label }
        right.isEmpty() || right == left -> left
        else -> "$left · $right"
    }
}

private fun usableSubject(raw: String): String? {
    val name = raw.trim().trimStart('|', '丨', '·', '•', ':', ' ').trim()
    if (name.isBlank() || labelOf(name) != null || name in pageHeaders || name in detailHeaders) return null
    return name
}
private val goodsKey = goodsLabels.sortedByDescending(String::length).joinToString("|") { label ->
    label.map { Regex.escape(it.toString()) }.joinToString("\\s*")
}
private val explicitGoods = Regex("^(?:[|丨·•]\\s*)?(?:$goodsKey)\\s*[:：]?\\s*(.*)$")
private val trailingField = Regex("\\s*(?:[|丨·•]\\s*)?(?:门店名称|门店|商家名称|商户名称|店铺名称|订单来源|来源APP|交易状态|订单状态|订单编号|交易单号|支付方式|付款方式)\\s*:", RegexOption.IGNORE_CASE)
private val goodsAggregate = Regex("^商品\\s*(?:金额|总价|小计|分类|列表|管理|详情|明细|清单)")
private val secondaryLabel = Regex("^(?:门店|店铺|商家|商户|来源\\s*APP)(?:\\s*[:：]|\\s+|$)", RegexOption.IGNORE_CASE)

private fun explicitGoodsValues(lines: List<String>): List<String> = lines.mapIndexedNotNull { index, line ->
    val match = explicitGoods.matchEntire(line) ?: return@mapIndexedNotNull null
    if (goodsAggregate.containsMatchIn(line)) return@mapIndexedNotNull null
    val value = match.groupValues[1].ifBlank {
        lines.getOrNull(index + 1)?.takeUnless { labelOf(it) != null }.orEmpty()
    }
    val clean = value.substring(0, trailingField.find(value)?.range?.first ?: value.length).trim()
    usableSubject(clean)?.takeUnless {
        secondaryLabel.containsMatchIn(it) || goodsAggregate.containsMatchIn(it) ||
            exactAmount.matches(it) || it in pageHeaders || it in detailHeaders
    }
}.distinct()

private data class PlatformMatch(val name: String, val lineIndex: Int, val alias: String)

private fun findPlatform(lines: List<String>): PlatformMatch? {
    val matches = lines.flatMapIndexed { index, line ->
        platformNames.mapNotNull { (name, aliases) ->
            aliases.firstOrNull { alias ->
                line == alias || line.startsWith("$alias ") || line.startsWith("$alias·") ||
                    line.startsWith("$alias•") || line.startsWith("$alias:") ||
                    line.startsWith("${alias}订单") || line.startsWith("${alias}交易")
            }?.let { PlatformMatch(name, index, it) }
        }
    }
    return matches.distinctBy(PlatformMatch::name).singleOrNull()
}

private fun productFromLayout(lines: List<String>, platform: PlatformMatch?, detail: Boolean, merchant: String?): List<String> {
    if (!detail && platform == null) return emptyList()
    fun possible(raw: String): String? {
        val value = usableSubject(namedQuantity.matchEntire(raw)?.groupValues?.get(1) ?: raw) ?: return null
        return value.takeIf {
            it.length in 2..65 && it.any { ch -> ch in '\u3400'..'\u9fff' || ch.isLetter() } &&
                it != merchant && labelOf(it) == null && it !in pageHeaders && it !in detailHeaders &&
                it !in refundStates + transferStates + incomeStates + paidStates + neutralStates + pendingStates &&
                !uiAction.matches(it) && platformNames.values.none { aliases -> it in aliases } &&
                it.none { ch -> ch == '¥' } && dateTime.find(it) == null
        }
    }

    val inline = platform?.let { match ->
        val remainder = lines[match.lineIndex].removePrefix(match.alias).trim()
        if (remainder.isBlank()) null else possible(titleSeparator.replaceFirst(remainder, ""))
    }
    if (inline != null) return listOf(inline)
    val quantityItems = lines.filter { namedQuantity.matches(it) }.mapNotNull(::possible)
    if (quantityItems.isNotEmpty()) return quantityItems

    val section = lines.indexOfFirst { it in detailHeaders }
    if (section >= 0) lines.getOrNull(section + 1)?.let(::possible)?.let { return listOf(it) }

    // Plain titles near a platform heading are often rendered without a field label.
    // Require a payment/detail page and an adjacent order heading to avoid guessing from unrelated text.
    if (platform != null && detail) {
        val nearby = lines.drop(platform.lineIndex + 1).take(4)
        val candidates = nearby.mapNotNull(::possible).distinct()
        if (nearby.any { it in pageHeaders || it.startsWith("订单状态") } && candidates.size == 1) return candidates
    }
    return emptyList()
}
internal fun recognizeScreen(text: String, today: LocalDate): ScreenDraft? =
    (readScreen(text, today) as? ScreenRead.Ready)?.draft

internal fun readScreen(text: String, today: LocalDate): ScreenRead {
    val lines = text.lineSequence().map(::normalize).filter(String::isNotEmpty).toList()
    if (lines.isEmpty()) return ScreenRead.Uncertain("这次没读到页面文字。请确认交易详情允许截屏。")
    val compact = lines.map { it.filterNot(Char::isWhitespace) }
    val fields = ScreenFields(lines)
    val explicitStatus = fields.values(statusLabels).map { it.filterNot(Char::isWhitespace) }
    val status = compact + explicitStatus
    fun has(states: List<String>) = status.any { line ->
        states.any { state -> line == state || line.startsWith("$state:") ||
            (line.startsWith(state) && line.drop(state.length).firstOrNull() in listOf('¥', '+', '-', '−')) }
    }
    if (has(pendingStates) || explicitStatus.any { value -> pendingStates.any(value::contains) }) {
        return ScreenRead.Uncertain("页面显示交易待确认、失败或已退回，暂不生成流水。")
    }
    val platformMatch = findPlatform(lines)
    val orderPlatform = platformMatch?.name
    val detail = explicitStatus.isNotEmpty() || compact.any {
        it in listOf("账单详情", "交易详情", "订单详情", "订单明细", "支付详情", "转账详情", "退款详情")
    }
    val transferPage = compact.any { it in listOf("转账详情", "微信转账", "支付宝转账", "转账记录") }
    val receivedTransfer = transferPage && has(listOf("已收款", "对方已收款", "已到账"))
    val fallback = fields.mainAmounts()
    val paid = fields.labeledAmounts(payLabels)
    val income = fields.labeledAmounts(incomeLabels)
    val refunds = fields.labeledAmounts(refundLabels)
    val signed = fallback.mapNotNull(SourcedAmount::direction).distinct().singleOrNull()
    val kind = when {
        has(refundStates) -> Kind.REFUND
        has(transferStates) || receivedTransfer || (transferPage && has(paidStates + neutralStates)) -> Kind.TRANSFER
        has(incomeStates) || (has(neutralStates) && income.isNotEmpty() && paid.isEmpty()) -> Kind.INCOME
        has(paidStates) -> Kind.EXPENSE
        has(neutralStates) && (detail || orderPlatform != null) && paid.isNotEmpty() -> Kind.EXPENSE
        has(neutralStates) && detail && signed != null -> signed
        else -> return ScreenRead.Uncertain("已经读到文字，但没判定是已完成的付款、收款还是退款。请显示交易状态。")
    }
    val primary = when (kind) {
        Kind.EXPENSE -> paid
        Kind.INCOME -> income
        Kind.REFUND -> refunds
        Kind.TRANSFER -> fields.labeledAmounts(transferLabels)
    }
    if (kind == Kind.REFUND && primary.isEmpty() && paid.isNotEmpty()) {
        return ScreenRead.Uncertain("订单已退款，但页面只显示原支付金额。请打开退款详情。")
    }
    val candidates = primary.ifEmpty { fields.labeledAmounts(genericAmountLabels) }.ifEmpty { fallback }
    val amounts = candidates.map(SourcedAmount::cents).distinct()
    val amount = amounts.singleOrNull() ?: return ScreenRead.Uncertain(
        if (amounts.isEmpty()) "已识别为${kind.label}，但没找到金额。请让实付、实收或转账金额完整显示。"
        else "读到了多个候选金额，无法确认哪一个应入账。请打开有「实付／实收金额」的详情。"
    )

    val flow = when (kind) {
        Kind.EXPENSE -> ScreenFlow.PAY
        Kind.INCOME, Kind.REFUND -> ScreenFlow.RECEIVE
        Kind.TRANSFER -> {
            val direction = (candidates + fallback).filter { it.cents == amount }
                .mapNotNull(SourcedAmount::direction).distinct().singleOrNull()
            when {
                direction == Kind.INCOME || has(listOf("收到转账", "转入成功", "我已收款")) -> ScreenFlow.RECEIVE
                direction == Kind.EXPENSE || has(listOf("对方已收款", "转出成功")) ||
                    fields.labeledAmounts(listOf("转出金额")).isNotEmpty() -> ScreenFlow.PAY
                fields.labeledAmounts(listOf("转入金额")).isNotEmpty() -> ScreenFlow.RECEIVE
                else -> return ScreenRead.Uncertain("识别到了转账金额，但没分清是收款还是付款。请显示交易方向或对方收款状态。")
            }
        }
    }
    val institution = fields.one(channelLabels)
    val method = fields.one(methodLabels)
    val combined = (listOfNotNull(institution, method) + compact).joinToString("|")
    val wechat = listOf("微信支付", "财付通", "微信转账").any(combined::contains)
    val alipay = listOf("支付宝", "支付宝交易号").any(combined::contains)
    val channel = when {
        wechat && !alipay -> WECHAT
        alipay && !wechat -> ALIPAY
        else -> null
    }
    val paymentChannel = institution ?: when (channel) { WECHAT -> "微信支付"; ALIPAY -> "支付宝"; else -> null }
    val merchant = fields.one(merchantLabels)
    val product = explicitGoodsValues(lines)
        .ifEmpty { productFromLayout(lines, platformMatch, detail, merchant) }
        .distinct().take(4).joinToString("、").take(100).ifBlank { null }
    val times = fields.values(payTimeLabels).ifEmpty { fields.values(generalTimeLabels) }.ifEmpty { lines }
    val matches = times.flatMap { dateTime.findAll(it).toList() }
    val parsed = matches.mapNotNull { match ->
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
    val hasPreciseTime = timestamp != null && matches.any { it.groupValues[6].isNotBlank() }
    val timePattern = if (hasPreciseTime) "HH:mm:ss" else "HH:mm"
    val transactionTime = date?.let {
        if (timestamp == null) it.toString() else "$it " + timestamp.format(java.time.format.DateTimeFormatter.ofPattern(timePattern))
    }
    val platform = orderPlatform ?: paymentChannel
    val title = screenTitle(platform, product, kind)
    val entry = Entry(title = title, cents = amount, kind = kind, category = "",
        date = (date ?: today).toString(),
        note = listOfNotNull(
            transactionTime?.let { "交易时间 $it" },
            flow.label.takeIf { kind == Kind.TRANSFER }
        ).joinToString(" · "))
    val ref = fields.one(refLabels)?.filterNot(Char::isWhitespace)?.takeIf { it.matches(Regex("[0-9A-Za-z_-]{8,64}")) }
    val unique = if (channel != null && ref != null) entry.copy(id = paymentId(channel, kind, ref)) else entry
    return ScreenRead.Ready(ScreenDraft(unique, flow, platform, product, transactionTime, channel != null && ref != null, hasPreciseTime))
}
