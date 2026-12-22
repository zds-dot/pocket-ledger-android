package cn.zds.pocketledger

import android.view.ViewGroup
import android.widget.NumberPicker
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import java.time.LocalDate
import java.time.YearMonth
import java.util.Locale

internal data class LedgerPeriod(val year: Int, val month: Int, val day: Int) {
    val label: String get() = when {
        month == 0 -> "${year} 年全年"
        day == 0 -> "${year} 年 ${month} 月整月"
        else -> "${year} 年 ${month} 月 ${day} 日"
    }

    private val prefix = when {
        month == 0 -> String.format(Locale.ROOT, "%04d-", year)
        day == 0 -> String.format(Locale.ROOT, "%04d-%02d-", year, month)
        else -> LocalDate.of(year, month, day).toString()
    }

    fun matches(date: String): Boolean = date.startsWith(prefix)

    fun withYear(value: Int): LedgerPeriod = adjusted(value, month)
    fun withMonth(value: Int): LedgerPeriod = adjusted(year, value)

    private fun adjusted(year: Int, month: Int): LedgerPeriod {
        val day = if (month == 0) 0 else day.coerceAtMost(YearMonth.of(year, month).lengthOfMonth())
        return LedgerPeriod(year, month, day)
    }
}

@Composable
internal fun PeriodHeader(period: LedgerPeriod, change: (LedgerPeriod) -> Unit) {
    var open by remember { mutableStateOf(false) }
    val today = LocalDate.now()
    Column {
        Row(
            Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            OutlinedButton({ open = true }, Modifier.weight(1f), contentPadding = PaddingValues(4.dp)) {
                Text("${period.year} 年", maxLines = 1)
            }
            OutlinedButton({ open = true }, Modifier.weight(1f), contentPadding = PaddingValues(4.dp)) {
                Text(if (period.month == 0) "全部月份" else "${period.month} 月", maxLines = 1)
            }
            OutlinedButton({ open = true }, Modifier.weight(1f), contentPadding = PaddingValues(4.dp)) {
                Text(if (period.day == 0) "全部日期" else "${period.day} 日", maxLines = 1)
            }
        }
        Text("查看 ${period.label}", style = MaterialTheme.typography.labelLarge)
    }
    if (open) {
        var draft by remember { mutableStateOf(period) }
        val maxDay = if (draft.month == 0) 0 else YearMonth.of(draft.year, draft.month).lengthOfMonth()
        AlertDialog(
            onDismissRequest = { open = false },
            title = { Text("选择日期范围") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                        PeriodWheel("年", 1, 9999, draft.year, Modifier.weight(1f), Int::toString) {
                            draft = draft.withYear(it)
                        }
                        PeriodWheel("月", 0, 12, draft.month, Modifier.weight(1f), { if (it == 0) "全部" else it.toString() }) {
                            draft = draft.withMonth(it)
                        }
                        PeriodWheel("日", 0, maxDay, draft.day, Modifier.weight(1f), { if (it == 0) "全部" else it.toString() }) {
                            draft = draft.copy(day = it)
                        }
                    }
                    Text(draft.label, style = MaterialTheme.typography.bodyMedium)
                    Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                        TextButton(onClick = { draft = draft.withMonth(0) }) { Text("全年") }
                        TextButton(onClick = {
                            draft = draft.withMonth(draft.month.takeIf { it > 0 } ?: today.monthValue).copy(day = 0)
                        }) { Text("整月") }
                        TextButton(onClick = {
                            draft = LedgerPeriod(today.year, today.monthValue, today.dayOfMonth)
                        }) { Text("今天") }
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = { change(draft); open = false }) { Text("应用") }
            },
            dismissButton = { TextButton(onClick = { open = false }) { Text("取消") } }
        )
    }
}

@Composable
private fun PeriodWheel(
    label: String, min: Int, max: Int, value: Int, modifier: Modifier,
    format: (Int) -> String, changed: (Int) -> Unit
) {
    val onChanged by rememberUpdatedState(changed)
    Column(modifier, horizontalAlignment = Alignment.CenterHorizontally) {
        Text(label, style = MaterialTheme.typography.labelLarge)
        AndroidView(
            modifier = Modifier.fillMaxWidth().height(118.dp),
            factory = { context ->
                NumberPicker(context).apply {
                    layoutParams = ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
                    descendantFocusability = ViewGroup.FOCUS_BLOCK_DESCENDANTS
                    contentDescription = label
                    setFormatter { format(it) }
                    setOnValueChangedListener { _, _, selected -> onChanged(selected) }
                }
            },
            update = { picker ->
                if (picker.maxValue != max || picker.minValue != min) {
                    picker.minValue = min
                    picker.maxValue = max
                    picker.wrapSelectorWheel = false
                    picker.setFormatter { format(it) }
                }
                if (picker.value != value) picker.value = value
                picker.isEnabled = max > min
            }
        )
    }
}
