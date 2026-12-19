package com.m57.hermescontrol.backend

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.net.HttpURLConnection
import java.net.URL

/** Hermes 版本查询与更新（GitHub releases）。 */
object HermesUpdater {
    private const val API_BASE = "https://api.github.com/repos/NousResearch/hermes-agent"

    data class Latest(
        val tag: String,
        val error: String,
    )

    fun installedVersion(context: Context): String {
        try {
            if (!LocalBackend.isRuntimeInstalled(context)) {
                return ""
            }
            val toml = File(LocalBackend.runtimeDir(context), "rootfs/opt/hermes/pyproject.toml").absolutePath
            val text = LocalBackend.runSuString(context, "cat '" + toml + "' 2>/dev/null")
            if (text.isEmpty()) {
                return ""
            }
            val regex = Regex("(?m)^version\\s*=\\s*\"([^\"]+)\"")
            return regex.find(text)?.groupValues?.get(1) ?: ""
        } catch (e: Exception) {
            return ""
        }
    }

    fun fetchLatest(): Latest {
        try {
            val text = get(API_BASE + "/releases/latest")
            val tag = JSONObject(text).optString("tag_name")
            return Latest(tag, if (tag.isBlank()) "没有找到 release" else "")
        } catch (e: Exception) {
            return Latest("", e.javaClass.simpleName + ": " + (e.message ?: ""))
        }
    }

    fun fetchVersions(): List<String> {
        val list = mutableListOf<String>()
        try {
            val text = get(API_BASE + "/releases?per_page=30")
            val array = JSONArray(text)
            for (i in 0 until array.length()) {
                val tag = array.getJSONObject(i).optString("tag_name")
                if (tag.startsWith("v") && !tag.startsWith("waived")) {
                    list.add(tag)
                }
            }
        } catch (e: Exception) {
            // 拉不到就走内置列表
        }
        if (list.isEmpty()) {
            return FALLBACK_VERSIONS
        }
        list.add(0, "main")
        return list
    }

    private val FALLBACK_VERSIONS =
        listOf("main", "v1.0.6", "v1.0.5", "v1.0.4", "v1.0.3", "v1.0.2", "v1.0.1", "v1.0.0")

    fun update(
        context: Context,
        version: String,
    ): String {
        LocalBackend.ensureScripts(context)
        val script = LocalBackend.scriptFile(context, "update.sh")
        val ver = if (version.isBlank()) "main" else version.trim()
        return LocalBackend.runSuString(context, "sh '" + script.absolutePath + "' '" + ver + "'")
    }

    private fun get(url: String): String {
        var lastError: Exception? = null
        for (attempt in 1..2) {
            try {
                return getOnce(url)
            } catch (e: Exception) {
                lastError = e
            }
        }
        throw lastError ?: IllegalStateException("http failed")
    }

    private fun getOnce(url: String): String {
        val connection = URL(url).openConnection() as HttpURLConnection
        connection.connectTimeout = 8000
        connection.readTimeout = 10000
        connection.setRequestProperty("Accept", "application/vnd.github+json")
        connection.setRequestProperty("User-Agent", "HermesMobile")
        val code = connection.responseCode
        if (code !in 200..299) {
            throw IllegalStateException("HTTP " + code)
        }
        return connection.inputStream.bufferedReader().use { it.readText() }
    }
}
