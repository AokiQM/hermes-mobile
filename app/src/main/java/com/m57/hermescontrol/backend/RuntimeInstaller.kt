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

    private const val MAX_ATTEMPTS = 8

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
            LocalBackend.log(context, "install: download start, existing=" + tar.length())
            download(context, RUNTIME_URL, tar)
            LocalBackend.log(context, "install: download done, size=" + tar.length())
            if (EXPECTED_SHA256.isNotEmpty()) {
                val sum = LocalBackend.runSuString(context, "sha256sum '" + tar.absolutePath + "'")
                if (!sum.startsWith(EXPECTED_SHA256)) {
                    error = "sha256 mismatch: " + sum
                    running = false
                    return false
                }
            }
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
        url: String,
        dest: File,
    ) {
        var attempt = 0
        while (true) {
            attempt++
            try {
                downloadOnce(url, dest)
                return
            } catch (e: Exception) {
                LocalBackend.log(
                    context,
                    "download attempt " + attempt + " failed at " + dest.length() + "B: " + e,
                )
                if (attempt >= MAX_ATTEMPTS) {
                    throw e
                }
                Thread.sleep(2000)
            }
        }
    }

    private fun downloadOnce(
        url: String,
        dest: File,
    ) {
        var downloaded = if (dest.exists()) dest.length() else 0L
        val connection = URL(url).openConnection() as HttpURLConnection
        connection.connectTimeout = 15000
        connection.readTimeout = 30000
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
