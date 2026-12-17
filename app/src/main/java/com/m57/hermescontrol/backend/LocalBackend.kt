package com.m57.hermescontrol.backend

import android.content.Context
import java.io.File
import java.net.HttpURLConnection
import java.net.URL

/** 本地 Hermes 后端的运行时状态与启停控制。 */
object LocalBackend {
    const val PORT = 9120
    const val TOKEN = "hermes-nono-2026"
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

    fun runtimeDir(context: Context): File = File(context.filesDir, "runtime")

    fun homeDir(context: Context): File = File(context.filesDir, "hermes_home")

    fun binDir(context: Context): File = File(context.filesDir, "bin")

    fun isRuntimeInstalled(context: Context): Boolean {
        val runtime = runtimeDir(context)
        return File(runtime, "proot").exists() && File(runtime, "rootfs").exists()
    }

    fun isHttpOk(url: String): Boolean {
        return try {
            val connection = URL(url).openConnection() as HttpURLConnection
            connection.connectTimeout = 1500
            connection.readTimeout = 1500
            connection.setRequestProperty("Authorization", "Bearer " + TOKEN)
            connection.responseCode == 200
        } catch (e: Exception) {
            false
        }
    }

    fun refreshState(context: Context) {
        state =
            when {
                !isRuntimeInstalled(context) -> State.NOT_INSTALLED
                isHttpOk(BASE_URL + "/api/status") -> State.RUNNING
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
        val boot = File(bin, "boot.sh")
        if (!boot.exists()) {
            boot.writeText(BOOT_SH)
        }
        val stop = File(bin, "stop.sh")
        if (!stop.exists()) {
            stop.writeText(STOP_SH)
        }
        val update = File(bin, "update.sh")
        if (!update.exists()) {
            update.writeText(UPDATE_SH)
        }
    }

    fun runSu(command: String): Int {
        return try {
            val process = ProcessBuilder("su", "-c", command).redirectErrorStream(true).start()
            process.inputStream.bufferedReader().readText()
            process.waitFor()
        } catch (e: Exception) {
            -1
        }
    }

    fun start(context: Context): Int {
        ensureScripts(context)
        if (!isRuntimeInstalled(context)) {
            return -2
        }
        state = State.STARTING
        val script = scriptFile(context, "boot.sh")
        val code = runSu("nohup sh '" + script.absolutePath + "' >/dev/null 2>&1 &")
        Thread.sleep(1500)
        refreshState(context)
        return code
    }

    fun stop(context: Context): Int {
        val code = runSu("sh '" + scriptFile(context, "stop.sh").absolutePath + "'")
        refreshState(context)
        return code
    }

    private const val BOOT_SH = """
#!/system/bin/sh
D=$(cd "$(dirname "$0")/.." && pwd)
R="$D/runtime"
H="$D/hermes_home"
[ -d "$H" ] || mkdir -p "$H"
[ -x "$R/proot" ] || { echo "runtime missing"; exit 2; }
export HERMES_HOME="$H"
export HERMES_DASHBOARD_SESSION_TOKEN=hermes-nono-2026
if [ -f "$D/hermes.env" ]; then set -a; . "$D/hermes.env"; set +a; fi
exec "$R/proot" -0 -r "$R/rootfs" -b /proc -b /dev -b /sys -b "$H:/root/.hermes" -w /root \\
  /opt/venv/bin/hermes serve --host 127.0.0.1 --port 9120
"""

    private const val STOP_SH = """
#!/system/bin/sh
pkill -f hermes_cli || true
pkill -f "hermes serve" || true
pkill -f "hermes gateway" || true
echo stopped
"""

    private const val UPDATE_SH = """
#!/system/bin/sh
V="$1"
D=$(cd "$(dirname "$0")/.." && pwd)
R="$D/runtime"
[ -n "$V" ] || V=main
"$R/proot" -0 -r "$R/rootfs" -b /proc -b /dev -b /sys -w /root /bin/sh -c \\
  "cd /opt/hermes && git fetch --depth 1 origin $V && git checkout FETCH_HEAD && /opt/venv/bin/pip install -e ."
"""
}
