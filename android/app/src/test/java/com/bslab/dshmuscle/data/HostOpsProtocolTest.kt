package com.bslab.dshmuscle.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class HostOpsProtocolTest {

    @Test
    fun parseHostOpsProbe_validV1Json() {
        val json = """
            {"dshHostOps":1,"processBootId":"boot-abc-123","currentVersion":"2.4.0","reloadSeq":7,"connectedUiClients":2,"restarting":false,"activeSessionsCount":3,"pendingRestartActive":true,"pendingRestartWaitedSec":18,"pendingRestartRemainingCount":2,"autoResumeEnabled":true}
        """.trimIndent()

        val result = parseHostOpsProbe(json)
        assertTrue(result is HostOpsProbeParseResult.V1)
        val p = (result as HostOpsProbeParseResult.V1).probe
        assertEquals(1, p.dshHostOps)
        assertEquals("boot-abc-123", p.processBootId)
        assertEquals("2.4.0", p.currentVersion)
        assertEquals(7, p.reloadSeq)
        assertEquals(2, p.connectedUiClients)
        assertEquals(false, p.restarting)
        assertEquals(3, p.activeSessionsCount)
        assertEquals(true, p.pendingRestartActive)
        assertEquals(18, p.pendingRestartWaitedSec)
        assertEquals(2, p.pendingRestartRemainingCount)
        assertEquals(true, p.autoResumeEnabled)
    }

    @Test
    fun parseHostOpsProbe_missingBootIdPreservesNull() {
        val json = """{"dshHostOps":1,"currentVersion":"2.4.0","reloadSeq":1,"connectedUiClients":1}"""
        val result = parseHostOpsProbe(json) as HostOpsProbeParseResult.V1
        assertNull(result.probe.processBootId)
        assertNull(result.probe.autoResumeEnabled)
        assertNull(result.probe.pendingRestartActive)
    }

    @Test
    fun parseHostOpsProbe_legacyMarkdownFallsBackCleanly() {
        val md = """
            电脑端 DSH 状态（我的 Mac）
            - 当前版本：`2.3.1`（通道：stable）
            - 官方最新：有新版本 `2.4.0`
            - 待安装缓存：已就绪
            - 活跃任务：2 个 · 在线桌面窗口：1 个
            - 屏幕保护：已开启 45 分钟空闲自动息屏
            - 重启自动续跑：已开启
            - 排队重启中：已等待 12 秒，仍有 2 个任务
        """.trimIndent()

        val result = parseHostOpsProbe(md)
        assertTrue(result is HostOpsProbeParseResult.Legacy)
        val snap = (result as HostOpsProbeParseResult.Legacy).snapshot
        assertEquals(HostOpsProtocol.LegacyMarkdown, snap.protocolMode)
        assertEquals("我的 Mac", snap.hostName)
        assertEquals("2.3.1", snap.currentVersion)
        assertEquals("stable", snap.channel)
        assertTrue(snap.hasUpdate)
        assertTrue(snap.pendingReadyToInstall)
        assertTrue(snap.activeSessionsKnown)
        assertEquals(2, snap.activeSessionsCount)
        assertTrue(snap.connectedUiClientsKnown)
        assertEquals(1, snap.connectedUiClients)
        assertTrue(snap.autoSleepEnabled)
        assertEquals(true, snap.autoResumeEnabled)
        assertTrue(snap.pendingRestartActive)
        assertEquals(12, snap.pendingRestartWaitedSec)
        assertEquals(2, snap.pendingRestartRemainingCount)
        assertNull(snap.processBootId)
    }

    @Test
    fun parseHostOpsProbe_emptyOrMalformedIsInvalid() {
        assertTrue(parseHostOpsProbe("") is HostOpsProbeParseResult.Invalid)
        assertTrue(parseHostOpsProbe("   ") is HostOpsProbeParseResult.Invalid)
        assertTrue(parseHostOpsProbe("{not json") is HostOpsProbeParseResult.Invalid)
        assertTrue(parseHostOpsProbe("{\"processBootId\":\"x\"}") is HostOpsProbeParseResult.Invalid)
        assertTrue(parseHostOpsProbe("hello world") is HostOpsProbeParseResult.Invalid)
    }

    @Test
    fun mergeProbe_preservesUpdateInfoWhileRefreshingRuntime() {
        val statusSnap = parseHostOpsStatus(
            """
            电脑端 DSH 状态（工作机）
            - 当前版本：`2.3.1`（通道：stable）
            - 官方最新：有新版本 `2.4.0`
            - 活跃任务：1 个 · 在线桌面窗口：1 个
            - 重启自动续跑：已关闭
            """.trimIndent(),
        )
        val probe = HostOpsProbe(
            dshHostOps = 1,
            processBootId = "boot-2",
            currentVersion = "2.4.0",
            reloadSeq = 4,
            connectedUiClients = 2,
            restarting = false,
            activeSessionsCount = 0,
            pendingRestartActive = false,
            pendingRestartWaitedSec = 0,
            pendingRestartRemainingCount = 0,
            autoResumeEnabled = true,
        )
        val merged = statusSnap.mergeProbe(probe)
        assertEquals("2.4.0", merged.currentVersion)
        assertEquals("stable", merged.channel)
        assertTrue(merged.hasUpdate)
        assertEquals(0, merged.activeSessionsCount)
        assertEquals(2, merged.connectedUiClients)
        assertEquals(true, merged.autoResumeEnabled)
        assertEquals("boot-2", merged.processBootId)
        assertEquals(4, merged.reloadSeq)
        assertEquals(HostOpsProtocol.ProbeV1, merged.protocolMode)
    }

    @Test
    fun parseAutoResumeBoolean_handlesOnOffAndUnknown() {
        assertEquals(true, parseAutoResumeBoolean("已开启"))
        assertEquals(true, parseAutoResumeBoolean("enabled"))
        assertEquals(true, parseAutoResumeBoolean("auto-resume on"))
        assertEquals(false, parseAutoResumeBoolean("已关闭"))
        assertEquals(false, parseAutoResumeBoolean("未开启"))
        assertEquals(false, parseAutoResumeBoolean("disabled"))
        assertEquals(false, parseAutoResumeBoolean("auto-resume off"))
        assertNull(parseAutoResumeBoolean("状态未知"))
        assertNull(parseAutoResumeBoolean(""))
    }

    @Test
    fun evaluateReloadResult_distinguishesConfirmedNoWindowSignalOnlyEmptyAndError() {
        val before = HostOpsProbe(1, "b1", "2.4.0", reloadSeq = 3, connectedUiClients = 2, false, 0, false, 0, 0, true)
        val afterTwo = before.copy(reloadSeq = 4, connectedUiClients = 2)
        val afterZero = before.copy(reloadSeq = 4, connectedUiClients = 0)
        val afterSameSeq = before.copy(reloadSeq = 3, connectedUiClients = 2)

        val ok = evaluateReloadResult("h1", before, afterTwo, "已通知 2 个桌面窗口刷新")
        assertEquals(HostOpsReloadStatus.Confirmed, ok.status)
        assertEquals(2, ok.notifiedWindows)
        assertTrue(ok.isConfirmed)

        val zeroWin = evaluateReloadResult("h1", before, afterZero, "已发送刷新信号")
        assertEquals(HostOpsReloadStatus.NoWindow, zeroWin.status)
        assertEquals(0, zeroWin.notifiedWindows)
        assertFalse(zeroWin.isConfirmed)

        val sameSeq = evaluateReloadResult("h1", before, afterSameSeq, "已发送刷新信号")
        assertEquals(HostOpsReloadStatus.SignalOnly, sameSeq.status)
        assertFalse(sameSeq.isConfirmed)

        val signalOnly = evaluateReloadResult("h1", null, null, "仅发出刷新信号")
        assertEquals(HostOpsReloadStatus.SignalOnly, signalOnly.status)
        assertFalse(signalOnly.isConfirmed)

        val empty = evaluateReloadResult("h1", null, null, "")
        assertEquals(HostOpsReloadStatus.Unverified, empty.status)
        assertFalse(empty.isConfirmed)

        val err = evaluateReloadResult("h1", before, null, null, errorMessage = "请求超时")
        assertEquals(HostOpsReloadStatus.Failed, err.status)
        assertFalse(err.isConfirmed)

        val legacyOk = evaluateReloadResult("h1", null, null, "已通知 3 个桌面窗口热重载")
        assertEquals(HostOpsReloadStatus.Confirmed, legacyOk.status)
        assertEquals(3, legacyOk.notifiedWindows)

        val legacyNoWin = evaluateReloadResult("h1", null, null, "当前无在线桌面窗口")
        assertEquals(HostOpsReloadStatus.NoWindow, legacyNoWin.status)
    }

    @Test
    fun shippedPluginRepliesDistinguishRecipientsFromLaterConnections() {
        val before = HostOpsProbe(1, "b1", "0.3.0-rc.4", 3, 1, false, 0, false, 0, 0, true)
        val reply = "已向电脑端 1 个界面窗口发送刷新指令（后台在途任务不受影响）。"
        val signal = "已下发刷新信号（序号 #4，若电脑端桌面窗口开着将在几秒内自动刷新）"
        val after = before.copy(reloadSeq = 4)
        assertEquals(1, evaluateReloadResult("h", null, null, reply).notifiedWindows)
        assertTrue(evaluateReloadResult("h", before, after.copy(connectedUiClients = 0), reply).isConfirmed)
        assertEquals(HostOpsReloadStatus.SignalOnly, evaluateReloadResult("h", before, after, signal).status)
        assertFalse(evaluateReloadResult("h", before, after, null).isConfirmed)
        assertFalse(evaluateReloadResult("h", before, after, "当前在线 1 个窗口").isConfirmed)
        assertTrue(isImmediateRestartReply("已安排电脑端安全重启，连接会短暂断开约 10～20 秒"))
        assertTrue(isImmediateRestartReply("电脑端重启已在执行中，请稍候约 10～20 秒等待自动重连。"))
        assertTrue(isRestartAlreadyPendingFromReply("已开启「不打断排队重启」，随时可发 /dsh-host cancel 取消。"))
        assertFalse(isCancelConfirmedByReply("当前没有正在排队的重启计划。"))
        assertTrue(isCancelConfirmedByReply("已取消排队的自动重启计划，电脑端将继续保持运行。"))
    }

    @Test
    fun restartPreflightRequiresRecognizedLiveStatus() {
        val legacy = parseHostOpsProbe("电脑端 DSH 状态（主机）\n- 当前版本：0.3.0-rc.4")
        assertNotNull(restartPreflightError(legacy, HostOpsRestartMode.Wait, callerBusy = true))
        assertEquals(null, restartPreflightError(legacy, HostOpsRestartMode.Wait, callerBusy = false))
        assertEquals(null, restartPreflightError(legacy, HostOpsRestartMode.Force, callerBusy = true))
        assertNotNull(restartPreflightError(null))
        assertNotNull(restartPreflightError(parseHostOpsProbe("不支持")))
        assertNotNull(restartPreflightError(parseHostOpsProbe("""{"dshHostOps":1}""")))
        assertNotNull(restartPreflightError(parseHostOpsProbe("""{"dshHostOps":1,"restarting":true}""")))
        assertEquals(null, restartPreflightError(parseHostOpsProbe("""{"dshHostOps":1,"restarting":false}""")))
        assertEquals(null, restartPreflightError(parseHostOpsProbe("电脑端 DSH 状态（主机）\n- 当前版本：`0.3.0-rc.4`")))
    }

    @Test
    fun describeRestartConfirmation_idleWaitStillImmediateAndBusyRecommendsWait() {
        val idleWait = describeRestartConfirmation("主力 Mac", HostOpsRestartMode.Wait, 0, true, true)
        assertTrue(idleWait.isImmediateRestart)
        assertTrue(idleWait.body.contains("主力 Mac"))
        assertTrue(idleWait.body.contains("0 个活跃任务"))
        assertTrue(idleWait.body.contains("立刻执行重启"))

        val busyForce = describeRestartConfirmation("主力 Mac", HostOpsRestartMode.Force, 3, true, true)
        assertTrue(busyForce.recommendWait)
        assertTrue(busyForce.isImmediateRestart)
        assertTrue(busyForce.body.contains("3 个活跃任务"))

        val unknownForce = describeRestartConfirmation("主力 Mac", HostOpsRestartMode.Force, null, false, null)
        assertTrue(unknownForce.recommendWait)
        assertTrue(unknownForce.body.contains("活跃任务数未知"))
    }

    @Test
    fun evaluateRestartObservation_requiresNewBootIdToConfirm() {
        val base = HostOpsRestartState(
            hostId = "host-1",
            hostName = "主力 Mac",
            mode = HostOpsRestartMode.Wait,
            phase = HostOpsRestartPhase.Queued,
            message = "排队中",
            baselineBootId = "boot-1",
            sawQueue = true,
            startedAtMs = 1_000L,
            updatedAtMs = 1_000L,
        )

        // Still queued -> shows remaining count and waited seconds.
        val queuedProbe = HostOpsProbeParseResult.V1(
            HostOpsProbe(1, "boot-1", "2.4.0", 2, 1, false, 2, true, 15, 2, true),
        )
        val stillQueued = evaluateRestartObservation(base, queuedProbe, true, 15_000L, 16_000L)
        assertEquals(HostOpsRestartPhase.Queued, stillQueued.phase)
        assertEquals(2, stillQueued.remainingCount)
        assertEquals(15, stillQueued.waitedSec)
        assertTrue(stillQueued.message.contains("2 个任务"))

        // Queue disappeared with same bootId -> pending verification, NOT restarted!
        val noQueueSameBoot = HostOpsProbeParseResult.V1(
            HostOpsProbe(1, "boot-1", "2.4.0", 2, 1, false, 0, false, 0, 0, true),
        )
        val disappeared = evaluateRestartObservation(stillQueued, noQueueSameBoot, true, 20_000L, 21_000L)
        assertEquals(HostOpsRestartPhase.QueueDisappearedUnverified, disappeared.phase)

        // Ordinary network reconnect with same bootId -> NOT confirmed restarted!
        val disconnected = evaluateRestartObservation(base.copy(sawQueue = false), null, false, 5_000L, 6_000L)
        assertEquals(HostOpsRestartPhase.WaitingReconnect, disconnected.phase)
        assertTrue(disconnected.sawDisconnect)

        val sameBootAfterReconnect = evaluateRestartObservation(disconnected, noQueueSameBoot, true, 12_000L, 13_000L)
        assertEquals(HostOpsRestartPhase.Verifying, sameBootAfterReconnect.phase)

        val sameBootTimedOut = evaluateRestartObservation(sameBootAfterReconnect, noQueueSameBoot, true, 95_000L, 96_000L)
        assertEquals(HostOpsRestartPhase.TimedOut, sameBootTimedOut.phase)

        // New bootId on same host -> confirmed restarted!
        val newBootProbe = HostOpsProbeParseResult.V1(
            HostOpsProbe(1, "boot-2", "2.4.1", 0, 1, false, 0, false, 0, 0, true),
        )
        val confirmed = evaluateRestartObservation(disconnected, newBootProbe, true, 14_000L, 15_000L)
        assertEquals(HostOpsRestartPhase.ConfirmedRestarted, confirmed.phase)
        assertEquals("boot-2", confirmed.latestBootId)
    }

    @Test
    fun evaluateRestartObservation_missingBootIdAndLegacyStayUnverified() {
        val noBaseline = HostOpsRestartState(
            hostId = "host-1",
            hostName = "旧 Mac",
            mode = HostOpsRestartMode.Force,
            phase = HostOpsRestartPhase.WaitingReconnect,
            message = "等待重连",
            baselineBootId = null,
            sawDisconnect = true,
            startedAtMs = 0L,
            updatedAtMs = 0L,
        )
        val v1NoBoot = HostOpsProbeParseResult.V1(
            HostOpsProbe(1, null, "2.3.0", 0, 1, false, 0, false, 0, 0, true),
        )
        val unverified1 = evaluateRestartObservation(noBaseline, v1NoBoot, true, 10_000L, 10_000L)
        assertEquals(HostOpsRestartPhase.UnverifiedMissingBootId, unverified1.phase)
        assertEquals(HOST_OPS_UNVERIFIED_RECONNECT_LABEL, unverified1.message)

        val legacy = HostOpsProbeParseResult.Legacy(
            parseHostOpsStatus("电脑端 DSH 状态（旧 Mac）\n- 当前版本：`2.2.0`"),
        )
        val unverified2 = evaluateRestartObservation(noBaseline, legacy, true, 10_000L, 10_000L)
        assertEquals(HostOpsRestartPhase.UnverifiedMissingBootId, unverified2.phase)
        assertEquals(HOST_OPS_UNVERIFIED_RECONNECT_LABEL, unverified2.message)
        assertTrue(unverified2.legacyMode)
    }

    @Test
    fun evaluateRestartObservation_timeoutsAndLegacyThrottle() {
        val config = HostOpsPollConfig(
            probeIntervalMs = 4_000L,
            legacyIntervalMs = 20_000L,
            legacyMaxPolls = 3,
            reconnectTimeoutMs = 90_000L,
            queueMaxTrackMs = 180_000L,
        )
        assertFalse(shouldPollHostOpsNow(HostOpsProtocol.LegacyMarkdown, 10_000L, 0, config))
        assertTrue(shouldPollHostOpsNow(HostOpsProtocol.LegacyMarkdown, 20_000L, 2, config))
        assertFalse(shouldPollHostOpsNow(HostOpsProtocol.LegacyMarkdown, 60_000L, 3, config))
        assertFalse(shouldPollHostOpsNow(HostOpsProtocol.ProbeV1, 2_000L, 0, config))
        assertTrue(shouldPollHostOpsNow(HostOpsProtocol.ProbeV1, 4_000L, 10, config))

        val base = HostOpsRestartState(
            hostId = "h1",
            hostName = "Mac",
            mode = HostOpsRestartMode.Force,
            phase = HostOpsRestartPhase.WaitingReconnect,
            message = "等待",
            baselineBootId = "b1",
        )
        val timedOut = evaluateRestartObservation(base, null, false, 90_000L, 90_000L, config)
        assertEquals(HostOpsRestartPhase.TimedOut, timedOut.phase)

        val queued = base.copy(mode = HostOpsRestartMode.Wait, phase = HostOpsRestartPhase.Queued, sawQueue = true)
        val queueProbe = HostOpsProbeParseResult.V1(
            HostOpsProbe(1, "b1", "2.4.0", 0, 1, false, 1, true, 180, 1, true),
        )
        val qTimeout = evaluateRestartObservation(queued, queueProbe, true, 180_000L, 180_000L, config)
        assertEquals(HostOpsRestartPhase.TimedOut, qTimeout.phase)
    }

    @Test
    fun observationGuard_hostSwitchAndSupersedeInvalidateLateResults() {
        val guard = HostOpsObservationGuard()
        val t1 = guard.start("host-A")
        assertTrue(guard.isCurrent(t1))

        val t2 = guard.start("host-A")
        assertFalse(guard.isCurrent(t1))
        assertTrue(guard.isCurrent(t2))
        assertTrue(guard.isSameHost(t1))

        guard.setHost("host-B")
        assertFalse(guard.isCurrent(t2))
        assertFalse(guard.isSameHost(t2))
    }

    @Test
    fun evaluateAutoResumeResult_verifiesMatchMismatchUnverifiedAndFailed() {
        val probeOn = HostOpsProbe(1, "b1", "2.4.0", 0, 1, false, 0, false, 0, 0, true)
        val probeOff = probeOn.copy(autoResumeEnabled = false)

        val ok = evaluateAutoResumeResult("h1", true, "已开启自动续跑", probeOn)
        assertEquals(HostOpsAutoResumeStatus.Confirmed, ok.status)

        assertEquals(HostOpsAutoResumeStatus.Unverified, evaluateAutoResumeResult("h1", true, "已开启自动续跑", null).status)
        assertEquals(HostOpsAutoResumeStatus.Mismatch, evaluateAutoResumeResult("h1", true, "已开启自动续跑", null, legacyEnabled = false).status)
        val mismatch = evaluateAutoResumeResult("h1", true, "已发送", probeOff)
        assertEquals(HostOpsAutoResumeStatus.Mismatch, mismatch.status)

        val unverified = evaluateAutoResumeResult("h1", false, "ok", null)
        assertEquals(HostOpsAutoResumeStatus.Unverified, unverified.status)

        val failed = evaluateAutoResumeResult("h1", true, null, null, errorMessage = "超时")
        assertEquals(HostOpsAutoResumeStatus.Failed, failed.status)
    }

    @Test
    fun missingPluginDetection_andDiagnosticsTips() {
        assertTrue(isMissingHostOpsPluginMessage("METHOD_NOT_ALLOWED", null))
        assertTrue(isMissingHostOpsPluginMessage(null, "Unknown command: /dsh-host"))
        assertFalse(isMissingHostOpsPluginMessage("TIMEOUT", "请求超时"))

        val relayOkHostFail = HostDiagnosticsSnapshot(
            relayStatus = DiagCheckStatus.Ok,
            relayDetail = "畅通",
            relayLatencyMs = 42L,
            hostStatus = DiagCheckStatus.Error,
            hostDetail = "超时",
            pluginAvailability = HostOpsPluginAvailability.Unknown,
        )
        assertTrue(relayOkHostFail.troubleshootingTips.any { it.contains("电脑未实际响应") })

        val missingPlugin = HostDiagnosticsSnapshot(
            relayStatus = DiagCheckStatus.Ok,
            hostStatus = DiagCheckStatus.Ok,
            pluginAvailability = HostOpsPluginAvailability.Missing,
        )
        assertTrue(missingPlugin.troubleshootingTips.any { it.contains("/dsh-host") })

        val allOk = HostDiagnosticsSnapshot(
            relayStatus = DiagCheckStatus.Ok,
            hostStatus = DiagCheckStatus.Ok,
            pluginAvailability = HostOpsPluginAvailability.Available,
            pluginProtocolLabel = "新版探针",
        )
        assertNotNull(allOk.troubleshootingTips.firstOrNull { it.contains("均正常") })
    }
}
