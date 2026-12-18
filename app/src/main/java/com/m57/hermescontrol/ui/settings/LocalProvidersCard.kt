package com.m57.hermescontrol.ui.settings

import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.m57.hermescontrol.applock.AlertDialog
import com.m57.hermescontrol.backend.ConfigAssistant
import com.m57.hermescontrol.backend.Provider
import com.m57.hermescontrol.backend.TestResult
import com.m57.hermescontrol.theme.LocalHermesStatusColors
import com.m57.hermescontrol.ui.common.ExpressiveButton
import com.m57.hermescontrol.ui.common.ExpressiveOutlinedButton
import com.m57.hermescontrol.ui.common.ExpressiveTextButton
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private data class ProviderPreset(
    val name: String,
    val baseUrl: String,
)

private val PROVIDER_PRESETS =
    listOf(
        ProviderPreset("OpenAI", "https://api.openai.com/v1"),
        ProviderPreset("DeepSeek", "https://api.deepseek.com/v1"),
        ProviderPreset("OpenRouter", "https://openrouter.ai/api/v1"),
        ProviderPreset("硅基流动", "https://api.siliconflow.cn/v1"),
        ProviderPreset("阿里百炼", "https://dashscope.aliyuncs.com/compatible-mode/v1"),
        ProviderPreset("智谱 GLM", "https://open.bigmodel.cn/api/paas/v4"),
        ProviderPreset("Kimi", "https://api.moonshot.cn/v1"),
        ProviderPreset("百度千帆", "https://qianfan.baidubce.com/v2"),
        ProviderPreset("火山方舟", "https://ark.cn-beijing.volces.com/api/v3"),
        ProviderPreset("xAI Grok", "https://api.x.ai/v1"),
        ProviderPreset("Gemini", "https://generativelanguage.googleapis.com/v1beta/openai"),
        ProviderPreset("腾讯混元", "https://api.hunyuan.cloud.tencent.com/v1"),
        ProviderPreset("自定义", ""),
    )

private fun maskKey(key: String): String {
    val trimmed = key.trim()
    if (trimmed.isEmpty()) {
        return "未填写"
    }
    if (trimmed.length <= 8) {
        return "****"
    }
    return trimmed.take(4) + "****" + trimmed.takeLast(4)
}

@Composable
internal fun ProvidersCard(onMessage: (String) -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val status = LocalHermesStatusColors.current
    var providers by remember { mutableStateOf(ConfigAssistant.loadProviders(context)) }
    var activeId by remember { mutableStateOf(ConfigAssistant.activeId(context)) }
    var testingId by remember { mutableStateOf("") }
    var testResults by remember { mutableStateOf<Map<String, TestResult>>(emptyMap()) }
    var dialogOpen by remember { mutableStateOf(false) }
    var editingId by remember { mutableStateOf<String?>(null) }
    var formName by remember { mutableStateOf("") }
    var formBase by remember { mutableStateOf("") }
    var formKey by remember { mutableStateOf("") }
    var formModel by remember { mutableStateOf("") }
    var showKey by remember { mutableStateOf(false) }
    var fetching by remember { mutableStateOf(false) }
    var fetchStatus by remember { mutableStateOf("") }
    var dialogTesting by remember { mutableStateOf(false) }
    var dialogTest by remember { mutableStateOf<TestResult?>(null) }
    var modelOptions by remember { mutableStateOf(listOf<String>()) }
    var modelQuery by remember { mutableStateOf("") }
    val active = providers.firstOrNull { it.id == activeId } ?: providers.firstOrNull()

    fun openEditor(provider: Provider?) {
        editingId = provider?.id
        formName = provider?.name ?: ""
        formBase = provider?.baseUrl ?: ""
        formKey = provider?.apiKey ?: ""
        formModel = provider?.model ?: ""
        fetchStatus = ""
        showKey = false
        dialogTest = null
        modelOptions = emptyList()
        modelQuery = ""
        dialogOpen = true
    }

    SectionCard {
        Text("模型与供应商", style = MaterialTheme.typography.titleMedium)
        if (active != null) {
            Text(
                text = "当前生效：" + active.name + " · " + active.model.ifBlank { "未填模型" },
                style = MaterialTheme.typography.bodyMedium,
                fontWeight = FontWeight.SemiBold,
            )
            Text(
                text = "切换后重启后端才会生效",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        } else {
            Text(
                text = "还没有配置供应商，点下面「添加供应商」选一个厂商填 API Key 就行。",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }

        providers.forEach { provider ->
            val isActive = provider.id == active?.id
            val result = testResults[provider.id]
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Row(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = provider.name.ifBlank { "未命名" },
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.SemiBold,
                    )
                    if (isActive) {
                        StatusBadge(text = "当前", color = status.success)
                    }
                }
                Text(
                    text = "模型 " + provider.model.ifBlank { "未填" },
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    text = provider.baseUrl + " · Key " + maskKey(provider.apiKey),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    if (!isActive) {
                        ExpressiveOutlinedButton(
                            onClick = {
                                ConfigAssistant.setActive(context, provider.id)
                                ConfigAssistant.applyActive(context)
                                activeId = provider.id
                                onMessage("当前供应商：" + provider.name + "（重启后端后生效）")
                            },
                        ) { Text("设为当前") }
                    }
                    ExpressiveTextButton(
                        onClick = {
                            if (testingId.isEmpty()) {
                                testingId = provider.id
                                testResults = testResults - provider.id
                                scope.launch {
                                    val r =
                                        withContext(Dispatchers.IO) {
                                            ConfigAssistant.testConnection(provider)
                                        }
                                    testResults = testResults + (provider.id to r)
                                    testingId = ""
                                }
                            }
                        },
                        enabled = testingId.isEmpty(),
                    ) { Text(if (testingId == provider.id) "测试中…" else "测试") }
                    ExpressiveTextButton(onClick = { openEditor(provider) }) { Text("编辑") }
                    ExpressiveTextButton(
                        onClick = {
                            val next = providers.filter { it.id != provider.id }.toMutableList()
                            ConfigAssistant.saveProviders(context, next)
                            providers = next
                            if (activeId == provider.id) {
                                val fallback = next.firstOrNull()?.id
                                activeId = fallback
                                if (fallback != null) {
                                    ConfigAssistant.setActive(context, fallback)
                                    ConfigAssistant.applyActive(context)
                                }
                            }
                            onMessage("已删除 " + provider.name)
                        },
                    ) { Text("删除") }
                }
                if (result != null) {
                    Text(
                        text = result.detail,
                        style = MaterialTheme.typography.bodySmall,
                        color = if (result.ok) status.success else status.error,
                    )
                }
            }
            HorizontalDivider()
        }

        ExpressiveButton(
            onClick = { openEditor(null) },
            modifier = Modifier.fillMaxWidth(),
        ) { Text("添加供应商") }
    }

    if (dialogOpen) {
        AlertDialog(
            onDismissRequest = { dialogOpen = false },
            title = { Text(if (editingId == null) "添加供应商" else "编辑供应商") },
            text = {
                Column(
                    modifier = Modifier.verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Text(
                        text = "厂商（点一下自动填地址）",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Row(
                        modifier = Modifier.horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        PROVIDER_PRESETS.forEach { preset ->
                            val picked = formBase == preset.baseUrl && preset.baseUrl.isNotBlank()
                            ExpressiveTextButton(
                                onClick = {
                                    formBase = preset.baseUrl
                                    val autoName =
                                        formName.isBlank() || PROVIDER_PRESETS.any { it.name == formName }
                                    if (autoName) {
                                        formName = if (preset.baseUrl.isBlank()) "" else preset.name
                                    }
                                },
                            ) { Text(if (picked) preset.name + " ✓" else preset.name) }
                        }
                    }
                    OutlinedTextField(
                        value = formName,
                        onValueChange = { formName = it },
                        label = { Text("名称") },
                        placeholder = { Text("例如：官方 / 某中转站") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth(),
                    )
                    OutlinedTextField(
                        value = formBase,
                        onValueChange = { formBase = it },
                        label = { Text("API 地址（Base URL）") },
                        placeholder = { Text("https://api.example.com/v1") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth(),
                    )
                    OutlinedTextField(
                        value = formKey,
                        onValueChange = { formKey = it },
                        label = { Text("API 密钥") },
                        singleLine = true,
                        visualTransformation =
                            if (showKey) VisualTransformation.None else PasswordVisualTransformation(),
                        modifier = Modifier.fillMaxWidth(),
                    )
                    OutlinedTextField(
                        value = formModel,
                        onValueChange = { formModel = it },
                        label = { Text("模型名称") },
                        placeholder = { Text("点下面「获取模型列表」选，或手输") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth(),
                    )
                    Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                        ExpressiveTextButton(
                            onClick = { showKey = !showKey },
                        ) { Text(if (showKey) "隐藏密钥" else "显示密钥") }
                        ExpressiveTextButton(
                            onClick = {
                                if (!fetching) {
                                    fetching = true
                                    fetchStatus = "获取模型列表中…"
                                    scope.launch {
                                        val r =
                                            withContext(Dispatchers.IO) {
                                                ConfigAssistant.fetchModels(
                                                    Provider(
                                                        id = editingId ?: "probe",
                                                        name = formName,
                                                        baseUrl = formBase,
                                                        apiKey = formKey,
                                                        model = formModel,
                                                    ),
                                                )
                                            }
                                        fetching = false
                                        fetchStatus = r.detail
                                        if (r.models.isNotEmpty()) {
                                            modelQuery = ""
                                            modelOptions = r.models
                                        }
                                    }
                                }
                            },
                            enabled = !fetching && formBase.isNotBlank(),
                        ) { Text(if (fetching) "获取中…" else "获取模型列表") }
                        ExpressiveTextButton(
                            onClick = {
                                if (!dialogTesting) {
                                    dialogTesting = true
                                    dialogTest = null
                                    scope.launch {
                                        val r =
                                            withContext(Dispatchers.IO) {
                                                ConfigAssistant.testConnection(
                                                    Provider(
                                                        id = editingId ?: "probe",
                                                        name = formName,
                                                        baseUrl = formBase,
                                                        apiKey = formKey,
                                                        model = formModel,
                                                    ),
                                                )
                                            }
                                        dialogTesting = false
                                        dialogTest = r
                                    }
                                }
                            },
                            enabled = !dialogTesting && formBase.isNotBlank(),
                        ) { Text(if (dialogTesting) "测试中…" else "测试连接") }
                    }
                    if (fetchStatus.isNotBlank()) {
                        Text(
                            text = fetchStatus,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    val dt = dialogTest
                    if (dt != null) {
                        Text(
                            text = dt.detail,
                            style = MaterialTheme.typography.bodySmall,
                            color = if (dt.ok) status.success else status.error,
                        )
                    }
                }
            },
            confirmButton = {
                ExpressiveButton(
                    onClick = {
                        val provider =
                            Provider(
                                id = editingId ?: ("p" + System.currentTimeMillis()),
                                name = formName.trim().ifBlank { formBase.trim() },
                                baseUrl = formBase.trim(),
                                apiKey = formKey.trim(),
                                model = formModel.trim(),
                            )
                        val next = providers.toMutableList()
                        val index = next.indexOfFirst { it.id == provider.id }
                        if (index >= 0) {
                            next[index] = provider
                        } else {
                            next.add(provider)
                        }
                        ConfigAssistant.saveProviders(context, next)
                        providers = next
                        if (activeId == null || activeId == provider.id) {
                            ConfigAssistant.setActive(context, provider.id)
                            activeId = provider.id
                            ConfigAssistant.applyActive(context)
                        } else if (providers.any { it.id == activeId }) {
                            ConfigAssistant.applyActive(context)
                        }
                        dialogOpen = false
                        onMessage("已保存供应商 " + provider.name)
                    },
                    enabled = formBase.isNotBlank(),
                ) { Text("保存") }
            },
            dismissButton = {
                ExpressiveTextButton(onClick = { dialogOpen = false }) { Text("取消") }
            },
        )
    }

    if (modelOptions.isNotEmpty()) {
        val filtered =
            if (modelQuery.isBlank()) {
                modelOptions
            } else {
                modelOptions.filter { it.contains(modelQuery.trim(), ignoreCase = true) }
            }
        AlertDialog(
            onDismissRequest = { modelOptions = emptyList() },
            title = { Text("选择模型（共 " + modelOptions.size + " 个）") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    OutlinedTextField(
                        value = modelQuery,
                        onValueChange = { modelQuery = it },
                        label = { Text("搜索模型") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth(),
                    )
                    if (filtered.isEmpty()) {
                        Text(
                            text = "没有匹配的模型",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    } else {
                        LazyColumn(modifier = Modifier.heightIn(max = 300.dp)) {
                            items(filtered) { item ->
                                Text(
                                    text = item,
                                    style = MaterialTheme.typography.bodyMedium,
                                    modifier =
                                        Modifier
                                            .fillMaxWidth()
                                            .padding(vertical = 8.dp)
                                            .clickable {
                                                formModel = item
                                                modelOptions = emptyList()
                                                modelQuery = ""
                                            },
                                )
                            }
                        }
                    }
                }
            },
            confirmButton = {
                ExpressiveTextButton(onClick = { modelOptions = emptyList() }) { Text("关闭") }
            },
        )
    }
}
