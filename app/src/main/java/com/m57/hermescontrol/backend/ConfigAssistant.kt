package com.m57.hermescontrol.backend

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.security.SecureRandom
import java.security.cert.X509Certificate
import javax.net.ssl.HttpsURLConnection
import javax.net.ssl.SSLContext
import javax.net.ssl.TrustManager
import javax.net.ssl.X509TrustManager

/** 一个账号（API Key）。 */
data class ProviderAccount(
    val id: String,
    val key: String,
    val name: String = "",
    val status: String = "untested",
)

/** 一个模型：上下文、能力、思考、总结阈值。 */
data class ProviderModel(
    val name: String,
    val contextK: Int = 1000,
    val tools: Boolean = true,
    val vision: Boolean = false,
    val audio: Boolean = false,
    val video: Boolean = false,
    val thinking: String = "off",
    val summaryPct: Int = 85,
)

/** 一个供应商配置（含多账号/多模型/高级设置）。 */
data class Provider(
    val id: String,
    val name: String,
    val baseUrl: String,
    val apiKey: String,
    val model: String,
    val type: String = "openai_chat",
    val models: List<ProviderModel> = emptyList(),
    val accounts: List<ProviderAccount> = emptyList(),
    val headers: String = "",
    val rpm: Int = 0,
    val concurrency: Int = 1,
)

data class TestResult(
    val ok: Boolean,
    val detail: String,
)

data class ModelsResult(
    val models: List<String>,
    val detail: String,
)

/** 前端直接读写 hermes 配置：多供应商、多模型、多账号、连通性测试。 */
object ConfigAssistant {
    private const val FILE_NAME = "providers.json"
    private const val PREF_NAME = "backend_console"
    private const val KEY_ACTIVE = "active_provider"

    @Volatile
    private var trustAllFactory: javax.net.ssl.SSLSocketFactory? = null

    private fun store(context: Context): File = File(context.filesDir, FILE_NAME)

    private fun trustAllFactory(): javax.net.ssl.SSLSocketFactory {
        trustAllFactory?.let { return it }
        val tm =
            object : X509TrustManager {
                override fun checkClientTrusted(
                    chain: Array<X509Certificate>,
                    authType: String,
                ) {
                }

                override fun checkServerTrusted(
                    chain: Array<X509Certificate>,
                    authType: String,
                ) {
                }

                override fun getAcceptedIssuers(): Array<X509Certificate> = emptyArray()
            }
        val context = SSLContext.getInstance("TLS")
        context.init(null, arrayOf<TrustManager>(tm), SecureRandom())
        val factory = context.socketFactory
        trustAllFactory = factory
        return factory
    }

    private fun openConnection(url: String): HttpURLConnection {
        val connection = URL(url).openConnection() as HttpURLConnection
        connection.connectTimeout = 6000
        connection.readTimeout = 12000
        connection.setRequestProperty("User-Agent", "Mozilla/5.0 HermesMobile")
        if (connection is HttpsURLConnection) {
            connection.sslSocketFactory = trustAllFactory()
            connection.hostnameVerifier = javax.net.ssl.HostnameVerifier { _, _ -> true }
        }
        return connection
    }

    /** 把 baseUrl 里的 /responses、/chat/completions、/messages 等尾缀去掉，用于请求 /models。 */
    fun apiRoot(baseUrl: String): String {
        var base = baseUrl.trim().trimEnd('/')
        for (suffix in listOf("/responses", "/chat/completions", "/messages")) {
            if (base.endsWith(suffix)) {
                base = base.dropLast(suffix.length).trimEnd('/')
            }
        }
        return base
    }

    /** 规整 API 根地址：去尾缀、必要时补 /v1（中转站多半要 /v1）。 */
    fun normalizeBase(
        baseUrl: String,
        type: String,
    ): String {
        var base = apiRoot(baseUrl)
        if (base.isBlank()) {
            return base
        }
        if (type == "anthropic" || type == "gemini") {
            return base
        }
        val hasVersion = Regex("/v[0-9]+[a-z0-9]*(/|$)").containsMatchIn(base)
        if (!hasVersion) {
            base = base + "/v1"
        }
        return base
    }

    private fun modelsUrl(
        provider: Provider,
        key: String,
    ): String {
        val base = normalizeBase(provider.baseUrl, provider.type)
        return when (provider.type) {
            "gemini" -> {
                if (base.contains("/openai")) base + "/models" else base + "/models?key=" + key
            }

            else -> {
                base + "/models"
            }
        }
    }

    private fun applyAuth(
        connection: HttpURLConnection,
        provider: Provider,
        key: String,
    ) {
        when (provider.type) {
            "anthropic" -> {
                connection.setRequestProperty("x-api-key", key)
                connection.setRequestProperty("anthropic-version", "2023-06-01")
            }

            "gemini" -> {
                if (apiRoot(provider.baseUrl).contains("/openai")) {
                    connection.setRequestProperty("Authorization", "Bearer " + key)
                }
            }

            else -> {
                connection.setRequestProperty("Authorization", "Bearer " + key)
            }
        }
    }

    private fun shortError(e: Exception): String {
        val message = (e.message ?: "").lineSequence().firstOrNull()?.trim() ?: ""
        val first = message.take(160)
        return if (first.isBlank()) e.javaClass.simpleName else e.javaClass.simpleName + ": " + first
    }

    private fun parseModels(text: String): List<String> {
        val ids = mutableListOf<String>()
        try {
            val root = JSONObject(text)
            val data = root.optJSONArray("data") ?: root.optJSONArray("models")
            if (data != null) {
                for (i in 0 until data.length()) {
                    val obj = data.optJSONObject(i) ?: continue
                    var id = obj.optString("id")
                    if (id.isBlank()) {
                        id = obj.optString("name")
                        if (id.startsWith("models/")) {
                            id = id.substring("models/".length)
                        }
                    }
                    if (id.isNotBlank()) {
                        ids.add(id)
                    }
                }
            }
        } catch (e: Exception) {
            // 非 JSON / 非标准响应：返回空列表，由调用方报错
        }
        return ids.distinct().sorted()
    }

    /** 首次启动 / 配置为空时的内置兜底：DeepSeek（统一按自定义的 OpenAI 兼容方式接）。 */
    fun builtinProviders(): MutableList<Provider> =
        mutableListOf(
            Provider(
                id = "builtin-deepseek",
                name = "DeepSeek",
                baseUrl = "https://api.deepseek.com/v1",
                apiKey = "",
                model = "deepseek-flash",
                type = "custom",
                models =
                    listOf(
                        ProviderModel(name = "deepseek-flash"),
                        ProviderModel(name = "deepseek-v4-pro"),
                    ),
            ),
        )

    fun loadProviders(context: Context): MutableList<Provider> {
        val list = mutableListOf<Provider>()
        val file = store(context)
        if (!file.exists()) {
            return builtinProviders()
        }
        try {
            val array = JSONArray(file.readText())
            for (i in 0 until array.length()) {
                val obj = array.getJSONObject(i)
                val id = obj.optString("id")
                val apiKey = obj.optString("apiKey")
                val model = obj.optString("model")
                val models = mutableListOf<ProviderModel>()
                val modelsArray = obj.optJSONArray("models")
                if (modelsArray != null) {
                    for (m in 0 until modelsArray.length()) {
                        val mo = modelsArray.optJSONObject(m) ?: continue
                        val name = mo.optString("name")
                        if (name.isBlank()) {
                            continue
                        }
                        models.add(
                            ProviderModel(
                                name = name,
                                contextK = mo.optInt("contextK", 0),
                                tools = mo.optBoolean("tools", true),
                                vision = mo.optBoolean("vision", false),
                                audio = mo.optBoolean("audio", false),
                                video = mo.optBoolean("video", false),
                                thinking = mo.optString("thinking", "off"),
                                summaryPct = mo.optInt("summaryPct", 85),
                            ),
                        )
                    }
                }
                if (models.isEmpty() && model.isNotBlank()) {
                    models.add(ProviderModel(name = model))
                }
                val accounts = mutableListOf<ProviderAccount>()
                val accountsArray = obj.optJSONArray("accounts")
                if (accountsArray != null) {
                    for (a in 0 until accountsArray.length()) {
                        val ao = accountsArray.optJSONObject(a) ?: continue
                        val key = ao.optString("key")
                        if (key.isBlank()) {
                            continue
                        }
                        accounts.add(
                            ProviderAccount(
                                id = ao.optString("id", id + "-" + a),
                                key = key,
                                name = ao.optString("name"),
                                status = ao.optString("status", "untested"),
                            ),
                        )
                    }
                }
                if (accounts.isEmpty() && apiKey.isNotBlank()) {
                    accounts.add(ProviderAccount(id = id + "-k0", key = apiKey))
                }
                list.add(
                    Provider(
                        id = id,
                        name = obj.optString("name"),
                        baseUrl = obj.optString("baseUrl"),
                        apiKey = apiKey,
                        model = model.ifBlank { models.firstOrNull()?.name ?: "" },
                        type = obj.optString("type", "openai_chat"),
                        models = models,
                        accounts = accounts,
                        headers = obj.optString("headers"),
                        rpm = obj.optInt("rpm", 0),
                        concurrency = obj.optInt("concurrency", 1),
                    ),
                )
            }
        } catch (e: Exception) {
            // 损坏的配置直接忽略，避免阻塞启动
        }
        return list
    }

    fun saveProviders(
        context: Context,
        list: List<Provider>,
    ) {
        val array = JSONArray()
        for (p in list) {
            val obj = JSONObject()
            obj.put("id", p.id)
            obj.put("name", p.name)
            obj.put("baseUrl", p.baseUrl)
            obj.put("apiKey", p.apiKey)
            obj.put("model", p.model)
            obj.put("type", p.type)
            obj.put("headers", p.headers)
            obj.put("rpm", p.rpm)
            obj.put("concurrency", p.concurrency)
            val models = JSONArray()
            for (m in p.models) {
                val mo = JSONObject()
                mo.put("name", m.name)
                mo.put("contextK", m.contextK)
                mo.put("tools", m.tools)
                mo.put("vision", m.vision)
                mo.put("audio", m.audio)
                mo.put("video", m.video)
                mo.put("thinking", m.thinking)
                mo.put("summaryPct", m.summaryPct)
                models.put(mo)
            }
            obj.put("models", models)
            val accounts = JSONArray()
            for (a in p.accounts) {
                val ao = JSONObject()
                ao.put("id", a.id)
                ao.put("key", a.key)
                ao.put("name", a.name)
                ao.put("status", a.status)
                accounts.put(ao)
            }
            obj.put("accounts", accounts)
            array.put(obj)
        }
        store(context).writeText(array.toString())
    }

    fun activeId(context: Context): String? {
        val prefs = context.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE)
        return prefs.getString(KEY_ACTIVE, null)
    }

    fun setActive(
        context: Context,
        id: String,
    ) {
        val prefs = context.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE)
        prefs.edit().putString(KEY_ACTIVE, id).apply()
    }

    fun testConnection(provider: Provider): TestResult = testConnectionWithKey(provider, provider.apiKey)

    fun testConnectionWithKey(
        provider: Provider,
        key: String,
    ): TestResult {
        val started = System.currentTimeMillis()
        try {
            val base = normalizeBase(provider.baseUrl, provider.type)
            if (base.isEmpty()) {
                return TestResult(false, "API 地址为空")
            }
            val connection = openConnection(modelsUrl(provider, key))
            applyAuth(connection, provider, key)
            val code = connection.responseCode
            val ms = System.currentTimeMillis() - started
            if (code in 200..299) {
                return TestResult(true, "连接成功 · " + ms + "ms")
            }
            val body = errorBody(connection)
            val tail = if (body.isNotBlank()) " · " + body.take(120) else ""
            return TestResult(false, "HTTP " + code + tail)
        } catch (e: Exception) {
            return TestResult(false, shortError(e))
        }
    }

    fun fetchModels(provider: Provider): ModelsResult {
        try {
            val base = normalizeBase(provider.baseUrl, provider.type)
            if (base.isEmpty()) {
                return ModelsResult(emptyList(), "API 地址为空")
            }
            val connection = openConnection(modelsUrl(provider, provider.apiKey))
            applyAuth(connection, provider, provider.apiKey)
            val code = connection.responseCode
            if (code !in 200..299) {
                return ModelsResult(emptyList(), "HTTP " + code)
            }
            val text = connection.inputStream.bufferedReader().use { it.readText() }
            val ids = parseModels(text)
            val detail = if (ids.isEmpty()) "接口没有返回模型" else "共 " + ids.size + " 个模型"
            return ModelsResult(ids, detail)
        } catch (e: Exception) {
            return ModelsResult(emptyList(), shortError(e))
        }
    }

    private fun errorBody(connection: HttpURLConnection): String =
        try {
            val text = connection.errorStream?.bufferedReader()?.use { it.readText() } ?: ""
            text.lineSequence().firstOrNull()?.take(120) ?: ""
        } catch (e: Exception) {
            ""
        }

    /** 接口协议 → hermes 的 model.api_mode。 */
    private fun apiModeFor(type: String): String =
        when (type) {
            "openai_responses" -> "codex_responses"
            "anthropic" -> "anthropic_messages"
            else -> "chat_completions"
        }

    /** App 进程无存储权限，读 /sdcard 下的配置只能走 su。 */
    private fun suReadFirst(
        context: Context,
        vararg paths: String,
    ): String {
        for (path in paths) {
            val text = LocalBackend.runSuString(context, "if [ -f '" + path + "' ]; then cat '" + path + "'; fi")
            if (text.isNotEmpty()) {
                return text
            }
        }
        return ""
    }

    private fun mergeEnv(
        existing: String,
        incoming: String,
    ): String {
        val lines = existing.split("\n").filter { it.isNotBlank() }.toMutableList()
        for (line in incoming.split("\n")) {
            if (line.isBlank() || !line.contains("=")) {
                continue
            }
            val key = line.substringBefore("=")
            val index = lines.indexOfFirst { it.startsWith(key + "=") }
            if (index >= 0) {
                lines[index] = line
            } else {
                lines.add(line)
            }
        }
        return lines.joinToString("\n") + "\n"
    }

    /** 把当前生效的供应商/模型写进 hermes 配置（config.yaml + .env），并同步到 hermes home。 */
    fun applyActive(context: Context) {
        val list = loadProviders(context)
        val id = activeId(context)
        val provider = list.firstOrNull { it.id == id } ?: list.firstOrNull()
        if (provider == null) {
            clearProviders(context)
            return
        }
        val activeModel = provider.models.firstOrNull { it.name == provider.model }
        val modelName = provider.model.ifBlank { activeModel?.name ?: provider.models.firstOrNull()?.name ?: "" }
        val baseUrl = normalizeBase(provider.baseUrl, provider.type)
        val content =
            buildString {
                append("HERMES_MODEL=").append(modelName).append("\n")
                append("OPENAI_API_KEY=").append(provider.apiKey).append("\n")
                when (provider.type) {
                    "anthropic" -> {
                        append("ANTHROPIC_API_KEY=").append(provider.apiKey).append("\n")
                        append("ANTHROPIC_BASE_URL=").append(baseUrl).append("\n")
                    }

                    "deepseek" -> {
                        append("DEEPSEEK_API_KEY=").append(provider.apiKey).append("\n")
                        append("DEEPSEEK_BASE_URL=").append(baseUrl).append("\n")
                    }

                    "openrouter" -> {
                        append("OPENROUTER_API_KEY=").append(provider.apiKey).append("\n")
                        append("OPENROUTER_BASE_URL=").append(baseUrl).append("\n")
                    }

                    "zai" -> {
                        append("GLM_API_KEY=").append(provider.apiKey).append("\n")
                        append("GLM_BASE_URL=").append(baseUrl).append("\n")
                    }

                    "kimi" -> {
                        append("KIMI_API_KEY=").append(provider.apiKey).append("\n")
                        append("KIMI_BASE_URL=").append(baseUrl).append("\n")
                    }

                    "alibaba" -> {
                        append("DASHSCOPE_API_KEY=").append(provider.apiKey).append("\n")
                        append("DASHSCOPE_BASE_URL=").append(baseUrl).append("\n")
                    }

                    else -> {
                        append("OPENAI_BASE_URL=").append(baseUrl).append("\n")
                    }
                }
            }
        val envFile = File(context.filesDir, "hermes.env")
        val home = LocalBackend.homeDir(context)
        val rootfsHome = File(LocalBackend.runtimeDir(context), "rootfs/root/.hermes")
        val mergedEnv =
            mergeEnv(
                suReadFirst(context, home.absolutePath + "/.env", rootfsHome.absolutePath + "/.env"),
                content,
            )
        envFile.writeText(mergedEnv)
        val cfgTmp = File(context.filesDir, "hermes-config.yaml")
        val values =
            linkedMapOf(
                "default" to modelName.trim(),
                "provider" to provider.id,
                "base_url" to baseUrl,
                "api_key" to provider.apiKey.trim(),
                "api_mode" to apiModeFor(provider.type),
            )
        if (activeModel != null && activeModel.contextK > 0) {
            values["context_length"] = (activeModel.contextK * 1024).toString()
        }
        val cfgText =
            suReadFirst(
                context,
                home.absolutePath + "/config.yaml",
                rootfsHome.absolutePath + "/config.yaml",
            )
        val cfgWithProviders = replaceTopSection(cfgText, "providers", buildProvidersSection(list))
        cfgTmp.writeText(
            mergeCompressionThreshold(mergeModelBlock(cfgWithProviders, values), activeModel?.summaryPct ?: 0),
        )
        // hermes home 属主是 root，普通写入会失败：写到 filesDir 再由 su 拷进去
        // 同时写 hermes_home 和 rootfs/root/.hermes（bind 挂载失败时实际生效的是后者）
        val envMergedTmp = File(context.filesDir, "hermes-env.merged")
        envMergedTmp.writeText(mergedEnv)
        val homePath = home.absolutePath
        val rfsPath = rootfsHome.absolutePath
        val cmd =
            "mkdir -p '" + homePath + "' '" + rfsPath + "' && " +
                "cp '" + envMergedTmp.absolutePath + "' '" + homePath + "/.env' && " +
                "chmod 644 '" + homePath + "/.env' && " +
                "cp '" + envMergedTmp.absolutePath + "' '" + rfsPath + "/.env' && " +
                "chmod 644 '" + rfsPath + "/.env' && " +
                "cp '" + cfgTmp.absolutePath + "' '" + homePath + "/config.yaml' && " +
                "chmod 644 '" + homePath + "/config.yaml' && " +
                "cp '" + cfgTmp.absolutePath + "' '" + rfsPath + "/config.yaml' && " +
                "chmod 644 '" + rfsPath + "/config.yaml'"
        val res = LocalBackend.runSuResult(context, cmd)
        LocalBackend.log(
            context,
            "config: model=" + modelName + " provider=" + provider.id + " base=" + baseUrl +
                " sync rc=" + res.code + " " + res.output.take(160),
        )
    }

    /**
     * 把当前模型的「总结阈值 (%)」写进 config.yaml 的 compression.threshold（0-1 比例），
     * 并把 compression.checkpoint_required 关掉（没有支持 checkpoint 的 memory provider 时
     * 开着它 hermes 会拒绝任何压缩，报 compression_checkpoint_required）。
     */
    private fun mergeCompressionThreshold(
        yaml: String,
        pct: Int,
    ): String {
        val lines = if (yaml.isEmpty()) mutableListOf<String>() else yaml.split("\n").toMutableList()
        while (lines.isNotEmpty() && lines[lines.size - 1].isBlank()) {
            lines.removeAt(lines.size - 1)
        }
        val ratio = if (pct > 0) String.format(java.util.Locale.US, "%.2f", pct / 100.0) else null
        val start = lines.indexOfFirst { it.trimEnd() == "compression:" }
        if (start < 0) {
            if (lines.isNotEmpty()) {
                lines.add("")
            }
            lines.add("compression:")
            lines.add("  checkpoint_required: false")
            if (ratio != null) {
                lines.add("  threshold: " + ratio)
            }
            return lines.joinToString("\n") + "\n"
        }
        var end = start + 1
        while (end < lines.size && (lines[end].isBlank() || lines[end].startsWith(" "))) {
            end++
        }
        fun findKey(name: String): Int =
            (start + 1 until end).firstOrNull {
                val line = lines[it]
                line.startsWith("  ") && !line.startsWith("   ") && line.trimStart().startsWith(name + ":")
            } ?: -1
        val thresholdIdx = findKey("threshold")
        val checkpointIdx = findKey("checkpoint_required")
        if (ratio != null && thresholdIdx >= 0) {
            lines[thresholdIdx] = "  threshold: " + ratio
        }
        if (checkpointIdx >= 0) {
            lines[checkpointIdx] = "  checkpoint_required: false"
        }
        var insertAt = end
        if (ratio != null && thresholdIdx < 0) {
            lines.add(insertAt, "  threshold: " + ratio)
            insertAt++
        }
        if (checkpointIdx < 0) {
            lines.add(insertAt, "  checkpoint_required: false")
        }
        return lines.joinToString("\n") + "\n"
    }

    /** 配置全删光时把 config.yaml 的 providers: 段清空，避免残留已删除的端点。 */
    private fun clearProviders(context: Context) {
        val home = LocalBackend.homeDir(context)
        val rootfsHome = File(LocalBackend.runtimeDir(context), "rootfs/root/.hermes")
        val cfgText =
            suReadFirst(
                context,
                home.absolutePath + "/config.yaml",
                rootfsHome.absolutePath + "/config.yaml",
            )
        val tmp = File(context.filesDir, "hermes-config.yaml")
        tmp.writeText(replaceTopSection(cfgText, "providers", "providers: {}\n"))
        val cmd =
            "cp '" + tmp.absolutePath + "' '" + home.absolutePath + "/config.yaml' && " +
                "chmod 644 '" + home.absolutePath + "/config.yaml' && " +
                "cp '" + tmp.absolutePath + "' '" + rootfsHome.absolutePath + "/config.yaml' && " +
                "chmod 644 '" + rootfsHome.absolutePath + "/config.yaml'"
        LocalBackend.runSuResult(context, cmd)
    }

    /** 顶层块（如 providers:）整体替换成生成内容。 */
    private fun replaceTopSection(
        yaml: String,
        sectionName: String,
        sectionText: String,
    ): String {
        val lines = yaml.split("\n").toMutableList()
        val out = mutableListOf<String>()
        var skipping = false
        for (line in lines) {
            if (line.trimEnd() == sectionName + ":") {
                skipping = true
                continue
            }
            if (skipping) {
                if (line.startsWith(" ") || line.isBlank()) {
                    continue
                }
                skipping = false
            }
            out.add(line)
        }
        while (out.isNotEmpty() && out[out.size - 1].isBlank()) {
            out.removeAt(out.size - 1)
        }
        if (out.isNotEmpty()) {
            out.add("")
        }
        return out.joinToString("\n") + "\n" + sectionText
    }

    /** 把 app 里所有配置写成 hermes 的 providers: 命名自定义端点（模型页可共存、可切换）。 */
    private fun buildProvidersSection(providers: List<Provider>): String {
        val sb = StringBuilder("providers:\n")
        for (p in providers) {
            sb.append("  ").append(p.id).append(":\n")
            sb.append("    name: ").append(yamlQuote(p.name.ifBlank { p.id })).append("\n")
            sb.append("    base_url: ").append(yamlQuote(normalizeBase(p.baseUrl, p.type))).append("\n")
            sb.append("    model: ").append(yamlQuote(p.model)).append("\n")
            sb.append("    api_mode: ").append(apiModeFor(p.type)).append("\n")
            sb.append("    discover_models: false\n")
            if (p.apiKey.isNotBlank()) {
                sb.append("    api_key: ").append(yamlQuote(p.apiKey.trim())).append("\n")
            }
            sb.append("    models:\n")
            val names = p.models.map { it.name }.ifEmpty { listOf(p.model) }
            for (name in names) {
                if (name.isNotBlank()) {
                    sb.append("      ").append(yamlQuote(name)).append(": {}\n")
                }
            }
        }
        return sb.toString()
    }

    private fun mergeModelBlock(
        yaml: String,
        values: LinkedHashMap<String, String>,
    ): String {
        val lines = if (yaml.isEmpty()) mutableListOf<String>() else yaml.split("\n").toMutableList()
        while (lines.isNotEmpty() && lines[lines.size - 1].isBlank()) {
            lines.removeAt(lines.size - 1)
        }
        val start = lines.indexOfFirst { it.trimEnd() == "model:" }
        if (start < 0) {
            if (lines.isNotEmpty()) {
                lines.add("")
            }
            lines.add("model:")
            for ((key, value) in values) {
                lines.add("  " + key + ": " + yamlQuote(value))
            }
            return lines.joinToString("\n") + "\n"
        }
        var end = start + 1
        while (end < lines.size) {
            val line = lines[end]
            if (line.isNotBlank() && !line.startsWith(" ")) {
                break
            }
            end++
        }
        val remaining = values.toMutableMap()
        for (i in start + 1 until end) {
            val line = lines[i]
            val isDirectChild = line.startsWith("  ") && !line.startsWith("   ") && line.contains(":")
            if (isDirectChild) {
                val key = line.trimStart().substringBefore(":").trim()
                val value = remaining.remove(key)
                if (value != null) {
                    lines[i] = "  " + key + ": " + yamlQuote(value)
                }
            }
        }
        var insertAt = end
        for ((key, value) in remaining) {
            lines.add(insertAt, "  " + key + ": " + yamlQuote(value))
            insertAt++
        }
        return lines.joinToString("\n") + "\n"
    }

    private fun yamlQuote(value: String): String {
        if (value.isNotEmpty() && value.all { it.isDigit() }) {
            return value
        }
        return "\"" + value.replace("\\", "\\\\").replace("\"", "\\\"") + "\""
    }
}
