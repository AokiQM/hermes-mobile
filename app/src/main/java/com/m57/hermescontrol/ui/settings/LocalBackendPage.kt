package com.m57.hermescontrol.ui.settings

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.HorizontalDivider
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
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.m57.hermescontrol.backend.ConfigAssistant
import com.m57.hermescontrol.backend.LocalBackend
import com.m57.hermescontrol.backend.Provider
import com.m57.hermescontrol.backend.RuntimeInstaller
import com.m57.hermescontrol.theme.LocalHermesStatusColors
import com.m57.hermescontrol.ui.common.ExpressiveButton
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
    var state by remember { mutableStateOf(LocalBackend.state) }
    var providers by remember { mutableStateOf(ConfigAssistant.loadProviders(context)) }
    var activeId by remember { mutableStateOf(ConfigAssistant.activeId(context)) }
    var message by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    var installing by remember { mutableStateOf(false) }
    var testingId by remember { mutableStateOf("") }
    var editName by remember { mutableStateOf("") }
    var editBase by remember { mutableStateOf("") }
    var editKey by remember { mutableStateOf("") }
    var editModel by remember { mutableStateOf("") }
    var updateVersion by remember { mutableStateOf("") }
    var logText by remember { mutableStateOf("") }
    var progress by remember { mutableStateOf(0) }
    val status = LocalHermesStatusColors.current

    LaunchedEffect(state, message) {
        logText = withContext(Dispatchers.IO) { LocalBackend.readLog(context) }
    }

    LaunchedEffect(installing) {
        while (installing) {
            progress = RuntimeInstaller.progress
            delay(500)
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
                    text = "地址 " + LocalBackend.BASE_URL,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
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
                        enabled = !busy,
                    ) { Text("刷新") }
                    ExpressiveButton(
                        onClick = {
                            scope.launch {
                                busy = true
                                message = "正在启动…"
                                withContext(Dispatchers.IO) {
                                    val code = LocalBackend.start(context)
                                    state = LocalBackend.state
                                    message =
                                        when (code) {
                                            0 -> "后端已启动"
                                            -2 -> "还没安装运行时，先点下面的「下载并安装运行时」"
                                            else -> "启动失败（rc=" + code + "），看最下面的日志"
                                        }
                                }
                                state = LocalBackend.state
                                busy = false
                            }
                        },
                        enabled = !busy && state != LocalBackend.State.RUNNING,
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
                        enabled = !busy && state == LocalBackend.State.RUNNING,
                    ) { Text("停止") }
                }
            }

            SectionCard {
                Text("运行时", style = MaterialTheme.typography.titleMedium)
                Text(
                    text =
                        if (installing) {
                            "下载中 " + progress + "%"
                        } else {
                            "首次使用需要下载运行时（含 Python 与 Hermes）"
                        },
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                ExpressiveButton(
                    onClick = {
                        if (!installing) {
                            installing = true
                            progress = 0
                            scope.launch {
                                withContext(Dispatchers.IO) {
                                    val ok = RuntimeInstaller.install(context)
                                    val err = RuntimeInstaller.error
                                    message = if (ok) "运行时安装完成" else "安装失败：" + err
                                    LocalBackend.refreshState(context)
                                }
                                state = LocalBackend.state
                                installing = false
                            }
                        }
                    },
                    enabled = !installing,
                ) { Text(if (installing) "安装中…" else "下载并安装运行时") }
            }

            SectionCard {
                Text("模型与供应商", style = MaterialTheme.typography.titleMedium)
                if (providers.isEmpty()) {
                    Text(
                        text = "还没有供应商，在下面填写一个中转站或官方 API 即可。",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                providers.forEach { provider ->
                    val isActive = provider.id == activeId
                    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                        Row(
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(
                                text = provider.name,
                                style = MaterialTheme.typography.titleSmall,
                                fontWeight = FontWeight.SemiBold,
                            )
                            if (isActive) StatusBadge(text = "当前", color = status.success)
                        }
                        Text(
                            text = provider.baseUrl + " · " + provider.model,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                            if (!isActive) {
                                ExpressiveTextButton(
                                    onClick = {
                                        ConfigAssistant.setActive(context, provider.id)
                                        activeId = provider.id
                                        ConfigAssistant.applyActive(context)
                                        message = "当前供应商：" + provider.name
                                    },
                                ) { Text("设为当前") }
                            }
                            ExpressiveTextButton(
                                onClick = {
                                    if (testingId.isEmpty()) {
                                        testingId = provider.id
                                        scope.launch {
                                            val ok =
                                                withContext(Dispatchers.IO) {
                                                    ConfigAssistant.testConnection(provider)
                                                }
                                            val tip = if (ok) " 连通性正常" else " 连接失败，检查 BaseURL / Key"
                                            message = provider.name + tip
                                            testingId = ""
                                        }
                                    }
                                },
                                enabled = testingId.isEmpty(),
                            ) { Text(if (testingId == provider.id) "测试中…" else "测试") }
                            ExpressiveTextButton(
                                onClick = {
                                    val next = providers.filter { it.id != provider.id }.toMutableList()
                                    providers = next
                                    ConfigAssistant.saveProviders(context, next)
                                    if (activeId == provider.id) {
                                        activeId = null
                                    }
                                    message = "已删除 " + provider.name
                                },
                            ) { Text("删除") }
                        }
                    }
                    HorizontalDivider()
                }

                OutlinedTextField(
                    value = editName,
                    onValueChange = { editName = it },
                    label = { Text("名称") },
                    placeholder = { Text("例如：官方 / 某中转站") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                OutlinedTextField(
                    value = editBase,
                    onValueChange = { editBase = it },
                    label = { Text("Base URL") },
                    placeholder = { Text("https://api.example.com/v1") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                OutlinedTextField(
                    value = editKey,
                    onValueChange = { editKey = it },
                    label = { Text("API Key") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                OutlinedTextField(
                    value = editModel,
                    onValueChange = { editModel = it },
                    label = { Text("模型") },
                    placeholder = { Text("例如：gpt-4o-mini") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                ExpressiveButton(
                    onClick = {
                        if (editName.isNotBlank() && editBase.isNotBlank()) {
                            val provider =
                                Provider(
                                    id = "p" + System.currentTimeMillis(),
                                    name = editName.trim(),
                                    baseUrl = editBase.trim(),
                                    apiKey = editKey.trim(),
                                    model = editModel.trim(),
                                )
                            val next = providers.toMutableList()
                            next.add(provider)
                            providers = next
                            ConfigAssistant.saveProviders(context, next)
                            if (activeId == null) {
                                activeId = provider.id
                                ConfigAssistant.setActive(context, provider.id)
                                ConfigAssistant.applyActive(context)
                            }
                            editName = ""
                            editBase = ""
                            editKey = ""
                            editModel = ""
                            message = "已保存供应商 " + provider.name
                        } else {
                            message = "名称和 Base URL 不能为空"
                        }
                    },
                ) { Text("保存供应商") }
            }

            SectionCard {
                Text("Hermes 版本更新", style = MaterialTheme.typography.titleMedium)
                Text(
                    text = "留空 = main 分支最新；填 tag 或分支名可锁定版本",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                OutlinedTextField(
                    value = updateVersion,
                    onValueChange = { updateVersion = it },
                    label = { Text("版本 / tag") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                ExpressiveButton(
                    onClick = {
                        scope.launch {
                            withContext(Dispatchers.IO) {
                                LocalBackend.ensureScripts(context)
                                val script = LocalBackend.scriptFile(context, "update.sh")
                                val out =
                                    LocalBackend.runSuString(
                                        context,
                                        "sh '" + script.absolutePath + "' '" + updateVersion.trim() + "'",
                                    )
                                message = out.takeLast(200)
                            }
                        }
                    },
                ) { Text("更新 Hermes") }
            }

            SectionCard {
                Text("诊断与日志", style = MaterialTheme.typography.titleMedium)
                Text(
                    text = "启动脚本、root 命令的输出都记在这里",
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
                                    message =
                                        if (who.contains("uid=0")) {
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
}

@Composable
private fun StatusBadge(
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

    LaunchedEffect(state, message) {
        logText = withContext(Dispatchers.IO) { LocalBackend.readLog(context) }
    }

    LaunchedEffect(installing) {
        while (installing) {
            progress = RuntimeInstaller.progress
            delay(500)
        }
    }
    return when (state) {
        LocalBackend.State.RUNNING -> status.success
        LocalBackend.State.ERROR -> status.error
        LocalBackend.State.STARTING -> status.warning
        else -> status.neutral
    }
}
