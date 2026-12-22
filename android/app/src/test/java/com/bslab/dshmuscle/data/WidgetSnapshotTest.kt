package com.bslab.dshmuscle.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.ZoneId
import java.time.ZonedDateTime

class WidgetSnapshotTest {
    private val zone = ZoneId.of("Asia/Shanghai")
    private val procA = "proc-a"
    private val procB = "proc-b"

    private fun millis(year: Int, month: Int, day: Int, hour: Int, minute: Int): Long =
        ZonedDateTime.of(year, month, day, hour, minute, 0, 0, zone).toInstant().toEpochMilli()

    @Test
    fun liveSnapshotDisplaysCountsAndAllowsQueueOnlyWhenPendingExists() {
        val syncedAt = millis(2026, 12, 22, 14, 32)
        val now = syncedAt + 60_000L

        val both = WidgetSnapshotPolicy.resolve(
            snapshot = WidgetSnapshot(
                hostName = "Mac Studio",
                online = true,
                runningCount = 2,
                pendingApprovals = 3,
                updatedAtMs = syncedAt,
                processInstanceId = procA,
            ),
            nowMs = now,
            currentProcessInstanceId = procA,
            zoneId = zone,
        )
        assertEquals(WidgetSyncStatus.LIVE, both.status)
        assertEquals("Mac Studio", both.hostName)
        assertEquals("待审批 3 · 运行 2", both.statusText)
        assertEquals("更新于 14:32", both.syncTimeText)
        assertEquals(WidgetDotTone.ONLINE, both.dotTone)
        assertEquals(2, both.runningCount)
        assertEquals(3, both.pendingApprovals)
        assertTrue(both.canOpenQuickQueue)

        val idle = WidgetSnapshotPolicy.resolve(
            snapshot = WidgetSnapshot(
                hostName = "Mac Studio",
                online = true,
                runningCount = -1,
                pendingApprovals = -2,
                updatedAtMs = syncedAt,
                processInstanceId = procA,
            ),
            nowMs = now,
            currentProcessInstanceId = procA,
            zoneId = zone,
        )
        assertEquals(WidgetSyncStatus.LIVE, idle.status)
        assertEquals("在线待命", idle.statusText)
        assertEquals(0, idle.runningCount)
        assertEquals(0, idle.pendingApprovals)
        assertFalse(idle.canOpenQuickQueue)

        val runningOnly = WidgetSnapshotPolicy.resolve(
            snapshot = WidgetSnapshot(
                hostName = "Mac Studio",
                online = true,
                runningCount = 4,
                pendingApprovals = 0,
                updatedAtMs = syncedAt,
                processInstanceId = procA,
            ),
            nowMs = now,
            currentProcessInstanceId = procA,
            zoneId = zone,
        )
        assertEquals("运行中 4", runningOnly.statusText)
        assertFalse(runningOnly.canOpenQuickQueue)
    }

    @Test
    fun processRestartAndLegacySnapshotDoNotShowOldCountsOrGreenOnline() {
        val syncedAt = millis(2026, 12, 22, 14, 32)
        val now = syncedAt + 2 * 60_000L

        val restarted = WidgetSnapshotPolicy.resolve(
            snapshot = WidgetSnapshot(
                hostName = "Mac Studio",
                online = true,
                runningCount = 2,
                pendingApprovals = 5,
                updatedAtMs = syncedAt,
                processInstanceId = procA,
            ),
            nowMs = now,
            currentProcessInstanceId = procB,
            zoneId = zone,
        )
        assertEquals(WidgetSyncStatus.PROCESS_RESTARTED, restarted.status)
        assertEquals(WidgetDotTone.VERIFY, restarted.dotTone)
        assertEquals("待核实，打开重连", restarted.statusText)
        assertEquals("更新于 14:32", restarted.syncTimeText)
        assertEquals(0, restarted.runningCount)
        assertEquals(0, restarted.pendingApprovals)
        assertFalse(restarted.canOpenQuickQueue)

        val legacy = WidgetSnapshotPolicy.resolve(
            snapshot = WidgetSnapshot(
                hostName = "Mac Studio",
                online = true,
                runningCount = 1,
                pendingApprovals = 2,
                updatedAtMs = syncedAt,
                processInstanceId = null,
            ),
            nowMs = now,
            currentProcessInstanceId = procB,
            zoneId = zone,
        )
        assertEquals(WidgetSyncStatus.PROCESS_RESTARTED, legacy.status)
        assertEquals(WidgetDotTone.VERIFY, legacy.dotTone)
        assertFalse(legacy.canOpenQuickQueue)
        assertEquals(0, legacy.pendingApprovals)
    }

    @Test
    fun staleThresholdIsStrictOverFifteenMinutes() {
        val syncedAt = millis(2026, 12, 22, 14, 0)
        val snap = WidgetSnapshot(
            hostName = "Mac Studio",
            online = true,
            runningCount = 1,
            pendingApprovals = 2,
            updatedAtMs = syncedAt,
            processInstanceId = procA,
        )

        val exactlyFifteen = WidgetSnapshotPolicy.resolve(
            snapshot = snap,
            nowMs = syncedAt + WidgetSnapshotPolicy.STALE_AFTER_MS,
            currentProcessInstanceId = procA,
            zoneId = zone,
        )
        assertEquals(WidgetSyncStatus.LIVE, exactlyFifteen.status)
        assertEquals(2, exactlyFifteen.pendingApprovals)
        assertTrue(exactlyFifteen.canOpenQuickQueue)

        val overFifteen = WidgetSnapshotPolicy.resolve(
            snapshot = snap,
            nowMs = syncedAt + WidgetSnapshotPolicy.STALE_AFTER_MS + 1L,
            currentProcessInstanceId = procA,
            zoneId = zone,
        )
        assertEquals(WidgetSyncStatus.STALE, overFifteen.status)
        assertEquals(WidgetDotTone.VERIFY, overFifteen.dotTone)
        assertEquals("已过期，打开重连", overFifteen.statusText)
        assertEquals("更新于 14:00", overFifteen.syncTimeText)
        assertEquals(0, overFifteen.runningCount)
        assertEquals(0, overFifteen.pendingApprovals)
        assertFalse(overFifteen.canOpenQuickQueue)
    }

    @Test
    fun invalidTimestampsFailClosedWithoutFakeTime() {
        val now = millis(2026, 12, 22, 14, 32)
        listOf(0L, -5_000L, now + 1L, now + 3_600_000L).forEach { badTs ->
            val model = WidgetSnapshotPolicy.resolve(
                snapshot = WidgetSnapshot(
                    hostName = "Mac Studio",
                    online = true,
                    runningCount = 3,
                    pendingApprovals = 2,
                    updatedAtMs = badTs,
                    processInstanceId = procA,
                ),
                nowMs = now,
                currentProcessInstanceId = procA,
                zoneId = zone,
            )
            assertEquals(WidgetSyncStatus.INVALID_TIMESTAMP, model.status)
            assertEquals(WidgetDotTone.VERIFY, model.dotTone)
            assertNull(model.syncTimeText)
            assertEquals(0, model.runningCount)
            assertEquals(0, model.pendingApprovals)
            assertFalse(model.canOpenQuickQueue)
        }
    }

    @Test
    fun offlineAndSyncingPreserveLastSyncTimeAndDropOldCounts() {
        val syncedAt = millis(2026, 12, 22, 14, 32)
        val live = WidgetSnapshotPolicy.prepareWrite(
            previous = WidgetSnapshot(),
            hostName = "Mac Studio",
            online = true,
            runningCount = 2,
            pendingApprovals = 3,
            nowMs = syncedAt,
            processInstanceId = procA,
        )

        val syncingWrite = WidgetSnapshotPolicy.prepareWrite(
            previous = live,
            hostName = "Mac Studio",
            online = true,
            runningCount = 2,
            pendingApprovals = 3,
            nowMs = syncedAt + 5 * 60_000L,
            processInstanceId = procA,
            approvalSyncing = true,
        )
        assertEquals(syncedAt, syncingWrite.updatedAtMs)
        assertEquals(0, syncingWrite.runningCount)
        assertEquals(0, syncingWrite.pendingApprovals)

        val syncingModel = WidgetSnapshotPolicy.resolve(
            snapshot = syncingWrite,
            nowMs = syncedAt + 5 * 60_000L,
            currentProcessInstanceId = procA,
            zoneId = zone,
        )
        assertEquals(WidgetSyncStatus.SYNCING, syncingModel.status)
        assertEquals(WidgetDotTone.VERIFY, syncingModel.dotTone)
        assertEquals("正在同步，请稍候", syncingModel.statusText)
        assertEquals("更新于 14:32", syncingModel.syncTimeText)
        assertFalse(syncingModel.canOpenQuickQueue)

        val offlineWrite = WidgetSnapshotPolicy.prepareWrite(
            previous = live,
            hostName = "Mac Studio",
            online = false,
            runningCount = 2,
            pendingApprovals = 3,
            nowMs = syncedAt + 8 * 60_000L,
            processInstanceId = procA,
        )
        assertEquals(syncedAt, offlineWrite.updatedAtMs)
        assertEquals(0, offlineWrite.runningCount)
        assertEquals(0, offlineWrite.pendingApprovals)

        val offlineModel = WidgetSnapshotPolicy.resolve(
            snapshot = offlineWrite,
            nowMs = syncedAt + 8 * 60_000L,
            currentProcessInstanceId = procA,
            zoneId = zone,
        )
        assertEquals(WidgetSyncStatus.OFFLINE, offlineModel.status)
        assertEquals(WidgetDotTone.OFFLINE, offlineModel.dotTone)
        assertEquals("已离线，打开重连", offlineModel.statusText)
        assertEquals("更新于 14:32", offlineModel.syncTimeText)
        assertFalse(offlineModel.canOpenQuickQueue)
    }

    @Test
    fun switchingHostsClearsOldCountsUntilFreshSyncedWrite() {
        val t1 = millis(2026, 12, 22, 14, 10)
        val t2 = millis(2026, 12, 22, 14, 12)
        val t3 = millis(2026, 12, 22, 14, 15)

        val hostALive = WidgetSnapshotPolicy.prepareWrite(
            previous = WidgetSnapshot(),
            hostName = "Mac Studio",
            online = true,
            runningCount = 2,
            pendingApprovals = 4,
            nowMs = t1,
            processInstanceId = procA,
        )
        val switchingOffline = WidgetSnapshotPolicy.prepareWrite(
            previous = hostALive,
            hostName = "MacBook Pro",
            online = false,
            runningCount = 2,
            pendingApprovals = 4,
            nowMs = t2,
            processInstanceId = procA,
        )
        assertTrue(switchingOffline.hostSwitched)
        assertEquals(t1, switchingOffline.updatedAtMs)
        assertEquals(0, switchingOffline.pendingApprovals)

        val switchedModel = WidgetSnapshotPolicy.resolve(
            snapshot = switchingOffline,
            nowMs = t2,
            currentProcessInstanceId = procA,
            zoneId = zone,
        )
        assertEquals(WidgetSyncStatus.HOST_SWITCHED, switchedModel.status)
        assertEquals("已切换主机，待重连", switchedModel.statusText)
        assertEquals("更新于 14:10", switchedModel.syncTimeText)
        assertEquals(WidgetDotTone.VERIFY, switchedModel.dotTone)
        assertFalse(switchedModel.canOpenQuickQueue)

        // Caller mismatch detection also blocks old host counts directly.
        val mismatchModel = WidgetSnapshotPolicy.resolve(
            snapshot = hostALive,
            nowMs = t2,
            currentProcessInstanceId = procA,
            expectedHostName = "MacBook Pro",
            zoneId = zone,
        )
        assertEquals(WidgetSyncStatus.HOST_SWITCHED, mismatchModel.status)
        assertEquals("MacBook Pro", mismatchModel.hostName)
        assertEquals(0, mismatchModel.pendingApprovals)
        assertFalse(mismatchModel.canOpenQuickQueue)

        val hostBLive = WidgetSnapshotPolicy.prepareWrite(
            previous = switchingOffline,
            hostName = "MacBook Pro",
            online = true,
            runningCount = 1,
            pendingApprovals = 0,
            nowMs = t3,
            processInstanceId = procA,
        )
        assertFalse(hostBLive.hostSwitched)
        val hostBModel = WidgetSnapshotPolicy.resolve(
            snapshot = hostBLive,
            nowMs = t3 + 1_000L,
            currentProcessInstanceId = procA,
            zoneId = zone,
        )
        assertEquals(WidgetSyncStatus.LIVE, hostBModel.status)
        assertEquals("运行中 1", hostBModel.statusText)
        assertEquals("更新于 14:15", hostBModel.syncTimeText)
    }

    @Test
    fun syncTimeFormatsTodayPreviousDayAndPreviousYear() {
        val now = millis(2026, 12, 22, 9, 5)
        assertEquals(
            "更新于 09:05",
            WidgetSnapshotPolicy.formatSyncTime(millis(2026, 12, 22, 9, 5), now, zone),
        )
        assertEquals(
            "更新于 12/21 23:45",
            WidgetSnapshotPolicy.formatSyncTime(millis(2026, 12, 21, 23, 45), now, zone),
        )
        assertEquals(
            "更新于 2025/12/31 23:59",
            WidgetSnapshotPolicy.formatSyncTime(millis(2025, 12, 31, 23, 59), now, zone),
        )
        assertNull(WidgetSnapshotPolicy.formatSyncTime(0L, now, zone))
        assertNull(WidgetSnapshotPolicy.formatSyncTime(now + 1_000L, now, zone))
    }

    @Test
    fun clearSnapshotWipesOldHostNameCountsAndTimestamp() {
        val syncedAt = millis(2026, 12, 22, 14, 32)
        val live = WidgetSnapshotPolicy.prepareWrite(
            previous = WidgetSnapshot(),
            hostName = "Secret Work Mac",
            online = true,
            runningCount = 3,
            pendingApprovals = 2,
            nowMs = syncedAt,
            processInstanceId = procA,
        )

        val cleared = WidgetSnapshotPolicy.prepareWrite(
            previous = live,
            hostName = "Secret Work Mac",
            online = true,
            runningCount = 3,
            pendingApprovals = 2,
            nowMs = syncedAt + 1_000L,
            processInstanceId = procA,
            clearSnapshot = true,
        )
        assertTrue(cleared.cleared)
        assertEquals("", cleared.hostName)
        assertEquals(0, cleared.runningCount)
        assertEquals(0, cleared.pendingApprovals)
        assertEquals(0L, cleared.updatedAtMs)
        assertNull(cleared.processInstanceId)

        listOf(cleared, WidgetSnapshot()).forEach { empty ->
            val model = WidgetSnapshotPolicy.resolve(
                snapshot = empty,
                nowMs = syncedAt + 1_000L,
                currentProcessInstanceId = procA,
                zoneId = zone,
            )
            assertEquals(WidgetSyncStatus.EMPTY, model.status)
            assertEquals(WidgetSnapshotPolicy.DEFAULT_HOST_LABEL, model.hostName)
            assertEquals("未登录，打开同步", model.statusText)
            assertNull(model.syncTimeText)
            assertEquals(WidgetDotTone.OFFLINE, model.dotTone)
            assertEquals(0, model.runningCount)
            assertEquals(0, model.pendingApprovals)
            assertFalse(model.canOpenQuickQueue)
        }
    }

    @Test
    fun syncingFromPreviousOrLegacyProcessMarksNeedsVerification() {
        val syncedAt = millis(2026, 12, 22, 14, 32)
        val now = syncedAt + 2 * 60_000L

        listOf(procA, null, "").forEach { oldProc ->
            val model = WidgetSnapshotPolicy.resolve(
                snapshot = WidgetSnapshot(
                    hostName = "Mac Studio",
                    online = true,
                    runningCount = 2,
                    pendingApprovals = 3,
                    updatedAtMs = syncedAt,
                    processInstanceId = oldProc,
                    approvalSyncing = true,
                ),
                nowMs = now,
                currentProcessInstanceId = procB,
                zoneId = zone,
            )
            assertEquals(WidgetSyncStatus.PROCESS_RESTARTED, model.status)
            assertEquals(WidgetDotTone.VERIFY, model.dotTone)
            assertEquals("待核实，打开重连", model.statusText)
            assertEquals("更新于 14:32", model.syncTimeText)
            assertEquals(0, model.runningCount)
            assertEquals(0, model.pendingApprovals)
            assertFalse(model.canOpenQuickQueue)
        }

        val oldFirstConnect = WidgetSnapshotPolicy.resolve(
            snapshot = WidgetSnapshot(
                hostName = "Mac Studio",
                online = true,
                runningCount = 1,
                pendingApprovals = 1,
                updatedAtMs = 0L,
                processInstanceId = procA,
                approvalSyncing = true,
            ),
            nowMs = now,
            currentProcessInstanceId = procB,
            zoneId = zone,
        )
        assertEquals(WidgetSyncStatus.PROCESS_RESTARTED, oldFirstConnect.status)
        assertNull(oldFirstConnect.syncTimeText)
        assertEquals(0, oldFirstConnect.runningCount)
        assertEquals(0, oldFirstConnect.pendingApprovals)
        assertFalse(oldFirstConnect.canOpenQuickQueue)
    }

    @Test
    fun syncingWithExpiredFutureOrOfflineSnapshotDoesNotPretendSyncing() {
        val syncedAt = millis(2026, 12, 22, 14, 0)

        val exactlyFifteen = WidgetSnapshotPolicy.resolve(
            snapshot = WidgetSnapshot(
                hostName = "Mac Studio",
                online = true,
                runningCount = 2,
                pendingApprovals = 3,
                updatedAtMs = syncedAt,
                processInstanceId = procA,
                approvalSyncing = true,
            ),
            nowMs = syncedAt + WidgetSnapshotPolicy.STALE_AFTER_MS,
            currentProcessInstanceId = procA,
            zoneId = zone,
        )
        assertEquals(WidgetSyncStatus.SYNCING, exactlyFifteen.status)
        assertEquals("更新于 14:00", exactlyFifteen.syncTimeText)
        assertEquals(0, exactlyFifteen.runningCount)
        assertEquals(0, exactlyFifteen.pendingApprovals)
        assertFalse(exactlyFifteen.canOpenQuickQueue)

        val staleSyncing = WidgetSnapshotPolicy.resolve(
            snapshot = WidgetSnapshot(
                hostName = "Mac Studio",
                online = true,
                runningCount = 2,
                pendingApprovals = 3,
                updatedAtMs = syncedAt,
                processInstanceId = procA,
                approvalSyncing = true,
            ),
            nowMs = syncedAt + WidgetSnapshotPolicy.STALE_AFTER_MS + 1L,
            currentProcessInstanceId = procA,
            zoneId = zone,
        )
        assertEquals(WidgetSyncStatus.STALE, staleSyncing.status)
        assertEquals(WidgetDotTone.VERIFY, staleSyncing.dotTone)
        assertEquals("已过期，打开重连", staleSyncing.statusText)
        assertEquals("更新于 14:00", staleSyncing.syncTimeText)
        assertEquals(0, staleSyncing.runningCount)
        assertEquals(0, staleSyncing.pendingApprovals)
        assertFalse(staleSyncing.canOpenQuickQueue)

        listOf(-1_000L, syncedAt + 60_000L).forEach { badTs ->
            val invalid = WidgetSnapshotPolicy.resolve(
                snapshot = WidgetSnapshot(
                    hostName = "Mac Studio",
                    online = true,
                    runningCount = 2,
                    pendingApprovals = 3,
                    updatedAtMs = badTs,
                    processInstanceId = procA,
                    approvalSyncing = true,
                ),
                nowMs = syncedAt + 1_000L,
                currentProcessInstanceId = procA,
                zoneId = zone,
            )
            assertEquals(WidgetSyncStatus.INVALID_TIMESTAMP, invalid.status)
            assertEquals(WidgetDotTone.VERIFY, invalid.dotTone)
            assertNull(invalid.syncTimeText)
            assertEquals(0, invalid.runningCount)
            assertEquals(0, invalid.pendingApprovals)
            assertFalse(invalid.canOpenQuickQueue)
        }

        val badNow = WidgetSnapshotPolicy.resolve(
            snapshot = WidgetSnapshot(
                hostName = "Mac Studio",
                online = true,
                updatedAtMs = 0L,
                processInstanceId = procA,
                approvalSyncing = true,
            ),
            nowMs = 0L,
            currentProcessInstanceId = procA,
            zoneId = zone,
        )
        assertEquals(WidgetSyncStatus.INVALID_TIMESTAMP, badNow.status)
        assertNull(badNow.syncTimeText)

        val offlineSyncing = WidgetSnapshotPolicy.resolve(
            snapshot = WidgetSnapshot(
                hostName = "Mac Studio",
                online = false,
                runningCount = 4,
                pendingApprovals = 5,
                updatedAtMs = syncedAt,
                processInstanceId = procA,
                approvalSyncing = true,
            ),
            nowMs = syncedAt + 60_000L,
            currentProcessInstanceId = procA,
            zoneId = zone,
        )
        assertEquals(WidgetSyncStatus.OFFLINE, offlineSyncing.status)
        assertEquals(WidgetDotTone.OFFLINE, offlineSyncing.dotTone)
        assertEquals("已离线，打开重连", offlineSyncing.statusText)
        assertEquals("更新于 14:00", offlineSyncing.syncTimeText)
        assertEquals(0, offlineSyncing.runningCount)
        assertEquals(0, offlineSyncing.pendingApprovals)
        assertFalse(offlineSyncing.canOpenQuickQueue)

        val switchedSyncing = WidgetSnapshotPolicy.resolve(
            snapshot = WidgetSnapshot(
                hostName = "Mac Studio",
                online = true,
                runningCount = 2,
                pendingApprovals = 3,
                updatedAtMs = syncedAt,
                processInstanceId = procA,
                approvalSyncing = true,
                hostSwitched = true,
            ),
            nowMs = syncedAt + 60_000L,
            currentProcessInstanceId = procA,
            zoneId = zone,
        )
        assertEquals(WidgetSyncStatus.HOST_SWITCHED, switchedSyncing.status)
        assertEquals(0, switchedSyncing.runningCount)
        assertEquals(0, switchedSyncing.pendingApprovals)
        assertFalse(switchedSyncing.canOpenQuickQueue)
    }

    @Test
    fun firstConnectSyncingInCurrentProcessWithoutTimestampShowsSyncing() {
        val now = millis(2026, 12, 22, 14, 32)
        val firstWrite = WidgetSnapshotPolicy.prepareWrite(
            previous = WidgetSnapshot(),
            hostName = "Mac Studio",
            online = true,
            runningCount = 2,
            pendingApprovals = 3,
            nowMs = now,
            processInstanceId = procA,
            approvalSyncing = true,
        )
        assertEquals(0L, firstWrite.updatedAtMs)
        assertEquals(0, firstWrite.runningCount)
        assertEquals(0, firstWrite.pendingApprovals)

        val model = WidgetSnapshotPolicy.resolve(
            snapshot = firstWrite,
            nowMs = now,
            currentProcessInstanceId = procA,
            zoneId = zone,
        )
        assertEquals(WidgetSyncStatus.SYNCING, model.status)
        assertEquals("Mac Studio", model.hostName)
        assertEquals("正在同步，请稍候", model.statusText)
        assertNull(model.syncTimeText)
        assertEquals(WidgetDotTone.VERIFY, model.dotTone)
        assertEquals(0, model.runningCount)
        assertEquals(0, model.pendingApprovals)
        assertFalse(model.canOpenQuickQueue)
    }

    @Test
    fun hostNameSanitizesControlCharsAndCapsLength() {
        assertEquals("Mac Studio", WidgetSnapshotPolicy.sanitizeHostName("  Mac\n\tStudio  "))
        assertEquals("", WidgetSnapshotPolicy.sanitizeHostName(" \n\r "))
        val longName = "A".repeat(80)
        assertEquals(WidgetSnapshotPolicy.MAX_HOST_NAME_CHARS, WidgetSnapshotPolicy.sanitizeHostName(longName).length)
    }
}
