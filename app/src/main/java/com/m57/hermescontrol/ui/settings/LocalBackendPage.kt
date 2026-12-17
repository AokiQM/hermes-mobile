package com.m57.hermescontrol.ui.settings

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import com.m57.hermescontrol.backend.ConfigAssistant
import com.m57.hermescontrol.backend.LocalBackend
import com.m57.hermescontrol.backend.Provider
import com.m57.hermescontrol.backend.RuntimeInstaller
import com.m57.hermescontrol.theme.LocalHermesStatusColors
import com.m57.hermescontrol.ui.common.HermesScaffold
import com.m57.hermescontrol.ui.common.NavIcon
import kotlinx.coroutines.Dispatchers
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
    var installing by remember { mutableStateOf(false) }
    var editName by remember { mutableStateOf("") }
    var editBase by remember { mutableStateOf("") }
    var editKey by remember { mutableStateOf("") }
    var editModel by remember { mutableStateOf("") }
    var updateVersion by remember { mutableStateOf("") }

    HermesScaffold(
        title = { Text("本地后端") },
        navigationIcon = NavIcon.Back(onBack),
        drawerGesturesEnabled = false,
    ) {
        Column(
            modifier = Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            SectionCard {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Text("后端状态", style = MaterialTheme.typography.titleMedium)
                    Text(
                        text = stateLabel(state),
                        color = stateColor(state),
                        style = MaterialTheme.typography.titleMedium,
                    )
                }
                Text(
                    text = message,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button(
                        onClick = {
                            scope.launch {
                                withContext(Dispatchers.IO) {
                                    LocalBackend.refreshState(context)
                                }
                                state = LocalBackend.state
                            }
                        },
                    ) { Text("刷新") }
                    Button(
                        onClick = {
                            scope.launch {
                                withContext(Dispatchers.IO) {
                                    val code = LocalBackend.start(context)
                                    state = LocalBackend.state
                                    message = "start rc=$code"
                                }
                            }
                        },
                    ) { Text("启动") }
                    OutlinedButton(
                        onClick = {
                            scope.launch {
                                withContext(Dispatchers.IO) {
                                    val code = LocalBackend.stop(context)
                                    state = LocalBackend.state
                                    message = "stop rc=$code"
                                }
                            }
                        },
                    ) { Text("停止") }
                }
            }

            SectionCard {
                Text("运行时", style = MaterialTheme.typography.titleMedium)
                Text(
                    text = if (installing) {
                        "下载中 " + RuntimeInstaller.progress + "%"
                    } else {
                        "进度 " + RuntimeInstaller.progress + "%"
                    },
                    style = MaterialTheme.typography.bodySmall,
                )
                Button(
                    onClick = {
                        if (!installing) {
                            installing = true
                            scope.launch {
                                withContext(Dispatchers.IO) {
                                    val ok = RuntimeInstaller.install(context)
                                    message = "runtime installed=$ok err=" + RuntimeInstaller.error
                                    LocalBackend.refreshState(context)
                                }
                                state = LocalBackend.state
                                installing = false
                            }
                        }
                    },
                ) { Text(if (installing) "安装中..." else "下载并安装运行时") }
            }

            SectionCard {
                Text("模型与供应商", style = MaterialTheme.typography.titleMedium)
                providers.forEach { provider ->
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                    ) {
                        Text(
                            text =
                                provider.name + " [" + provider.model + "]" +
                                    if (provider.id == activeId) " *" else "",
                        )
                        Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                            OutlinedButton(
                                onClick = {
                                    ConfigAssistant.setActive(context, provider.id)
                                    activeId = provider.id
                                    ConfigAssistant.applyActive(context)
                                    message = "active=" + provider.name
                                },
                            ) { Text("设为当前") }
                            OutlinedButton(
                                onClick = {
                                    scope.launch {
                                        val ok =
                                            withContext(Dispatchers.IO) {
                                                ConfigAssistant.testConnection(provider)
                                            }
                                        message = provider.name + " test=" + ok
                                    }
                                },
                            ) { Text("测试") }
                            OutlinedButton(
                                onClick = {
                                    val next = providers.filter { it.id != provider.id }.toMutableList()
                                    providers = next
                                    ConfigAssistant.saveProviders(context, next)
                                    message = "deleted " + provider.name
                                },
                            ) { Text("删除") }
                        }
                    }
                }

                OutlinedTextField(
                    value = editName,
                    onValueChange = { editName = it },
                    label = { Text("名称") },
                    modifier = Modifier.fillMaxWidth(),
                )
                OutlinedTextField(
                    value = editBase,
                    onValueChange = { editBase = it },
                    label = { Text("Base URL") },
                    modifier = Modifier.fillMaxWidth(),
                )
                OutlinedTextField(
                    value = editKey,
                    onValueChange = { editKey = it },
                    label = { Text("API Key") },
                    modifier = Modifier.fillMaxWidth(),
                )
                OutlinedTextField(
                    value = editModel,
                    onValueChange = { editModel = it },
                    label = { Text("模型") },
                    modifier = Modifier.fillMaxWidth(),
                )
                Button(
                    onClick = {
                        if (editName.isNotBlank() && editBase.isNotBlank()) {
                            val provider =
                                Provider(
                                    id = "p" + System.currentTimeMillis(),
                                    name = editName,
                                    baseUrl = editBase,
                                    apiKey = editKey,
                                    model = editModel,
                                )
                            val next = providers.toMutableList()
                            next.add(provider)
                            providers = next
                            ConfigAssistant.saveProviders(context, next)
                            editName = ""
                            editBase = ""
                            editKey = ""
                            editModel = ""
                            message = "saved provider"
                        }
                    },
                ) { Text("保存供应商") }
            }

            SectionCard {
                Text("Hermes 版本更新", style = MaterialTheme.typography.titleMedium)
                OutlinedTextField(
                    value = updateVersion,
                    onValueChange = { updateVersion = it },
                    label = { Text("版本/tag（留空 = main）") },
                    modifier = Modifier.fillMaxWidth(),
                )
                Button(
                    onClick = {
                        scope.launch {
                            withContext(Dispatchers.IO) {
                                LocalBackend.ensureScripts(context)
                                val script = LocalBackend.scriptFile(context, "update.sh")
                                val out =
                                    LocalBackend.runSuString(
                                        "sh '" + script.absolutePath + "' '" + updateVersion + "'",
                                    )
                                message = out.takeLast(200)
                            }
                        }
                    },
                ) { Text("更新 Hermes") }
            }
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
