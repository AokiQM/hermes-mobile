package com.m57.hermescontrol.backend

import android.content.Context
import java.io.File
import java.net.HttpURLConnection
import java.net.URL

/** 本地 Hermes 后端的运行时状态与启停控制。 */
object LocalBackend {
    const val PORT = 9120
    const val BASE_URL = "http://127.0.0.1:9120"

    enum class State {
        NOT_INSTALLED,
        STOPPED,
        STARTING,
        RUNNING,
        ERROR,
    }

    @Volatile
    var state: State = State.STOPPED
        private set

    private const val PREF = "backend_console"
    private const val TOKEN_KEY = "session_token"

    fun token(context: Context): String {
        val prefs = context.getSharedPreferences(PREF, Context.MODE_PRIVATE)
        val existing = prefs.getString(TOKEN_KEY, null)
        if (!existing.isNullOrBlank()) {
            return existing
        }
        val bytes = ByteArray(24)
        java.security.SecureRandom().nextBytes(bytes)
        val generated =
            android.util.Base64.encodeToString(
                bytes,
                android.util.Base64.URL_SAFE or android.util.Base64.NO_WRAP or android.util.Base64.NO_PADDING,
            )
        prefs.edit().putString(TOKEN_KEY, generated).apply()
        return generated
    }

    fun runtimeDir(context: Context): File = File(context.filesDir, "runtime")

    fun homeDir(context: Context): File = File(context.filesDir, "hermes_home")

    fun binDir(context: Context): File = File(context.filesDir, "bin")

    fun isRuntimeInstalled(context: Context): Boolean {
        val runtime = runtimeDir(context)
        return File(runtime, "proot").exists() && File(runtime, "rootfs").exists()
    }

    fun isHttpOk(url: String, token: String): Boolean =
        try {
            val connection = URL(url).openConnection() as HttpURLConnection
            connection.connectTimeout = 1500
            connection.readTimeout = 1500
            connection.setRequestProperty("Authorization", "Bearer " + token)
            connection.responseCode == 200
        } catch (e: Exception) {
            false
        }

    fun refreshState(context: Context) {
        state =
            when {
                !isRuntimeInstalled(context) -> State.NOT_INSTALLED
                isHttpOk(BASE_URL + "/api/status", token(context)) -> State.RUNNING
                else -> State.STOPPED
            }
    }

    fun scriptFile(
        context: Context,
        name: String,
    ): File = File(binDir(context), name)

    fun ensureScripts(context: Context) {
        val bin = binDir(context)
        if (!bin.exists()) {
            bin.mkdirs()
        }
        File(context.filesDir, "token").writeText(token(context))
        for (name in listOf("boot.sh", "stop.sh", "update.sh")) {
            val source = context.assets.open("backend/" + name)
            val text =
                source.bufferedReader().use {
                    it.readText()
                }
            val file = File(bin, name)
            if (!file.exists() || file.readText() != text) {
                file.writeText(text)
            }
        }
    }

    fun runSu(command: String): Int =
        try {
            val process = ProcessBuilder("su", "-c", command).redirectErrorStream(true).start()
            process.inputStream.bufferedReader().readText()
            process.waitFor()
        } catch (e: Exception) {
            -1
        }

    fun runSuString(command: String): String =
        try {
            val process = ProcessBuilder("su", "-c", command).redirectErrorStream(true).start()
            val out = process.inputStream.bufferedReader().readText()
            process.waitFor()
            out.trim()
        } catch (e: Exception) {
            ""
        }

    fun start(context: Context): Int {
        ensureScripts(context)
        if (!isRuntimeInstalled(context)) {
            return -2
        }
        state = State.STARTING
        val script = scriptFile(context, "boot.sh")
        val command = "nohup sh '" + script.absolutePath + "' >/dev/null 2>&1 &"
        val code = runSu(command)
        var waited = 0
        while (waited < 30000) {
            Thread.sleep(1000)
            waited += 1000
            if (isHttpOk(BASE_URL + "/api/status", token(context))) {
                break
            }
        }
        refreshState(context)
        return code
    }

    fun stop(context: Context): Int {
        val code = runSu("sh '" + scriptFile(context, "stop.sh").absolutePath + "'")
        refreshState(context)
        return code
    }
}
