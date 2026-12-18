package com.m57.hermescontrol.backend

import android.content.Context
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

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
    private const val LOG_FILE = "backend.log"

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

    fun log(
        context: Context,
        line: String,
    ) {
        try {
            val file = File(context.filesDir, LOG_FILE)
            if (file.exists() && file.length() > 256 * 1024) {
                file.writeText("")
            }
            val stamp = SimpleDateFormat("MM-dd HH:mm:ss", Locale.US).format(Date())
            file.appendText(stamp + " " + line + "\n")
        } catch (e: Exception) {
        }
    }

    fun readLog(context: Context): String {
        val parts = mutableListOf<String>()
        try {
            val backend = File(context.filesDir, LOG_FILE)
            if (backend.exists()) {
                parts.add("== backend.log ==")
                parts.add(backend.readText().takeLast(3000))
            }
            val boot = File(context.filesDir, "boot.log")
            if (boot.exists()) {
                parts.add("== boot.log ==")
                parts.add(boot.readText().takeLast(3000))
            }
        } catch (e: Exception) {
        }
        return parts.joinToString("\n")
    }

    fun clearLog(context: Context) {
        File(context.filesDir, LOG_FILE).writeText("")
        File(context.filesDir, "boot.log").writeText("")
    }

    fun runtimeDir(context: Context): File = File(context.filesDir, "runtime_v2")

    fun homeDir(context: Context): File = File(context.filesDir, "hermes_home")

    fun binDir(context: Context): File = File(context.filesDir, "bin")

    fun isRuntimeInstalled(context: Context): Boolean {
        val rootfs = File(runtimeDir(context), "rootfs")
        if (!rootfs.isDirectory) {
            return false
        }
        // 注意：alpine 的 bin/sh 是指向 /bin/busybox 的绝对软链，App 未 chroot 时跟随它会
        // 落到 Android 自己的 /bin/busybox（不存在）而误判未安装；所以只查真实文件。
        val markers =
            listOf(
                "bin/busybox",
                "opt/hermes/pyproject.toml",
                "opt/venv/pyvenv.cfg",
            )
        if (markers.any { File(rootfs, it).exists() }) {
            return true
        }
        return File(rootfs, "bin").isDirectory && File(rootfs, "opt").isDirectory
    }

    fun isHttpOk(
        url: String,
        token: String,
    ): Boolean =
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

    data class SuResult(
        val code: Int,
        val output: String,
    )

    fun runSuResult(
        context: Context,
        command: String,
    ): SuResult {
        try {
            log(context, "su> " + command)
            val process = ProcessBuilder("su", "-c", command).redirectErrorStream(true).start()
            val out = process.inputStream.bufferedReader().readText()
            val code = process.waitFor()
            if (out.isNotBlank()) {
                log(context, "su< " + out.trim().take(800))
            }
            log(context, "su rc=" + code)
            return SuResult(code, out.trim())
        } catch (e: Exception) {
            log(context, "su error: " + e)
            return SuResult(-1, e.toString())
        }
    }

    fun runSu(
        context: Context,
        command: String,
    ): Int = runSuResult(context, command).code

    fun runSuString(
        context: Context,
        command: String,
    ): String {
        try {
            log(context, "su> " + command)
            val process = ProcessBuilder("su", "-c", command).redirectErrorStream(true).start()
            val out = process.inputStream.bufferedReader().readText()
            process.waitFor()
            log(context, "su< " + out.trim().take(800))
            return out.trim()
        } catch (e: Exception) {
            log(context, "su error: " + e)
            return ""
        }
    }

    fun start(context: Context): Int {
        ensureScripts(context)
        if (!isRuntimeInstalled(context)) {
            return -2
        }
        state = State.STARTING
        val script = scriptFile(context, "boot.sh")
        val command = "nohup sh '" + script.absolutePath + "' >/dev/null 2>&1 &"
        var lastCode = 0
        for (attempt in 1..5) {
            log(context, "start attempt " + attempt + "/5")
            lastCode = runSu(context, command)
            if (lastCode != 0) {
                log(context, "start attempt " + attempt + " su rc=" + lastCode)
                Thread.sleep(1500)
                continue
            }
            var waited = 0
            while (waited < 25000) {
                Thread.sleep(1000)
                waited += 1000
                if (isHttpOk(BASE_URL + "/api/status", token(context))) {
                    state = State.RUNNING
                    log(context, "start ok on attempt " + attempt)
                    return 0
                }
            }
            log(context, "start attempt " + attempt + " not ready in 25s")
            runSu(context, "sh '" + scriptFile(context, "stop.sh").absolutePath + "'")
            Thread.sleep(1000)
        }
        refreshState(context)
        log(context, "start failed after 5 attempts, last su rc=" + lastCode)
        return if (lastCode != 0) lastCode else -3
    }

    fun stop(context: Context): Int {
        val code = runSu(context, "sh '" + scriptFile(context, "stop.sh").absolutePath + "'")
        refreshState(context)
        return code
    }
}
