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
            val deps = File(context.filesDir, "deps.log")
            if (deps.exists()) {
                parts.add("== deps.log ==")
                parts.add(deps.readText().takeLast(3000))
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

    fun baseMarker(context: Context): File = File(context.filesDir, "base.ok")

    fun hermesMarker(context: Context): File = File(context.filesDir, "hermes.ok")

    fun isBaseInstalled(context: Context): Boolean {
        val rootfs = File(runtimeDir(context), "rootfs")
        if (!rootfs.isDirectory) {
            return false
        }
        // 标记 + 真实文件都要在；只认标记会被失败的重装留下“假已安装”状态
        return baseMarker(context).exists() && File(rootfs, "usr/local/bin/uv").exists()
    }

    fun isHermesInstalled(context: Context): Boolean = hermesMarker(context).exists()

    fun isRuntimeInstalled(context: Context): Boolean {
        val rootfs = File(runtimeDir(context), "rootfs")
        if (!rootfs.isDirectory) {
            return false
        }
        if (!isBaseInstalled(context)) {
            return false
        }
        if (hermesMarker(context).exists()) {
            return true
        }
        // 自愈：依赖已在后台装完、但写标记前 App 被更新/杀进程（标记缺失）
        val toml = File(rootfs, "opt/hermes/pyproject.toml")
        val launcher = File(rootfs, "opt/venv/bin/hermes")
        if (!toml.exists() || !launcher.exists() || launcher.length() <= 0) {
            return false
        }
        return try {
            hermesMarker(context).writeText("main")
            log(context, "runtime: marker self-healed (hermes installed, marker missing)")
            true
        } catch (e: Exception) {
            false
        }
    }

    fun httpStatus(
        url: String,
        token: String,
    ): String =
        try {
            val connection = URL(url).openConnection() as HttpURLConnection
            connection.connectTimeout = 1500
            connection.readTimeout = 1500
            connection.setRequestProperty("Authorization", "Bearer " + token)
            connection.responseCode.toString()
        } catch (e: Exception) {
            e.javaClass.simpleName + ": " + (e.message ?: "")
        }

    fun isHttpOk(
        url: String,
        token: String,
    ): Boolean = httpStatus(url, token) == "200"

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
        for (name in listOf("boot.sh", "stop.sh", "update.sh", "deps_install.sh")) {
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

    data class SuStreamResult(
        val code: Int,
        val output: String,
    )

    fun runSuStream(
        context: Context,
        command: String,
        onLine: (String) -> Unit,
    ): SuStreamResult {
        try {
            log(context, "su> " + command)
            val process = ProcessBuilder("su", "-c", command).redirectErrorStream(true).start()
            val reader = process.inputStream.bufferedReader()
            val all = StringBuilder()
            while (true) {
                val line = reader.readLine() ?: break
                all.append(line).append('\n')
                onLine(line)
            }
            val code = process.waitFor()
            val out = all.toString().trim()
            if (out.isNotBlank()) {
                log(context, "su< " + out.takeLast(800))
            }
            log(context, "su rc=" + code)
            return SuStreamResult(code, out)
        } catch (e: Exception) {
            log(context, "su error: " + e)
            return SuStreamResult(-1, e.toString())
        }
    }

    fun start(context: Context): Int {
        ensureScripts(context)
        log(context, "start: begin (runtime=" + isRuntimeInstalled(context) + ")")
        if (!isRuntimeInstalled(context)) {
            log(context, "start: runtime missing, abort")
            return -2
        }
        val tokenValue = token(context)
        val pre = httpStatus(BASE_URL + "/api/status", tokenValue)
        log(context, "start: precheck /api/status -> " + pre)
        if (pre == "200") {
            state = State.RUNNING
            log(context, "start: already running, skip launch")
            return 0
        }
        val stopScript = scriptFile(context, "stop.sh").absolutePath
        val cleanCode = runSu(context, "sh '" + stopScript + "'")
        log(context, "start: pre-clean old processes rc=" + cleanCode)
        state = State.STARTING
        val script = scriptFile(context, "boot.sh")
        val command = "nohup sh '" + script.absolutePath + "' >/dev/null 2>&1 &"
        var lastCode = 0
        for (attempt in 1..5) {
            log(context, "start attempt " + attempt + "/5: launch boot.sh")
            val res = runSuResult(context, command)
            lastCode = res.code
            if (lastCode != 0) {
                log(
                    context,
                    "start attempt " + attempt + " su failed rc=" + lastCode +
                        " out=" + res.output.take(200),
                )
                Thread.sleep(1500)
                continue
            }
            var waited = 0
            var lastProbe = ""
            while (waited < 25000) {
                Thread.sleep(1000)
                waited += 1000
                lastProbe = httpStatus(BASE_URL + "/api/status", tokenValue)
                if (lastProbe == "200") {
                    state = State.RUNNING
                    log(context, "start ok on attempt " + attempt + " after " + waited + "ms")
                    return 0
                }
            }
            log(context, "start attempt " + attempt + " not ready in 25s, last probe=" + lastProbe)
            runSu(context, "sh '" + stopScript + "'")
            Thread.sleep(1000)
        }
        refreshState(context)
        log(context, "start failed after 5 attempts, last su rc=" + lastCode)
        val bootTail = bootLogTail(context)
        if (bootTail.isNotBlank()) {
            log(context, "start failure boot.log tail: " + bootTail)
        }
        return if (lastCode != 0) lastCode else -3
    }

    private fun bootLogTail(context: Context): String =
        try {
            val file = File(context.filesDir, "boot.log")
            if (!file.exists()) "" else file.readText().takeLast(600).trim()
        } catch (e: Exception) {
            "boot.log read error: " + e
        }

    @Synchronized
    fun stop(context: Context): Int {
        ensureScripts(context)
        log(context, "stop: begin")
        val res = runSuResult(context, "sh '" + scriptFile(context, "stop.sh").absolutePath + "'")
        log(context, "stop: rc=" + res.code + " out=" + res.output.take(120))
        refreshState(context)
        if (state == State.RUNNING) {
            state = State.STOPPED
        }
        return res.code
    }
}
