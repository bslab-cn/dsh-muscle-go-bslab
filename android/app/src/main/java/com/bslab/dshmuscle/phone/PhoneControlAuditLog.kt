package com.bslab.dshmuscle.phone

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update

enum class PhoneControlAuditOutcome { ALLOWED, CONFIRMED, DENIED, FAILED }

data class PhoneControlAuditEntry(
    val timestampMs: Long,
    val action: String,
    val packageName: String,
    val targetSummary: String,
    val outcome: PhoneControlAuditOutcome,
    val detail: String = "",
)

/** 最近控机操作流水（环形缓冲，最多 20 条）。entries 为倒序：最新在前。 */
class PhoneControlAuditLog(
    private val capacity: Int = MAX_ENTRIES,
    private val clock: () -> Long = System::currentTimeMillis,
) {
    private val _entries = MutableStateFlow<List<PhoneControlAuditEntry>>(emptyList())
    val entries: StateFlow<List<PhoneControlAuditEntry>> = _entries.asStateFlow()

    fun record(
        action: String,
        packageName: String,
        targetSummary: String,
        outcome: PhoneControlAuditOutcome,
        detail: String = "",
    ): PhoneControlAuditEntry {
        val entry = PhoneControlAuditEntry(clock(), action, packageName, targetSummary, outcome, detail)
        _entries.update { (listOf(entry) + it).take(capacity) }
        return entry
    }

    fun clear() {
        _entries.value = emptyList()
    }

    companion object {
        const val MAX_ENTRIES = 20
    }
}
