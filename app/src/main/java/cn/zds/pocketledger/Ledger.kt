package cn.zds.pocketledger

import android.app.Application
import android.content.Context
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import androidx.room.*
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.launch
import java.math.BigDecimal
import java.time.LocalDate
import java.time.ZoneId
import java.util.UUID

enum class Kind(val label: String) { EXPENSE("支出"), INCOME("收入"), REFUND("退款"), TRANSFER("转账") }

@Entity(tableName = "entries", indices = [Index("date")])
data class Entry(
    @PrimaryKey val id: String = UUID.randomUUID().toString(),
    val title: String, val cents: Long, val kind: Kind, val category: String,
    val date: String = LocalDate.now().toString(), val note: String = "",
    val currency: String = "CNY", val zone: String = ZoneId.systemDefault().id
)

@Dao
interface EntryDao {
    @Query("SELECT * FROM entries ORDER BY date DESC, rowid DESC")
    fun observe(): Flow<List<Entry>>
    @Upsert suspend fun save(entries: List<Entry>)
    @Insert(onConflict = OnConflictStrategy.IGNORE) suspend fun insertNew(entry: Entry)
    @Insert(onConflict = OnConflictStrategy.IGNORE) suspend fun insertNew(entries: List<Entry>): List<Long>
    @Delete suspend fun delete(entry: Entry)
}

@Database(entities = [Entry::class], version = 1)
abstract class LedgerDb : RoomDatabase() {
    abstract fun entries(): EntryDao

    companion object {
        @Volatile private var instance: LedgerDb? = null

        fun open(context: Context): LedgerDb = instance ?: synchronized(this) {
            instance ?: Room.databaseBuilder(context.applicationContext, LedgerDb::class.java, "pocket-ledger.db")
                .build().also { instance = it }
        }
    }
}

class LedgerRepository(private val dao: EntryDao) {
    val entries = dao.observe()
    suspend fun save(entries: List<Entry>) = dao.save(entries)
    suspend fun delete(entry: Entry) = dao.delete(entry)
    suspend fun import(entries: List<Entry>) = dao.insertNew(entries).count { it != -1L }
}

class LedgerViewModel(app: Application) : AndroidViewModel(app) {
    private val database = LedgerDb.open(app)
    private val repository = LedgerRepository(database.entries())
    val entries = repository.entries.stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())
    fun save(entries: List<Entry>, finished: (Boolean) -> Unit) = write(finished) { repository.save(entries) }
    fun delete(entry: Entry, finished: (Boolean) -> Unit) = write(finished) { repository.delete(entry) }
    fun import(entries: List<Entry>, finished: (Int?) -> Unit) {
        viewModelScope.launch {
            try {
                finished(repository.import(entries))
            } catch (e: android.database.SQLException) {
                finished(null)
            }
        }
    }

    private fun write(finished: (Boolean) -> Unit, operation: suspend () -> Unit) {
        viewModelScope.launch {
            try {
                operation()
                finished(true)
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: android.database.SQLException) {
                finished(false)
            }
        }
    }
}

val categories = listOf("餐饮", "交通", "旅游", "住宿", "购物", "居住", "医疗", "教育", "娱乐", "通信", "订阅", "收入", "转账", "其他")

fun cents(input: String): Long? = try {
    input.trim().takeIf { it.matches(Regex("[0-9]{1,9}(?:\\.[0-9]{1,2})?")) }
        ?.let { BigDecimal(it).movePointRight(2).longValueExact() }?.takeIf { it > 0 }
} catch (_: ArithmeticException) { null }

fun money(value: Long): String = "¥" + BigDecimal.valueOf(value, 2).toPlainString()

private val categoryWords = mapOf(
    "餐饮" to listOf("鸡", "饭", "外卖", "咖啡", "奶茶", "午餐", "晚餐", "早餐", "火锅", "面条"),
    "交通" to listOf("打车", "地铁", "公交", "高铁", "加油", "停车"),
    "购物" to listOf("洗发", "衣服", "耳机", "牙膏", "手机", "纸巾"),
    "居住" to listOf("房租", "水费", "电费"), "医疗" to listOf("挂号", "药", "医院"),
    "娱乐" to listOf("电影", "游戏"), "住宿" to listOf("酒店", "民宿"),
    "通信" to listOf("话费", "宽带"), "教育" to listOf("学费", "教材")
)

fun category(title: String, kind: Kind): String = when (kind) {
    Kind.INCOME -> "收入"
    Kind.TRANSFER -> "转账"
    else -> categoryWords.entries.firstOrNull { (_, words) -> words.any(title::contains) }?.key ?: "其他"
}

private val phrase = Regex("^(.+?)(?:花了|付了|花费|付款)?\\s*[¥￥]?([0-9]+(?:\\.[0-9]{1,2})?)\\s*(?:元|块(?:钱)?)?$")

fun parseQuick(input: String, today: LocalDate = LocalDate.now()): List<Entry>? {
    val parts = input.trim().trimEnd('。', '，', ',', '；', ';').split(Regex("[，,；;。\\n]+"))
    if (parts.size > 50) return null
    return parts.map { raw ->
        val part = raw.trim()
        val match = phrase.matchEntire(part) ?: return null
        val value = cents(match.groupValues[2]) ?: return null
        val title = match.groupValues[1].trim()
        if (title.isBlank() || title.last().isDigit() || title.last() in ".-+" || title.contains(Regex("失败|取消|[0-9]+(?:元|块)"))) return null
        val kind = when {
            "退款" in title || "退回" in title -> Kind.REFUND
            "转账" in title || "划转" in title -> Kind.TRANSFER
            listOf("收入", "工资", "奖金", "收款").any(title::contains) -> Kind.INCOME
            else -> Kind.EXPENSE
        }
        val date = when {
            title.startsWith("昨天") -> today.minusDays(1)
            title.startsWith("前天") -> today.minusDays(2)
            else -> today
        }
        Entry(title = title, cents = value, kind = kind, category = category(title, kind), date = date.toString())
    }
}

data class Totals(val income: Long, val expense: Long) {
    val balance get() = income - expense
}

fun totals(entries: List<Entry>): Totals = Totals(
    entries.filter { it.kind == Kind.INCOME }.sumOf(Entry::cents),
    entries.filter { it.kind == Kind.EXPENSE }.sumOf(Entry::cents) -
        entries.filter { it.kind == Kind.REFUND }.sumOf(Entry::cents)
)
