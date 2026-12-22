package cn.zds.pocketledger

import android.content.Context
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp

internal class CategoryBook(context: Context) {
    private val prefs = context.getSharedPreferences("ledger-categories", Context.MODE_PRIVATE)
    private var current by mutableStateOf(load())

    private fun load() = listOf(Kind.EXPENSE, Kind.INCOME, Kind.TRANSFER).associateWith(::options)

    private fun scope(kind: Kind): Kind = if (kind == Kind.REFUND) Kind.EXPENSE else kind

    private fun values(kind: Kind, type: String): Set<String> {
        return prefs.getStringSet("${scope(kind).name}-$type", emptySet()).orEmpty().toSet()
    }

    fun list(kind: Kind): List<String> {
        return current.getValue(scope(kind))
    }

    private fun options(kind: Kind): List<String> {
        val defaults = when (scope(kind)) {
            Kind.INCOME -> listOf("工资", "奖金", "经营收入", "投资收益", "兼职", "收入")
            Kind.TRANSFER -> listOf("转账")
            else -> categories.filterNot { it == "收入" || it == "转账" || it == "其他" }
        }
        return ((defaults + values(kind, "added").sorted()).distinct() - values(kind, "hidden")) + "其他"
    }

    fun add(kind: Kind, name: String): Boolean {
        if (name.isBlank() || name.length > 20 || list(kind).any { it.equals(name, ignoreCase = true) }) return false
        val prefix = scope(kind).name
        prefs.edit()
            .putStringSet("$prefix-added", values(kind, "added") + name)
            .putStringSet("$prefix-hidden", values(kind, "hidden") - name)
            .apply()
        current = load()
        return true
    }

    fun remove(kind: Kind, names: Set<String>) {
        val selected = names - "其他"
        val prefix = scope(kind).name
        val custom = values(kind, "added")
        prefs.edit()
            .putStringSet("$prefix-added", custom - selected)
            .putStringSet("$prefix-hidden", values(kind, "hidden") + selected)
            .apply()
        current = load()
    }

    fun suggest(title: String, kind: Kind): String {
        val label = if (kind == Kind.INCOME) {
            listOf("工资", "奖金", "兼职", "投资收益", "经营收入").firstOrNull(title::contains) ?: "收入"
        } else category(title, kind)
        return label.takeIf { it in list(kind) } ?: "其他"
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun CategoryPicker(
    book: CategoryBook, kind: Kind, suggestion: String, selected: String?,
    open: Boolean, close: () -> Unit, choose: (String?) -> Unit
) {
    var removing by remember { mutableStateOf<Set<String>>(emptySet()) }
    var adding by remember { mutableStateOf(false) }
    var newName by remember { mutableStateOf("") }
    var error by remember { mutableStateOf("") }
    fun reset() {
        removing = emptySet()
        adding = false
        newName = ""
        error = ""
    }
    fun select(name: String?) { choose(name); reset(); close() }
    fun add() {
        val name = newName.trim()
        if (book.add(kind, name)) select(name)
        else error = "请输入 1–20 个字符，名称不能重复。"
    }

    DropdownMenu(
        expanded = open,
        onDismissRequest = { reset(); close() },
        modifier = Modifier.width(266.dp).heightIn(max = 326.dp)
    ) {
        Row(
            Modifier.fillMaxWidth().padding(start = 14.dp, end = 6.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                when {
                    removing.isNotEmpty() -> "已选 ${removing.size} 项"
                    adding -> "新增分类"
                    else -> "${kind.label}分类"
                },
                Modifier.weight(1f),
                style = MaterialTheme.typography.titleSmall
            )
            when {
                removing.isNotEmpty() -> TextButton(onClick = {
                    book.remove(kind, removing)
                    if (selected in removing) choose(null)
                    reset()
                }) { Text("删除", color = ExpenseColor) }
                adding -> TextButton(onClick = ::add) { Text("添加") }
                else -> TextButton(onClick = { adding = true }) { Text("＋ 新分类") }
            }
        }
        if (adding) {
            OutlinedTextField(
                newName, { newName = it; error = "" },
                Modifier.fillMaxWidth().padding(horizontal = 14.dp),
                singleLine = true, label = { Text("分类名称") },
                isError = error.isNotBlank(),
                supportingText = { if (error.isNotBlank()) Text(error) }
            )
        } else {
            if (removing.isEmpty()) {
                DropdownMenuItem({ Text("自动 · $suggestion") }, onClick = { select(null) })
            } else {
                DropdownMenuItem({ Text("取消选择") }, onClick = { removing = emptySet() })
            }
            book.list(kind).forEach { name ->
                Row(
                    Modifier.fillMaxWidth().combinedClickable(
                        onClick = {
                            if (removing.isEmpty()) select(name)
                            else if (name != "其他") removing = if (name in removing) removing - name else removing + name
                        },
                        onLongClick = if (name == "其他") null else ({ removing = removing + name })
                    ).heightIn(min = 46.dp).padding(horizontal = 14.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(name, Modifier.weight(1f))
                    if (name in removing || (removing.isEmpty() && name == selected)) Text("✓")
                }
            }
        }
    }
}
