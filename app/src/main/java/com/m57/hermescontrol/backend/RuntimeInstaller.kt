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

    /** 发布包（runtime-1）的 SHA-256，下载后据此校验是否损坏。 */
    const val EXPECTED_SHA256 = "7a83a033ef9edd1fb312ea4b3ce6496cce6f34820065b7066d5fb2bb060fbfb2"

    /** runtime.tar.gz 的精确字节数，用来判断下载是否完整。 */
    private const val EXPECTED_SIZE = 441687558L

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

    /** 删除备份、临时文件和失败状态（用户手动点「删除备份」时调用）。 */
    fun deleteBackup(context: Context) {
        val backup = backupFile(context)
        backup.delete()
        backup.parentFile?.let { File(it, backup.name + ".tmp").delete() }
        File(context.filesDir, "runtime.tar.gz").delete()
        error = null
        progress = 0
        downloadedBytes = 0
        totalBytes = 0
        speedBytesPerSec = 0
        status = ""
    }

    /** 从零下载 → 校验 → 存备份 → 解压。 */
    fun install(context: Context): Boolean {
        begin()
        val runtime = LocalBackend.runtimeDir(context)
        try {
            if (!runtime.exists()) {
                runtime.mkdirs()
            }
            val tar = File(context.filesDir, "runtime.tar.gz")
            val backup = backupFile(context)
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
                error = "下载不完整（" + tar.length() + "/" + EXPECTED_SIZE + "），可删除后重新下载"
                LocalBackend.log(context, "install: " + error)
                running = false
                return false
            }
            status = "校验文件…"
            val sum = sha256(tar)
            if (sum != EXPECTED_SHA256) {
                error = "文件校验失败（SHA-256 不匹配），可删除后重新下载"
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
            val ok = extract(context, tar, runtime)
            if (!ok) {
                running = false
                return false
            }
            tar.delete()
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

    /** 校验本地备份 → 解压（不联网）。 */
    fun installFromBackup(context: Context): Boolean {
        begin()
        val runtime = LocalBackend.runtimeDir(context)
        try {
            if (!runtime.exists()) {
                runtime.mkdirs()
            }
            val tar = File(context.filesDir, "runtime.tar.gz")
            val backup = backupFile(context)
            if (!backup.exists() || backup.length() != EXPECTED_SIZE) {
                error = "没有可用的备份文件"
                running = false
                return false
            }
            status = "校验备份…"
            val sum = sha256(backup)
            if (sum != EXPECTED_SHA256) {
                error = "备份文件已损坏（SHA-256 不匹配），可删除后重新下载"
                LocalBackend.log(context, "restore: backup sha mismatch " + sum)
                running = false
                return false
            }
            status = "从备份解压…"
            tar.delete()
            copyFile(backup, tar)
            val ok = extract(context, tar, runtime)
            if (!ok) {
                running = false
                return false
            }
            tar.delete()
            progress = 100
            status = ""
            LocalBackend.log(context, "restore: done")
            running = false
            return true
        } catch (e: Exception) {
            LocalBackend.log(context, "restore failed: " + e)
            error = e.toString()
            running = false
            return false
        }
    }

    private fun begin() {
        running = true
        cancelRequested = false
        error = null
        progress = 0
        downloadedBytes = 0
        speedBytesPerSec = 0
        attempt = 0
        totalBytes = EXPECTED_SIZE
    }

    private fun extract(
        context: Context,
        tar: File,
        runtime: File,
    ): Boolean {
        status = "解压中…"
        // 旧版 runtime 目录（可能残留 root 属主文件）尽量一并清掉
        val legacy = File(context.filesDir, "runtime")
        if (legacy.exists()) {
            legacy.deleteRecursively()
            if (legacy.exists()) {
                LocalBackend.runSuResult(context, "rm -rf '" + legacy.absolutePath + "'")
                legacy.deleteRecursively()
            }
        }
        runtime.deleteRecursively()
        if (runtime.exists()) {
            val stale = File(context.filesDir, "runtime.stale." + System.currentTimeMillis())
            val moved = runtime.renameTo(stale)
            LocalBackend.log(context, "install: stale runtime rename=" + moved)
            if (moved) {
                LocalBackend.runSuResult(context, "rm -rf '" + stale.absolutePath + "'")
            } else {
                LocalBackend.runSuResult(context, "rm -rf '" + runtime.absolutePath + "'")
                runtime.deleteRecursively()
            }
        }
        if (runtime.exists()) {
            error = "旧运行环境目录删不掉（残留文件权限异常），请重启 App 后重试"
            LocalBackend.log(context, "install: cannot clear runtime dir")
            return false
        }
        runtime.mkdirs()
        // 优先用 su 解压：tar 里有硬链接条目，普通 App 身份会被内核拒绝（Permission denied）；
        // root 则无此限制。只有 su 不可用时才降级普通身份。
        val su =
            LocalBackend.runSuResult(
                context,
                "/system/bin/tar -xzf '" + tar.absolutePath + "' -C '" + runtime.absolutePath + "'",
            )
        if (su.code == 0) {
            markInstalled(context)
            return true
        }
        LocalBackend.log(context, "install: su tar rc=" + su.code + " out=" + su.output.take(200))
        runtime.deleteRecursively()
        if (runtime.exists()) {
            val stale = File(context.filesDir, "runtime.stale." + System.currentTimeMillis())
            runtime.renameTo(stale)
        }
        runtime.mkdirs()
        val plain = extractPlain(tar, runtime)
        if (plain.first != 0) {
            val detail = plain.second.takeLast(160)
            error = "解压失败（su rc=" + su.code + "，普通 rc=" + plain.first + "）：" + detail
            LocalBackend.log(context, "install: plain tar failed: " + plain.second.take(300))
            return false
        }
        if (!File(runtime, "bin/busybox").exists()) {
            error = "解压后没找到 rootfs/bin/busybox，可能被中断"
            return false
        }
        markInstalled(context)
        return true
    }

    private fun markInstalled(context: Context) {
        LocalBackend.runtimeMarker(context).writeText("ok")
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
        LocalBackend.runtimeMarker(context).delete()
    }
}
