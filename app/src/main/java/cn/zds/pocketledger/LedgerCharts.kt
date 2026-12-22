package cn.zds.pocketledger

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import java.time.LocalDate
import java.time.YearMonth

internal val chartColors = listOf(
    Color(0xFF11664E), Color(0xFF4678A1), Color(0xFFBF6A36), Color(0xFF8067A2),
    Color(0xFF728A38), Color(0xFFB84D70), Color(0xFF987A48), Color(0xFF387E80)
)

@Composable
internal fun CalendarWithTotals(
    month: YearMonth, entries: List<Entry>, selected: Int,
    previewDay: LocalDate, total: Totals, select: (Int) -> Unit
) {
    Surface(shape = MaterialTheme.shapes.medium, tonalElevation = 1.dp) {
        Column(Modifier.fillMaxWidth().padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text("${month.year} 年 ${month.monthValue} 月日历", style = MaterialTheme.typography.titleSmall)
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                Box(Modifier.weight(1f)) {
                    LedgerCalendar(month, entries, selected, select)
                }
                VerticalDivider(Modifier.height(128.dp))
                Column(Modifier.widthIn(min = 76.dp, max = 148.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text("${previewDay.monthValue} 月 ${previewDay.dayOfMonth} 日", style = MaterialTheme.typography.titleSmall)
                    Column {
                        Text("收入", color = IncomeColor, style = MaterialTheme.typography.labelMedium)
                        Text(money(total.income), color = IncomeColor, style = MaterialTheme.typography.titleSmall)
                    }
                    Column {
                        Text("支出", color = ExpenseColor, style = MaterialTheme.typography.labelMedium)
                        Text(money(total.expense), color = ExpenseColor, style = MaterialTheme.typography.titleSmall)
                    }
                }
            }
        }
    }
}

@Composable
private fun LedgerCalendar(month: YearMonth, entries: List<Entry>, day: Int, select: (Int) -> Unit) {
    val first = month.atDay(1).dayOfWeek.value - 1
    val count = (first + month.lengthOfMonth() + 6) / 7
    val recorded = entries.mapTo(hashSetOf(), Entry::date)
    Column(Modifier.fillMaxWidth()) {
        Row(Modifier.fillMaxWidth()) {
            listOf("一", "二", "三", "四", "五", "六", "日").forEach {
                Box(Modifier.weight(1f), contentAlignment = Alignment.Center) { Text(it) }
            }
        }
        repeat(count) { week ->
            Row(Modifier.fillMaxWidth()) {
                repeat(7) { weekday ->
                    val n = week * 7 + weekday - first + 1
                    Box(Modifier.weight(1f).height(38.dp), contentAlignment = Alignment.Center) {
                        if (n in 1..month.lengthOfMonth()) {
                            val date = month.atDay(n).toString()
                            val colors = if (day == n) ButtonDefaults.textButtonColors(
                                containerColor = MaterialTheme.colorScheme.secondaryContainer
                            ) else ButtonDefaults.textButtonColors()
                            TextButton(
                                onClick = { select(if (day == n) 0 else n) },
                                colors = colors, contentPadding = PaddingValues(0.dp)
                            ) {
                                Text(n.toString() + if (date in recorded) "·" else "")
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
internal fun ExpensePie(groups: List<Map.Entry<String, Long>>) {
    val positive = groups.filter { it.value > 0L }
    val sum = positive.sumOf { it.value }
    if (sum <= 0L) return
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.Center) {
        Canvas(Modifier.size(144.dp)) {
            var start = -90f
            positive.forEachIndexed { i, entry ->
                // Percent-to-angle conversion is only for drawing. Financial totals use integer cents.
                val sweep = (360.0 * entry.value / sum).toFloat()
                drawArc(chartColors[i % chartColors.size], start, sweep, useCenter = true)
                start += sweep
            }
        }
    }
}
