package com.bslab.dshmuscle.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.bslab.dshmuscle.AppViewModel
import com.bslab.dshmuscle.UiState
import com.bslab.dshmuscle.data.RelayModel
import com.bslab.dshmuscle.data.RelayTask

/**
 * Native Jetpack Compose Zero-Doc Cross-Session Task Hub (`dsh-relay`).
 * Supports multi-computer KDocs unification, one-tap Resume-to-Chat, actionable orphan sweeping,
 * and visual onboarding without reading any documentation.
 */
@Composable
fun RelaySheet(state: UiState, vm: AppViewModel) {
    val p = LocalPalette.current
    val haptics = LocalHaptics.current
    val uriHandler = LocalUriHandler.current
    val clipboard = LocalClipboardManager.current

    val snap = state.relaySnapshot
    var tab by rememberSaveable { mutableStateOf("tasks") } // tasks | sweep | setup
    var bucketFilter by rememberSaveable { mutableStateOf("ALL") }
    var hostFilter by rememberSaveable { mutableStateOf("ALL") }

    // Quick-add state
    var title by rememberSaveable { mutableStateOf("") }
    var project by rememberSaveable { mutableStateOf("") }
    var bucket by rememberSaveable { mutableStateOf("⚡ 立刻可做") }
    var context by rememberSaveable { mutableStateOf("💻 电脑前") }
    var dueDate by rememberSaveable { mutableStateOf("") }
    var nextAction by rememberSaveable { mutableStateOf("") }
    var showMoreAdd by rememberSaveable { mutableStateOf(false) }

    // Bucket mover state
    var movingTask by remember { mutableStateOf<RelayTask?>(null) }

    // Setup wizard state
    var hostNameInput by rememberSaveable { mutableStateOf("") }
    var rootsInput by rememberSaveable { mutableStateOf("") }
    var kdocsFileIdInput by rememberSaveable { mutableStateOf("") }
    var kdocsUrlInput by rememberSaveable { mutableStateOf("") }

    LaunchedEffect(tab) {
        when (tab) {
            "tasks" -> vm.refreshRelay(includeDone = bucketFilter == "✅ 已完成")
            "sweep" -> vm.runRelaySweep()
            "setup" -> vm.refreshRelaySetup()
        }
    }

    LaunchedEffect(state.relaySetup) {
        val st = state.relaySetup ?: return@LaunchedEffect
        if (hostNameInput.isBlank() && st.hostName.isNotBlank()) hostNameInput = st.hostName
        if (rootsInput.isBlank()) {
            rootsInput = (st.workspaceRoots.ifEmpty { st.suggestedRoots }).joinToString(", ")
        }
        if (kdocsFileIdInput.isBlank() && st.kdocsFileId.isNotBlank()) kdocsFileIdInput = st.kdocsFileId
        if (kdocsUrlInput.isBlank() && st.kdocsUrl.isNotBlank()) kdocsUrlInput = st.kdocsUrl
    }

    val subtitle = buildString {
        val hName = snap.hostName.ifBlank { state.host?.name.orEmpty() }
        if (hName.isNotBlank()) append(hName)
        if (snap.installed) {
            if (isNotEmpty()) append(" · ")
            append("主推 ${snap.wip.focusProjectCount}/${snap.wip.limit}")
            if (snap.kdocsEnabled) append(" · 多维表已联")
        }
    }.ifBlank { null }

    Sheet(
        onDismiss = vm::closeRelay,
        title = "跨会话待办",
        subtitle = subtitle,
        headerAction = {
            Row(verticalAlignment = Alignment.CenterVertically) {
                if (snap.kdocsEnabled) {
                    IconBtn(Icons.bolt, "同步多维表", { vm.syncRelayKdocs() }, tint = p.accent, iconSize = 18.dp)
                }
                IconBtn(
                    Icons.refresh,
                    "刷新",
                    {
                        when (tab) {
                            "sweep" -> vm.runRelaySweep()
                            "setup" -> vm.refreshRelaySetup()
                            else -> vm.refreshRelay(includeDone = bucketFilter == "✅ 已完成")
                        }
                    },
                    tint = p.text2,
                    iconSize = 18.dp,
                )
            }
        },
    ) {
        Box(Modifier.fillMaxWidth().height(2.dp)) {
            if (state.relayBusy) {
                LinearProgressIndicator(Modifier.fillMaxWidth().height(2.dp), color = p.accent, trackColor = Color.Transparent)
            }
        }

        Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            state.relayNotice?.let { note ->
                NoticeBar(title = note, tone = Tone.Soft, icon = Icons.todoActive)
            }

            // Not-installed guided onboarding card (zero docs needed!)
            if (!snap.installed && !state.relayBusy) {
                RelayCard {
                    Text("电脑端尚未安装 dsh-relay 插件", style = MaterialTheme.typography.titleMedium, color = p.text)
                    Text(
                        "安装后即可在这里跨会话管待办、一键带上下文续做、自动扫出电脑上的脏 Git 仓库，并把多台电脑的任务统一同步到同一张金山多维表格。",
                        style = MaterialTheme.typography.bodySmall,
                        color = p.text2,
                    )
                    SoftButton(
                        text = "复制电脑端安装命令",
                        onClick = {
                            clipboard.setText(AnnotatedString("git clone https://github.com/paoxiaozhuan/dsh-relay.git"))
                            vm.notifyCopied("已复制安装命令，在电脑终端运行即可")
                        },
                        modifier = Modifier.fillMaxWidth(),
                        tone = Tone.Primary,
                        icon = Icons.copy,
                        height = 44.dp,
                    )
                }
            } else {

            TextTabs(
                items = listOf(
                    "tasks" to "待办 (${snap.counts.totalActive})",
                    "sweep" to "防漏体检",
                    "setup" to "引导配置",
                ),
                selected = tab,
                onSelect = { tab = it },
                modifier = Modifier.fillMaxWidth(),
            )

            when (tab) {
                "tasks" -> {
                    // Multi-Host Filter Bar (auto-appears when tasks span >=2 computers via shared KDocs sheet!)
                    if (snap.hosts.size > 1) {
                        Row(
                            Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            FilterPill("全部电脑", hostFilter == "ALL") { hostFilter = "ALL" }
                            snap.hosts.forEach { host ->
                                val label = if (host == snap.hostName) "🖥️ $host (当前)" else "🖥️ $host"
                                FilterPill(label, hostFilter == host) { hostFilter = host }
                            }
                        }
                    }

                    // 3-Bucket Filter Bar with live counts
                    Row(
                        Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        val pills = listOf(
                            "ALL" to "全部 ${snap.counts.totalActive}",
                            "⚡ 立刻可做" to "⚡ 立刻 ${snap.counts.byBucket["⚡ 立刻可做"] ?: 0}",
                            "🔥 本周主推" to "🔥 主推 ${snap.counts.byBucket["🔥 本周主推"] ?: 0}",
                            "📦 等待外部" to "📦 等外部 ${snap.counts.byBucket["📦 等待外部"] ?: 0}",
                            "🤖 待AI收尾" to "🤖 AI收尾 ${snap.counts.byBucket["🤖 待AI收尾"] ?: 0}",
                            "✅ 已完成" to "✅ 已完 ${snap.counts.byBucket["✅ 已完成"] ?: 0}",
                        )
                        pills.forEach { (key, label) ->
                            FilterPill(label, bucketFilter == key) {
                                bucketFilter = key
                                vm.refreshRelay(includeDone = key == "✅ 已完成")
                            }
                        }
                    }

                    // Quick-Add Card
                    RelayCard {
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                            QuietField(
                                value = title,
                                onChange = { title = it },
                                placeholder = "随手记一条待办...",
                                modifier = Modifier.weight(1f),
                                icon = Icons.add,
                                height = 44.dp,
                                imeAction = ImeAction.Done,
                                onDone = {
                                    if (title.isNotBlank()) {
                                        vm.addRelayTask(
                                            title = title.trim(),
                                            project = project.trim().ifBlank { "其他项目" },
                                            bucket = bucket,
                                            context = context,
                                            dueDate = dueDate.trim(),
                                            nextAction = nextAction.trim(),
                                        )
                                        title = ""
                                        nextAction = ""
                                        dueDate = ""
                                        showMoreAdd = false
                                    }
                                },
                            )
                            SoftButton(
                                text = "记",
                                onClick = {
                                    if (title.isNotBlank()) {
                                        haptics?.confirm()
                                        vm.addRelayTask(
                                            title = title.trim(),
                                            project = project.trim().ifBlank { "其他项目" },
                                            bucket = bucket,
                                            context = context,
                                            dueDate = dueDate.trim(),
                                            nextAction = nextAction.trim(),
                                        )
                                        title = ""
                                        nextAction = ""
                                        dueDate = ""
                                        showMoreAdd = false
                                    }
                                },
                                tone = Tone.Primary,
                                enabled = title.isNotBlank() && !state.relayBusy,
                                height = 44.dp,
                            )
                        }
                        Row(
                            Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            RelayModel.ACTIVE_BUCKETS.forEach { b ->
                                FilterPill(b, bucket == b) { bucket = b }
                            }
                            TextAction(if (showMoreAdd) "收起详情" else "更多详情", { showMoreAdd = !showMoreAdd }, color = p.text2)
                        }
                        if (showMoreAdd) {
                            QuietField(project, { project = it }, "所属项目（如 硬件/客户端）", icon = Icons.folder, height = 40.dp, imeAction = ImeAction.Next)
                            QuietField(nextAction, { nextAction = it }, "下一步最小动作（30秒能开干）", icon = Icons.chevron, height = 40.dp, imeAction = ImeAction.Next)
                            QuietField(dueDate, { dueDate = it }, "复查日期（YYYY-MM-DD，可选）", icon = Icons.todoActive, height = 40.dp, imeAction = ImeAction.Done)
                            Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                RelayModel.CONTEXTS.forEach { c ->
                                    FilterPill(c, context == c) { context = c }
                                }
                            }
                        }
                    }

                    val visible = snap.tasks.filter { t ->
                        val bucketOk = if (bucketFilter == "ALL") t.bucket != "✅ 已完成" else t.bucket == bucketFilter
                        val hostOk = hostFilter == "ALL" || t.sourceHost.equals(hostFilter, ignoreCase = true)
                        bucketOk && hostOk
                    }

                    if (visible.isEmpty() && !state.relayBusy) {
                        RelayCard {
                            Text(
                                if (bucketFilter == "ALL") "还没有挂起待办，点下面 1 秒扫描电脑上的半截项目" else "当前分类暂无待办",
                                style = MaterialTheme.typography.titleSmall,
                                color = p.text,
                            )
                            if (bucketFilter == "ALL") {
                                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                    SoftButton("🧭 扫描半截项目", { tab = "sweep" }, Modifier.weight(1f), tone = Tone.Primary, height = 42.dp)
                                    SoftButton("⚙️ 引导配置", { tab = "setup" }, Modifier.weight(1f), height = 42.dp)
                                }
                            }
                        }
                    } else {
                        visible.forEach { task ->
                            val overdue = RelayModel.isOverdue(task, snap.counts.today)
                            val fromOtherHost = task.sourceHost.isNotBlank() && snap.hostName.isNotBlank() && !task.sourceHost.equals(snap.hostName, ignoreCase = true)
                            RelayCard(urgent = overdue) {
                                Text(task.title, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold, color = p.text)
                                Row(
                                    Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    MetaTag(task.bucket)
                                    MetaTag(task.project)
                                    if (task.sourceHost.isNotBlank() && (snap.hosts.size > 1 || fromOtherHost)) {
                                        MetaTag("🖥️ ${task.sourceHost}", highlight = fromOtherHost)
                                    }
                                    MetaTag(task.context)
                                    if (task.dueDate.isNotBlank()) {
                                        MetaTag(if (overdue) "⏰ 到期 ${task.dueDate}" else "复查 ${task.dueDate}", highlight = overdue)
                                    }
                                }
                                if (task.nextAction.isNotBlank() && task.nextAction != task.title) {
                                    Text("下一步：${task.nextAction}", style = MaterialTheme.typography.bodySmall, color = p.text2, maxLines = 2, overflow = TextOverflow.Ellipsis)
                                }
                                Row(
                                    Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    if (task.bucket != "✅ 已完成") {
                                        SoftButton(
                                            text = if (fromOtherHost) "复制续接词" else "▶ 立刻续做",
                                            onClick = {
                                                haptics?.click()
                                                if (fromOtherHost) {
                                                    clipboard.setText(AnnotatedString(RelayModel.buildResumePrompt(task)))
                                                    vm.notifyCopied("该任务属于 ${task.sourceHost}，已复制续接提示词")
                                                } else {
                                                    vm.resumeRelayTask(task)
                                                }
                                            },
                                            modifier = Modifier.weight(1f),
                                            tone = Tone.Primary,
                                            height = 38.dp,
                                        )
                                        SoftButton(
                                            text = "✓ 完成",
                                            onClick = {
                                                haptics?.confirm()
                                                vm.completeRelayTask(task.id)
                                            },
                                            tone = Tone.Soft,
                                            height = 38.dp,
                                        )
                                    }
                                    TextAction("挪桶", { movingTask = task }, color = p.text2)
                                    if (overdue) {
                                        TextAction("+2天", { vm.postponeRelayTask(task.id, 2) }, color = p.amber)
                                    }
                                }
                            }
                        }
                    }
                }

                "sweep" -> {
                    val report = state.relaySweep
                    if (report == null) {
                        Text("正在扫描电脑近 10 天活跃 DSH 会话与未提交 Git 仓库...", style = MaterialTheme.typography.bodyMedium, color = p.muted, modifier = Modifier.padding(vertical = 12.dp))
                    } else {
                        val rootNote = report.workspaceRootsUsed.joinToString(", ").ifBlank { "仅扫描 DSH 会话" }
                        Text(
                            "扫描范围：$rootNote${if (report.usedAutoInferredRoots) "（自动识别）" else ""}",
                            style = MaterialTheme.typography.bodySmall,
                            color = p.muted,
                        )
                        if (report.dueOrOverdue.isNotEmpty()) {
                            RelayCard(urgent = true) {
                                Text("⏰ 到期 / 超期复查（${report.dueOrOverdue.size}）", style = MaterialTheme.typography.titleSmall, color = p.amber, fontWeight = FontWeight.SemiBold)
                                report.dueOrOverdue.forEach { t ->
                                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                        Text("[${t.project}] ${t.title}", style = MaterialTheme.typography.bodySmall, color = p.text, maxLines = 2, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
                                        TextAction("✓", { haptics?.confirm(); vm.completeRelayTask(t.id) }, color = p.accent)
                                        TextAction("+2天", { vm.postponeRelayTask(t.id, 2) }, color = p.amber)
                                    }
                                }
                            }
                        }
                        RelayCard {
                            Text("🕵️ 未提交脏 Git 仓库（${report.untrackedDirtyRepos.size}）", style = MaterialTheme.typography.titleSmall, color = p.text, fontWeight = FontWeight.SemiBold)
                            if (report.untrackedDirtyRepos.isEmpty()) {
                                Text("太棒了，没有漏登记的半截代码改动。", style = MaterialTheme.typography.bodySmall, color = p.text2)
                            } else {
                                report.untrackedDirtyRepos.forEach { repo ->
                                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                        Column(Modifier.weight(1f)) {
                                            Text("${repo.project}（${repo.changedCount} 处未提交）", style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Medium, color = p.text)
                                            Text(repo.dir, style = MaterialTheme.typography.bodySmall, color = p.muted, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                        }
                                        SoftButton(
                                            text = "+ 转待办",
                                            onClick = {
                                                haptics?.confirm()
                                                vm.addRelayTask(
                                                    title = "收口并提交 ${repo.project} 未完成改动（${repo.changedCount} 处）",
                                                    project = repo.project,
                                                    bucket = "🔥 本周主推",
                                                    context = "💻 电脑前",
                                                    nextAction = "检查 git status：${repo.sampleFiles.take(2).joinToString(", ")}",
                                                    anchorPath = repo.dir,
                                                )
                                            },
                                            tone = Tone.Primary,
                                            height = 36.dp,
                                        )
                                    }
                                }
                            }
                        }
                        RelayCard {
                            Text("💬 近 10 天活跃 DSH 工作区（${report.activeSessions.size}）", style = MaterialTheme.typography.titleSmall, color = p.text, fontWeight = FontWeight.SemiBold)
                            report.activeSessions.take(6).forEach { s ->
                                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                                    Text("${s.workspaceLabel}（${s.recentSessions} 会话）", style = MaterialTheme.typography.bodySmall, color = p.text2, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
                                    TextAction("+ 记一条", {
                                        project = s.workspaceLabel.substringAfterLast('-')
                                        tab = "tasks"
                                    }, color = p.accent)
                                }
                            }
                        }
                    }
                }

                "setup" -> {
                    val st = state.relaySetup
                    RelayCard {
                        Text("① 本机身份与扫描目录（多台电脑串表关键）", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold, color = p.text)
                        Text(
                            "给这台电脑起个好认的名字（如 书房主机 / 公司电脑），多台电脑绑定同一张金山多维表格时，手机端即可自动区分每条待办来自哪台电脑。",
                            style = MaterialTheme.typography.bodySmall,
                            color = p.text2,
                        )
                        QuietField(hostNameInput, { hostNameInput = it }, "电脑名称（如 书房主机）", icon = Icons.computer, height = 42.dp, imeAction = ImeAction.Next)
                        QuietField(rootsInput, { rootsInput = it }, "代码扫描目录（逗号隔开）", icon = Icons.folder, height = 42.dp, imeAction = ImeAction.Done)
                        SoftButton(
                            text = "保存本机名称与目录",
                            onClick = { vm.saveRelaySetup(hostName = hostNameInput.trim(), workspaceRootsText = rootsInput.trim()) },
                            modifier = Modifier.fillMaxWidth(),
                            tone = Tone.Soft,
                            height = 42.dp,
                        )
                    }

                    RelayCard {
                        Text(
                            "② 金山多维表格（多台电脑统一云端主库）",
                            style = MaterialTheme.typography.titleSmall,
                            fontWeight = FontWeight.SemiBold,
                            color = p.text,
                        )
                        val kdocsStatusText = when {
                            st?.kdocsEnabled == true -> "✅ 已连接云端多维表（多电脑可填入同一 file_id 共用）"
                            st?.dbsheetAuthenticated == true -> "🟡 电脑已登录 dbsheet-cli，点下方按钮 3 秒一键建表"
                            else -> "⚪ 电脑未登录 dbsheet-cli，或可手动填入已有表的 file_id"
                        }
                        Text(kdocsStatusText, style = MaterialTheme.typography.bodySmall, color = p.text2)
                        if (st?.kdocsEnabled == true) {
                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                if (st.kdocsUrl.isNotBlank()) {
                                    SoftButton(
                                        text = "📊 打开多维表",
                                        onClick = { runCatching { uriHandler.openUri(st.kdocsUrl) } },
                                        modifier = Modifier.weight(1f),
                                        tone = Tone.Primary,
                                        height = 42.dp,
                                    )
                                }
                                SoftButton(
                                    text = "🔄 双向同步",
                                    onClick = { vm.syncRelayKdocs() },
                                    modifier = Modifier.weight(1f),
                                    height = 42.dp,
                                )
                            }
                        } else if (st?.dbsheetAuthenticated == true) {
                            SoftButton(
                                text = "✨ 一键创建云端三桶多维表",
                                onClick = { vm.initRelayKdocs() },
                                modifier = Modifier.fillMaxWidth(),
                                tone = Tone.Primary,
                                height = 44.dp,
                            )
                        }
                        QuietField(kdocsFileIdInput, { kdocsFileIdInput = it }, "共用多维表 file_id（多台电脑填同一个即互通）", icon = Icons.fileSheet, height = 40.dp, imeAction = ImeAction.Next)
                        QuietField(kdocsUrlInput, { kdocsUrlInput = it }, "多维表分享链接 URL（可选）", icon = Icons.chevron, height = 40.dp, imeAction = ImeAction.Done)
                        SoftButton(
                            text = "绑定已有金山多维表",
                            onClick = {
                                if (kdocsFileIdInput.isNotBlank() || kdocsUrlInput.isNotBlank()) {
                                    vm.saveRelaySetup(kdocsFileId = kdocsFileIdInput.trim(), kdocsUrl = kdocsUrlInput.trim())
                                }
                            },
                            modifier = Modifier.fillMaxWidth(),
                            enabled = kdocsFileIdInput.isNotBlank() || kdocsUrlInput.isNotBlank(),
                            height = 40.dp,
                        )
                    }

                    RelayCard {
                        Text("③ Home Assistant 书房场景推送", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold, color = p.text)
                        Text(
                            if (st?.haEnabled == true) "✅ 已启用（模式：${st.haMode}），可点下方立即把书房/快递待办推送到 HA" else "⚪ 未启用（可在电脑端 DSH 顶栏 ⚙️ 配置页一键开启）",
                            style = MaterialTheme.typography.bodySmall,
                            color = p.text2,
                        )
                        if (st?.haEnabled == true) {
                            SoftButton(
                                text = "🏠 立即同步书房待办至 HA",
                                onClick = { vm.syncRelayHa() },
                                modifier = Modifier.fillMaxWidth(),
                                height = 42.dp,
                            )
                        }
                    }
                }
            }
            }

            Spacer(Modifier.height(8.dp))
        }
    }

    // Quick bucket mover sheet
    movingTask?.let { target ->
        Sheet(onDismiss = { movingTask = null }, title = "切换状态桶", subtitle = target.title) {
            Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                RelayModel.ALL_BUCKETS.forEach { b ->
                    SoftButton(
                        text = if (b == target.bucket) "$b（当前）" else b,
                        onClick = {
                            haptics?.click()
                            vm.moveRelayTaskBucket(target.id, b)
                            movingTask = null
                        },
                        modifier = Modifier.fillMaxWidth(),
                        tone = if (b == target.bucket) Tone.Primary else Tone.Neutral,
                        height = 44.dp,
                    )
                }
            }
        }
    }
}

@Composable
private fun RelayCard(urgent: Boolean = false, content: @Composable () -> Unit) {
    val p = LocalPalette.current
    Column(
        Modifier
            .fillMaxWidth()
            .clip(Radius.medium)
            .background(if (urgent) p.amberSoft else p.ink)
            .let { if (urgent) it.border(1.dp, p.amber.copy(alpha = 0.45f), Radius.medium) else it }
            .padding(horizontal = 14.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        content()
    }
}

@Composable
private fun FilterPill(label: String, selected: Boolean, onClick: () -> Unit) {
    val p = LocalPalette.current
    Box(
        Modifier
            .clip(RoundedCornerShape(999.dp))
            .background(if (selected) p.accent.copy(alpha = 0.16f) else p.cardHigh)
            .border(1.dp, if (selected) p.accent else Color.Transparent, RoundedCornerShape(999.dp))
            .clickable(onClick = onClick)
            .padding(horizontal = 10.dp, vertical = 5.dp),
    ) {
        Text(
            label,
            style = MaterialTheme.typography.labelMedium,
            fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
            color = if (selected) p.accent else p.text2,
            maxLines = 1,
        )
    }
}

@Composable
private fun MetaTag(text: String, highlight: Boolean = false) {
    val p = LocalPalette.current
    Box(
        Modifier
            .clip(RoundedCornerShape(6.dp))
            .background(if (highlight) p.amberSoft else p.cardHigh)
            .padding(horizontal = 6.dp, vertical = 2.dp),
    ) {
        Text(
            text,
            style = MaterialTheme.typography.labelSmall,
            color = if (highlight) p.amber else p.text2,
            maxLines = 1,
        )
    }
}
