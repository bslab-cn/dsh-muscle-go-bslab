package com.bslab.dshmuscle.phone

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class PhoneControlAuditLogTest {
    private fun log(): PhoneControlAuditLog {
        var t = 0L
        return PhoneControlAuditLog(clock = { ++t })
    }

    @Test fun emptyInitially() {
        assertTrue(log().entries.value.isEmpty())
    }

    @Test fun recordsFieldsAndNewestFirst() {
        val l = log()
        l.record("click", "com.tencent.mm", "发送", PhoneControlAuditOutcome.ALLOWED)
        l.record("click", "com.tencent.mm", "发红包", PhoneControlAuditOutcome.DENIED, "拦截")
        val list = l.entries.value
        assertEquals(listOf("发红包", "发送"), list.map { it.targetSummary })
        assertEquals(PhoneControlAuditOutcome.DENIED, list[0].outcome)
        assertEquals("拦截", list[0].detail)
        assertEquals("com.tencent.mm", list[0].packageName)
        assertEquals(2L, list[0].timestampMs)
    }

    @Test fun evictsOldestBeyond20() {
        val l = log()
        repeat(25) { l.record("click", "pkg", "t$it", PhoneControlAuditOutcome.ALLOWED) }
        val list = l.entries.value
        assertEquals(20, list.size)
        assertEquals("t24", list.first().targetSummary)
        assertEquals("t5", list.last().targetSummary)
    }

    @Test fun clearEmpties() {
        val l = log()
        l.record("back", "", "", PhoneControlAuditOutcome.FAILED)
        l.clear()
        assertTrue(l.entries.value.isEmpty())
    }
}
