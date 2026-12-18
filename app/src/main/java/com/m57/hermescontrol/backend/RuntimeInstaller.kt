package com.m57.hermescontrol.backend

import android.content.Context
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest

/**
 * 本地运行环境安装器：分三层独立下载/升级。
 * L1 base：Alpine + Python 3.14 + git/bash/curl/uv（固定小包，极少变）
 * L2 Hermes 源码：官方 GitHub 按版本下载（可走镜像）
 * L3 Python 依赖：chroot 里 uv sync（PyPI 源可切换）
 */
object RuntimeInstaller {
    const val BASE_URL =
        "https://github.com/AokiQM/hermes-mobile/releases/download/base-1/base.tar.gz"
    const val BASE_SHA256 = "f05cba20c9e0609434575ba66fa5b7fa5bad048c48e29ed44245006807c8846e"
    private const val BASE_SIZE = 134594417L

    private const val HERMES_REPO = "https://github.com/NousResearch/hermes-agent"
    private const val PREF = "backend_console"
    private const val KEY_DL_SOURCE = "dl_source"
    private const val KEY_PYPI_SOURCE = "pypi_source"

    /** 下载源名称（索引对应 sourcePref）：0 = 自动测速，1.. = 固定源。 */
    val downloadSourceNames = listOf("自动测速", "官方", "gh-proxy", "ghproxy.net")

    /** PyPI 源名称。 */
    val pypiSourceNames = listOf("自动测速", "官方", "清华", "阿里")

    private val PYPI_SOURCES =
        listOf(
            "官方" to "https://pypi.org/simple",
            "清华" to "https://pypi.tuna.tsinghua.edu.cn/simple",
            "阿里" to "https://mirrors.aliyun.com/pypi/simple/",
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
    var error: String? = null
        private set

    @Volatile
    var running: Boolean = false
        private set

    @Volatile
    private var cancelRequested: Boolean = false

    // ---------- 源偏好 ----------

    fun downloadSource(context: Context): Int =
        context
            .getSharedPreferences(PREF, Context.MODE_PRIVATE)
            .getInt(KEY_DL_SOURCE, 0)

    fun setDownloadSource(
        context: Context,
        value: Int,
    ) {
        context
            .getSharedPreferences(PREF, Context.MODE_PRIVATE)
            .edit()
            .putInt(KEY_DL_SOURCE, value)
            .apply()
    }

    fun pypiSource(context: Context): Int =
        context
            .getSharedPreferences(PREF, Context.MODE_PRIVATE)
            .getInt(KEY_PYPI_SOURCE, 0)

    fun setPypiSource(
        context: Context,
        value: Int,
    ) {
        context
            .getSharedPreferences(PREF, Context.MODE_PRIVATE)
            .edit()
            .putInt(KEY_PYPI_SOURCE, value)
            .apply()
    }

    // ---------- 备份 ----------

    fun backupDir(context: Context): File {
        val dir = context.getExternalFilesDir(null) ?: context.filesDir
        return File(dir, "hermes")
    }

    fun baseBackup(context: Context): File = File(backupDir(context), "base.tar.gz")

    fun hermesSourceBackup(
        context: Context,
        version: String,
    ): File = File(backupDir(context), "hermes-src-" + safeName(version) + ".tar.gz")

    fun hasBaseBackup(context: Context): Boolean {
        val backup = baseBackup(context)
        return backup.exists() && (BASE_SIZE <= 0 || backup.length() == BASE_SIZE)
    }

    fun hasHermesSourceBackup(
        context: Context,
        version: String,
    ): Boolean {
        val backup = hermesSourceBackup(context, version)
        return backup.exists() && backup.length() > 1000000
    }

    /** 删除所有备份和临时文件（用户手动点「删除备份」）。 */
    fun deleteBackups(context: Context) {
        baseBackup(context).delete()
        File(context.filesDir, "base.tar.gz").delete()
        backupDir(context).listFiles()?.forEach { file ->
            if (file.name.startsWith("hermes-src-") || file.name.endsWith(".tmp")) {
                file.delete()
            }
        }
        error = null
        progress = 0
        status = ""
    }

    fun deleteHermesBackups(context: Context) {
        backupDir(context).listFiles()?.forEach { file ->
            if (file.name.startsWith("hermes-src-")) {
                file.delete()
            }
        }
    }

    private fun safeName(value: String): String = value.replace("/", "_").replace("\\", "_")

    fun cancel() {
        cancelRequested = true
    }

    // ---------- L1 base ----------

    fun installBase(context: Context): Boolean {
        begin()
        val runtime = LocalBackend.runtimeDir(context)
        try {
            if (!runtime.exists()) {
                runtime.mkdirs()
            }
            val tar = File(context.filesDir, "base.tar.gz")
            val backup = baseBackup(context)
            val backupOk =
                backup.exists() &&
                    (BASE_SIZE <= 0 || backup.length() == BASE_SIZE) &&
                    sha256(backup) == BASE_SHA256
            if (backupOk) {
                status = "从基础层备份恢复…"
                LocalBackend.log(context, "base: restore from backup")
                tar.delete()
                copyFile(backup, tar)
            } else {
                if (backup.exists()) {
                    backup.delete()
                }
                tar.delete()
                val srcPref = downloadSource(context)
                downloadWithSources(context, baseSources(), srcPref, tar, BASE_SIZE, "base")
                if (cancelRequested) {
                    cancelCleanup(context, tar)
                    return false
                }
                if (BASE_SIZE > 0 && tar.length() != BASE_SIZE) {
                    error = "基础层下载不完整（" + tar.length() + "/" + BASE_SIZE + "）"
                    LocalBackend.log(context, "base: " + error)
                    running = false
                    return false
                }
                status = "校验基础层…"
                val sum = sha256(tar)
                if (sum != BASE_SHA256) {
                    error = "基础层校验失败（SHA-256 不匹配）"
                    LocalBackend.log(context, "base: sha256=" + sum)
                    running = false
                    return false
                }
                try {
                    saveBackup(tar, backup, BASE_SIZE)
                } catch (e: Exception) {
                    LocalBackend.log(context, "base: backup failed: " + e)
                }
            }
            status = "解压基础环境…"
            val res = extractFresh(context, tar, runtime)
            if (res != null) {
                error = res
                running = false
                return false
            }
            if (!File(runtime, "rootfs/usr/local/bin/uv").exists()) {
                error = "基础层解压不完整（缺少 /usr/local/bin/uv）"
                running = false
                return false
            }
            // 新的基础层要重新装 Hermes
            LocalBackend.hermesMarker(context).delete()
            LocalBackend.baseMarker(context).writeText("ok")
            tar.delete()
            progress = 100
            status = ""
            LocalBackend.log(context, "base: done")
            running = false
            return true
        } catch (e: Exception) {
            LocalBackend.log(context, "base failed: " + e)
            error = e.toString()
            running = false
            return false
        }
    }

    // ---------- L2 + L3 Hermes ----------

    fun installHermes(
        context: Context,
        version: String,
    ): Boolean {
        begin()
        val runtime = LocalBackend.runtimeDir(context)
        val rootfs = File(runtime, "rootfs")
        val ver = if (version.isBlank()) "main" else version.trim()
        try {
            if (!LocalBackend.baseMarker(context).exists() || !rootfs.isDirectory) {
                error = "还没安装基础环境，请先安装运行环境"
                running = false
                return false
            }
            val tar = File(context.filesDir, "hermes-src.tmp.tar.gz")
            val backup = hermesSourceBackup(context, ver)
            if (backup.exists() && backup.length() > 1000000) {
                status = "使用源码备份…"
                LocalBackend.log(context, "hermes: restore src from backup " + backup.name)
                tar.delete()
                copyFile(backup, tar)
            } else {
                tar.delete()
                val srcPref = downloadSource(context)
                downloadWithSources(context, hermesSources(ver), srcPref, tar, -1L, "hermes " + ver)
                if (cancelRequested) {
                    cancelCleanup(context, tar)
                    return false
                }
                if (tar.length() < 1000000) {
                    error = "Hermes 源码包下载不完整"
                    running = false
                    return false
                }
                try {
                    saveBackup(tar, backup, -1L)
                } catch (e: Exception) {
                    LocalBackend.log(context, "hermes: src backup failed: " + e)
                }
            }
            progress = 40
            status = "解压 Hermes 源码…"
            val extractCmd =
                "cd '" + File(rootfs, "opt").absolutePath + "' && rm -rf hermes tmp_h && mkdir -p tmp_h && " +
                    "/system/bin/tar -xzf '" + tar.absolutePath + "' -C tmp_h && " +
                    "mv tmp_h/* hermes && rm -rf tmp_h"
            val res = LocalBackend.runSuResult(context, extractCmd)
            if (res.code != 0) {
                error = "Hermes 源码解压失败 rc=" + res.code + "：" + res.output.takeLast(160)
                LocalBackend.log(context, "hermes: extract failed: " + res.output.take(240))
                running = false
                return false
            }
            if (!File(rootfs, "opt/hermes/pyproject.toml").exists()) {
                error = "解压后没找到 /opt/hermes/pyproject.toml"
                running = false
                return false
            }
            progress = 50
            downloadedBytes = 0
            totalBytes = 0
            status = "安装 Python 依赖（uv sync）…"
            val sync = runUvSyncWithFallback(context, rootfs)
            if (sync.first != 0) {
                error = "依赖安装失败（rc=" + sync.first + "）：" + sync.second.takeLast(240)
                running = false
                return false
            }
            status = "校验依赖…"
            val check =
                LocalBackend.runSuResult(
                    context,
                    "chroot '" + rootfs.absolutePath + "' /opt/venv/bin/python -c " +
                        "\"import hermes_cli, ruamel.yaml, openai, fastapi; print('DEPS_OK')\"",
                )
            if (!check.output.contains("DEPS_OK")) {
                error = "依赖校验失败：" + check.output.takeLast(200)
                LocalBackend.log(context, "hermes: verify failed: " + check.output.take(240))
                running = false
                return false
            }
            LocalBackend.hermesMarker(context).writeText(ver)
            tar.delete()
            progress = 100
            status = ""
            LocalBackend.log(context, "hermes: installed " + ver)
            running = false
            return true
        } catch (e: Exception) {
            LocalBackend.log(context, "hermes install failed: " + e)
            error = e.toString()
            running = false
            return false
        }
    }

    private fun runUvSyncWithFallback(
        context: Context,
        rootfs: File,
    ): Pair<Int, String> {
        val preferred = pypiSource(context)
        val order =
            if (preferred in 1..PYPI_SOURCES.size) {
                listOf(preferred - 1) + PYPI_SOURCES.indices.filter { it != preferred - 1 }
            } else {
                val ms = probeAll(PYPI_SOURCES.map { it.second })
                LocalBackend.log(context, "pypi probe ms: " + ms.joinToString())
                PYPI_SOURCES.indices.sortedBy { index ->
                    if (ms[index] < 0) Long.MAX_VALUE else ms[index]
                }
            }
        var last: Pair<Int, String> = -1 to ""
        for (index in order) {
            if (cancelRequested) {
                return -1 to "cancelled"
            }
            val name = PYPI_SOURCES[index].first
            val url = PYPI_SOURCES[index].second
            status = "uv sync · PyPI " + name
            LocalBackend.log(context, "uv sync using pypi " + name + " -> " + url)
            val res = runUvSync(context, rootfs, url)
            LocalBackend.log(context, "uv sync " + name + " rc=" + res.first)
            if (res.first == 0) {
                return res
            }
            last = res
        }
        return last
    }

    private fun runUvSync(
        context: Context,
        rootfs: File,
        indexUrl: String,
    ): Pair<Int, String> {
        val rfs = rootfs.absolutePath
        // chroot 里需要：resolv.conf（否则 DNS 解析失败）、/dev（没 /dev/null 时 uv 探测
        // Python 会失败）、/proc /sys；并用 env -i 清掉宿主环境变量（XDG/TMPDIR 等）避免污染。
        val mounts =
            "printf 'nameserver 223.5.5.5\nnameserver 1.1.1.1\n' > '" + rfs + "/etc/resolv.conf' " +
                "2>/dev/null; " +
                "mount /dev '" + rfs + "/dev' 2>/dev/null; " +
                "mount -t proc proc '" + rfs + "/proc' 2>/dev/null; " +
                "mount -t sysfs sys '" + rfs + "/sys' 2>/dev/null; " +
                "if [ ! -e '" + rfs + "/dev/null' ]; then echo WARN_MOUNT_DEV_FAILED; fi; "
        val inner = "cd /opt/hermes && uv sync --frozen --no-dev 2>&1"
        val cmd =
            mounts +
                "chroot '" + rfs + "' /usr/bin/env -i " +
                "PATH=/opt/venv/bin:/usr/local/sbin:/usr/local/bin:/usr/sbin:/usr/bin:/sbin:/bin " +
                "HOME=/root TMPDIR=/tmp " +
                "UV_PROJECT_ENVIRONMENT=/opt/venv " +
                "UV_INDEX_URL=\"" + indexUrl + "\" " +
                "UV_DEFAULT_INDEX=\"" + indexUrl + "\" " +
                "UV_PYTHON_DOWNLOADS=never " +
                "/bin/sh -c '" + inner + "'"
        val res = LocalBackend.runSuResult(context, cmd)
        return Pair(res.code, res.output)
    }

    // ---------- 下载 ----------

    private fun baseSources(): List<Pair<String, String>> = githubSources(BASE_URL)

    private fun hermesSources(version: String): List<Pair<String, String>> {
        val url =
            if (version == "main") {
                HERMES_REPO + "/archive/refs/heads/main.tar.gz"
            } else {
                HERMES_REPO + "/archive/refs/tags/" + version + ".tar.gz"
            }
        return githubSources(url)
    }

    private fun githubSources(url: String): List<Pair<String, String>> =
        listOf(
            "官方" to url,
            "gh-proxy" to "https://gh-proxy.com/" + url,
            "ghproxy.net" to "https://ghproxy.net/" + url,
        )

    private fun downloadWithSources(
        context: Context,
        sources: List<Pair<String, String>>,
        preferred: Int,
        dest: File,
        expectedSize: Long,
        label: String,
    ) {
        val order: List<Int>
        if (preferred in 1..sources.size) {
            order = listOf(preferred - 1) + sources.indices.filter { it != preferred - 1 }
            LocalBackend.log(context, "download " + label + " source fixed: " + sources[preferred - 1].first)
        } else {
            status = "测速选源…"
            val ms = probeAll(sources.map { it.second })
            LocalBackend.log(
                context,
                "download " + label + " probe ms: " +
                    sources.indices.joinToString(" ") { index -> sources[index].first + "=" + ms[index] },
            )
            order = sources.indices.sortedBy { index -> if (ms[index] < 0) Long.MAX_VALUE else ms[index] }
        }
        var lastError: Exception? = null
        for (index in order) {
            if (cancelRequested) {
                return
            }
            try {
                status = "下载 · " + sources[index].first
                LocalBackend.log(context, "download " + label + " via " + sources[index].first)
                downloadOnce(sources[index].second, dest, expectedSize)
                return
            } catch (e: Exception) {
                if (cancelRequested) {
                    return
                }
                lastError = e
                LocalBackend.log(context, "download " + label + " via " + sources[index].first + " failed: " + e)
                dest.delete()
            }
        }
        throw lastError ?: IOException("download failed")
    }

    private fun probeAll(urls: List<String>): List<Long> {
        val results = LongArray(urls.size) { -1L }
        val threads =
            urls.mapIndexed { index, url ->
                Thread {
                    results[index] = probeMs(url)
                }.also {
                    it.isDaemon = true
                    it.start()
                }
            }
        threads.forEach { thread ->
            try {
                thread.join(8000)
            } catch (e: InterruptedException) {
                Thread.currentThread().interrupt()
            }
        }
        return results.toList()
    }

    private fun probeMs(url: String): Long =
        try {
            val connection = URL(url).openConnection() as HttpURLConnection
            connection.connectTimeout = 5000
            connection.readTimeout = 5000
            connection.setRequestProperty("Range", "bytes=0-32767")
            connection.setRequestProperty("User-Agent", "Mozilla/5.0 HermesMobile")
            val started = System.currentTimeMillis()
            val code = connection.responseCode
            if (code !in 200..299) {
                connection.disconnect()
                return -1
            }
            val input = connection.inputStream
            val buffer = ByteArray(4096)
            var read = 0
            while (read < 16 * 1024) {
                val n = input.read(buffer)
                if (n < 0) {
                    break
                }
                read += n
            }
            input.close()
            connection.disconnect()
            System.currentTimeMillis() - started
        } catch (e: Exception) {
            -1
        }

    private fun downloadOnce(
        url: String,
        dest: File,
        expectedSize: Long,
    ) {
        val connection = URL(url).openConnection() as HttpURLConnection
        connection.connectTimeout = 15000
        connection.readTimeout = 20000
        connection.setRequestProperty("User-Agent", "Mozilla/5.0 HermesMobile")
        val code = connection.responseCode
        if (code !in 200..299) {
            throw IOException("http " + code)
        }
        val total = if (expectedSize > 0) expectedSize else connection.contentLengthLong
        totalBytes = if (total > 0) total else 0
        downloadedBytes = 0
        progress = 0
        var lastSample = System.currentTimeMillis()
        var lastBytes = 0L
        connection.inputStream.use { input ->
            FileOutputStream(dest, false).use { output ->
                val buffer = ByteArray(64 * 1024)
                while (true) {
                    if (cancelRequested) {
                        throw IOException("cancelled")
                    }
                    val read = input.read(buffer)
                    if (read < 0) {
                        break
                    }
                    output.write(buffer, 0, read)
                    downloadedBytes += read
                    if (total > 0) {
                        progress = (downloadedBytes * 100 / total).toInt().coerceIn(0, 100)
                    }
                    val now = System.currentTimeMillis()
                    if (now - lastSample >= 500) {
                        speedBytesPerSec = (downloadedBytes - lastBytes) * 1000 / (now - lastSample)
                        lastSample = now
                        lastBytes = downloadedBytes
                    }
                }
            }
        }
        if (total > 0 && downloadedBytes != total) {
            throw IOException("short read " + downloadedBytes + "/" + total)
        }
    }

    // ---------- 工具 ----------

    private fun begin() {
        running = true
        cancelRequested = false
        error = null
        progress = 0
        downloadedBytes = 0
        speedBytesPerSec = 0
        totalBytes = 0
        status = ""
    }

    private fun cancelCleanup(
        context: Context,
        tar: File,
    ) {
        tar.delete()
        progress = 0
        downloadedBytes = 0
        totalBytes = 0
        speedBytesPerSec = 0
        status = ""
        error = "已取消"
        LocalBackend.log(context, "cancelled, temp file removed")
        running = false
    }

    /** 清空 runtime 目录并用 su tar 解压（返回 null 表示成功，否则返回错误文本）。 */
    private fun extractFresh(
        context: Context,
        tar: File,
        runtime: File,
    ): String? {
        runtime.deleteRecursively()
        if (runtime.exists()) {
            val stale = File(context.filesDir, "runtime.stale." + System.currentTimeMillis())
            val moved = runtime.renameTo(stale)
            LocalBackend.log(context, "extract: stale runtime rename=" + moved)
            if (moved) {
                LocalBackend.runSuResult(context, "rm -rf '" + stale.absolutePath + "'")
            } else {
                LocalBackend.runSuResult(context, "rm -rf '" + runtime.absolutePath + "'")
                runtime.deleteRecursively()
            }
        }
        if (runtime.exists()) {
            return "旧运行环境目录删不掉，请重启 App 后重试"
        }
        runtime.mkdirs()
        val res =
            LocalBackend.runSuResult(
                context,
                "/system/bin/tar -xzf '" + tar.absolutePath + "' -C '" + runtime.absolutePath + "'",
            )
        if (res.code != 0) {
            LocalBackend.log(context, "extract failed rc=" + res.code + " out=" + res.output.take(200))
            return "解压失败（rc=" + res.code + "）：" + res.output.takeLast(160)
        }
        return null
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

    private fun saveBackup(
        source: File,
        backup: File,
        expectedSize: Long,
    ) {
        backup.parentFile?.mkdirs()
        val tmp = File(backup.parentFile, backup.name + ".tmp")
        copyFile(source, tmp)
        if (expectedSize > 0 && tmp.length() != expectedSize) {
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

    fun deleteRuntime(context: Context) {
        LocalBackend.runtimeDir(context).deleteRecursively()
        LocalBackend.baseMarker(context).delete()
        LocalBackend.hermesMarker(context).delete()
    }
}
