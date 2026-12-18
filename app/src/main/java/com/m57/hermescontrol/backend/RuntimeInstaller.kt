package com.m57.hermescontrol.backend

import android.content.Context
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest

/** 下载/解压/校验/删除本地运行环境（alpine rootfs + python + hermes）。 */
object RuntimeInstaller {
    const val RUNTIME_URL =
        "https://github.com/AokiQM/hermes-mobile/releases/download/runtime-1/runtime.tar.gz"

    /** 发布时可把 sha256 填进来；空串表示跳过校验。 */
    const val EXPECTED_SHA256 = "e68562b2998d1fc09c1fc1e9b485c966a1fd31f84d47bded4526ce6d9d90485d"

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
    var downloadedBytes: Long = 0
        private set

    @Volatile
    var totalBytes: Long = 0
        private set

    @Volatile
    var speedBytesPerSec: Long = 0
        private set

    @Volatile
    var status: String = ""
        private set

    @Volatile
    var attempt: Int = 0
        private set

    @Volatile
    var error: String? = null
        private set

    @Volatile
    var running: Boolean = false
        private set

    @Volatile
    private var cancelRequested: Boolean = false

    fun backupFile(context: Context): File {
        val dir = context.getExternalFilesDir(null) ?: context.filesDir
        return File(dir, "hermes/runtime.tar.gz")
    }

    fun hasBackup(context: Context): Boolean {
        val backup = backupFile(context)
        return backup.exists() && backup.length() == EXPECTED_SIZE
    }

    fun cancel() {
        cancelRequested = true
    }

    fun install(context: Context): Boolean {
        running = true
        cancelRequested = false
        error = null
        progress = 0
        downloadedBytes = 0
        speedBytesPerSec = 0
        attempt = 0
        totalBytes = EXPECTED_SIZE
        val runtime = LocalBackend.runtimeDir(context)
        try {
            if (!runtime.exists()) {
                runtime.mkdirs()
            }
            val tar = File(context.filesDir, "runtime.tar.gz")
            val backup = backupFile(context)
            val backupOk =
                backup.exists() &&
                    backup.length() == EXPECTED_SIZE &&
                    sha256(backup) == EXPECTED_SHA256
            if (backupOk) {
                status = "从备份恢复…"
                LocalBackend.log(context, "install: restore from backup")
                tar.delete()
                copyFile(backup, tar)
            } else {
                if (backup.exists()) {
                    backup.delete()
                }
                // 每次点击下载都从零开始，不沿用上次的半截文件
                tar.delete()
                LocalBackend.log(context, "install: download start from zero")
                download(context, tar)
                if (cancelRequested) {
                    tar.delete()
                    progress = 0
                    downloadedBytes = 0
                    totalBytes = 0
                    speedBytesPerSec = 0
                    status = ""
                    error = "已取消下载"
                    LocalBackend.log(context, "install: cancelled, partial file removed")
                    running = false
                    return false
                }
                if (tar.length() != EXPECTED_SIZE) {
                    val got = tar.length()
                    tar.delete()
                    error = "下载不完整（" + got + "/" + EXPECTED_SIZE + "），请重试"
                    LocalBackend.log(context, "install: " + error)
                    running = false
                    return false
                }
                status = "校验文件…"
                val sum = sha256(tar)
                if (sum != EXPECTED_SHA256) {
                    tar.delete()
                    error = "文件校验失败（SHA-256 不匹配），已删除，请重试下载"
                    LocalBackend.log(context, "install: sha256=" + sum)
                    running = false
                    return false
                }
                LocalBackend.log(context, "install: download done, size=" + tar.length())
                status = "保存备份…"
                try {
                    saveBackup(tar, backup)
                } catch (e: Exception) {
                    LocalBackend.log(context, "install: backup failed: " + e)
                }
            }
            status = "解压中…"
            val command = "tar -xzf '" + tar.absolutePath + "' -C '" + runtime.absolutePath + "'"
            val res = LocalBackend.runSuResult(context, command)
            if (res.code != 0) {
                LocalBackend.log(context, "install: su tar rc=" + res.code)
                runtime.deleteRecursively()
                runtime.mkdirs()
                val plain = extractPlain(tar, runtime)
                if (plain.first != 0) {
                    error = "解压失败（rc=" + plain.first + "）：" + plain.second.takeLast(160)
                    LocalBackend.log(context, "install: plain tar failed: " + plain.second.take(300))
                    running = false
                    return false
                }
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

    private fun extractPlain(
        tar: File,
        runtime: File,
    ): Pair<Int, String> =
        try {
            val tarBin = if (File("/system/bin/tar").exists()) "/system/bin/tar" else "tar"
            val process =
                ProcessBuilder(tarBin, "-xzf", tar.absolutePath, "-C", runtime.absolutePath)
                    .redirectErrorStream(true)
                    .start()
            val out = process.inputStream.bufferedReader().readText()
            val code = process.waitFor()
            Pair(code, out.trim())
        } catch (e: Exception) {
            Pair(-1, e.toString())
        }

    private fun sha256(file: File): String {
        val digest = MessageDigest.getInstance("SHA-256")
        file.inputStream().use { input ->
            val buffer = ByteArray(64 * 1024)
            while (true) {
                val read = input.read(buffer)
                if (read < 0) {
                    break
                }
                digest.update(buffer, 0, read)
            }
        }
        val sb = StringBuilder()
        for (b in digest.digest()) {
            sb.append(String.format("%02x", b))
        }
        return sb.toString()
    }

    private fun download(
        context: Context,
        dest: File,
    ) {
        var lastError: Exception? = null
        for (round in 1..3) {
            for ((index, url) in MIRRORS.withIndex()) {
                if (cancelRequested) {
                    return
                }
                attempt++
                try {
                    status = "线路 " + (index + 1) + "/" + MIRRORS.size + " · 第 " + round + " 轮"
                    LocalBackend.log(context, "download: " + status)
                    downloadOnce(url, dest)
                    return
                } catch (e: Exception) {
                    if (cancelRequested) {
                        return
                    }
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
        if (downloaded > EXPECTED_SIZE) {
            dest.delete()
            downloaded = 0
        }
        val connection = URL(url).openConnection() as HttpURLConnection
        connection.connectTimeout = 15000
        connection.readTimeout = 20000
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
        val total = EXPECTED_SIZE
        totalBytes = total
        downloadedBytes = downloaded
        progress = (downloaded * 100 / total).toInt().coerceIn(0, 100)
        connection.inputStream.use { input ->
            FileOutputStream(dest, downloaded > 0).use { output ->
                val buffer = ByteArray(64 * 1024)
                var lastSample = System.currentTimeMillis()
                var lastBytes = downloaded
                while (true) {
                    if (cancelRequested) {
                        throw IOException("cancelled")
                    }
                    val read = input.read(buffer)
                    if (read < 0) {
                        break
                    }
                    output.write(buffer, 0, read)
                    downloaded += read
                    downloadedBytes = downloaded
                    progress = (downloaded * 100 / total).toInt().coerceIn(0, 100)
                    val now = System.currentTimeMillis()
                    if (now - lastSample >= 500) {
                        val delta = downloaded - lastBytes
                        speedBytesPerSec = delta * 1000 / (now - lastSample)
                        lastSample = now
                        lastBytes = downloaded
                    }
                }
            }
        }
        if (downloaded < total) {
            throw IOException("short read " + downloaded + "/" + total)
        }
    }

    private fun saveBackup(
        source: File,
        backup: File,
    ) {
        backup.parentFile?.mkdirs()
        val tmp = File(backup.parentFile, backup.name + ".tmp")
        copyFile(source, tmp)
        if (tmp.length() != EXPECTED_SIZE) {
            tmp.delete()
            throw IOException("backup size mismatch")
        }
        if (backup.exists()) {
            backup.delete()
        }
        if (!tmp.renameTo(backup)) {
            copyFile(tmp, backup)
            tmp.delete()
        }
    }

    private fun copyFile(
        source: File,
        dest: File,
    ) {
        source.inputStream().use { input ->
            FileOutputStream(dest, false).use { output ->
                val buffer = ByteArray(64 * 1024)
                while (true) {
                    val read = input.read(buffer)
                    if (read < 0) {
                        break
                    }
                    output.write(buffer, 0, read)
                }
            }
        }
    }

    fun delete(context: Context) {
        LocalBackend.runtimeDir(context).deleteRecursively()
    }
}
