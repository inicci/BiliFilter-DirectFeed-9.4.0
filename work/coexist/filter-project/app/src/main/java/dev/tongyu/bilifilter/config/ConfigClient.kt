package dev.tongyu.bilifilter.config

import android.app.ActivityManager
import android.app.Application
import android.content.Context
import android.content.Intent
import android.database.ContentObserver
import android.os.Build
import android.os.Bundle
import android.os.Process
import android.os.SystemClock
import android.util.Log
import dev.tongyu.bilifilter.engine.FilterEngine
import dev.tongyu.bilifilter.engine.Rules
import dev.tongyu.bilifilter.engine.Scene
import java.util.UUID
import java.util.concurrent.Executors

internal class RuleSnapshot(val rules: Rules) {
    val engine = FilterEngine(rules)
    fun active(scene: Scene) = rules.active(scene) && (engine.hasMatchers || rules.categories(scene) != 0)
}

internal object ConfigClient {
    private val disabled = RuleSnapshot(Rules(enabled = false))
    @Volatile private var current = disabled
    private val updates = Executors.newSingleThreadExecutor()
    private val lock = Any()
    @Volatile private var nextCheck = 0L
    private var queued = false
    private var revision = 0L
    // Only the update worker accesses these fields.
    private var observer: ContentObserver? = null
    private var checkedGrant = false
    private var cached: Pair<String, RuleSnapshot>? = null
    private val counters = Executors.newSingleThreadExecutor()
    private var acknowledged = 0L // Accessed only on the counter worker.

    fun snapshot(context: Context): RuleSnapshot {
        if (SystemClock.elapsedRealtime() >= nextCheck) schedule(context.applicationContext, false)
        return current
    }

    private fun schedule(app: Context, changed: Boolean) {
        synchronized(lock) {
            if (changed) {
                revision++
                current = disabled
                nextCheck = 0
            }
            if (queued || SystemClock.elapsedRealtime() < nextCheck) return
            queued = true
        }
        updates.execute {
            observe(app)
            while (true) {
                val before = synchronized(lock) { revision }
                val loaded = load(app)
                synchronized(lock) {
                    if (before == revision) {
                        current = loaded ?: disabled
                        // Also refresh with an older companion or after a missed notification.
                        nextCheck = SystemClock.elapsedRealtime() + if (loaded == null) 1_000L else 5_000L
                        queued = false
                        return@execute
                    }
                }
            }
        }
    }

    private fun observe(app: Context) {
        if (observer != null) return
        val listener = object : ContentObserver(null) {
            override fun onChange(selfChange: Boolean) = schedule(app, true)
        }
        try {
            app.contentResolver.registerContentObserver(RuleContract.changes, false, listener)
            observer = listener
        } catch (_: RuntimeException) {
            // Periodic background reads also support providers without an observer grant.
        }
    }

    private fun load(app: Context): RuleSnapshot? {
        return try {
            val payload = loadPayload(app) ?: return null
            cached?.takeIf { it.first == payload }?.second ?: RuleSnapshot(RuleCodec.decode(payload)).also {
                cached = payload to it
            }
        } catch (e: Throwable) {
            Log.d("BiliFilter", "Rule snapshot unavailable")
            null
        }
    }

    private fun loadPayload(app: Context): String? = try {
        val reply = app.contentResolver.call(RuleContract.uri, RuleContract.READ, null, null)
        val value = requireNotNull(reply?.getString(RuleContract.PAYLOAD))
        keepGrant(app)
        // Also flush a counter persisted before the host process last stopped.
        counters.execute { syncCount(app, 0) }
        value
    } catch (_: Throwable) {
        RuleFallback.read()
    }

    fun recordBlocked(context: Context, count: Int) {
        if (count <= 0) return
        val app = context.applicationContext
        counters.execute { syncCount(app, count) }
    }

    private fun syncCount(app: Context, delta: Int) {
        try {
            // Separate files keep multiple host processes from writing the same preferences.
            val name = if (Build.VERSION.SDK_INT >= 28) Application.getProcessName() else {
                val manager = app.getSystemService(ActivityManager::class.java)
                manager.runningAppProcesses.first { it.pid == Process.myPid() }.processName
            }
            val prefs = app.getSharedPreferences("bilifilter_count_$name", Context.MODE_PRIVATE)
            val old = prefs.getLong(RuleContract.TOTAL, 0)
            if (delta == 0 && old <= acknowledged) return
            val total = Math.addExact(old, delta.toLong())
            val writer = prefs.getString(RuleContract.WRITER, null) ?: UUID.randomUUID().toString()
            if (delta > 0) {
                check(prefs.edit().putLong(RuleContract.TOTAL, total)
                    .putString(RuleContract.WRITER, writer).commit())
            }
            val report = Bundle().apply {
                putString(RuleContract.WRITER, writer)
                putLong(RuleContract.TOTAL, total)
            }
            val result = app.contentResolver.call(RuleContract.uri, RuleContract.COUNT, null, report)
            check(result?.getLong(RuleContract.TOTAL, -1) == total)
            acknowledged = total
        } catch (e: Throwable) {
            Log.d("BiliFilter", "Counter sync failed; stored totals are retried on the next batch", e)
        }
    }

    private fun keepGrant(context: Context) {
        if (checkedGrant) return
        try {
            context.contentResolver.takePersistableUriPermission(
                RuleContract.uri, Intent.FLAG_GRANT_READ_URI_PERMISSION
            )
            checkedGrant = true
        } catch (_: SecurityException) {
            // A visible provider can also be reached before the settings app grants this URI.
        }
    }
}
