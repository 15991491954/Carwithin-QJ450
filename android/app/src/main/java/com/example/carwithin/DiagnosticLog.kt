package com.example.carwithin

import android.content.Context
import android.os.Build
import java.io.File
import java.io.FileOutputStream
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/**
 * 运行日志：内存里按时间顺序保留最近若干条供界面显示，同时按天写入
 * `filesDir/diagnostics/carwithin-YYYY-MM-DD.log`，支持导出成 zip 供分析。
 *
 * 每行格式固定为 `HH:mm:ss.SSS [级别] 步骤：结果`，一条一行，方便直接比对。
 * 日志写盘失败绝不影响主流程。
 */
internal enum class LogLevel(val label: String, val mark: String) {
    INFO("信息", "▸"),
    OK("成功", "✔"),
    WARN("警告", "⚠"),
    ERROR("错误", "✖");

    companion object {
        fun of(message: String): LogLevel = when {
            message.startsWith(ERROR.mark) -> ERROR
            message.startsWith(WARN.mark) -> WARN
            message.startsWith(OK.mark) -> OK
            message.contains("本次投屏改用兼容方式") -> WARN
            message.contains("失败自动改用兼容") -> WARN
            message.startsWith("YUV→位图") && message.contains("取图失败 0 帧") -> INFO
            message.startsWith("YUV→位图") && message.contains("取图失败") -> WARN
            message.startsWith("运行状态（每 10 秒）") -> INFO
            listOf("失败", "异常", "超时", "错误", "拒绝连接", "被占用").any { message.contains(it) } -> ERROR
            message.contains("拒绝") || message.contains("未响应") -> WARN
            message.startsWith("已") || message.startsWith("成功") -> OK
            else -> INFO
        }
    }
}

internal object DiagnosticLog {
    private const val MAX_MEMORY = 400
    private const val RETENTION_DAYS = 7L
    private const val MAX_FILE_BYTES = 4L * 1024 * 1024

    private val lock = Any()
    private val memory = ArrayDeque<String>()
    private val clock = SimpleDateFormat("HH:mm:ss.SSS", Locale.US)
    private val dayStamp = SimpleDateFormat("yyyy-MM-dd", Locale.US)
    private val fileStamp = SimpleDateFormat("yyyyMMdd-HHmmss", Locale.US)
    private var directory: File? = null
    private var persist = true

    fun attach(context: Context) {
        synchronized(lock) {
            val target = File(context.applicationContext.filesDir, "diagnostics")
            if (!target.isDirectory && !target.mkdirs()) return
            directory = target
            prune(target)
        }
    }

    /** 仅供单元测试：直接指定日志目录（不做过期清理）。 */
    internal fun attachDirectory(target: File?) {
        synchronized(lock) { directory = target }
    }

    /** 是否把日志写入本地文件；关闭后界面仍保留最近 [MAX_MEMORY] 条。 */
    fun setPersistEnabled(enabled: Boolean) {
        synchronized(lock) { persist = enabled }
    }

    fun persistEnabled(): Boolean = synchronized(lock) { persist }

    /** 记录一条日志，返回更新后的界面快照（时间顺序，旧→新）。 */
    fun record(level: LogLevel, message: String): List<String> {
        if (message.isBlank()) return snapshot()
        val trimmed = message.trim()
        val line = "${clock.format(Date())} [${level.label}] ${trimmed.removePrefix(level.mark).trim()}"
        synchronized(lock) {
            memory.addLast(line)
            while (memory.size > MAX_MEMORY) memory.removeFirst()
            if (persist) write(line)
            return memory.toList()
        }
    }

    fun record(message: String): List<String> = record(LogLevel.of(message), message)

    fun snapshot(): List<String> = synchronized(lock) { memory.toList() }

    fun clear() {
        clear(directory)
    }

    internal fun clear(directoryToClear: File?) {
        synchronized(lock) {
            memory.clear()
            directoryToClear
                ?.listFiles { file -> file.isFile && file.name.endsWith(".log") }
                ?.forEach { it.delete() }
        }
    }

    fun directory(): File? = synchronized(lock) { directory }

    fun files(): List<File> {
        val dir = directory() ?: return emptyList()
        return dir.listFiles { file -> file.isFile && file.name.endsWith(".log") }
            ?.sortedBy { it.name } ?: emptyList()
    }

    /** 每日日志文件名；与原作者版本区分，避免导出包内文件同名。 */
    internal fun dailyFileName(stamp: String): String = "carwithin-dev-$stamp.log"

    /** 导出 zip 的文件名；与原作者版本区分，避免保存到同一目录时互相覆盖。 */
    internal fun exportFileName(stamp: String): String = "CarWithinDev-logs-$stamp.zip"

    fun todayFile(): File? {
        val dir = directory() ?: return null
        return File(dir, dailyFileName(dayStamp.format(Date())))
    }

    private fun write(line: String) {
        val dir = directory ?: return
        val file = File(dir, dailyFileName(dayStamp.format(Date())))
        try {
            if (file.length() > MAX_FILE_BYTES) {
                val rotated = File(dir, dailyFileName(fileStamp.format(Date())))
                if (!file.renameTo(rotated)) file.delete()
            }
            FileOutputStream(file, true).use { output -> output.write((line + "\n").toByteArray(Charsets.UTF_8)) }
        } catch (_: Exception) {
            // 日志写盘失败不能影响投屏本身。
        }
    }

    private fun prune(dir: File) {
        val cutoff = System.currentTimeMillis() - RETENTION_DAYS * 24 * 60 * 60 * 1000
        dir.listFiles { file -> file.isFile && file.name.endsWith(".log") }
            ?.filter { it.lastModified() < cutoff }
            ?.forEach { it.delete() }
    }

    /** 把保留期内的全部日志连同设备信息打成 zip，放在 cacheDir/log-exports 下。 */
    fun export(context: Context): File {
        val dir = File(context.cacheDir, "log-exports")
        if (!dir.isDirectory && !dir.mkdirs()) error("无法创建导出目录")
        val target = File(dir, exportFileName(fileStamp.format(Date())))
        val header = buildString {
            appendLine("CarWithin Dev Android 诊断日志")
            appendLine("导出时间: ${SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US).format(Date())}")
            appendLine("应用版本: ${BuildConfig.VERSION_NAME} (${BuildConfig.VERSION_CODE})")
            appendLine("包名: ${context.packageName}")
            appendLine("设备: ${Build.MANUFACTURER} ${Build.MODEL}")
            appendLine("系统: Android ${Build.VERSION.RELEASE} (API ${Build.VERSION.SDK_INT})")
            appendLine("日志目录: ${directory()?.absolutePath ?: "不可用"}")
            appendLine()
        }
        ZipOutputStream(target.outputStream().buffered()).use { zip ->
            zip.putNextEntry(ZipEntry("device.txt"))
            zip.write(header.toByteArray(Charsets.UTF_8))
            zip.closeEntry()
            files().forEach { file ->
                zip.putNextEntry(ZipEntry(file.name))
                file.inputStream().use { input -> input.copyTo(zip) }
                zip.closeEntry()
            }
            val pending = snapshot()
            if (pending.isNotEmpty()) {
                zip.putNextEntry(ZipEntry("session-current.log"))
                zip.write((pending.joinToString("\n") + "\n").toByteArray(Charsets.UTF_8))
                zip.closeEntry()
            }
        }
        return target
    }
}
