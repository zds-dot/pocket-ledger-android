package cn.zds.pocketledger

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import java.time.YearMonth

internal val chartColors = listOf(
    Color(0xFF11664E), Color(0xFF4678A1), Color(0xFFBF6A36), Color(0xFF8067A2),
    Color(0xFF728A38), Color(0xFFB84D70), Color(0xFF987A48), Color(0xFF387E80)
)

@Composable
internal fun LedgerCalendar(month: YearMonth, entries: List<Entry>, day: String?, select: (String?) -> Unit) {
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
                    Box(Modifier.weight(1f).height(44.dp), contentAlignment = Alignment.Center) {
                        if (n in 1..month.lengthOfMonth()) {
                            val date = month.atDay(n).toString()
                            val colors = if (day == date) ButtonDefaults.textButtonColors(
                                containerColor = MaterialTheme.colorScheme.secondaryContainer
                            ) else ButtonDefaults.textButtonColors()
                            TextButton(
                                onClick = { select(if (day == date) null else date) },
                                colors = colors, contentPadding = PaddingValues(0.dp)
                            ) {
                                Text(n.toString() + if (date in recorded) "·" else "")
                            }
                        }
                    }
                }
            }
        }
        if (day != null) TextButton(onClick = { select(null) }) { Text("查看全月流水") }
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
