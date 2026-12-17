package com.m57.hermescontrol.backend

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.net.HttpURLConnection
import java.net.URL

/** 一个模型供应商（含自定义中转站）。 */
data class Provider(
    val id: String,
    val name: String,
    val baseUrl: String,
    val apiKey: String,
    val model: String,
)

data class TestResult(
    val ok: Boolean,
    val detail: String,
)

data class ModelsResult(
    val models: List<String>,
    val detail: String,
)

/** 前端直接读写 hermes 配置：多供应商、当前生效项、连通性测试。 */
object ConfigAssistant {
    private const val FILE_NAME = "providers.json"
    private const val PREF_NAME = "backend_console"
    private const val KEY_ACTIVE = "active_provider"

    private fun store(context: Context): File = File(context.filesDir, FILE_NAME)

    fun loadProviders(context: Context): MutableList<Provider> {
        val list = mutableListOf<Provider>()
        val file = store(context)
        if (!file.exists()) {
            return list
        }
        try {
            val array = JSONArray(file.readText())
            for (i in 0 until array.length()) {
                val obj = array.getJSONObject(i)
                list.add(
                    Provider(
                        id = obj.optString("id"),
                        name = obj.optString("name"),
                        baseUrl = obj.optString("baseUrl"),
                        apiKey = obj.optString("apiKey"),
                        model = obj.optString("model"),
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

    fun testConnection(provider: Provider): TestResult {
        val started = System.currentTimeMillis()
        try {
            val base = provider.baseUrl.trim().trimEnd('/')
            if (base.isEmpty()) {
                return TestResult(false, "Base URL 为空")
            }
            val connection = URL(base + "/models").openConnection() as HttpURLConnection
            connection.connectTimeout = 6000
            connection.readTimeout = 8000
            connection.setRequestProperty("Authorization", "Bearer " + provider.apiKey)
            val code = connection.responseCode
            val ms = System.currentTimeMillis() - started
            if (code in 200..299) {
                return TestResult(true, "连接成功 · " + ms + "ms")
            }
            val body = errorBody(connection)
            val tail = if (body.isNotBlank()) " · " + body.take(120) else ""
            return TestResult(false, "HTTP " + code + tail)
        } catch (e: Exception) {
            return TestResult(false, e.javaClass.simpleName + ": " + (e.message ?: ""))
        }
    }

    fun fetchModels(provider: Provider): ModelsResult {
        try {
            val base = provider.baseUrl.trim().trimEnd('/')
            if (base.isEmpty()) {
                return ModelsResult(emptyList(), "Base URL 为空")
            }
            val connection = URL(base + "/models").openConnection() as HttpURLConnection
            connection.connectTimeout = 6000
            connection.readTimeout = 10000
            connection.setRequestProperty("Authorization", "Bearer " + provider.apiKey)
            val code = connection.responseCode
            if (code !in 200..299) {
                return ModelsResult(emptyList(), "HTTP " + code)
            }
            val text = connection.inputStream.bufferedReader().use { it.readText() }
            val array = JSONObject(text).optJSONArray("data")
            val ids = mutableListOf<String>()
            if (array != null) {
                for (i in 0 until array.length()) {
                    val id = array.optJSONObject(i)?.optString("id") ?: ""
                    if (id.isNotBlank()) {
                        ids.add(id)
                    }
                }
            }
            ids.sort()
            val detail = if (ids.isEmpty()) "接口没有返回模型" else "共 " + ids.size + " 个模型"
            return ModelsResult(ids, detail)
        } catch (e: Exception) {
            return ModelsResult(emptyList(), e.javaClass.simpleName + ": " + (e.message ?: ""))
        }
    }

    private fun errorBody(connection: HttpURLConnection): String =
        try {
            connection.errorStream?.bufferedReader()?.use { it.readText() } ?: ""
        } catch (e: Exception) {
            ""
        }

    /** 把当前生效的供应商写进 hermes 配置（config.yaml + .env，boot.sh 也会读 hermes.env）。 */
    fun applyActive(context: Context) {
        val list = loadProviders(context)
        val id = activeId(context)
        val provider = list.firstOrNull { it.id == id } ?: list.firstOrNull() ?: return
        val content =
            "OPENAI_BASE_URL=" + provider.baseUrl + "\n" +
                "OPENAI_API_KEY=" + provider.apiKey + "\n" +
                "HERMES_MODEL=" + provider.model + "\n"
        File(context.filesDir, "hermes.env").writeText(content)
        val home = LocalBackend.homeDir(context)
        if (!home.exists()) {
            home.mkdirs()
        }
        File(home, ".env").writeText(content)
        writeModelConfig(home, provider)
    }

    private fun writeModelConfig(
        home: File,
        provider: Provider,
    ) {
        val cfg = File(home, "config.yaml")
        val original = if (cfg.exists()) cfg.readText() else ""
        cfg.writeText(mergeModelBlock(original, provider))
    }

    private fun mergeModelBlock(
        yaml: String,
        provider: Provider,
    ): String {
        val values =
            linkedMapOf(
                "default" to provider.model.trim(),
                "provider" to "custom",
                "base_url" to provider.baseUrl.trim(),
                "api_key" to provider.apiKey.trim(),
            )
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

    private fun yamlQuote(value: String): String = "\"" + value.replace("\\", "\\\\").replace("\"", "\\\"") + "\""
}
