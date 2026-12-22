package cn.zds.pocketledger

import android.os.Bundle
import android.content.Intent
import android.provider.Settings
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.viewModels
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.math.BigDecimal
import java.time.LocalDate
import java.time.YearMonth

internal val IncomeColor = Color(0xFF176842)
internal val ExpenseColor = Color(0xFFB3262E)
private val Accent = Color(0xFF385C82)
private val Ink = Color(0xFF222A34)
private val Paper = Color(0xFFF7F8FA)

class MainActivity : ComponentActivity() {
    private val ledger by viewModels<LedgerViewModel>()
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContent {
            MaterialTheme(colorScheme = lightColorScheme(
                primary = Accent, background = Paper, surface = Color.White,
                onSurface = Ink, onBackground = Ink, secondaryContainer = Color(0xFFE0EAF5)
            )) { LedgerScreen(ledger) }
        }
    }
}

@Composable
private fun LedgerScreen(model: LedgerViewModel) {
    val entries by model.entries.collectAsState()
    val categoryContext = LocalContext.current
    val categoryBook = remember(categoryContext) { CategoryBook(categoryContext) }
    var settings by rememberSaveable { mutableStateOf(false) }
    var expanded by rememberSaveable { mutableStateOf(true) }
    var selectedCategory by rememberSaveable { mutableStateOf<String?>(null) }
    BackHandler(settings) { settings = false }
    var query by rememberSaveable { mutableStateOf("") }
    var filter by rememberSaveable { mutableStateOf<Kind?>(null) }
    val today = LocalDate.now()
    var year by rememberSaveable { mutableIntStateOf(today.year) }
    var monthNumber by rememberSaveable { mutableIntStateOf(today.monthValue) }
    var day by rememberSaveable { mutableIntStateOf(0) }
    val period = LedgerPeriod(year, monthNumber, day)
    val periodEntries = remember(entries, period) { entries.filter { period.matches(it.date) } }
    val month = YearMonth.of(year, if (monthNumber == 0) today.monthValue else monthNumber)
    val calendarPeriod = LedgerPeriod(year, month.monthValue, 0)
    val calendarEntries = remember(entries, calendarPeriod) { entries.filter { calendarPeriod.matches(it.date) } }
    val previewDay = when {
        day != 0 -> month.atDay(day)
        YearMonth.from(today) == month -> today
        else -> month.atDay(1)
    }
    val previewTotals = remember(calendarEntries, previewDay) {
        totals(calendarEntries.filter { it.date == previewDay.toString() })
    }
    fun changePeriod(value: LedgerPeriod) {
        year = value.year
        monthNumber = value.month
        day = value.day
        selectedCategory = null
    }
    var creating by rememberSaveable { mutableStateOf(false) }
    var editorId by rememberSaveable { mutableStateOf<String?>(null) }
    var deleting by remember { mutableStateOf<Entry?>(null) }
    val snackbar = remember { SnackbarHostState() }
    val scope = rememberCoroutineScope()
    fun notice(message: String) { scope.launch { snackbar.showSnackbar(message) } }

    Scaffold(
        snackbarHost = { SnackbarHost(snackbar) },
        bottomBar = {
            if (!settings) Column(Modifier.imePadding().navigationBarsPadding()) {
                QuickPad(model, categoryBook, saved = {
                    notice("已记入今天")
                }, failed = { notice("保存失败") })
            }
        }
    ) { padding ->
        Box(Modifier.fillMaxSize().padding(padding), contentAlignment = Alignment.TopCenter) {
            LazyColumn(
                Modifier.widthIn(max = 780.dp).fillMaxWidth(),
                contentPadding = PaddingValues(20.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                item {
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                        Text(if (settings) "设置" else "青账", style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold)
                        TextButton(onClick = { settings = !settings }) { Text(if (settings) "返回账本" else "设置") }
                    }
                }
                if (!settings) {
                    item { PeriodHeader(period, ::changePeriod) }
                    item { Summary(totals(periodEntries)) }
                    item {
                        TextButton(onClick = { expanded = !expanded }) { Text(if (expanded) "收起日历和分类统计" else "展开日历和分类统计") }
                    }
                    if (expanded) {
                        item {
                            CalendarWithTotals(month, calendarEntries, day, previewDay, previewTotals) { chosen ->
                                changePeriod(LedgerPeriod(year, month.monthValue, chosen))
                            }
                            Text("分类净支出", style = MaterialTheme.typography.titleMedium)
                        }
                        val groups = periodEntries.filter { it.kind == Kind.EXPENSE || it.kind == Kind.REFUND }
                            .groupBy(Entry::category).mapValues { totals(it.value).expense }
                            .entries.sortedByDescending { it.value }
                        if (groups.isEmpty()) item { Text("该时段暂无支出。") } else item { ExpensePie(groups) }
                        items(groups, key = { "category:" + it.key }) { group ->
                            Card(onClick = { selectedCategory = group.key; filter = null; expanded = false }, modifier = Modifier.fillMaxWidth()) {
                                Row(Modifier.fillMaxWidth().padding(16.dp), horizontalArrangement = Arrangement.SpaceBetween) {
                                    val chartIndex = groups.filter { it.value > 0 }.indexOf(group)
                                    Text(group.key, color = if (chartIndex >= 0) chartColors[chartIndex % chartColors.size] else Ink)
                                    Text(money(group.value))
                                }
                            }
                        }
                    }

                    item {
                        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            OutlinedTextField(query, { query = it }, Modifier.weight(1f),
                                label = { Text("搜索当前流水") }, singleLine = true)
                            val searchKinds = filter?.let { listOf(it) } ?: listOf(Kind.EXPENSE, Kind.INCOME, Kind.TRANSFER)
                            val used = entries.filter { entry ->
                                filter == null || filter == entry.kind ||
                                    (filter == Kind.EXPENSE && entry.kind == Kind.REFUND)
                            }.map(Entry::category)
                            val options = (searchKinds.flatMap(categoryBook::list) + used).distinct()
                            var categorySearch by remember { mutableStateOf(false) }
                            Box {
                                OutlinedButton(onClick = { categorySearch = true }, modifier = Modifier.widthIn(max = 144.dp)) {
                                    Text(selectedCategory ?: "分类", maxLines = 1, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis)
                                }
                                DropdownMenu(categorySearch, { categorySearch = false }) {
                                    DropdownMenuItem({ Text("全部分类") }, onClick = {
                                        selectedCategory = null
                                        categorySearch = false
                                    })
                                    options.forEach { option ->
                                        DropdownMenuItem({ Text(option) }, onClick = {
                                            selectedCategory = option
                                            categorySearch = false
                                        })
                                    }
                                }
                            }
                        }
                        Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            listOf(null, Kind.EXPENSE, Kind.INCOME).forEach { kind ->
                                FilterChip(filter == kind, { if (kind != filter) selectedCategory = null; filter = kind }, { Text(kind?.label ?: "全部") })
                            }
                        }
                    }
                    if (selectedCategory != null) item {
                        FilterChip(true, { selectedCategory = null }, { Text("${selectedCategory} ×") })
                    }
                    val visible = periodEntries.filter { entry ->
                            (selectedCategory == null || entry.category == selectedCategory) &&
                            (filter == null || filter == entry.kind || (filter == Kind.EXPENSE && entry.kind == Kind.REFUND)) &&
                            listOf(entry.title, entry.category, entry.note).any { it.contains(query.trim(), ignoreCase = true) }
                    }
                    if (visible.isEmpty()) item { Text(if (periodEntries.isEmpty()) "该时段暂无流水。" else "没有符合条件的流水。") }
                    items(visible, key = Entry::id) { entry ->
                        EntryCard(entry) { editorId = entry.id }
                    }
                } else {
                    item {
                        Text("青账 0.2.5", style = MaterialTheme.typography.titleLarge)
                        Spacer(Modifier.height(12.dp))
                        Text("人民币账本。数据保存在本机，无需注册，也无需联网。")
                        Spacer(Modifier.height(8.dp))
                        Text("此版本暂无备份与还原功能。卸载应用或清除应用数据会删除本机流水。")
                        ScreenLedgerSettings()
                        Spacer(Modifier.height(12.dp))
                        PaymentNoticeSettings()
                        HistoricalBillImport(model)
                        TextButton(onClick = { creating = true }) { Text("批量文字录入／手动表单") }
                    }
                }
            }
        }
    }
    if (creating) {
        key("create") {
            EntryDialog(null, categoryBook, { creating = false }, { rows, done ->
                model.save(rows) { ok ->
                    done(ok)
                    if (ok) {
                        val firstDate = LocalDate.parse(rows.first().date)
                        changePeriod(LedgerPeriod(firstDate.year, firstDate.monthValue, 0))
                        creating = false
                        settings = false
                        filter = null
                        query = ""
                    }
                }
            })
        }
    }
    val editing = entries.firstOrNull { it.id == editorId }
    if (editing != null && deleting == null) key(editing.id) {
        EntryDialog(editing, categoryBook, { editorId = null }, { rows, done ->
            model.save(rows) { ok -> done(ok); if (ok) editorId = null }
        }, { deleting = editing })
    }
    deleting?.let { target ->
        var busy by remember { mutableStateOf(false) }
        AlertDialog(
            onDismissRequest = { if (!busy) deleting = null },
            title = { Text("删除这笔流水？") },
            text = { Text(target.title) },
            confirmButton = {
                TextButton(enabled = !busy, onClick = {
                    busy = true
                    model.delete(target) { ok ->
                        busy = false
                        deleting = null
                        if (ok) {
                            editorId = null
                            scope.launch {
                                if (snackbar.showSnackbar("流水已删除", "撤销", duration = SnackbarDuration.Long) == SnackbarResult.ActionPerformed) {
                                    model.save(listOf(target)) { restored -> notice(if (restored) "已恢复流水" else "恢复失败") }
                                }
                            }
                        } else notice("删除失败")
                    }
                }) { Text("删除") }
            },
            dismissButton = { TextButton({ deleting = null }, enabled = !busy) { Text("取消") } }
        )
    }
}

@Composable
private fun Summary(total: Totals) {
    Surface(shape = MaterialTheme.shapes.medium, tonalElevation = 1.dp) {
        Row(
            Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 10.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            SummaryValue("收入", money(total.income), IncomeColor, Modifier.weight(1f))
            SummaryValue("净支出", money(total.expense), ExpenseColor, Modifier.weight(1f))
            SummaryValue("结余", money(total.balance), Ink, Modifier.weight(1f))
        }
    }
}

@Composable
private fun SummaryValue(label: String, value: String, color: Color, modifier: Modifier) {
    Column(modifier) {
        Text(label, style = MaterialTheme.typography.labelMedium, color = color)
        Text(value, style = MaterialTheme.typography.titleMedium, color = color, fontWeight = FontWeight.SemiBold)
    }
}

@Composable
private fun EntryCard(entry: Entry, onEdit: () -> Unit) {
    Card(onClick = onEdit, modifier = Modifier.fillMaxWidth(), colors = CardDefaults.cardColors(containerColor = Color.White)) {
        Row(Modifier.fillMaxWidth().padding(16.dp), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f).padding(end = 12.dp)) {
                Text(entry.title, fontWeight = FontWeight.SemiBold)
                Text("${entry.date} · ${entry.category} · ${entry.kind.label}", style = MaterialTheme.typography.bodySmall)
                if (entry.note.isNotBlank()) Text(entry.note, style = MaterialTheme.typography.bodySmall)
            }
            val sign = when (entry.kind) { Kind.EXPENSE -> "−"; Kind.INCOME, Kind.REFUND -> "+"; Kind.TRANSFER -> "" }
            val color = when (entry.kind) {
                Kind.EXPENSE -> ExpenseColor
                Kind.INCOME, Kind.REFUND -> IncomeColor
                Kind.TRANSFER -> Ink
            }
            Text(sign + money(entry.cents), color = color, fontWeight = FontWeight.SemiBold)
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun EntryDialog(
    entry: Entry?, book: CategoryBook, close: () -> Unit,
    save: (List<Entry>, (Boolean) -> Unit) -> Unit, remove: (() -> Unit)? = null
) {
    var quick by rememberSaveable { mutableStateOf(entry == null) }
    var input by rememberSaveable { mutableStateOf("") }
    var title by rememberSaveable { mutableStateOf(entry?.title.orEmpty()) }
    var amount by rememberSaveable { mutableStateOf(entry?.let { BigDecimal.valueOf(it.cents, 2).toPlainString() }.orEmpty()) }
    var date by rememberSaveable { mutableStateOf(entry?.date ?: LocalDate.now().toString()) }
    var note by rememberSaveable { mutableStateOf(entry?.note.orEmpty()) }
    var kind by rememberSaveable { mutableStateOf(entry?.kind ?: Kind.EXPENSE) }
    var selectedCategory by rememberSaveable { mutableStateOf(entry?.category) }
    var categoryMenu by remember { mutableStateOf(false) }
    var preview by remember { mutableStateOf<List<Entry>?>(null) }
    var error by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    val focus = remember { FocusRequester() }
    val keyboard = LocalSoftwareKeyboardController.current
    fun submit(rows: List<Entry>) {
        busy = true
        save(rows) { ok ->
            busy = false
            if (!ok) error = "保存失败，请重试。"
        }
    }

    AlertDialog(
        onDismissRequest = { if (!busy) close() },
        title = { Text(if (entry == null) "记一笔" else "编辑流水") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                if (entry == null) Row {
                    TextButton({ quick = true; error = ""; preview = null }) { Text("文字记账") }
                    TextButton({ quick = false; error = ""; preview = null }) { Text("手动表单") }
                }
                if (quick) {
                    OutlinedTextField(input, { input = it; preview = null; error = "" }, Modifier.fillMaxWidth().focusRequester(focus),
                        label = { Text("描述这笔消费") }, placeholder = { Text("黄焖鸡25元，打车18元") }, minLines = 2, maxLines = 5)
                    preview?.forEach { row -> Text("${row.title} · ${row.category} · ${row.kind.label} · ${money(row.cents)}") }
                    LaunchedEffect(Unit) { focus.requestFocus(); delay(150); keyboard?.show() }
                } else {
                    OutlinedTextField(title, { title = it }, label = { Text("消费内容") }, singleLine = true)
                    OutlinedTextField(amount, { amount = it }, label = { Text("金额（元）") }, singleLine = true,
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal))
                    Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        Kind.entries.forEach { option ->
                            FilterChip(kind == option, { kind = option; selectedCategory = null }, { Text(option.label) })
                        }
                    }
                    Box {
                        OutlinedButton({ categoryMenu = true }) { Text("分类　" + (selectedCategory ?: book.suggest(title, kind))) }
                        DropdownMenu(categoryMenu, { categoryMenu = false }) {
                            book.list(kind).forEach { option -> DropdownMenuItem({ Text(option) }, { selectedCategory = option; categoryMenu = false }) }
                        }
                    }
                    OutlinedTextField(date, { date = it }, label = { Text("日期（YYYY-MM-DD）") }, singleLine = true)
                    OutlinedTextField(note, { note = it }, label = { Text("备注") }, maxLines = 3)
                }
                if (error.isNotBlank()) Text(error, color = MaterialTheme.colorScheme.error)
            }
        },
        confirmButton = {
            TextButton(enabled = !busy, onClick = {
                error = ""
                if (quick) {
                    val rows = preview
                    if (rows != null) submit(rows) else {
                        preview = parseQuick(input)
                        if (preview == null) error = "请用逗号分开，每笔写明内容和金额。也可切换到手动表单。"
                        else keyboard?.hide()
                    }
                } else {
                    val value = cents(amount)
                    val day = runCatching { LocalDate.parse(date.trim()) }.getOrNull()
                    if (title.isBlank() || value == null || day == null || day.year !in 1..9999) {
                        error = "请输入内容、有效日期和大于零的金额，金额最多两位小数。"
                    } else {
                        val row = Entry(title = title.trim(), cents = value, kind = kind,
                            category = selectedCategory ?: book.suggest(title, kind), date = day.toString(), note = note.trim())
                        submit(listOf(if (entry == null) row else row.copy(id = entry.id, zone = entry.zone)))
                    }
                }
            }) { Text(if (quick && preview == null) "解析预览" else "保存") }
        },
        dismissButton = {
            Row {
                if (remove != null) TextButton(remove, enabled = !busy) { Text("删除") }
                TextButton(close, enabled = !busy) { Text("取消") }
            }
        }
    )
}

@Composable
private fun QuickPad(model: LedgerViewModel, book: CategoryBook, saved: () -> Unit, failed: () -> Unit) {
    var note by rememberSaveable { mutableStateOf("") }
    var amount by rememberSaveable { mutableStateOf("") }
    var kind by rememberSaveable { mutableStateOf(Kind.EXPENSE) }
    var busy by remember { mutableStateOf(false) }
    var assigned by rememberSaveable { mutableStateOf<String?>(null) }
    var choosing by remember { mutableStateOf(false) }
    val suggested = book.suggest(note, kind)
    val value = cents(amount)
    fun press(key: String) {
        amount = when {
            key == "⌫" -> amount.dropLast(1)
            key == "." && '.' !in amount -> if (amount.isEmpty()) "0." else "$amount."
            key == "." -> amount
            '.' in amount && amount.substringAfter('.').length >= 2 -> amount
            '.' !in amount && amount.length >= 9 -> amount
            amount == "0" -> key
            else -> amount + key
        }
    }
    Surface(color = Color.White, tonalElevation = 2.dp) {
        Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
            Column(
                Modifier.widthIn(max = 780.dp).fillMaxWidth().padding(horizontal = 20.dp, vertical = 8.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    listOf(Kind.EXPENSE, Kind.INCOME).forEach { choice ->
                        FilterChip(kind == choice, { if (kind != choice) assigned = null; kind = choice }, { Text(choice.label, color = if (choice == Kind.INCOME) IncomeColor else ExpenseColor) })
                    }
                }
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(
                        note, { note = it }, Modifier.weight(1f),
                        placeholder = { Text("买了什么？可填备注") },
                        singleLine = true, enabled = !busy
                    )
                    Box {
                        OutlinedButton(onClick = { choosing = true }, enabled = !busy,
                            modifier = Modifier.widthIn(max = 136.dp), contentPadding = PaddingValues(horizontal = 10.dp)) {
                            Text(assigned ?: "分类", maxLines = 1, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis)
                        }
                        CategoryPicker(book, kind, suggested, assigned, choosing, { choosing = false }) { assigned = it }
                    }
                    Text("¥" + amount.ifEmpty { "0" }, style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
                }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(3f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        listOf(listOf("1", "2", "3"), listOf("4", "5", "6"),
                            listOf("7", "8", "9"), listOf(".", "0", "⌫")).forEach { keys ->
                            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                keys.forEach { key ->
                                    FilledTonalButton(
                                        { press(key) }, Modifier.weight(1f).height(46.dp),
                                        enabled = !busy, contentPadding = PaddingValues(0.dp)
                                    ) { Text(key, style = MaterialTheme.typography.titleLarge) }
                                }
                            }
                        }
                    }
                    Button(
                        onClick = {
                            val confirmed = cents(amount) ?: return@Button
                            busy = true
                            val title = note.trim().ifBlank { if (kind == Kind.INCOME) "日常收入" else "日常支出" }
                            model.save(listOf(Entry(title = title, cents = confirmed, kind = kind,
                                category = assigned ?: suggested))) { ok ->
                                busy = false
                                if (ok) {
                                    note = ""
                                    amount = ""
                                    assigned = null
                                    saved()
                                } else failed()
                            }
                        },
                        modifier = Modifier.weight(1f).height(196.dp),
                        enabled = value != null && !busy,
                        contentPadding = PaddingValues(horizontal = 8.dp)
                    ) { Text("确认", style = MaterialTheme.typography.titleMedium) }
                }
            }
        }
    }
}

@Composable
private fun ScreenLedgerSettings() {
    val context = LocalContext.current
    var status by remember { mutableStateOf("") }
    val capture = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        val data = result.data
        if (result.resultCode == android.app.Activity.RESULT_OK && data != null) {
            context.startForegroundService(Intent(context, ScreenLedgerService::class.java).putExtra("projection", data))
            status = "切到交易详情，点屏幕右侧「识屏记账」。"
        } else {
            status = "未授权屏幕共享。"
        }
    }
    Text("悬浮记账", style = MaterialTheme.typography.titleMedium)
    Text("点悬浮按钮时才识别当前画面，核对后入账。悬浮按钮可随时关闭，五分钟后自动结束。")
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        OutlinedButton(onClick = {
            if (Settings.canDrawOverlays(context)) {
                val manager = context.getSystemService(android.media.projection.MediaProjectionManager::class.java)
                capture.launch(manager.createScreenCaptureIntent())
            } else {
                context.startActivity(Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                    android.net.Uri.parse("package:" + context.packageName)))
                status = "允许青账显示在其他应用上层后，返回这里再点一次。"
            }
        }) { Text("开启悬浮记账") }
        TextButton(onClick = {
            context.stopService(Intent(context, ScreenLedgerService::class.java))
            status = "悬浮记账已关闭。"
        }) { Text("关闭") }
    }
    if (status.isNotBlank()) Text(status)
}

@Composable
private fun PaymentNoticeSettings() {
    val context = LocalContext.current
    val prefs = remember(context) { captureSettings(context) }
    Text("支付通知自动记账", style = MaterialTheme.typography.titleMedium)
    Text("授权后只识别所选应用中能确定金额的支付、收款、退款或已完成转账的通知。旧账单和未发到本机的交易不在采集范围内。")
    listOf(WECHAT to "微信", ALIPAY to "支付宝").forEach { (source, label) ->
        var enabled by remember { mutableStateOf(prefs.getBoolean(source, false)) }
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Text(label)
            Switch(checked = enabled, onCheckedChange = {
                enabled = it
                prefs.edit().putBoolean(source, it).apply()
            })
        }
    }
    OutlinedButton(onClick = { context.startActivity(Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS)) }) {
        Text("打开系统通知使用权设置")
    }
}

@Composable
private fun HistoricalBillImport(model: LedgerViewModel) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var preview by remember { mutableStateOf<BillPreview?>(null) }
    var message by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) {
            busy = true
            scope.launch {
                try {
                    preview = withContext(Dispatchers.IO) {
                        val bytes = context.contentResolver.openInputStream(uri)?.use { readBillBytes(it) }
                            ?: throw java.io.IOException()
                        parseBill(bytes)
                    }
                    message = ""
                } catch (e: IllegalArgumentException) {
                    message = e.message ?: "无法识别账单。"
                } catch (_: java.io.IOException) {
                    message = "无法打开账单。"
                } finally {
                    busy = false
                }
            }
        }
    }
    Spacer(Modifier.height(12.dp))
    Text("历史账单", style = MaterialTheme.typography.titleMedium)
    Text("在微信或支付宝导出个人账单后，选择已解压的 CSV。选取文件后先核对可导入条数。")
    OutlinedButton(onClick = { picker.launch(arrayOf("*/*")) }, enabled = !busy) {
        Text("导入微信／支付宝 CSV")
    }
    if (message.isNotBlank()) Text(message)
    preview?.let { bill ->
        AlertDialog(
            onDismissRequest = { if (!busy) preview = null },
            title = { Text("核对账单") },
            text = {
                Column(Modifier.verticalScroll(rememberScrollState())) {
                    Text("可识别 ${bill.rows.size} 笔，跳过 ${bill.skipped} 笔。导入时按交易编号去重。")
                    bill.rows.take(5).forEach { row ->
                        Text("${row.date} · ${row.title} · ${row.kind.label} ${money(row.cents)}")
                    }
                }
            },
            confirmButton = {
                TextButton(enabled = !busy && bill.rows.isNotEmpty(), onClick = {
                    busy = true
                    model.import(bill.rows) { count ->
                        busy = false
                        preview = null
                        message = if (count == null) "导入失败，请重试。" else "已新增 ${count} 笔，${bill.rows.size - count} 笔已存在。"
                    }
                }) { Text("导入") }
            },
            dismissButton = { TextButton(onClick = { preview = null }, enabled = !busy) { Text("取消") } }
        )
    }
}
