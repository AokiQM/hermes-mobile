package com.m57.hermescontrol.backend

import android.content.Context
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL

/** 下载/解压/校验/删除本地运行环境（alpine rootfs + python + hermes）。 */
object RuntimeInstaller {
    const val RUNTIME_URL =
        "https://github.com/AokiQM/hermes-mobile/releases/download/runtime-1/runtime.tar.gz"

    /** 发布时可把 sha256 填进来；空串表示跳过校验。 */
    const val EXPECTED_SHA256 = ""

    /** runtime.tar.gz 的精确字节数，用来判断下载是否完整。 */
    private const val EXPECTED_SIZE = 290950056L

    /** 直连 + 几个 GitHub 反向代理（国内网络直连 GitHub release 经常断流）。 */
    private val MIRRORS =
        listOf(
            "https://gh-proxy.com/" + RUNTIME_URL,
            "https://ghproxy.net/" + RUNTIME_URL,
            RUNTIME_URL,
            "https://ghfast.top/" + RUNTIME_URL,
            "https://github.moeyy.xyz/" + RUNTIME_URL,
        )

    @Volatile
    var progress: Int = 0
        private set

    @Volatile
    var status: String = ""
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
        status = ""
        error = null
        val runtime = LocalBackend.runtimeDir(context)
        try {
            if (!runtime.exists()) {
                runtime.mkdirs()
            }
            val tar = File(context.filesDir, "runtime.tar.gz")
            LocalBackend.log(context, "install: download start, existing=" + tar.length())
            download(context, tar)
            if (tar.length() != EXPECTED_SIZE) {
                error = "下载不完整（" + tar.length() + "/" + EXPECTED_SIZE + "），请重试"
                LocalBackend.log(context, "install: " + error)
                running = false
                return false
            }
            LocalBackend.log(context, "install: download done, size=" + tar.length())
            if (EXPECTED_SHA256.isNotEmpty()) {
                val sum = LocalBackend.runSuString(context, "sha256sum '" + tar.absolutePath + "'")
                if (!sum.startsWith(EXPECTED_SHA256)) {
                    error = "sha256 mismatch: " + sum
                    running = false
                    return false
                }
            }
            status = "解压中…"
            val command = "tar -xzf '" + tar.absolutePath + "' -C '" + runtime.absolutePath + "'"
            val code = LocalBackend.runSu(context, command)
            if (code != 0) {
                tar.delete()
                error = "解压失败（压缩包可能损坏），请重试安装"
                running = false
                return false
            }
            tar.delete()
            if (!LocalBackend.isRuntimeInstalled(context)) {
                error = "runtime extract incomplete"
                running = false
                return false
            }
            progress = 100
            status = ""
            LocalBackend.log(context, "install: done")
            running = false
            return true
        } catch (e: Exception) {
            LocalBackend.log(context, "install failed: " + e)
            error = e.toString()
            running = false
            return false
        }
    }

    private fun download(
        context: Context,
        dest: File,
    ) {
        var lastError: Exception? = null
        for (round in 1..2) {
            for ((index, url) in MIRRORS.withIndex()) {
                try {
                    status = "线路 " + (index + 1) + "/" + MIRRORS.size + " · 第 " + round + " 轮"
                    downloadOnce(url, dest)
                    return
                } catch (e: Exception) {
                    lastError = e
                    LocalBackend.log(
                        context,
                        "mirror " + (index + 1) + " round " + round +
                            " failed at " + dest.length() + "B: " + e,
                    )
                }
            }
            Thread.sleep(1500)
        }
        throw lastError ?: IOException("download failed")
    }

    private fun downloadOnce(
        url: String,
        dest: File,
    ) {
        var downloaded = if (dest.exists()) dest.length() else 0L
        val connection = URL(url).openConnection() as HttpURLConnection
        connection.connectTimeout = 15000
        connection.readTimeout = 30000
        connection.setRequestProperty("User-Agent", "Mozilla/5.0 HermesMobile")
        if (downloaded > 0) {
            connection.setRequestProperty("Range", "bytes=" + downloaded + "-")
        }
        val code = connection.responseCode
        if (code == 416 && downloaded > 0) {
            return
        }
        if (code == HttpURLConnection.HTTP_OK) {
            downloaded = 0
        } else if (code != HttpURLConnection.HTTP_PARTIAL) {
            throw IOException("http " + code)
        }
        val contentLength = connection.contentLengthLong
        val total = if (contentLength > 0) contentLength + downloaded else -1L
        connection.inputStream.use { input ->
            FileOutputStream(dest, downloaded > 0).use { output ->
                val buffer = ByteArray(64 * 1024)
                while (true) {
                    val read = input.read(buffer)
                    if (read < 0) {
                        break
                    }
                    output.write(buffer, 0, read)
                    downloaded += read
                    if (total > 0) {
                        progress = (downloaded * 100 / total).toInt().coerceAtMost(100)
                    }
                }
            }
        }
        if (total > 0 && downloaded < total) {
            throw IOException("short read " + downloaded + "/" + total)
        }
    }

    fun delete(context: Context) {
        LocalBackend.runtimeDir(context).deleteRecursively()
    }
}
