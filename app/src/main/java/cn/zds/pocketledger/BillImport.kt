package cn.zds.pocketledger

import java.nio.ByteBuffer
import java.nio.charset.CharacterCodingException
import java.nio.charset.CodingErrorAction
import java.time.LocalDate
import java.time.ZoneId
import java.util.UUID

internal const val BILL_LIMIT = 8 * 1024 * 1024

internal data class BillPreview(val rows: List<Entry>, val skipped: Int)

internal fun paymentId(source: String, kind: Kind, key: String): String =
    UUID.nameUUIDFromBytes("$source|${kind.name}|$key".toByteArray(Charsets.UTF_8)).toString()

internal fun parseBill(bytes: ByteArray): BillPreview {
    require(bytes.size <= BILL_LIMIT) { "文件超过 8 MB，请按月份分别导出。" }
    val text = try {
        Charsets.UTF_8.newDecoder().onMalformedInput(CodingErrorAction.REPORT)
            .decode(ByteBuffer.wrap(bytes)).toString()
    } catch (_: CharacterCodingException) {
        bytes.toString(charset("GB18030"))
    }
    val rows = readCsv(text.trimStart('\uFEFF'))
    val headerIndex = rows.indexOfFirst { row ->
        val columns = row.map(::cleanColumn)
        ("交易单号" in columns || "交易订单号" in columns || "交易号" in columns) &&
            ("收/支" in columns) && ("金额(元)" in columns || "金额" in columns)
    }
    require(headerIndex >= 0) { "未找到个人账单表头，请选择微信或支付宝的 CSV 文件。" }
    val header = rows[headerIndex].map(::cleanColumn)
    fun col(vararg names: String) = names.firstNotNullOfOrNull { header.indexOf(it).takeIf { i -> i >= 0 } }
    val account = when {
        "商户单号" in header && "交易单号" in header -> WECHAT
        "商家订单号" in header && ("交易号" in header || "交易订单号" in header) -> ALIPAY
        else -> throw IllegalArgumentException("暂不支持该账单格式。")
    }
    val channel = if (account == WECHAT) "微信支付" else "支付宝"
    val idCol = col("交易单号", "交易订单号", "交易号")
    val directionCol = col("收/支")
    val dateCol = col("交易时间", "付款时间", "交易创建时间")
    val stateCol = col("当前状态", "交易状态")
    val amountCol = col("金额(元)", "金额")
    val titleCol = col("商品", "商品说明", "商品名称")
    val counterparty = col("交易对方")
    val typeCol = col("交易类型", "类型", "交易分类")
    var skipped = 0
    val unique = linkedMapOf<String, Entry>()
    for (row in rows.drop(headerIndex + 1)) {
        fun get(index: Int?) = index?.let { row.getOrNull(it) }.orEmpty().trim().trimStart('\u0060')
        if (row.all { it.isBlank() } || row.size <= 1) continue
        val state = get(stateCol)
        val direction = get(directionCol)
        val type = get(typeCol)
        val id = get(idCol)
        val date = runCatching { LocalDate.parse(get(dateCol).take(10)) }.getOrNull()
        val amount = cents(get(amountCol).trimStart('¥', '￥').replace(",", ""))
        val kind = when {
            state in setOf("退款成功", "已退款") && direction == "收入" -> Kind.REFUND
            state !in setOf("支付成功", "交易成功", "付款成功", "已收钱", "已收款", "退款成功") -> null
            "退款" in type && direction == "收入" -> Kind.REFUND
            listOf("转账", "充值", "提现", "零钱通", "余额宝", "还款").any(type::contains) -> Kind.TRANSFER
            direction == "收入" -> Kind.INCOME
            direction == "支出" -> Kind.EXPENSE
            else -> null
        }
        if (date == null || amount == null || kind == null || !id.matches(Regex("[0-9A-Za-z_-]{8,64}"))) {
            skipped++
            continue
        }
        val title = get(titleCol).ifBlank { get(counterparty) }.ifBlank { "$channel${kind.label}" }.take(200)
        val key = paymentId(account, kind, id)
        if (key in unique) { skipped++; continue }
        unique[key] = Entry(id = key, title = title, cents = amount, kind = kind, category = category(title, kind),
            date = date.toString(), note = "$channel CSV 导入", zone = ZoneId.of("Asia/Shanghai").id)
    }
    return BillPreview(unique.values.toList(), skipped)
}

private fun cleanColumn(value: String) = value.trim().replace('（', '(').replace('）', ')')

private fun readCsv(text: String): List<List<String>> {
    val rows = mutableListOf<List<String>>()
    val row = mutableListOf<String>()
    val cell = StringBuilder()
    var quoted = false
    var i = 0
    while (i < text.length) {
        val char = text[i]
        when {
            char == '"' && quoted && text.getOrNull(i + 1) == '"' -> { cell.append('"'); i++ }
            char == '"' && (quoted || cell.isEmpty()) -> quoted = !quoted
            quoted -> cell.append(char)
            char == ',' -> { row.add(cell.toString()); cell.clear() }
            char == '\n' || char == '\r' -> {
                row.add(cell.toString())
                rows.add(row.toList())
                row.clear()
                cell.clear()
                if (char == '\r' && text.getOrNull(i + 1) == '\n') i++
            }
            else -> cell.append(char)
        }
        i++
    }
    require(!quoted) { "CSV 内容不完整，存在未闭合的引号。" }
    if (row.isNotEmpty() || cell.isNotEmpty()) rows.add(row + cell.toString())
    return rows
}

internal fun readBillBytes(input: java.io.InputStream): ByteArray {
    val output = java.io.ByteArrayOutputStream()
    val buffer = ByteArray(8192)
    while (true) {
        val read = input.read(buffer)
        if (read < 0) return output.toByteArray()
        require(output.size() + read <= BILL_LIMIT) { "文件超过 8 MB，请按月份分别导出。" }
        output.write(buffer, 0, read)
    }
}
