package com.m57.hermescontrol.backend

import android.content.Context
import java.io.File

/** 全局系统提示词 SOUL.md：读写 /root/.hermes/SOUL.md（实际在 rootfs 里）。 */
object SystemPrompt {
    fun rootfsSoul(context: Context): File =
        File(LocalBackend.runtimeDir(context), "rootfs/root/.hermes/SOUL.md")

    fun homeSoul(context: Context): File = File(LocalBackend.homeDir(context), "SOUL.md")

    fun read(context: Context): String {
        val candidates = listOf(rootfsSoul(context), homeSoul(context))
        for (file in candidates) {
            if (!file.exists()) {
                continue
            }
            val direct =
                try {
                    file.readText()
                } catch (e: Exception) {
                    null
                }
            if (direct != null) {
                return direct
            }
            val viaSu = LocalBackend.runSuString(context, "cat '" + file.absolutePath + "'")
            return if (viaSu.contains("No such file")) "" else viaSu
        }
        return ""
    }

    fun write(
        context: Context,
        text: String,
    ): Boolean {
        val tmp = File(context.filesDir, "soul.tmp")
        return try {
            tmp.writeText(text)
            val rfs = rootfsSoul(context)
            val home = homeSoul(context)
            val rfsParent = rfs.parentFile?.absolutePath ?: ""
            val homeParent = home.parentFile?.absolutePath ?: ""
            val cmd =
                "mkdir -p '" + rfsParent + "' && cp '" + tmp.absolutePath + "' '" + rfs.absolutePath + "' && " +
                    "chmod 644 '" + rfs.absolutePath + "' && mkdir -p '" + homeParent + "' && " +
                    "cp '" + tmp.absolutePath + "' '" + home.absolutePath + "' && " +
                    "chmod 644 '" + home.absolutePath + "'"
            val res = LocalBackend.runSuResult(context, cmd)
            LocalBackend.log(context, "soul: save rc=" + res.code + " len=" + text.length)
            res.code == 0
        } catch (e: Exception) {
            LocalBackend.log(context, "soul: save failed " + e)
            false
        }
    }
}
