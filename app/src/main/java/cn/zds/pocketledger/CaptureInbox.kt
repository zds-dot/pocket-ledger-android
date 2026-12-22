package cn.zds.pocketledger

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import java.time.LocalDate
import java.util.UUID

internal data class PendingCapture(val text: String, val reason: String)

internal object CaptureInbox {
    private val latest = MutableStateFlow<List<PendingCapture>>(emptyList())
    val items = latest.asStateFlow()
    fun put(text: String, reason: String) {
        if (text.isNotBlank()) latest.update { queue -> (queue + PendingCapture(text.take(20_000), reason)).distinct().takeLast(10) }
    }
    fun clear(item: PendingCapture?) { if (item != null) latest.update { it - item } }
}

internal fun captureKey(draft: ScreenDraft): String? {
    if (draft.hasReference) return draft.entry.id
    if (draft.platform.isNullOrBlank() || !draft.hasPreciseTime) return null
    val name = draft.product ?: return null
    val stamp = draft.transactionTime?.takeIf { it.matches(Regex("\\d{4}-\\d{2}-\\d{2} \\d{2}:\\d{2}:\\d{2}")) } ?: return null
    val entry = draft.entry
    val identity = listOf("scan", draft.platform, name, draft.flow.name, entry.kind.name, entry.cents.toString(), stamp)
    return UUID.nameUUIDFromBytes(identity.joinToString("|").toByteArray(Charsets.UTF_8)).toString()
}

internal fun textEntries(text: String, today: LocalDate = LocalDate.now()): List<Entry>? {
    if (text.length > 20_000) return null
    val blocks = text.trim().split(Regex("\\r?\\n[ \\t]*\\r?\\n")).filter(String::isNotBlank)
    if (blocks.isEmpty() || blocks.size > 50) return null
    val entries = blocks.flatMap { block ->
        val screen = recognizeScreen(block, today)
        if (screen != null) {
            listOf(screen.confirmed(category(screen.product.orEmpty(), screen.entry.kind)))
        } else {
            parseQuick(block, today) ?: return null
        }
    }
    return entries.takeIf { it.size in 1..50 }
}
