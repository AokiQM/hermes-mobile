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

    fun testConnection(provider: Provider): Boolean {
        return try {
            val base = provider.baseUrl.trimEnd('/')
            val connection = URL(base + "/models").openConnection() as HttpURLConnection
            connection.connectTimeout = 4000
            connection.readTimeout = 4000
            connection.setRequestProperty("Authorization", "Bearer " + provider.apiKey)
            connection.responseCode in 200..299
        } catch (e: Exception) {
            false
        }
    }

    /** 把当前生效的供应商写进 hermes 的环境文件（boot.sh 会读）。 */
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
    }
}
