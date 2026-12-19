package com.m57.hermescontrol.backend

import android.content.Context
import java.io.BufferedWriter
import java.io.File
import java.io.FileOutputStream
import java.io.FileWriter
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference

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
        // 重装期间先撤销旧标记：失败/中断不会留下“基础环境已安装”的假状态
        LocalBackend.baseMarker(context).delete()
        LocalBackend.hermesMarker(context).delete()
        try {
            LocalBackend.runSuResult(
                context,
                "mkdir -p '" + runtime.absolutePath + "' && chmod 755 '" + runtime.absolutePath + "'",
            )
            val tar = File(context.filesDir, "base.tar.gz")
            val backup = baseBackup(context)
            val backupOk =
                backup.exists() &&
                    (BASE_SIZE <= 0 || backup.length() == BASE_SIZE) &&
                    sha256(backup) == BASE_SHA256
            if (backupOk) {
                status = "[1/4] 从基础层备份恢复…"
                progress = 20
                LocalBackend.log(context, "base: [1/4] restore from backup")
                tar.delete()
                copyFile(backup, tar)
            } else {
                if (backup.exists()) {
                    backup.delete()
                }
                tar.delete()
                status = "[1/4] 无有效备份，准备下载基础层…"
                LocalBackend.log(context, "base: [1/4] no valid backup, start download")
                val srcPref = downloadSource(context)
                downloadWithSources(context, baseSources(), srcPref, tar, BASE_SIZE, "base", "[2/4]")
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
                progress = 90
                status = "[3/4] 校验基础层（SHA-256）…"
                LocalBackend.log(context, "base: [3/4] sha256 check, size=" + tar.length())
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
            progress = 95
            status = "[4/4] 解压基础环境…"
            LocalBackend.log(context, "base: [4/4] extract to " + runtime.absolutePath)
            val res = extractFresh(context, tar, runtime)
            if (res != null) {
                error = res
                running = false
                return false
            }
            if (!LocalBackend.existsAsRoot(context, File(runtime, "rootfs/usr/local/bin/uv").absolutePath)) {
                error = "基础层解压不完整（缺少 /usr/local/bin/uv）"
                running = false
                return false
            }
            // 新的基础层要重新装 Hermes
            LocalBackend.hermesMarker(context).delete()
            LocalBackend.baseMarker(context).writeText("ok")
            LocalBackend.invalidateProbe()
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
            status = "[1/5] 检查基础环境…"
            LocalBackend.log(context, "hermes: [1/5] check base env, target=" + ver)
            if (!LocalBackend.isBaseInstalled(context)) {
                error = "还没安装基础环境，请先安装运行环境"
                running = false
                return false
            }
            val tar = File(context.filesDir, "hermes-src.tmp.tar.gz")
            val backup = hermesSourceBackup(context, ver)
            if (backup.exists() && backup.length() > 1000000) {
                status = "[2/5] 使用源码备份（" + backup.name + "）…"
                progress = 15
                LocalBackend.log(context, "hermes: [2/5] restore src from backup " + backup.name)
                tar.delete()
                copyFile(backup, tar)
            } else {
                tar.delete()
                val srcPref = downloadSource(context)
                status = "[2/5] 下载 Hermes 源码 " + ver + "…"
                LocalBackend.log(context, "hermes: [2/5] download src " + ver)
                downloadWithSources(
                    context,
                    hermesSources(ver),
                    srcPref,
                    tar,
                    -1L,
                    "hermes " + ver,
                    "[2/5]",
                )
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
            progress = 30
            status = "[3/5] 解压 Hermes 源码…"
            LocalBackend.log(context, "hermes: [3/5] extract src to /opt/hermes, tar bytes=" + tar.length())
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
            if (!LocalBackend.existsAsRoot(context, File(rootfs, "opt/hermes/pyproject.toml").absolutePath)) {
                error = "解压后没找到 /opt/hermes/pyproject.toml"
                running = false
                return false
            }
            progress = 50
            downloadedBytes = 0
            totalBytes = 0
            status = "[4/5] 安装 Python 依赖…"
            LocalBackend.log(context, "hermes: [4/5] install python deps")
            val sync = runUvSyncWithFallback(context, rootfs)
            if (sync.first != 0) {
                error = "依赖安装失败（rc=" + sync.first + "）：" + sync.second.takeLast(240)
                running = false
                return false
            }
            progress = 95
            status = "[5/5] 校验依赖与启动器…"
            LocalBackend.log(context, "hermes: [5/5] verify deps and launcher")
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
            if (!LocalBackend.existsAsRoot(context, File(rootfs, "opt/venv/bin/hermes").absolutePath)) {
                error = "hermes 启动器缺失（/opt/venv/bin/hermes）"
                LocalBackend.log(context, "hermes: launcher missing")
                running = false
                return false
            }
            LocalBackend.hermesMarker(context).writeText(ver)
            LocalBackend.invalidateProbe()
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

    private fun elapsedText(startMs: Long): String {
        val sec = ((System.currentTimeMillis() - startMs) / 1000).toInt()
        return if (sec >= 60) {
            (sec / 60).toString() + "m" + (sec % 60).toString() + "s"
        } else {
            sec.toString() + "s"
        }
    }

    private fun runUvSyncWithFallback(
        context: Context,
        rootfs: File,
    ): Pair<Int, String> {
        LocalBackend.ensureScripts(context)
        val script = LocalBackend.scriptFile(context, "deps_install.sh")
        val preferred = pypiSource(context)
        val order =
            if (preferred in 1..PYPI_SOURCES.size) {
                listOf(preferred - 1) + PYPI_SOURCES.indices.filter { it != preferred - 1 }
            } else {
                // 国内镜像优先（官方直连在国内很慢），失败由循环依次兜底
                status = "步骤4/5 自动选源（清华→阿里→官方）…"
                LocalBackend.log(context, "pypi auto order: 清华>阿里>官方")
                listOf(1, 2, 0)
            }
        val depsLog = File(context.filesDir, "deps.log")
        val startMs = System.currentTimeMillis()
        val stageText = AtomicReference("步骤4/5 准备安装依赖…")
        val timerStop = AtomicBoolean(false)
        val timer =
            Thread {
                while (!timerStop.get()) {
                    status = stageText.get() + " · 已用 " + elapsedText(startMs)
                    try {
                        Thread.sleep(1000)
                    } catch (e: InterruptedException) {
                        break
                    }
                }
            }
        timer.isDaemon = true
        timer.start()
        LocalBackend.log(
            context,
            "deps: begin, source order=" + order.joinToString(">") { PYPI_SOURCES[it].first },
        )
        var last: Pair<Int, String> = Pair(-1, "")
        try {
            for (index in order) {
                if (cancelRequested) {
                    return Pair(-1, "cancelled")
                }
                val name = PYPI_SOURCES[index].first
                val url = PYPI_SOURCES[index].second
                val stepText = "步骤4/5 尝试 PyPI " + name
                stageText.set(stepText)
                status = stepText
                progress = 50
                LocalBackend.log(context, "deps: try pypi " + name + " -> " + url)
                val out = StringBuilder()
                var lines = 0
                val writer = BufferedWriter(FileWriter(depsLog, false))
                val mark = File(context.filesDir, "hermes.ok").absolutePath
                val res =
                    try {
                        writer.write("== deps via " + name + " " + url + " ==\n")
                        LocalBackend.runSuStream(
                            context,
                            "sh '" + script.absolutePath + "' '" + rootfs.absolutePath + "' '" + url + "' '" +
                                mark + "'",
                        ) { line ->
                            lines++
                            if (out.length < 200000) {
                                out.append(line).append('\n')
                            }
                            if (line.startsWith("STAGE:")) {
                                val rest = line.substring(6)
                                val sep = rest.indexOf(':')
                                if (sep > 0) {
                                    val pct = rest.substring(0, sep).toIntOrNull()
                                    val text = rest.substring(sep + 1)
                                    if (pct != null && pct in 0..100) {
                                        progress = pct
                                    }
                                    stageText.set(text)
                                    status = text + " · 已用 " + elapsedText(startMs)
                                    LocalBackend.log(context, "deps: " + pct + "% " + text)
                                }
                            } else if (line.isNotBlank()) {
                                if (lines <= 4000) {
                                    writer.write(line + "\n")
                                    if (lines % 20 == 0) {
                                        writer.flush()
                                    }
                                }
                                val important =
                                    line.startsWith("DEPS_METHOD=") ||
                                        line.startsWith("ALL_DEPS") ||
                                        line.startsWith("WARN_")
                                if (important) {
                                    LocalBackend.log(context, "deps: " + line)
                                }
                            }
                        }
                    } finally {
                        writer.flush()
                        writer.close()
                    }
                LocalBackend.log(context, "deps: pypi " + name + " rc=" + res.code + " lines=" + lines)
                if (res.code == 0) {
                    return Pair(res.code, out.toString())
                }
                LocalBackend.log(context, "deps: " + name + " tail: " + res.output.takeLast(400))
                last = Pair(res.code, out.toString())
            }
            return last
        } finally {
            timerStop.set(true)
            timer.interrupt()
        }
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
        step: String,
    ) {
        val order: List<Int>
        if (preferred in 1..sources.size) {
            order = listOf(preferred - 1) + sources.indices.filter { it != preferred - 1 }
            LocalBackend.log(context, "download " + label + " source fixed: " + sources[preferred - 1].first)
        } else {
            status = step + " 测速选源（" + label + "）…"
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
                status = step + " 下载 " + label + " · " + sources[index].first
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
        // 运行时在 /data 下（root 属主），App 进程删不掉，必须用 su
        LocalBackend.runSuResult(context, "rm -rf '" + runtime.absolutePath + "'")
        if (LocalBackend.existsAsRoot(context, runtime.absolutePath)) {
            return "旧运行环境目录删不掉，请重启 App 后重试"
        }
        LocalBackend.runSuResult(
            context,
            "mkdir -p '" + runtime.absolutePath + "' && chmod 755 '" + runtime.absolutePath + "'",
        )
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
        val runtime = LocalBackend.runtimeDir(context)
        LocalBackend.runSuResult(context, "rm -rf '" + runtime.absolutePath + "'")
        LocalBackend.baseMarker(context).delete()
        LocalBackend.hermesMarker(context).delete()
        LocalBackend.invalidateProbe()
    }
}
