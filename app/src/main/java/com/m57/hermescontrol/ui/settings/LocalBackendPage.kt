package com.m57.hermescontrol.ui.settings

import android.content.ClipData
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.ClipEntry
import androidx.compose.ui.platform.LocalClipboard
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.m57.hermescontrol.applock.AlertDialog
import com.m57.hermescontrol.backend.HermesUpdater
import com.m57.hermescontrol.backend.LocalBackend
import com.m57.hermescontrol.backend.RuntimeInstaller
import com.m57.hermescontrol.backend.SystemPrompt
import com.m57.hermescontrol.data.local.AuthManager
import com.m57.hermescontrol.theme.LocalHermesStatusColors
import com.m57.hermescontrol.ui.common.ExpressiveButton
import com.m57.hermescontrol.ui.common.ExpressiveLinearProgressIndicator
import com.m57.hermescontrol.ui.common.ExpressiveOutlinedButton
import com.m57.hermescontrol.ui.common.ExpressiveTextButton
import com.m57.hermescontrol.ui.common.HermesScaffold
import com.m57.hermescontrol.ui.common.NavIcon
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@Composable
internal fun LocalBackendPage(onBack: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val clipboard = LocalClipboard.current
    val localUrl = LocalBackend.BASE_URL
    val localToken = remember { LocalBackend.token(context) }
    var state by remember { mutableStateOf(LocalBackend.state) }
    var message by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    var installing by remember { mutableStateOf(false) }
    var rootStatus by remember { mutableStateOf("") }
    var installedVer by remember { mutableStateOf("") }
    var latestTag by remember { mutableStateOf("") }
    var versionStatus by remember { mutableStateOf("") }
    var checkingVersion by remember { mutableStateOf(false) }
    var updating by remember { mutableStateOf(false) }
    var showVersions by remember { mutableStateOf(false) }
    var versions by remember { mutableStateOf(listOf<String>()) }
    var loadingVersions by remember { mutableStateOf(false) }
    var logText by remember { mutableStateOf("") }
    var soulText by remember { mutableStateOf("") }
    var soulEditing by remember { mutableStateOf("") }
    var soulDialog by remember { mutableStateOf(false) }
    var soulStatus by remember { mutableStateOf("") }
    var workDirText by remember { mutableStateOf(LocalBackend.DEFAULT_WORK_DIR) }
    var progress by remember { mutableStateOf(0) }
    var dlDownloaded by remember { mutableStateOf(0L) }
    var dlTotal by remember { mutableStateOf(0L) }
    var dlSpeed by remember { mutableStateOf(0L) }
    var dlStatus by remember { mutableStateOf("") }
    var dlSourcePref by remember { mutableStateOf(RuntimeInstaller.downloadSource(context)) }
    var pypiPref by remember { mutableStateOf(RuntimeInstaller.pypiSource(context)) }
    val baseReady = LocalBackend.isBaseInstalled(context)
    val runtimeReady = LocalBackend.isRuntimeInstalled(context)
    val hasBaseBackup = RuntimeInstaller.hasBaseBackup(context)
    val installError = RuntimeInstaller.error ?: ""

    fun runHermes(target: String) {
        if (updating || installing) {
            return
        }
        if (!LocalBackend.isBaseInstalled(context)) {
            message = "请先安装基础环境（上面的「安装运行环境」）"
            return
        }
        updating = true
        installing = true
        progress = 0
        scope.launch {
            message = "正在安装 Hermes " + target + "（下载源码 → 装依赖）…"
            val ok =
                withContext(Dispatchers.IO) {
                    RuntimeInstaller.installHermes(context, target)
                }
            val err = RuntimeInstaller.error
            installing = false
            updating = false
            withContext(Dispatchers.IO) { LocalBackend.refreshState(context) }
            installedVer = HermesUpdater.installedVersion(context)
            state = LocalBackend.state
            if (ok) {
                message = "Hermes " + target + " 安装完成，正在启动后端…"
                busy = true
                val who = withContext(Dispatchers.IO) { LocalBackend.runSuString(context, "id") }
                val rootOk = who.contains("uid=0")
                rootStatus = if (rootOk) "granted" else "denied"
                val code =
                    if (rootOk) {
                        withContext(Dispatchers.IO) { LocalBackend.start(context) }
                    } else {
                        -4
                    }
                busy = false
                state = LocalBackend.state
                message =
                    when (code) {
                        0 -> "Hermes " + target + " 已安装，后端已启动"
                        -2 -> "Hermes 已安装（未找到运行时）"
                        -4 -> "Hermes 已安装，但还没获得 Root 权限，未启动；授权后点启动"
                        -3 -> "Hermes 已安装，但后端试了 5 次都没起来，看日志"
                        else -> "Hermes 已安装，但后端启动失败（rc=" + code + "），看日志"
                    }
            } else {
                message =
                    when {
                        err == "已取消" -> "已取消"
                        err != null -> "Hermes 安装失败：" + err
                        else -> "Hermes 安装失败"
                    }
            }
        }
    }

    fun runLatest() {
        if (updating || installing) {
            return
        }
        scope.launch {
            message = "正在获取最新版本…"
            val latest = withContext(Dispatchers.IO) { HermesUpdater.fetchLatest() }
            val target = latest.tag.ifBlank { "main" }
            if (latest.tag.isNotBlank()) {
                latestTag = latest.tag
                versionStatus = "最新发布：" + latest.tag
            }
            runHermes(target)
        }
    }

    fun runBase() {
        if (installing) {
            return
        }
        installing = true
        progress = 0
        scope.launch {
            val ok =
                withContext(Dispatchers.IO) {
                    RuntimeInstaller.installBase(context)
                }
            val err = RuntimeInstaller.error
            withContext(Dispatchers.IO) { LocalBackend.refreshState(context) }
            state = LocalBackend.state
            installing = false
            if (ok) {
                message = "基础环境安装完成"
                installedVer = ""
                runLatest()
            } else {
                message =
                    when {
                        err == "已取消" -> "已取消，临时文件已清理"
                        err != null -> "基础环境安装失败：" + err
                        else -> "基础环境安装失败"
                    }
            }
        }
    }

    LaunchedEffect(Unit) {
        while (true) {
            logText = withContext(Dispatchers.IO) { LocalBackend.readLog(context) }
            delay(1000)
        }
    }

    LaunchedEffect(Unit) {
        soulText = withContext(Dispatchers.IO) { SystemPrompt.read(context) }
        workDirText = LocalBackend.workDir(context)
        installedVer = withContext(Dispatchers.IO) { HermesUpdater.installedVersion(context) }
        withContext(Dispatchers.IO) { LocalBackend.refreshState(context) }
        state = LocalBackend.state
        val who = withContext(Dispatchers.IO) { LocalBackend.runSuString(context, "id") }
        rootStatus = if (who.contains("uid=0")) "granted" else "denied"
    }

    LaunchedEffect(installing) {
        while (installing) {
            progress = RuntimeInstaller.progress
            dlDownloaded = RuntimeInstaller.downloadedBytes
            dlTotal = RuntimeInstaller.totalBytes
            dlSpeed = RuntimeInstaller.speedBytesPerSec
            dlStatus = RuntimeInstaller.status
            delay(400)
        }
    }

    HermesScaffold(
        title = { Text("本地后端") },
        navigationIcon = NavIcon.Back(onBack),
        drawerGesturesEnabled = false,
    ) {
        Column(
            modifier =
                Modifier
                    .fillMaxSize()
                    .verticalScroll(rememberScrollState())
                    .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            SectionCard {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text("后端状态", style = MaterialTheme.typography.titleMedium)
                    StatusBadge(text = stateLabel(state), color = stateColor(state))
                }
                Text(
                    text = "网站地址（Server URL）：" + localUrl,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Text(
                    text = "Session Token：" + localToken,
                    style = MaterialTheme.typography.bodySmall,
                    fontFamily = FontFamily.Monospace,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    ExpressiveTextButton(
                        onClick = {
                            scope.launch {
                                clipboard.setClipEntry(
                                    ClipEntry(ClipData.newPlainText(null, localUrl)),
                                )
                                message = "已复制网站地址：" + localUrl
                            }
                        },
                    ) { Text("复制地址") }
                    ExpressiveTextButton(
                        onClick = {
                            scope.launch {
                                clipboard.setClipEntry(
                                    ClipEntry(ClipData.newPlainText(null, localToken)),
                                )
                                message = "已复制 Session Token"
                            }
                        },
                    ) { Text("复制 Token") }
                    ExpressiveTextButton(
                        onClick = {
                            AuthManager.setBaseUrl(localUrl)
                            AuthManager.setToken(localToken)
                            message = "已写入本地连接（Server URL + Token），回首页即可进入聊天"
                        },
                    ) { Text("设为当前连接") }
                }
                if (rootStatus == "denied") {
                    Text(
                        text = "未获得 Root 权限：后端要 root 才能启动。请允许本 App 的超级用户申请",
                        style = MaterialTheme.typography.bodySmall,
                        color = LocalHermesStatusColors.current.error,
                    )
                } else if (rootStatus == "granted") {
                    Text(
                        text = "Root：已授权",
                        style = MaterialTheme.typography.bodySmall,
                        color = LocalHermesStatusColors.current.success,
                    )
                }
                if (message.isNotBlank()) {
                    Text(
                        text = message,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    ExpressiveButton(
                        onClick = {
                            scope.launch {
                                busy = true
                                withContext(Dispatchers.IO) {
                                    LocalBackend.refreshState(context)
                                }
                                state = LocalBackend.state
                                busy = false
                            }
                        },
                        enabled = !busy && !installing && !updating,
                    ) { Text("刷新") }
                    ExpressiveButton(
                        onClick = {
                            scope.launch {
                                busy = true
                                if (rootStatus != "granted") {
                                    val who =
                                        withContext(Dispatchers.IO) {
                                            LocalBackend.runSuString(context, "id")
                                        }
                                    if (who.contains("uid=0")) {
                                        rootStatus = "granted"
                                    } else {
                                        rootStatus = "denied"
                                        message =
                                            "未获得 Root 权限：请在 KernelSU 弹窗里允许本 App 的超级用户申请"
                                        busy = false
                                        return@launch
                                    }
                                }
                                message = "正在启动（最多重试 5 次）…"
                                withContext(Dispatchers.IO) {
                                    val code = LocalBackend.start(context)
                                    state = LocalBackend.state
                                    message =
                                        when (code) {
                                            0 -> "后端已启动"
                                            -2 -> "还没安装好运行环境，先在上面安装"
                                            -3 -> "后端启动失败（试了 5 次都没就绪），看日志"
                                            else -> "启动失败（rc=" + code + "），看最下面的日志"
                                        }
                                }
                                state = LocalBackend.state
                                busy = false
                            }
                        },
                        enabled = !busy && !installing && !updating && state != LocalBackend.State.RUNNING,
                    ) { Text("启动") }
                    ExpressiveOutlinedButton(
                        onClick = {
                            scope.launch {
                                busy = true
                                withContext(Dispatchers.IO) {
                                    val code = LocalBackend.stop(context)
                                    state = LocalBackend.state
                                    message = if (code == 0) "后端已停止" else "停止失败（rc=" + code + "）"
                                }
                                state = LocalBackend.state
                                busy = false
                            }
                        },
                        enabled = !busy && !installing && !updating && state == LocalBackend.State.RUNNING,
                    ) { Text("停止") }
                }
            }

            SectionCard {
                Text("运行环境（基础层）", style = MaterialTheme.typography.titleMedium)
                Text(
                    text =
                        "Alpine + Python 3.14 + git/curl/uv（独立小包，与 Hermes 版本分开）",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                if (installing && !updating) {
                    ExpressiveLinearProgressIndicator(
                        progress = { progress / 100f },
                        modifier = Modifier.fillMaxWidth(),
                    )
                    val baseBytes =
                        if (dlTotal > 0) {
                            " · " + formatMb(dlDownloaded) + " / " + formatMb(dlTotal) +
                                if (dlSpeed > 0) " · " + formatMb(dlSpeed) + "/s" else ""
                        } else {
                            ""
                        }
                    Text(
                        text = progress.toString() + "%" + baseBytes,
                        style = MaterialTheme.typography.bodySmall,
                        fontWeight = FontWeight.SemiBold,
                    )
                    if (dlStatus.isNotBlank()) {
                        Text(
                            text = dlStatus,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    ExpressiveOutlinedButton(onClick = { RuntimeInstaller.cancel() }) { Text("取消") }
                } else {
                    Text(
                        text =
                            when {
                                baseReady && runtimeReady -> {
                                    "基础环境已安装，Hermes 已安装"
                                }

                                baseReady -> {
                                    "基础环境已安装；Hermes 未安装（去下面选版本安装）"
                                }

                                installError.isNotBlank() -> {
                                    "上次失败：" + installError
                                }

                                hasBaseBackup -> {
                                    "检测到基础层备份，可直接安装（免下载）"
                                }

                                else -> {
                                    "首次使用需下载基础环境（约 100 MB）"
                                }
                            },
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                        ExpressiveButton(
                            onClick = { runBase() },
                            enabled = !installing && !updating,
                        ) {
                            Text(
                                if (baseReady) {
                                    "重新安装基础环境"
                                } else if (hasBaseBackup) {
                                    "从备份安装"
                                } else {
                                    "安装运行环境"
                                },
                            )
                        }
                        if (hasBaseBackup || installError.isNotBlank()) {
                            ExpressiveTextButton(
                                onClick = {
                                    scope.launch {
                                        withContext(Dispatchers.IO) {
                                            RuntimeInstaller.deleteBackups(context)
                                        }
                                        message = "已删除基础层与源码备份"
                                    }
                                },
                            ) { Text("删除备份") }
                        }
                    }
                }
                SourcePicker(
                    title = "下载源",
                    names = RuntimeInstaller.downloadSourceNames,
                    selected = dlSourcePref,
                    onSelect = { index ->
                        RuntimeInstaller.setDownloadSource(context, index)
                        dlSourcePref = index
                        message = "下载源：" + RuntimeInstaller.downloadSourceNames[index]
                    },
                )
                if (LocalBackend.isBaseInstalled(context)) {
                    Text(
                        text = "基础层版本：Python 3.14" + if (baseReady) " · 已安装" else "",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                if (hasBaseBackup) {
                    Text(
                        text = "基础层备份：" + RuntimeInstaller.baseBackup(context).absolutePath,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }

            SectionCard {
                Text("Hermes 版本", style = MaterialTheme.typography.titleMedium)
                Text(
                    text = "独立下载官方源码（官方 GitHub / 镜像可选）+ uv sync 依赖；不动基础层",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Text(
                    text = "当前版本：" + installedVer.ifBlank { "未安装 Hermes" },
                    style = MaterialTheme.typography.bodyMedium,
                    fontWeight = FontWeight.SemiBold,
                )
                if (versionStatus.isNotBlank()) {
                    Text(
                        text = versionStatus,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                if (updating) {
                    ExpressiveLinearProgressIndicator(
                        progress = { progress / 100f },
                        modifier = Modifier.fillMaxWidth(),
                    )
                    val dlBytes =
                        if (dlTotal > 0) {
                            " · " + formatMb(dlDownloaded) + " / " + formatMb(dlTotal) +
                                if (dlSpeed > 0) " · " + formatMb(dlSpeed) + "/s" else ""
                        } else {
                            ""
                        }
                    Text(
                        text = progress.toString() + "%" + dlBytes,
                        style = MaterialTheme.typography.bodySmall,
                        fontWeight = FontWeight.SemiBold,
                    )
                    Text(
                        text = dlStatus.ifBlank { "准备中…" },
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    ExpressiveTextButton(
                        onClick = {
                            if (!checkingVersion) {
                                checkingVersion = true
                                versionStatus = "正在检查更新…"
                                scope.launch {
                                    val latest =
                                        withContext(Dispatchers.IO) {
                                            HermesUpdater.fetchLatest()
                                        }
                                    checkingVersion = false
                                    latestTag = latest.tag
                                    versionStatus =
                                        when {
                                            latest.error.isNotBlank() -> {
                                                "检查失败：" + latest.error
                                            }

                                            latest.tag.isBlank() -> {
                                                "没有找到可用版本"
                                            }

                                            installedVer.isBlank() -> {
                                                "最新发布：" + latest.tag + "（未安装 Hermes）"
                                            }

                                            latest.tag == "v" + installedVer -> {
                                                "已是最新版本 " + latest.tag
                                            }

                                            else -> {
                                                "发现新版本 " + latest.tag + "（当前 " + installedVer + "）"
                                            }
                                        }
                                }
                            }
                        },
                        enabled = !checkingVersion,
                    ) { Text(if (checkingVersion) "检查中…" else "检查更新") }
                    ExpressiveTextButton(
                        onClick = { runLatest() },
                        enabled = !updating && !installing,
                    ) { Text(if (updating) "安装中…" else "安装 / 更新到最新版") }
                    ExpressiveTextButton(
                        onClick = {
                            if (!updating && !installing) {
                                showVersions = true
                                if (versions.isEmpty()) {
                                    loadingVersions = true
                                    scope.launch {
                                        val list =
                                            withContext(Dispatchers.IO) {
                                                HermesUpdater.fetchVersions()
                                            }
                                        versions = list
                                        loadingVersions = false
                                    }
                                }
                            }
                        },
                        enabled = !updating && !installing,
                    ) { Text("选择版本") }
                }
                SourcePicker(
                    title = "PyPI 依赖源",
                    names = RuntimeInstaller.pypiSourceNames,
                    selected = pypiPref,
                    onSelect = { index ->
                        RuntimeInstaller.setPypiSource(context, index)
                        pypiPref = index
                        message = "PyPI 源：" + RuntimeInstaller.pypiSourceNames[index]
                    },
                )
            }

            SectionCard {
                Text("默认工作目录", style = MaterialTheme.typography.titleMedium)
                Text(
                    text = "终端/文件工具默认在这里打开；其它路径也能访问（root 权限全开）。重启后端生效",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                OutlinedTextField(
                    value = workDirText,
                    onValueChange = { workDirText = it },
                    label = { Text("工作目录路径") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    ExpressiveTextButton(
                        onClick = {
                            LocalBackend.setWorkDir(context, workDirText)
                            workDirText = LocalBackend.workDir(context)
                            message = "默认工作目录已设为 " + workDirText + "（重启后端生效）"
                        },
                    ) { Text("保存") }
                    ExpressiveTextButton(
                        onClick = {
                            LocalBackend.setWorkDir(context, LocalBackend.DEFAULT_WORK_DIR)
                            workDirText = LocalBackend.workDir(context)
                            message = "已恢复默认工作目录"
                        },
                    ) { Text("恢复默认") }
                }
            }

            SectionCard {
                Text("全局系统提示词（SOUL.md）", style = MaterialTheme.typography.titleMedium)
                Text(
                    text = "/root/.hermes/SOUL.md · 注入所有新会话开头；改完要新开会话才生效",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Text(
                    text = soulText.ifBlank { "（空）" },
                    style = MaterialTheme.typography.bodySmall,
                    fontFamily = FontFamily.Monospace,
                    maxLines = 8,
                    overflow = TextOverflow.Ellipsis,
                )
                Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    ExpressiveTextButton(
                        onClick = {
                            soulEditing = soulText
                            soulStatus = ""
                            soulDialog = true
                        },
                    ) { Text("编辑 SOUL.md") }
                    ExpressiveTextButton(
                        onClick = {
                            scope.launch {
                                soulText = withContext(Dispatchers.IO) { SystemPrompt.read(context) }
                            }
                        },
                    ) { Text("刷新") }
                }
                if (soulStatus.isNotBlank()) {
                    Text(
                        text = soulStatus,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }

            ProvidersCard(onMessage = { message = it })

            SectionCard {
                Text("诊断与日志", style = MaterialTheme.typography.titleMedium)
                Text(
                    text = "安装、启动、root 命令的输出都记在这里",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    ExpressiveTextButton(
                        onClick = {
                            scope.launch {
                                busy = true
                                withContext(Dispatchers.IO) {
                                    val who = LocalBackend.runSuString(context, "id")
                                    val rootOk = who.contains("uid=0")
                                    rootStatus = if (rootOk) "granted" else "denied"
                                    message =
                                        if (rootOk) {
                                            "Root 已授权"
                                        } else {
                                            "Root 不可用：" + who.take(120)
                                        }
                                    logText = LocalBackend.readLog(context)
                                }
                                busy = false
                            }
                        },
                        enabled = !busy,
                    ) { Text("检查 Root") }
                    ExpressiveTextButton(
                        onClick = {
                            scope.launch {
                                logText =
                                    withContext(Dispatchers.IO) {
                                        LocalBackend.readLog(context)
                                    }
                            }
                        },
                    ) { Text("刷新日志") }
                    ExpressiveTextButton(
                        onClick = {
                            LocalBackend.clearLog(context)
                            logText = ""
                        },
                    ) { Text("清空日志") }
                }
                if (logText.isBlank()) {
                    Text(
                        text = "暂无日志",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                } else {
                    Text(
                        text = logText,
                        style = MaterialTheme.typography.bodySmall,
                        fontFamily = FontFamily.Monospace,
                    )
                }
            }
        }
    }

    if (soulDialog) {
        AlertDialog(
            onDismissRequest = { soulDialog = false },
            title = { Text("编辑全局系统提示词（SOUL.md）") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(
                        value = soulEditing,
                        onValueChange = { soulEditing = it },
                        label = { Text("SOUL.md 内容") },
                        modifier = Modifier.fillMaxWidth().heightIn(min = 180.dp, max = 360.dp),
                    )
                    Text(
                        text = "保存后新开一个会话才生效",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            },
            confirmButton = {
                ExpressiveButton(
                    onClick = {
                        scope.launch {
                            val ok =
                                withContext(Dispatchers.IO) {
                                    SystemPrompt.write(context, soulEditing)
                                }
                            if (ok) {
                                soulText = soulEditing
                                soulDialog = false
                                soulStatus = "已保存 SOUL.md（新开会话生效）"
                                message = "系统提示词已保存，新开会话生效"
                            } else {
                                soulStatus = "保存失败，看日志"
                            }
                        }
                    },
                ) { Text("保存") }
            },
            dismissButton = {
                ExpressiveTextButton(onClick = { soulDialog = false }) { Text("取消") }
            },
        )
    }

    if (showVersions) {
        AlertDialog(
            onDismissRequest = { showVersions = false },
            title = { Text("选择 Hermes 版本") },
            text = {
                if (loadingVersions) {
                    Text("正在获取版本列表…")
                } else if (versions.isEmpty()) {
                    Text("没有拿到版本列表（需联网）")
                } else {
                    LazyColumn(modifier = Modifier.heightIn(max = 360.dp)) {
                        items(versions) { item ->
                            Text(
                                text = item,
                                style = MaterialTheme.typography.bodyMedium,
                                modifier =
                                    Modifier
                                        .fillMaxWidth()
                                        .padding(vertical = 8.dp)
                                        .clickable {
                                            showVersions = false
                                            runHermes(item)
                                        },
                            )
                        }
                    }
                }
            },
            confirmButton = {
                ExpressiveTextButton(onClick = { showVersions = false }) { Text("取消") }
            },
        )
    }
}

@Composable
private fun SourcePicker(
    title: String,
    names: List<String>,
    selected: Int,
    onSelect: (Int) -> Unit,
) {
    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
        Text(
            text = title + "：" + names.getOrElse(selected) { "" } + "（选中打 ✓）",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Row(
            modifier = Modifier.horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            names.forEachIndexed { index, name ->
                ExpressiveTextButton(onClick = { onSelect(index) }) {
                    Text(if (index == selected) name + " ✓" else name)
                }
            }
        }
    }
}

@Composable
internal fun StatusBadge(
    text: String,
    color: Color,
) {
    Surface(
        shape = RoundedCornerShape(50),
        color = color.copy(alpha = 0.14f),
        contentColor = color,
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(modifier = Modifier.size(8.dp).background(color, CircleShape))
            Text(text = text, style = MaterialTheme.typography.labelMedium)
        }
    }
}

private fun stateLabel(state: LocalBackend.State): String =
    when (state) {
        LocalBackend.State.NOT_INSTALLED -> "未安装运行时"
        LocalBackend.State.STOPPED -> "已停止"
        LocalBackend.State.STARTING -> "启动中…"
        LocalBackend.State.RUNNING -> "运行中"
        LocalBackend.State.ERROR -> "出错"
    }

@Composable
private fun stateColor(state: LocalBackend.State): Color {
    val status = LocalHermesStatusColors.current
    return when (state) {
        LocalBackend.State.RUNNING -> status.success
        LocalBackend.State.ERROR -> status.error
        LocalBackend.State.STARTING -> status.warning
        else -> status.neutral
    }
}

private fun formatMb(bytes: Long): String {
    val mb = bytes / (1024.0 * 1024.0)
    return "%.1f".format(mb) + " MB"
}
