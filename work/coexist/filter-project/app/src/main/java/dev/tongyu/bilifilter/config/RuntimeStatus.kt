package dev.tongyu.bilifilter.config

import android.content.Context
import android.content.pm.PackageManager
import android.os.Bundle
import android.os.Process
import android.os.SystemClock
import android.provider.Settings
import android.util.Log
import dev.tongyu.bilifilter.engine.Scene
import java.util.concurrent.ForkJoinPool

internal enum class SceneStartup(val label: String) {
    PENDING("尚未报告"), READY("已就绪"), FAILED("失败")
}

internal data class StartupReceipt(
    val recordedAt: Long,
    val pid: Int,
    val home: SceneStartup,
    val story: SceneStartup,
    val failed: Boolean,
    val previousExit: String? = null
)

/** Publishes cumulative snapshots. A slow or unavailable settings process cannot block startup. */
internal class RuntimeReport(context: Context) {
    private val app = context.applicationContext
    private val started = Process.getStartElapsedRealtime()
    private val enteredAt = System.currentTimeMillis()
    private var sequence = 0
    private var home = SceneStartup.PENDING
    private var story = SceneStartup.PENDING
    private var startupFailed = false

    private var previousExit: String? = null

    @Synchronized fun previousExit(summary: String) {
        previousExit = summary.take(2048)
        publish()
    }

    @Synchronized fun entered() = publish()

    @Synchronized fun scene(scene: Scene, ready: Boolean) {
        val result = if (ready) SceneStartup.READY else SceneStartup.FAILED
        when (scene) {
            Scene.HOME -> home = result
            Scene.STORY -> story = result
        }
        publish()
    }

    @Synchronized fun failed() {
        startupFailed = true
        publish()
    }

    private fun publish() {
        try {
            val snapshot = Bundle().apply {
                putInt("protocol", RuleContract.STARTUP_PROTOCOL)
                putInt("version", RuleContract.LEGACY_STARTUP_VERSION)
                putLong("started", started)
                putLong("entered_at", enteredAt)
                putInt("sequence", ++sequence)
                putString("home", home.name)
                putString("story", story.name)
                putBoolean("failed", startupFailed)
                putString("previous_exit", previousExit)
            }
            ForkJoinPool.commonPool().execute {
                try {
                    app.contentResolver.call(RuleContract.uri, RuleContract.STARTUP, null, snapshot)
                } catch (error: RuntimeException) {
                    Log.w("BiliFilter", "Could not deliver startup status", error)
                }
            }
        } catch (error: RuntimeException) {
            Log.w("BiliFilter", "Could not schedule startup status", error)
        }
    }
}

/** Owned by the module's provider process. The caller UID is checked before calling record(). */
internal class RuntimeReceipts(private val app: Context) {
    private val prefs by lazy { app.getSharedPreferences("bilifilter_startup", Context.MODE_PRIVATE) }
    @Suppress("DEPRECATION")
    private fun updatedAt(name: String): Long? = try {
        app.packageManager.getPackageInfo(name, 0).lastUpdateTime
    } catch (_: PackageManager.NameNotFoundException) {
        null
    }

    @Synchronized fun record(report: Bundle, callerPid: Int): Boolean {
        if (report.containsKey("protocol")) {
            if (report.getInt("protocol") != RuleContract.STARTUP_PROTOCOL) return false
        } else if (report.getInt("version", -1) != RuleContract.LEGACY_STARTUP_VERSION) return false
        val installedAt = updatedAt(app.packageName) ?: return false
        val hostInstalled = updatedAt(RuleContract.HOST) ?: return false
        val enteredAt = report.getLong("entered_at", -1)
        if (enteredAt < maxOf(installedAt, hostInstalled)) return false
        val started = report.getLong("started", -1)
        val sequence = report.getInt("sequence", 0)
        require(started in 0..SystemClock.elapsedRealtime() && sequence > 0 && callerPid > 0)
        val home = SceneStartup.valueOf(requireNotNull(report.getString("home")))
        val story = SceneStartup.valueOf(requireNotNull(report.getString("story")))
        val boot = try {
            Settings.Global.getInt(app.contentResolver, Settings.Global.BOOT_COUNT, -1)
        } catch (_: SecurityException) {
            -1
        }
        val previousBoot = prefs.getInt("boot", -1)
        val comparableUptime = boot >= 0 && previousBoot >= 0
        if (prefs.getLong("installed", -1) == installedAt &&
            prefs.getLong("host_installed", -1) == hostInstalled && (!comparableUptime || boot == previousBoot)) {
            val previousElapsed = prefs.getLong("started", -1)
            // Wall time is only used for cross-session ordering if the boot number is unavailable.
            val order = if (comparableUptime) started.compareTo(previousElapsed)
                else enteredAt.compareTo(prefs.getLong("entered_at", -1))
            if (order < 0) return false
            if (order == 0 && (callerPid != prefs.getInt("pid", -1) ||
                    started != previousElapsed || sequence <= prefs.getInt("sequence", 0))) return false
        }
        return prefs.edit()
            .putLong("installed", installedAt).putLong("host_installed", hostInstalled).putInt("boot", boot)
            .putLong("started", started).putLong("entered_at", enteredAt)
            .putInt("pid", callerPid).putInt("sequence", sequence)
            .putLong("seen", System.currentTimeMillis()).putString("home", home.name)
            .putString("story", story.name).putBoolean("failed", report.getBoolean("failed"))
            .putString("previous_exit", report.getString("previous_exit")?.take(2048)).commit()
    }

    @Synchronized fun last(): StartupReceipt? {
        if (prefs.getLong("installed", -1) != updatedAt(app.packageName) ||
            prefs.getLong("host_installed", -1) != updatedAt(RuleContract.HOST)) return null
        return StartupReceipt(
            prefs.getLong("seen", 0), prefs.getInt("pid", -1),
            SceneStartup.valueOf(requireNotNull(prefs.getString("home", null))),
            SceneStartup.valueOf(requireNotNull(prefs.getString("story", null))),
            prefs.getBoolean("failed", false), prefs.getString("previous_exit", null)
        )
    }
}
