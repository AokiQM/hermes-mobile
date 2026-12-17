package com.m57.hermescontrol.console

import android.app.Activity
import android.graphics.Color
import android.graphics.Typeface
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.ViewGroup
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import java.io.File
import java.net.HttpURLConnection
import java.net.URL

/**
 * Hermes 后端控制台。
 *
 * 负责：配置模型/API Key、启动/停止本地 Hermes 后端、更新 Hermes 版本、查看状态与日志。
 * 后端运行时（proot + rootfs + python + hermes）放在 filesDir/runtime 下，
 * 控制台只调用 filesDir/bin 下的 boot.sh / stop.sh / update.sh。
 */
class BackendConsoleActivity : Activity() {
    private val ui = Handler(Looper.getMainLooper())

    private lateinit var logView: TextView
    private lateinit var statusView: TextView
    private lateinit var modelEdit: EditText
    private lateinit var keyEdit: EditText
    private lateinit var baseUrlEdit: EditText
    private lateinit var versionEdit: EditText

    private val base = "http://127.0.0.1:9120"
    private val token = "hermes-nono-2026"

    private fun log(message: String) {
        ui.post {
            logView.append("\n" + message)
        }
    }

    private fun sh(
        script: String,
        block: (Int, String) -> Unit,
    ) {
        Thread {
            try {
                val process =
                    try {
                        ProcessBuilder("su", "-c", script).redirectErrorStream(true).start()
                    } catch (e: Exception) {
                        ProcessBuilder("sh", "-c", script).redirectErrorStream(true).start()
                    }
                val out = process.inputStream.bufferedReader().readText()
                val code = process.waitFor()
                block(code, out.trim().takeLast(4000))
            } catch (e: Exception) {
                block(-1, e.toString())
            }
        }.start()
    }

    private fun status() {
        Thread {
            try {
                val connection = URL("$base/api/status").openConnection() as HttpURLConnection
                connection.connectTimeout = 1500
                connection.readTimeout = 1500
                connection.setRequestProperty("Authorization", "Bearer $token")
                val code = connection.responseCode
                val stream = if (code == 200) connection.inputStream else connection.errorStream
                val body = stream?.bufferedReader()?.readText().orEmpty()
                ui.post {
                    statusView.text = "HTTP $code  " + body.take(200)
                }
            } catch (e: Exception) {
                ui.post {
                    statusView.text = "后端未运行: " + e.message
                }
            }
        }.start()
    }

    private fun button(
        label: String,
        onClick: () -> Unit,
    ): Button {
        val button = Button(this)
        button.text = label
        button.setOnClickListener {
            onClick()
        }
        return button
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        ensureScripts()

        val root = LinearLayout(this)
        root.orientation = LinearLayout.VERTICAL
        root.setPadding(48, 96, 48, 48)

        val title = TextView(this)
        title.text = "Hermes 后端控制台"
        title.textSize = 22f
        title.setTypeface(null, Typeface.BOLD)
        root.addView(title)

        statusView = TextView(this)
        statusView.text = "状态：点击刷新"
        statusView.textSize = 14f
        statusView.setPadding(0, 16, 0, 16)
        root.addView(statusView)

        modelEdit = EditText(this)
        modelEdit.hint = "模型（如 deepseek-chat）"
        keyEdit = EditText(this)
        keyEdit.hint = "API Key"
        baseUrlEdit = EditText(this)
        baseUrlEdit.hint = "Base URL（可留空）"
        versionEdit = EditText(this)
        versionEdit.hint = "要更新的 Hermes 版本/tag（留空=最新 main）"
        root.addView(modelEdit)
        root.addView(keyEdit)
        root.addView(baseUrlEdit)
        root.addView(versionEdit)

        val row1 = LinearLayout(this)
        row1.orientation = LinearLayout.HORIZONTAL
        row1.addView(button("刷新状态") { status() })
        row1.addView(button("保存配置") { saveConfig() })
        root.addView(row1)

        val row2 = LinearLayout(this)
        row2.orientation = LinearLayout.HORIZONTAL
        row2.addView(button("启动后端") { runScript("boot.sh", "", "启动") })
        row2.addView(button("停止后端") { runScript("stop.sh", "", "停止") })
        root.addView(row2)

        val row3 = LinearLayout(this)
        row3.orientation = LinearLayout.HORIZONTAL
        row3.addView(button("更新 Hermes") { runScript("update.sh", versionEdit.text.toString().trim(), "更新") })
        root.addView(row3)

        logView = TextView(this)
        logView.textSize = 12f
        logView.setTextColor(Color.DKGRAY)
        logView.setPadding(0, 16, 0, 0)
        val scroll = ScrollView(this)
        scroll.layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f)
        scroll.addView(logView)
        root.addView(scroll)

        setContentView(root)
        loadConfig()
        status()
    }

    private fun ensureScripts() {
        val bin = File(filesDir, "bin")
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

    private fun envFile(): File = File(filesDir, "hermes.env")

    private fun loadConfig() {
        val file = envFile()
        if (!file.exists()) {
            return
        }
        for (line in file.readLines()) {
            val i = line.indexOf('=')
            if (i <= 0) {
                continue
            }
            when (line.substring(0, i).trim()) {
                "MODEL" -> modelEdit.setText(line.substring(i + 1).trim())
                "API_KEY" -> keyEdit.setText(line.substring(i + 1).trim())
                "BASE_URL" -> baseUrlEdit.setText(line.substring(i + 1).trim())
            }
        }
    }

    private fun saveConfig() {
        val envLines =
            listOf(
                "MODEL=" + modelEdit.text,
                "API_KEY=" + keyEdit.text,
                "BASE_URL=" + baseUrlEdit.text,
            )
        envFile().writeText(envLines.joinToString("\n") + "\n")
        log("已保存到 " + envFile().absolutePath)
    }

    private fun runScript(
        name: String,
        arg: String,
        what: String,
    ) {
        val script = File(File(filesDir, "bin"), name)
        if (!script.exists()) {
            log("[$what] 缺少运行脚本: " + script.absolutePath + "（运行时尚未部署）")
            return
        }
        log("[$what] 执行 $name $arg...")
        sh("sh '" + script.absolutePath + "' '" + arg + "'") { code, out ->
            log("[$what] rc=$code")
            if (out.isNotBlank()) {
                log(out)
            }
            status()
        }
    }

    companion object {
        private const val BOOT_SH = """
#!/system/bin/sh
D=$(cd "$(dirname "$0")/.." && pwd)
R="$D/runtime"
H="$D/hermes_home"
[ -d "$H" ] || mkdir -p "$H"
[ -x "$R/proot" ] || { echo "runtime missing: $R/proot"; exit 2; }
export HERMES_HOME="$H"
export HERMES_DASHBOARD_SESSION_TOKEN=hermes-nono-2026
if [ -f "$D/hermes.env" ]; then set -a; . "$D/hermes.env"; set +a; fi
exec "$R/proot" -0 -r "$R/rootfs" -b /proc -b /dev -b /sys -b "$H:/root/.hermes" -w /root /opt/venv/bin/hermes serve --host 127.0.0.1 --port 9120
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
echo "update to $V..."
"$R/proot" -0 -r "$R/rootfs" -b /proc -b /dev -b /sys -w /root /opt/hermes/bin/sh -c \
  "cd /opt/hermes && git fetch --depth 1 origin $V && git checkout FETCH_HEAD && /opt/venv/bin/pip install -e ." || exit 1
echo updated
"""
    }
}
