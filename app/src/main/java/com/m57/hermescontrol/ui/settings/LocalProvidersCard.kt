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
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.m57.hermescontrol.applock.AlertDialog
import com.m57.hermescontrol.backend.ConfigAssistant
import com.m57.hermescontrol.backend.LocalBackend
import com.m57.hermescontrol.backend.Provider
import com.m57.hermescontrol.backend.ProviderAccount
import com.m57.hermescontrol.backend.ProviderModel
import com.m57.hermescontrol.backend.TestResult
import com.m57.hermescontrol.theme.LocalHermesStatusColors
import com.m57.hermescontrol.ui.common.ExpressiveButton
import com.m57.hermescontrol.ui.common.ExpressiveOutlinedButton
import com.m57.hermescontrol.ui.common.ExpressiveTextButton
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private data class ProviderType(
    val id: String,
    val label: String,
    val defaultUrl: String,
)

private val PROVIDER_TYPES =
    listOf(
        ProviderType("openai_chat", "OpenAI 兼容", "https://api.openai.com/v1"),
        ProviderType("openai_responses", "OpenAI Responses 兼容", "https://api.openai.com/v1"),
        ProviderType("anthropic", "Anthropic 兼容", "https://api.anthropic.com"),
        ProviderType("gemini", "Gemini 兼容", "https://generativelanguage.googleapis.com/v1beta/openai"),
        ProviderType("local", "本地网关", "http://127.0.0.1:8080/v1"),
        ProviderType("custom", "自定义", ""),
    )

private val THINKING_LEVELS = listOf("off", "low", "high", "max")

private fun typeLabel(type: String): String = PROVIDER_TYPES.firstOrNull { it.id == type }?.label ?: type

private fun maskKey(key: String): String {
    val trimmed = key.trim()
    if (trimmed.isEmpty()) {
        return "未填写"
    }
    if (trimmed.length <= 4) {
        return "••••"
    }
    return "•••• " + trimmed.takeLast(4)
}

private fun statusLabel(status: String): String =
    when (status) {
        "ok" -> "可用"
        "fail" -> "不可用"
        else -> "未测试"
    }

private fun contextLabel(k: Int): String =
    if (k >= 1000 && k % 1000 == 0) {
        (k / 1000).toString() + "M"
    } else if (k > 0) {
        k.toString() + "K"
    } else {
        ""
    }

@Composable
internal fun ProvidersCard(onMessage: (String) -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val status = LocalHermesStatusColors.current
    var providers by remember { mutableStateOf<List<Provider>>(ConfigAssistant.loadProviders(context)) }
    var activeId by remember { mutableStateOf(ConfigAssistant.activeId(context)) }
    var expandedProvider by remember { mutableStateOf(activeId ?: providers.firstOrNull()?.id ?: "") }
    var expandedModel by remember { mutableStateOf("") }
    var testingKey by remember { mutableStateOf("") }
    var testResults by remember { mutableStateOf<Map<String, TestResult>>(emptyMap()) }
    var dialogOpen by remember { mutableStateOf(false) }
    var editingProvider by remember { mutableStateOf<Provider?>(null) }
    var editName by remember { mutableStateOf("") }
    var editType by remember { mutableStateOf("openai_chat") }
    var editBase by remember { mutableStateOf("") }
    var editAccounts by remember { mutableStateOf(listOf<ProviderAccount>()) }
    var editModels by remember { mutableStateOf(listOf<ProviderModel>()) }
    var editActiveModel by remember { mutableStateOf("") }
    var editHeaders by remember { mutableStateOf("") }
    var editRpm by remember { mutableStateOf("0") }
    var editConcurrency by remember { mutableStateOf("1") }
    var showAdvanced by remember { mutableStateOf(false) }
    var addingAccount by remember { mutableStateOf(false) }
    var newAccountKey by remember { mutableStateOf("") }
    var accountTesting by remember { mutableStateOf(false) }
    var modelDialogOpen by remember { mutableStateOf(false) }
    var modelTargetId by remember { mutableStateOf("") }
    var newModelName by remember { mutableStateOf("") }
    var fetchedModels by remember { mutableStateOf(listOf<String>()) }
    var modelFetchStatus by remember { mutableStateOf("") }
    var modelFetching by remember { mutableStateOf(false) }
    var syncingProviderId by remember { mutableStateOf("") }
    var selectionProviderId by remember { mutableStateOf("") }
    var selectedModels by remember { mutableStateOf(setOf<String>()) }
    val active = providers.firstOrNull { it.id == activeId } ?: providers.firstOrNull()

    fun save(next: List<Provider>) {
        providers = next
        ConfigAssistant.saveProviders(context, next)
    }

    fun replaceProvider(provider: Provider) {
        save(providers.map { if (it.id == provider.id) provider else it })
    }

    fun syncActiveConfig() {
        scope.launch {
            withContext(Dispatchers.IO) { ConfigAssistant.applyActive(context) }
        }
    }

    fun applyAndRestart(tip: String) {
        scope.launch {
            onMessage(tip + " · 应用配置中…")
            withContext(Dispatchers.IO) {
                ConfigAssistant.applyActive(context)
                if (LocalBackend.isRuntimeInstalled(context)) {
                    LocalBackend.stop(context)
                    LocalBackend.start(context)
                }
            }
            onMessage(tip + " · 已应用并重启后端")
        }
    }

    fun openEditor(provider: Provider?) {
        editingProvider = provider
        editName = provider?.name ?: ""
        editType = provider?.type?.takeIf { t -> PROVIDER_TYPES.any { it.id == t } } ?: "openai_chat"
        editBase = provider?.baseUrl ?: ""
        editAccounts = provider?.accounts ?: emptyList()
        editModels = provider?.models ?: emptyList()
        editActiveModel = provider?.model ?: ""
        editHeaders = provider?.headers ?: ""
        editRpm = (provider?.rpm ?: 0).toString()
        editConcurrency = (provider?.concurrency ?: 1).toString()
        showAdvanced = false
        addingAccount = false
        newAccountKey = ""
        dialogOpen = true
    }

    SectionCard {
        Text("模型与 AI", style = MaterialTheme.typography.titleMedium)
        if (active != null) {
            val activeLabel =
                "当前激活：" + active.name.ifBlank { active.baseUrl } + " · " +
                    active.model.ifBlank { "未选模型" }
            Text(
                text = activeLabel,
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
                text = "还没有配置，点下面「添加配置」填中转站/AI 的 API 地址和密钥。",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }

        providers.forEach { provider ->
            val expanded = expandedProvider == provider.id
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Row(
                    modifier =
                        Modifier
                            .fillMaxWidth()
                            .clickable {
                                expandedProvider = if (expanded) "" else provider.id
                            },
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = provider.name.ifBlank { typeLabel(provider.type) },
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.SemiBold,
                        modifier = Modifier.weight(1f),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Text(
                        text = provider.models.size.toString() + " 个模型",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    ExpressiveTextButton(onClick = { openEditor(provider) }) { Text("编辑") }
                    ExpressiveTextButton(
                        onClick = {
                            val remaining = providers.filter { it.id != provider.id }
                            save(remaining)
                            if (activeId == provider.id) {
                                activeId = remaining.firstOrNull()?.id
                                if (activeId != null) {
                                    ConfigAssistant.setActive(context, activeId!!)
                                }
                            }
                            // 删除后也要重写 hermes 的 providers 段，不能留下已删配置的残留
                            applyAndRestart("已删除 " + provider.name.ifBlank { typeLabel(provider.type) })
                        },
                    ) { Text("删除") }
                    ExpressiveTextButton(
                        onClick = { expandedProvider = if (expanded) "" else provider.id },
                    ) { Text(if (expanded) "收起" else "展开") }
                }
                Text(
                    text = typeLabel(provider.type) + " · " + provider.baseUrl,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )

                if (expanded) {
                    val isActiveProv = isActiveProvider(provider, active?.id)
                    Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                        ExpressiveTextButton(
                            onClick = {
                                if (testingKey.isEmpty()) {
                                    testingKey = provider.id
                                    testResults = testResults - provider.id
                                    scope.launch {
                                        val r =
                                            withContext(Dispatchers.IO) {
                                                ConfigAssistant.testConnection(provider)
                                            }
                                        testResults = testResults + (provider.id to r)
                                        testingKey = ""
                                    }
                                }
                            },
                            enabled = testingKey.isEmpty(),
                        ) { Text(if (testingKey == provider.id) "测试中…" else "测试全部") }
                        ExpressiveTextButton(
                            onClick = {
                                newModelName = ""
                                fetchedModels = emptyList()
                                modelFetchStatus = ""
                                modelTargetId = provider.id
                                modelDialogOpen = true
                            },
                        ) { Text("+ 添加模型") }
                        ExpressiveTextButton(
                            onClick = {
                                if (syncingProviderId.isEmpty()) {
                                    syncingProviderId = provider.id
                                    scope.launch {
                                        val r =
                                            withContext(Dispatchers.IO) {
                                                ConfigAssistant.fetchModels(provider)
                                            }
                                        syncingProviderId = ""
                                        if (r.models.isNotEmpty()) {
                                            val fetched = r.models
                                            val added = fetched.filter { n -> provider.models.none { it.name == n } }
                                            val removed = provider.models.filter { m -> fetched.none { it == m.name } }
                                            val kept =
                                                provider.models.filter { m -> fetched.contains(m.name) } +
                                                    added.map { ProviderModel(name = it) }
                                            val keptModel =
                                                provider.model.takeIf { m ->
                                                    m.isNotBlank() && kept.any { k -> k.name == m }
                                                }
                                            val nextModel = keptModel ?: kept.firstOrNull()?.name ?: ""
                                            replaceProvider(provider.copy(models = kept, model = nextModel))
                                            syncActiveConfig()
                                            onMessage("同步完成：新增 " + added.size + " 个，移除 " + removed.size + " 个")
                                        } else {
                                            onMessage("同步失败：" + r.detail)
                                        }
                                    }
                                }
                            },
                            enabled = syncingProviderId.isEmpty(),
                        ) { Text(if (syncingProviderId == provider.id) "同步中…" else "同步全部") }
                        ExpressiveTextButton(
                            onClick = {
                                selectionProviderId = if (selectionProviderId == provider.id) "" else provider.id
                                selectedModels = emptySet()
                            },
                        ) { Text(if (selectionProviderId == provider.id) "取消多选" else "多选") }
                    }
                    if (selectionProviderId == provider.id) {
                        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            ExpressiveTextButton(
                                onClick = {
                                    val all = provider.models.map { it.name }.toSet()
                                    selectedModels = if (selectedModels.size == all.size) emptySet() else all
                                },
                            ) { Text(if (selectedModels.size == provider.models.size) "取消全选" else "全选") }
                            ExpressiveTextButton(
                                onClick = {
                                    if (selectedModels.isNotEmpty()) {
                                        val count = selectedModels.size
                                        replaceProvider(
                                            provider.copy(
                                                models = provider.models.filter { it.name !in selectedModels },
                                            ),
                                        )
                                        selectedModels = emptySet()
                                        syncActiveConfig()
                                        onMessage("已删除 " + count + " 个模型")
                                    }
                                },
                            ) { Text("删除选中 (" + selectedModels.size + ")") }
                        }
                    }
                    val tr = testResults[provider.id]
                    if (tr != null) {
                        Text(
                            text = tr.detail,
                            style = MaterialTheme.typography.bodySmall,
                            color = if (tr.ok) status.success else status.error,
                        )
                    }

                    provider.models.forEach { model ->
                        val isActiveModel = model.name == provider.model
                        val isExpanded = expandedModel == provider.id + "::" + model.name
                        Column(
                            modifier = Modifier.fillMaxWidth().padding(start = 4.dp),
                            verticalArrangement = Arrangement.spacedBy(4.dp),
                        ) {
                            Row(
                                modifier =
                                    Modifier
                                        .fillMaxWidth()
                                        .clickable {
                                            expandedModel =
                                                if (isExpanded) "" else provider.id + "::" + model.name
                                        },
                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                if (selectionProviderId == provider.id) {
                                    ExpressiveTextButton(
                                        onClick = {
                                            selectedModels =
                                                if (model.name in selectedModels) {
                                                    selectedModels - model.name
                                                } else {
                                                    selectedModels + model.name
                                                }
                                        },
                                    ) { Text(if (model.name in selectedModels) "☑" else "☐") }
                                }
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(
                                        text = model.name,
                                        style = MaterialTheme.typography.bodyMedium,
                                        fontWeight = FontWeight.SemiBold,
                                    )
                                    val tags = mutableListOf<String>()
                                    if (model.contextK > 0) {
                                        tags.add(contextLabel(model.contextK))
                                    }
                                    if (model.tools) {
                                        tags.add("工具调用")
                                    }
                                    if (model.vision) {
                                        tags.add("图片")
                                    }
                                    if (model.audio) {
                                        tags.add("音频")
                                    }
                                    if (model.video) {
                                        tags.add("视频")
                                    }
                                    if (tags.isNotEmpty()) {
                                        Text(
                                            text = tags.joinToString(" · "),
                                            style = MaterialTheme.typography.bodySmall,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        )
                                    }
                                }
                                if (isActiveModel) {
                                    StatusBadge(text = "当前激活", color = status.success)
                                } else {
                                    ExpressiveOutlinedButton(
                                        onClick = {
                                            replaceProvider(provider.copy(model = model.name))
                                            if (activeId != provider.id) {
                                                activeId = provider.id
                                                ConfigAssistant.setActive(context, provider.id)
                                            }
                                            applyAndRestart("当前模型：" + model.name)
                                        },
                                    ) { Text("设为当前") }
                                }
                                ExpressiveTextButton(
                                    onClick = {
                                        expandedModel =
                                            if (isExpanded) "" else provider.id + "::" + model.name
                                    },
                                ) { Text(if (isExpanded) "收起" else "展开") }
                            }
                            if (isExpanded) {
                                ModelEditor(
                                    model = model,
                                    provider = provider,
                                    onChanged = { nextModel ->
                                        replaceProvider(withModel(provider, model.name, nextModel))
                                        syncActiveConfig()
                                    },
                                )
                            }
                        }
                    }
                    if (provider.models.isEmpty()) {
                        Text(
                            text = "还没有模型，点「+ 添加模型」从 API 拉取或手输。",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    ExpressiveTextButton(
                        onClick = {
                            if (!isActiveProv) {
                                ConfigAssistant.setActive(context, provider.id)
                                activeId = provider.id
                            }
                            val provLabel = provider.name.ifBlank { typeLabel(provider.type) }
                            applyAndRestart("当前供应商：" + provLabel)
                        },
                    ) { Text(if (isActiveProv) "重新应用配置" else "设为当前供应商") }
                }
                HorizontalDivider()
            }
        }

        ExpressiveButton(
            onClick = { openEditor(null) },
            modifier = Modifier.fillMaxWidth(),
        ) { Text("添加配置") }
    }

    if (dialogOpen) {
        val typeDef = PROVIDER_TYPES.firstOrNull { it.id == editType }
        AlertDialog(
            onDismissRequest = { dialogOpen = false },
            title = { Text(if (editingProvider == null) "添加配置" else "编辑配置") },
            text = {
                Column(
                    modifier = Modifier.verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    OutlinedTextField(
                        value = editName,
                        onValueChange = { editName = it },
                        label = { Text("档案名称") },
                        placeholder = { Text("例如：西宫") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth(),
                    )
                    Text(
                        text = "供应商类型",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Row(
                        modifier = Modifier.horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        PROVIDER_TYPES.forEach { item ->
                            ExpressiveTextButton(
                                onClick = {
                                    editType = item.id
                                    val oldDefault =
                                        PROVIDER_TYPES.firstOrNull { it.id == typeDef?.id }?.defaultUrl ?: ""
                                    if (editBase.isBlank() || editBase == oldDefault) {
                                        editBase = item.defaultUrl
                                    }
                                    if (editName.isBlank()) {
                                        editName = item.label
                                    }
                                },
                            ) { Text(if (item.id == editType) item.label + " ✓" else item.label) }
                        }
                    }
                    OutlinedTextField(
                        value = editBase,
                        onValueChange = { editBase = it },
                        label = { Text("API 地址") },
                        placeholder = { Text("https://api.example.com/v1") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth(),
                    )
                    Row(
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            text = "账号（API Key）",
                            style = MaterialTheme.typography.bodyMedium,
                            fontWeight = FontWeight.SemiBold,
                            modifier = Modifier.weight(1f),
                        )
                        ExpressiveTextButton(
                            onClick = {
                                if (!accountTesting && editAccounts.isNotEmpty()) {
                                    accountTesting = true
                                    scope.launch {
                                        val next = mutableListOf<ProviderAccount>()
                                        for (account in editAccounts) {
                                            val tmp =
                                                Provider(
                                                    id = editingProvider?.id ?: "probe",
                                                    name = editName,
                                                    baseUrl = editBase,
                                                    apiKey = account.key,
                                                    model = editActiveModel,
                                                    type = editType,
                                                )
                                            val r =
                                                withContext(Dispatchers.IO) {
                                                    ConfigAssistant.testConnectionWithKey(tmp, account.key)
                                                }
                                            next.add(
                                                account.copy(status = if (r.ok) "ok" else "fail"),
                                            )
                                        }
                                        accountTesting = false
                                        editAccounts = next
                                        val okCount = next.count { it.status == "ok" }
                                        onMessage("账号测试完成：" + okCount + "/" + next.size + " 可用")
                                    }
                                }
                            },
                            enabled = !accountTesting && editAccounts.isNotEmpty(),
                        ) { Text(if (accountTesting) "测试中…" else "测试") }
                        ExpressiveTextButton(onClick = { addingAccount = !addingAccount }) {
                            Text(if (addingAccount) "收起" else "+ 添加")
                        }
                    }
                    editAccounts.forEachIndexed { index, account ->
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(
                                text = maskKey(account.key) + " · " + statusLabel(account.status),
                                style = MaterialTheme.typography.bodySmall,
                                fontFamily = FontFamily.Monospace,
                                modifier = Modifier.weight(1f),
                            )
                            ExpressiveTextButton(
                                onClick = {
                                    editAccounts =
                                        listOf(account) + editAccounts.filterIndexed { i, _ -> i != index }
                                },
                            ) { Text(if (index == 0) "当前 ✓" else "设为当前") }
                            ExpressiveTextButton(
                                onClick = {
                                    editAccounts = editAccounts.filterIndexed { i, _ -> i != index }
                                },
                            ) { Text("删") }
                        }
                    }
                    if (addingAccount) {
                        Row(
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            OutlinedTextField(
                                value = newAccountKey,
                                onValueChange = { newAccountKey = it },
                                label = { Text("新的 API Key") },
                                singleLine = true,
                                modifier = Modifier.weight(1f),
                            )
                            ExpressiveTextButton(
                                onClick = {
                                    val key = newAccountKey.trim()
                                    if (key.isNotBlank()) {
                                        val newId = "a" + System.currentTimeMillis()
                                        val acc = ProviderAccount(id = newId, key = key)
                                        editAccounts = editAccounts + acc
                                        newAccountKey = ""
                                        addingAccount = false
                                    }
                                },
                            ) { Text("保存") }
                        }
                    }
                    ExpressiveTextButton(onClick = { showAdvanced = !showAdvanced }) {
                        Text(if (showAdvanced) "收起高级设置" else "高级设置")
                    }
                    if (showAdvanced) {
                        OutlinedTextField(
                            value = editHeaders,
                            onValueChange = { editHeaders = it },
                            label = { Text("自定义 Headers（JSON）") },
                            placeholder = { Text("{\"X-Key\": \"value\"}") },
                            modifier = Modifier.fillMaxWidth(),
                        )
                        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            OutlinedTextField(
                                value = editRpm,
                                onValueChange = { editRpm = it.filter { c -> c.isDigit() } },
                                label = { Text("每分钟请求数") },
                                singleLine = true,
                                modifier = Modifier.weight(1f),
                            )
                            OutlinedTextField(
                                value = editConcurrency,
                                onValueChange = { editConcurrency = it.filter { c -> c.isDigit() } },
                                label = { Text("最大并发请求") },
                                singleLine = true,
                                modifier = Modifier.weight(1f),
                            )
                        }
                    }
                }
            },
            confirmButton = {
                ExpressiveButton(
                    onClick = {
                        val accounts = editAccounts
                        val provider =
                            Provider(
                                id = editingProvider?.id ?: ("p" + System.currentTimeMillis()),
                                name = editName.trim(),
                                baseUrl = editBase.trim(),
                                apiKey = accounts.firstOrNull()?.key ?: "",
                                model = editActiveModel,
                                type = editType,
                                models = editModels,
                                accounts = accounts,
                                headers = editHeaders.trim(),
                                rpm = editRpm.toIntOrNull() ?: 0,
                                concurrency = editConcurrency.toIntOrNull() ?: 1,
                            )
                        val next = providers.toMutableList()
                        val index = next.indexOfFirst { it.id == provider.id }
                        if (index >= 0) {
                            next[index] = provider
                        } else {
                            next.add(provider)
                        }
                        save(next)
                        if (activeId == null || activeId == provider.id) {
                            ConfigAssistant.setActive(context, provider.id)
                            activeId = provider.id
                        }
                        dialogOpen = false
                        val savedName = provider.name.ifBlank { typeLabel(provider.type) }
                        applyAndRestart("已保存配置 " + savedName)
                    },
                    enabled = editBase.isNotBlank(),
                ) { Text("保存") }
            },
            dismissButton = {
                ExpressiveTextButton(onClick = { dialogOpen = false }) { Text("取消") }
            },
        )
    }

    if (modelDialogOpen) {
        val target = providers.firstOrNull { it.id == modelTargetId }
        AlertDialog(
            onDismissRequest = { modelDialogOpen = false },
            title = { Text("添加模型") },
            text = {
                Column(
                    modifier = Modifier.verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    OutlinedTextField(
                        value = newModelName,
                        onValueChange = { newModelName = it },
                        label = { Text("模型名称") },
                        placeholder = { Text("手输，或点下面从 API 拉取选择") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth(),
                    )
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        ExpressiveTextButton(
                            onClick = {
                                if (target != null && !modelFetching) {
                                    modelFetching = true
                                    modelFetchStatus = "拉取中…"
                                    scope.launch {
                                        val r =
                                            withContext(Dispatchers.IO) {
                                                ConfigAssistant.fetchModels(target)
                                            }
                                        modelFetching = false
                                        modelFetchStatus = r.detail
                                        fetchedModels = r.models
                                    }
                                }
                            },
                            enabled = !modelFetching && target != null,
                        ) { Text(if (modelFetching) "拉取中…" else "从 API 拉取模型") }
                    }
                    if (modelFetchStatus.isNotBlank()) {
                        Text(
                            text = modelFetchStatus,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    if (fetchedModels.isNotEmpty()) {
                        LazyColumn(modifier = Modifier.heightIn(max = 220.dp)) {
                            items(fetchedModels) { item ->
                                Text(
                                    text = item,
                                    style = MaterialTheme.typography.bodyMedium,
                                    modifier =
                                        Modifier.fillMaxWidth().padding(vertical = 6.dp).clickable {
                                            newModelName = item
                                            fetchedModels = emptyList()
                                        },
                                )
                            }
                        }
                        ExpressiveTextButton(
                            onClick = {
                                if (target != null) {
                                    val existing = target.models.map { it.name }.toMutableSet()
                                    val newNames = fetchedModels.filter { existing.add(it) }
                                    if (newNames.isNotEmpty()) {
                                        val added = newNames.map { ProviderModel(name = it) }
                                        val nextProvider =
                                            target.copy(
                                                models = target.models + added,
                                                model = target.model.ifBlank { newNames.first() },
                                            )
                                        replaceProvider(nextProvider)
                                        if (editingProvider?.id == target.id) {
                                            editingProvider = nextProvider
                                            editModels = nextProvider.models
                                            editActiveModel = nextProvider.model
                                        }
                                    }
                                    fetchedModels = emptyList()
                                    modelDialogOpen = false
                                    syncActiveConfig()
                                    onMessage("已加入 " + newNames.size + " 个模型")
                                }
                            },
                        ) { Text("一键添加全部（" + fetchedModels.size + "）") }
                    }
                    ExpressiveTextButton(
                        onClick = {
                            val name = newModelName.trim()
                            modelDialogOpen = false
                            if (target == null) {
                                return@ExpressiveTextButton
                            }
                            if (name.isNotBlank() && target.models.none { it.name == name }) {
                                val added = ProviderModel(name = name)
                                val nextProvider =
                                    target.copy(
                                        models = target.models + added,
                                        model = target.model.ifBlank { name },
                                    )
                                replaceProvider(nextProvider)
                                syncActiveConfig()
                                if (editingProvider?.id == target.id) {
                                    editingProvider = nextProvider
                                    editModels = nextProvider.models
                                    editActiveModel = nextProvider.model
                                }
                            }
                        },
                    ) { Text("加入模型列表") }
                }
            },
            confirmButton = {
                ExpressiveTextButton(onClick = { modelDialogOpen = false }) { Text("关闭") }
            },
        )
    }
}

private fun withModel(
    provider: Provider,
    modelName: String,
    next: ProviderModel,
): Provider {
    val updated = mutableListOf<ProviderModel>()
    for (m in provider.models) {
        updated.add(if (m.name == modelName) next else m)
    }
    return provider.copy(models = updated)
}

private fun isActiveProvider(
    provider: Provider,
    activeId: String?,
): Boolean = provider.id == activeId || activeId == null

@Composable
private fun ModelEditor(
    model: ProviderModel,
    provider: Provider,
    onChanged: (ProviderModel) -> Unit,
) {
    val status = LocalHermesStatusColors.current
    val scope = rememberCoroutineScope()
    var testing by remember(model.name) { mutableStateOf(false) }
    var testResult by remember(model.name) { mutableStateOf<TestResult?>(null) }
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Text(
            text = "能力",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
            CapChip("工具调用", model.tools) { onChanged(model.copy(tools = it)) }
            CapChip("图片", model.vision) { onChanged(model.copy(vision = it)) }
            CapChip("音频", model.audio) { onChanged(model.copy(audio = it)) }
            CapChip("视频", model.video) { onChanged(model.copy(video = it)) }
        }
        Text(
            text = "思考",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
            THINKING_LEVELS.forEach { level ->
                ExpressiveTextButton(
                    onClick = { onChanged(model.copy(thinking = level)) },
                ) { Text(if (model.thinking == level) level + " ✓" else level) }
            }
        }
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            OutlinedTextField(
                value = if (model.contextK > 0) model.contextK.toString() else "",
                onValueChange = { text ->
                    onChanged(model.copy(contextK = text.filter { c -> c.isDigit() }.toIntOrNull() ?: 0))
                },
                label = { Text("上下文 (K)") },
                singleLine = true,
                modifier = Modifier.weight(1f),
            )
            OutlinedTextField(
                value = model.summaryPct.toString(),
                onValueChange = { text ->
                    val pct = text.filter { c -> c.isDigit() }.toIntOrNull() ?: 0
                    onChanged(model.copy(summaryPct = pct.coerceIn(0, 100)))
                },
                label = { Text("总结阈值 (%)") },
                singleLine = true,
                modifier = Modifier.weight(1f),
            )
        }
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            ExpressiveOutlinedButton(
                onClick = {
                    if (!testing) {
                        testing = true
                        scope.launch {
                            val r =
                                withContext(Dispatchers.IO) {
                                    ConfigAssistant.testConnection(provider)
                                }
                            testResult = r
                            testing = false
                        }
                    }
                },
                enabled = !testing,
            ) { Text(if (testing) "测试中…" else "测试") }
            val tr = testResult
            if (tr != null) {
                Text(
                    text = tr.detail,
                    style = MaterialTheme.typography.bodySmall,
                    color = if (tr.ok) status.success else status.error,
                    modifier = Modifier.weight(1f),
                )
            }
        }
    }
}

@Composable
private fun CapChip(
    label: String,
    active: Boolean,
    onToggle: (Boolean) -> Unit,
) {
    if (active) {
        ExpressiveOutlinedButton(onClick = { onToggle(false) }) { Text(label + " ✓") }
    } else {
        ExpressiveTextButton(onClick = { onToggle(true) }) { Text(label) }
    }
}
