package com.bslab.dshmuscle.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.time.LocalDate
import java.time.ZoneId

class HostTimeTest {
    private val shanghai = ZoneId.of("Asia/Shanghai")
    private val today = LocalDate.of(2026, 12, 27)

    private fun show(raw: String?) = HostTime.friendlyOrRaw(raw, shanghai, today)

    @Test
    fun utcStampsMoveToLocalTime() {
        assertEquals("今天 17:30", show("2026-12-27T09:30:00Z"))
        assertEquals("明天 01:00", show("2026-12-27T17:00:46.123Z"))
        assertEquals("昨天 23:59", show("2026-12-26T15:59:00Z"))
    }

    @Test
    fun offsetsAndZonelessStampsAreHandled() {
        assertEquals("今天 09:00", show("2026-12-27T09:00:00+08:00"))
        assertEquals("今天 22:00", show("2026-12-27T09:00:00-05:00"))
        assertEquals("今天 09:00", show("2026-12-27T09:00:00"))
        assertEquals("今天 09:00", show("2026-12-27 09:00:00"))
    }

    @Test
    fun nearDaysUseWeekdayAndFarDaysUseDate() {
        assertEquals("周四 09:00", show("2026-12-31T01:00:00Z"))
        assertEquals("1月8日 09:00", show("2027-01-08T01:00:00Z"))
        assertEquals("2027年9月1日 08:00", show("2027-09-01T00:00:00Z"))
    }

    @Test
    fun nonTimestampsStayAsTheyAre() {
        assertEquals("2天3小时后重置", show("2天3小时后重置"))
        assertEquals("", show(null))
        assertNull(HostTime.parse("not a time", shanghai))
    }

    @Test
    fun scheduleKindsReadInChinese() {
        assertEquals("每天", HostTime.scheduleKindLabel("daily"))
        assertEquals("每周", HostTime.scheduleKindLabel("Weekly"))
        assertEquals("自定义", HostTime.scheduleKindLabel("自定义"))
    }
}
