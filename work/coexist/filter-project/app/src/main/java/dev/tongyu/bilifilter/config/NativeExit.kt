package dev.tongyu.bilifilter.config

import android.app.ActivityManager
import android.app.Application
import android.app.ApplicationExitInfo
import android.content.Context
import android.os.Build
import android.os.Process
import android.provider.Settings
import android.util.Log
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.io.Reader
import java.text.DateFormat
import java.util.Date

internal data class VisibleRun(val pid: Int, val firstShown: Long, val installed: Long, val boot: Int) {
    fun precedes(now: Long, thisInstall: Long, thisBoot: Int): Boolean =
        pid > 0 && installed == thisInstall && boot >= 0 && boot == thisBoot && firstShown in installed..now

    fun contains(recordPid: Int, timestamp: Long, now: Long) =
        pid == recordPid && timestamp in firstShown..now
}

/** Called once per process, on a worker, when the native home or Story is first shown. */
internal object NativeExit {
    @Suppress("DEPRECATION")
    fun last(context: Context): String? {
        if (Build.VERSION.SDK_INT < 30) return null
        val name = context.packageName
        if (Application.getProcessName() != name) return null
        val installed = context.packageManager.getPackageInfo(name, 0).lastUpdateTime
        val boot = Settings.Global.getInt(context.contentResolver, Settings.Global.BOOT_COUNT, -1)
        val now = System.currentTimeMillis()
        val prefs = context.getSharedPreferences("bilifilter_foreground_run", Context.MODE_PRIVATE)
        val previous = VisibleRun(prefs.getInt("pid", -1), prefs.getLong("first_shown", -1),
            prefs.getLong("installed", -1), prefs.getInt("boot", -1))
        prefs.edit().putInt("pid", Process.myPid()).putLong("first_shown", now)
            .putLong("installed", installed).putInt("boot", boot).commit()
        if (!previous.precedes(now, installed, boot)) return null
        val appTrace = LocalNativeTrace.last(File(context.filesDir, "tombstones"), name, previous, now)
            ?: LocalNativeTrace.last(File(context.applicationInfo.dataDir, "app_bugly"), name, previous, now, true)
        val manager = context.getSystemService(ActivityManager::class.java)
        val records = try { manager?.getHistoricalProcessExitReasons(name, previous.pid, 0) }
            catch (_: SecurityException) { null }
        val record = records?.firstOrNull { it.processName == name && previous.contains(it.pid, it.timestamp, now) }
            ?: return appTrace
        val reason = when (record.reason) {
            ApplicationExitInfo.REASON_CRASH_NATIVE -> "原生崩溃"
            ApplicationExitInfo.REASON_SIGNALED -> "系统信号"
            ApplicationExitInfo.REASON_CRASH -> "应用异常"
            ApplicationExitInfo.REASON_ANR -> "无响应"
            ApplicationExitInfo.REASON_EXIT_SELF -> "系统记为自行退出"
            else -> "系统退出原因 ${record.reason}"
        }
        val time = DateFormat.getDateTimeInstance().format(Date(record.timestamp))
        val headline = "$time  PID ${record.pid}  $reason（状态 ${record.status}）"
        if (appTrace != null) return "$headline\n$appTrace"
        if (Build.VERSION.SDK_INT < 31 || record.reason != ApplicationExitInfo.REASON_CRASH_NATIVE) return headline
        val frames = try {
            record.traceInputStream?.use(TombstoneFrames::read)
        } catch (e: Exception) {
            Log.d("BiliFilter", "System crash trace unavailable")
            null
        }
        return if (frames.isNullOrBlank()) headline else "$headline\n$frames"
    }
}

/** Bilibili also writes its own native trace when Android records a normal exit. */
internal object LocalNativeTrace {
    private val process = Regex("""(?m)^pid:\s*(\d+),[^\r\n]*>>> ([\w.]+) <<<[ \t\r]*$""")
    private val signal = Regex("""(?m)^signal:?\s+\d+\s+\((SIG[A-Z0-9]+)\)""")
    private val frame = Regex("""\s*#\d+\s+pc\s+([\da-fA-F]{1,16})\s+(\S+).*""")
    private val library = Regex("""[A-Za-z0-9_.+-]{1,91}\.so""")

    fun read(reader: Reader, name: String, pid: Int): String? {
        val prefix = CharArray(48 * 1024)
        var used = 0
        while (used < prefix.size) {
            val count = reader.read(prefix, used, prefix.size - used)
            if (count <= 0) break
            used += count
        }
        val header = String(prefix, 0, used)
        val owner = process.find(header) ?: return null
        if (owner.groupValues[1].toIntOrNull() != pid || owner.groupValues[2] != name) return null
        val afterOwner = header.substring(owner.range.last + 1)
        val bugly = header.lineSequence().firstOrNull()?.contains("Bugly NDK") == true
        // Bugly NDK 3.9.2 writes frame #00 directly after the register block.
        val lines = afterOwner.lineSequence()
        val marker = if (bugly) lines.dropWhile { !it.trimStart().startsWith("#00 ") }
            else lines.dropWhile { it.trim() != "backtrace:" }.drop(1)
        val cause = signal.find(afterOwner)?.groupValues?.get(1) ?: return null
        val frames = marker.takeWhile { it.trimStart().startsWith("#") }.take(12).mapNotNull { line ->
            val matched = frame.matchEntire(line) ?: return@mapNotNull null
            val lib = matched.groupValues[2].substringAfterLast('/')
            if (!library.matches(lib)) return@mapNotNull null
            val pc = matched.groupValues[1].trimStart('0').ifEmpty { "0" }
            "$lib +0x$pc"
        }.toList()
        if (frames.isNotEmpty()) return frames.joinToString("\n", "客户端原生记录 $cause\n")
        if (bugly && owner.value.contains("name: crash_trace_dp ")) {
            return "无响应转储线程收到 $cause，未记录首发故障的调用栈"
        }
        return null
    }

    fun last(dir: File, name: String, run: VisibleRun, now: Long, bugly: Boolean = false): String? {
        val names = dir.listFiles { _, filename ->
            if (bugly) filename.startsWith("tomb_") && filename.endsWith(".txt")
            else filename.startsWith("tombstone_") && filename.endsWith("__" + name + ".native.crash")
        } ?: return null
        for (file in names.filter { it.lastModified() in run.firstShown..now }.sortedByDescending { it.lastModified() }) {
            try {
                if (!file.isFile || file.canonicalFile.parentFile != dir.canonicalFile) continue
                val summary = file.bufferedReader().use { read(it, name, run.pid) } ?: continue
                val time = DateFormat.getDateTimeInstance().format(Date(file.lastModified()))
                return "$time  PID ${run.pid}\n$summary"
            } catch (_: IOException) {
                // The host crash reporter may consume the file concurrently.
            }
        }
        return null
    }
}

/** AOSP debuggerd/proto/tombstone.proto. Only the crashing thread's library names and relative PCs leave this reader. */
internal object TombstoneFrames {
    private const val MAX_BYTES = 8 * 1024 * 1024
    private data class Part(val data: ByteArray, val start: Int, val end: Int) {
        data class Field(val tag: Int, val number: Long = 0, val content: Part? = null)
        fun fields(): Sequence<Field> = sequence {
            var pos = start
            fun number(): Long {
                var value = 0L
                for (shift in 0..63 step 7) {
                    require(pos < end)
                    val byte = data[pos++].toInt() and 255
                    require(shift != 63 || byte <= 1)
                    value = value or ((byte and 127).toLong() shl shift)
                    if (byte < 128) return value
                }
                throw IllegalArgumentException("Invalid integer")
            }
            fun skip(n: Long) {
                require(n in 0..(end - pos).toLong())
                pos += n.toInt()
            }
            while (pos < end) {
                val key = number()
                require(key in 8..0xffffffffL)
                val tag = (key ushr 3).toInt()
                when ((key and 7).toInt()) {
                    0 -> yield(Field(tag, number()))
                    1 -> skip(8)
                    2 -> {
                        val n = number()
                        val begin = pos
                        skip(n)
                        yield(Field(tag, content = Part(data, begin, pos)))
                    }
                    5 -> skip(4)
                    else -> throw IllegalArgumentException("Unsupported wire type")
                }
            }
        }
        fun content(tag: Int) = fields().firstOrNull { it.tag == tag }?.content
        fun number(tag: Int) = fields().firstOrNull { it.tag == tag }?.number ?: 0L
        fun string() = if (end - start <= 768) String(data, start, end - start, Charsets.UTF_8) else ""
    }
    private val filename = Regex("""[A-Za-z0-9_.+-]{1,96}""")
    fun read(input: InputStream): String? {
        val buffer = ByteArray(8192)
        val out = ByteArrayOutputStream()
        while (true) {
            val n = input.read(buffer)
            if (n < 0) break
            if (n == 0 || out.size() + n > MAX_BYTES) return null
            out.write(buffer, 0, n)
        }
        val root = Part(out.toByteArray(), 0, out.size())
        val tid = root.number(6)
        if (tid <= 0) return null
        fun frames(map: Int): List<String> {
            val thread = root.fields().filter { it.tag == map }.mapNotNull { it.content }
                .firstOrNull { it.number(1) == tid }?.content(2) ?: return emptyList()
            return thread.fields().filter { it.tag == 4 }.mapNotNull { it.content }.take(12).mapNotNull {
                val name = it.content(6)?.string()?.substringAfterLast('/')?.takeIf(filename::matches)
                if (name == null) null else "$name +0x${java.lang.Long.toHexString(it.number(1))}"
            }.toList()
        }
        val guest = frames(25)
        val normal = frames(16)
        return listOfNotNull(guest.takeIf { it.isNotEmpty() }?.joinToString("\n", "转译栈\n"),
            normal.takeIf { it.isNotEmpty() }?.joinToString("\n")).joinToString("\n").ifBlank { null }
    }
}
