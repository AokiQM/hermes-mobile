package com.m57.hermescontrol.backend

import android.content.Context
import java.io.File
import java.io.FileOutputStream
import java.net.HttpURLConnection
import java.net.URL

/** 下载/解压/校验/删除本地运行环境（proot + rootfs + hermes）。 */
object RuntimeInstaller {
    const val RUNTIME_URL =
        "https://github.com/AokiQM/hermes-mobile/releases/download/runtime-1/runtime.tar.gz"

    /** 发布时可把 sha256 填进来；空串表示跳过校验。 */
    const val EXPECTED_SHA256 = ""

    @Volatile
    var progress: Int = 0
        private set

    @Volatile
    var error: String? = null
        private set

    @Volatile
    var running: Boolean = false
        private set

    fun install(context: Context): Boolean {
        running = true
        progress = 0
        error = null
        val runtime = LocalBackend.runtimeDir(context)
        try {
            if (!runtime.exists()) {
                runtime.mkdirs()
            }
            val tar = File(context.filesDir, "runtime.tar.gz")
            download(RUNTIME_URL, tar)
            if (EXPECTED_SHA256.isNotEmpty()) {
                val sum = LocalBackend.runSuString("sha256sum '" + tar.absolutePath + "'")
                if (!sum.startsWith(EXPECTED_SHA256)) {
                    error = "sha256 mismatch: " + sum
                    running = false
                    return false
                }
            }
            val command = "tar -xzf '" + tar.absolutePath + "' -C '" + runtime.absolutePath + "'"
            val code = LocalBackend.runSu(command)
            LocalBackend.runSu("chmod 755 '" + runtime.absolutePath + "/proot'")
            tar.delete()
            if (!LocalBackend.isRuntimeInstalled(context)) {
                error = "runtime extract incomplete"
                running = false
                return false
            }
            progress = 100
            running = false
            return code == 0
        } catch (e: Exception) {
            error = e.toString()
            running = false
            return false
        }
    }

    private fun download(
        url: String,
        dest: File,
    ) {
        var downloaded = dest.length()
        val connection = URL(url).openConnection() as HttpURLConnection
        connection.connectTimeout = 10000
        connection.readTimeout = 15000
        if (downloaded > 0) {
            connection.setRequestProperty("Range", "bytes=" + downloaded + "-")
        }
        connection.connect()
        val total = connection.contentLengthLong + downloaded
        connection.inputStream.use { input ->
            FileOutputStream(dest, true).use { output ->
                val buffer = ByteArray(64 * 1024)
                while (true) {
                    val read = input.read(buffer)
                    if (read < 0) {
                        break
                    }
                    output.write(buffer, 0, read)
                    downloaded += read
                    if (total > 0) {
                        progress = (downloaded * 100 / total).toInt()
                    }
                }
            }
        }
    }

    fun delete(context: Context) {
        LocalBackend.runtimeDir(context).deleteRecursively()
    }
}
