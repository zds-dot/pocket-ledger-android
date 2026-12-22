package cn.zds.pocketledger

import android.content.Context
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectDragGesturesAfterLongPress
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.boundsInWindow
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import kotlinx.coroutines.delay
import org.json.JSONArray
import kotlin.math.roundToInt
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
        val available = ((defaults + values(kind, "added").sorted()).distinct() - values(kind, "hidden")) + "其他"
        val order = prefs.getString("${scope(kind).name}-order", null)?.let { encoded ->
            runCatching {
                val json = JSONArray(encoded)
                List(json.length()) { json.getString(it) }
            }.getOrNull()
        }.orEmpty()
        return orderedCategories(available, order)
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

    fun move(kind: Kind, name: String, index: Int) {
        val previous = list(kind)
        val next = moveCategory(previous, name, index)
        if (next == previous) return
        prefs.edit().putString("${scope(kind).name}-order", JSONArray(next).toString()).apply()
        current = load()
    }

    fun suggest(title: String, kind: Kind): String {
        val label = if (kind == Kind.INCOME) {
            listOf("工资", "奖金", "兼职", "投资收益", "经营收入").firstOrNull(title::contains) ?: "收入"
        } else category(title, kind)
        return label.takeIf { it in list(kind) } ?: "其他"
    }
}

private data class CategoryDrag(
    val name: String, val origin: Int, val scrollStart: Int,
    val pointerY: Float, val distance: Float = 0f
)

@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun CategoryRows(
    names: List<String>, scroll: ScrollState, viewport: Rect?,
    selected: (String) -> Boolean, select: (String) -> Unit,
    longSelect: ((String) -> Unit)? = null, move: ((String, Int) -> Unit)? = null
) {
    var drag by remember { mutableStateOf<CategoryDrag?>(null) }
    val latestViewport by rememberUpdatedState(viewport)
    val latestMove by rememberUpdatedState(move)
    val latestNames by rememberUpdatedState(names)
    val rowHeight = with(LocalDensity.current) { 48.dp.toPx() }

    fun destination(active: CategoryDrag): Int {
        val offset = active.distance + scroll.value - active.scrollStart
        return (active.origin + (offset / rowHeight).roundToInt()).coerceIn(0, latestNames.lastIndex.coerceAtLeast(0))
    }

    LaunchedEffect(drag?.name) {
        if (drag == null) return@LaunchedEffect
        while (true) {
            val active = drag ?: break
            val bounds = latestViewport
            if (bounds != null) {
                val edge = rowHeight * 0.8f
                val speed = when {
                    active.pointerY < bounds.top + edge -> -rowHeight / 7f
                    active.pointerY > bounds.bottom - edge -> rowHeight / 7f
                    else -> 0f
                }
                if (speed != 0f) scroll.dispatchRawDelta(speed)
            }
            delay(20)
        }
    }

    names.forEachIndexed { index, name ->
        key(name) {
            val active = drag
            val source = active?.name == name
            val target = active != null && destination(active) == index
            val highlight = source || target
            Row(
                Modifier.fillMaxWidth().height(48.dp)
                    .background(if (highlight) MaterialTheme.colorScheme.secondaryContainer else Color.Transparent),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Row(
                    Modifier.weight(1f).fillMaxHeight().combinedClickable(
                        onClick = { if (drag == null) select(name) },
                        onLongClick = longSelect?.let { callback -> { callback(name) } }
                    ).padding(start = 14.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(name, Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis)
                    if (selected(name)) Text("✓", Modifier.padding(end = 6.dp))
                }
                if (move != null && names.size > 1) {
                    var handleTop by remember { mutableFloatStateOf(0f) }
                    Box(
                        Modifier.width(52.dp).fillMaxHeight()
                            .onGloballyPositioned { handleTop = it.boundsInWindow().top }
                            .semantics { contentDescription = "长按拖动 $name" }
                            .pointerInput(name) {
                                detectDragGesturesAfterLongPress(
                                    onDragStart = { point ->
                                        val origin = latestNames.indexOf(name)
                                        if (origin >= 0) drag = CategoryDrag(name, origin, scroll.value, handleTop + point.y)
                                    },
                                    onDrag = { change, delta ->
                                        change.consume()
                                        drag = drag?.let { it.copy(pointerY = it.pointerY + delta.y, distance = it.distance + delta.y) }
                                    },
                                    onDragEnd = {
                                        drag?.let { latestMove?.invoke(it.name, destination(it)) }
                                        drag = null
                                    },
                                    onDragCancel = { drag = null }
                                )
                            },
                        contentAlignment = Alignment.Center
                    ) {
                        Text("⠿", style = MaterialTheme.typography.titleLarge, color = MaterialTheme.colorScheme.primary)
                    }
                }
            }
        }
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
    var viewport by remember { mutableStateOf<Rect?>(null) }
    val scroll = rememberScrollState()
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
        scrollState = scroll,
        modifier = Modifier.width(266.dp).heightIn(max = 344.dp)
            .onGloballyPositioned { viewport = it.boundsInWindow() }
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
            CategoryRows(
                book.list(kind), scroll, viewport,
                selected = { name -> name in removing || (removing.isEmpty() && name == selected) },
                select = { name ->
                    if (removing.isEmpty()) select(name)
                    else if (name != "其他") removing = if (name in removing) removing - name else removing + name
                },
                longSelect = { name -> if (name != "其他") removing = removing + name },
                move = if (removing.isEmpty()) ({ name, index -> book.move(kind, name, index) }) else null
            )
        }
    }
}

@Composable
internal fun CategorySearchMenu(
    book: CategoryBook, kinds: List<Kind>, used: List<String>, selected: String?,
    open: Boolean, close: () -> Unit, choose: (String?) -> Unit
) {
    val scroll = rememberScrollState()
    var viewport by remember { mutableStateOf<Rect?>(null) }
    val currentNames = kinds.flatMap(book::list).toSet()
    val historical = used.distinct().filterNot(currentNames::contains)
    DropdownMenu(
        expanded = open, onDismissRequest = close, scrollState = scroll,
        modifier = Modifier.width(236.dp).heightIn(max = 370.dp).onGloballyPositioned { viewport = it.boundsInWindow() }
    ) {
        DropdownMenuItem({ Text("全部分类") }, onClick = { choose(null) })
        kinds.forEach { kind ->
            Text("${kind.label}分类", Modifier.padding(start = 14.dp, top = 6.dp), style = MaterialTheme.typography.labelMedium)
            CategoryRows(book.list(kind), scroll, viewport, selected = { it == selected }, select = choose,
                move = { name, index -> book.move(kind, name, index) })
        }
        if (historical.isNotEmpty()) {
            Text("历史分类", Modifier.padding(start = 14.dp, top = 6.dp), style = MaterialTheme.typography.labelMedium)
            CategoryRows(historical, scroll, viewport, selected = { it == selected }, select = choose)
        }
    }
}
