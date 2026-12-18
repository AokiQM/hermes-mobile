package com.m57.hermescontrol.util

import android.content.Context
import org.json.JSONArray
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder

/** 动态英文文案（技能描述等）用 Google Translate 公共端点翻成中文，带缓存。 */
object Translator {
    private const val PREF = "ui_translations"

    fun needsTranslation(text: String): Boolean {
        if (text.isBlank()) {
            return false
        }
        if (text.any { it in '\u4e00'..'\u9fff' }) {
            return false
        }
        return text.any { it.isLetter() }
    }

    private fun cacheKey(text: String): String =
        text.length.toString() + "_" + Integer.toHexString(text.hashCode())

    fun translate(
        context: Context,
        text: String,
    ): String {
        if (!needsTranslation(text)) {
            return text
        }
        val prefs = context.getSharedPreferences(PREF, Context.MODE_PRIVATE)
        val key = cacheKey(text)
        val cached = prefs.getString(key, null)
        if (!cached.isNullOrBlank()) {
            return cached
        }
        val out = fetch(text) ?: return text
        prefs.edit().putString(key, out).apply()
        return out
    }

    private fun fetch(text: String): String? {
        try {
            val query = URLEncoder.encode(text, "UTF-8")
            val endpoint =
                "https://translate.googleapis.com/translate_a/single" +
                    "?client=gtx&sl=auto&tl=zh-CN&dt=t&q=" + query
            val connection = URL(endpoint).openConnection() as HttpURLConnection
            connection.connectTimeout = 5000
            connection.readTimeout = 8000
            connection.setRequestProperty("User-Agent", "Mozilla/5.0")
            if (connection.responseCode !in 200..299) {
                return null
            }
            val body = connection.inputStream.bufferedReader().use { it.readText() }
            val segments = JSONArray(body).optJSONArray(0) ?: return null
            val sb = StringBuilder()
            for (i in 0 until segments.length()) {
                val seg = segments.optJSONArray(i) ?: continue
                sb.append(seg.optString(0))
            }
            return sb.toString().trim().ifBlank { null }
        } catch (e: Exception) {
            return null
        }
    }
}
