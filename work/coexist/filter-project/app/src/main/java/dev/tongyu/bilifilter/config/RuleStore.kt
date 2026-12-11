package dev.tongyu.bilifilter.config

import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import android.net.Uri
import android.util.Log
import dev.tongyu.bilifilter.engine.Rules
import dev.tongyu.bilifilter.engine.CardCategory
import org.json.JSONArray
import org.json.JSONObject

internal object RuleContract {
    const val MODULE = "dev.tongyu.bilifilter.coexist.settings"
    const val HOST = "dev.tongyu.bilifilter.client"
    val uri: Uri = Uri.parse("content://$MODULE.rules/config")
    // An Android observer also receives ancestor notifications. Keep status and rules as siblings.
    val changes: Uri = Uri.parse("content://$MODULE.rules/changes")
    const val STARTUP_PROTOCOL = 1
    // Older 0.2.2 clients and providers use their original build number on the wire.
    const val LEGACY_STARTUP_VERSION = 4
    const val READ = "get_rules"
    const val COUNT = "report_total"
    const val STARTUP = "report_startup"
    const val PAYLOAD = "rules"
    const val MIRROR = "bilifilter_shared_rules"
    const val WRITER = "writer"
    const val TOTAL = "total"
}

internal object RuleCodec {
    fun encode(rules: Rules): String = JSONObject().apply {
        put("enabled", rules.enabled)
        put("home", rules.homeEnabled)
        put("story", rules.storyEnabled)
        put("keywords", JSONArray(rules.titleKeywords))
        put("regexes", JSONArray(rules.titleRegexes))
        put("uploaders", JSONArray(rules.blockedUploaders))
        put("fuzzy", rules.fuzzyUploader)
        put("limit", rules.maxAutoLoads)
        put("home_fetch", rules.homeFetchCount)
        put("home_categories", rules.homeCategories)
        put("story_categories", rules.storyCategories)
    }.toString()

    fun decode(value: String): Rules = JSONObject(value).run {
        Rules(
            enabled = getBoolean("enabled"),
            homeEnabled = getBoolean("home"),
            storyEnabled = getBoolean("story"),
            titleKeywords = strings("keywords"),
            titleRegexes = strings("regexes"),
            blockedUploaders = strings("uploaders"),
            fuzzyUploader = getBoolean("fuzzy"),
            maxAutoLoads = getInt("limit").coerceIn(1, 3),
            homeFetchCount = optInt("home_fetch", Rules.DEFAULT_HOME_FETCH).coerceIn(1, Rules.MAX_HOME_FETCH),
            homeCategories = optInt("home_categories", CardCategory.homeMask) and CardCategory.homeMask,
            storyCategories = optInt("story_categories", CardCategory.storyMask) and CardCategory.storyMask
        )
    }

    private fun JSONObject.strings(key: String): List<String> {
        val items = getJSONArray(key)
        return List(items.length()) { items.getString(it) }
    }
}

/** The module owns this database. Host processes can only fetch rules and report counts. */
internal class RuleStore private constructor(private val app: Context) :
    SQLiteOpenHelper(app, "bilifilter.db", null, 2) {
    val runtime = RuntimeReceipts(app)

    override fun onCreate(db: SQLiteDatabase) {
        db.execSQL("CREATE TABLE config (id INTEGER PRIMARY KEY, payload TEXT NOT NULL, host_requested INTEGER NOT NULL DEFAULT 0)")
        insertDefaultRules(db)
        db.execSQL("CREATE TABLE counters (writer TEXT PRIMARY KEY, total INTEGER NOT NULL)")
    }

    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {
        if (oldVersion < 2) {
            db.execSQL("ALTER TABLE config ADD COLUMN host_requested INTEGER NOT NULL DEFAULT 0")
            insertDefaultRules(db)
        }
    }

    private fun insertDefaultRules(db: SQLiteDatabase) {
        db.execSQL("INSERT OR IGNORE INTO config(id, payload) VALUES(1, ?)", arrayOf(RuleCodec.encode(Rules())))
    }

    fun snapshot(requestedByHost: Boolean = false): String {
        var pendingRequest = false
        val payload = readableDatabase.rawQuery("SELECT payload, host_requested FROM config WHERE id=1", null).use {
            check(it.moveToFirst())
            pendingRequest = requestedByHost && it.getInt(1) == 0
            it.getString(0)
        }
        if (pendingRequest) noteHostRequest(payload)
        return payload
    }

    fun hostRequestedRules(): Boolean = readableDatabase.rawQuery(
        "SELECT host_requested FROM config WHERE id=1", null
    ).use { it.moveToFirst() && it.getInt(0) != 0 }

    private fun noteHostRequest(payload: String) {
        try {
            val changed = writableDatabase.update("config", ContentValues().apply { put("host_requested", 1) },
                "id=1 AND payload=? AND host_requested=0", arrayOf(payload))
            if (changed > 0) app.contentResolver.notifyChange(RuleContract.uri, null)
        } catch (e: RuntimeException) {
            Log.d("BiliFilter", "Could not record rules request", e)
        }
    }

    @Suppress("DEPRECATION")
    @Synchronized
    fun save(rules: Rules) {
        val payload = RuleCodec.encode(rules)
        val updated = writableDatabase.update("config", ContentValues().apply {
            put("payload", payload)
            put("host_requested", 0)
        }, "id=1 AND payload<>?", arrayOf(payload))
        if (updated > 0) {
            try {
                app.contentResolver.notifyChange(RuleContract.changes, null, 0)
            } catch (_: RuntimeException) {
                Log.d("BiliFilter", "Configuration notification unavailable")
            }
        }
        // LSPosed 93+ makes this preferences file available to XSharedPreferences.
        // The provider and standalone UI always use the database as their authority.
        try {
            val preferences = app.getSharedPreferences(RuleContract.MIRROR, Context.MODE_WORLD_READABLE)
            check(preferences.edit().putString(RuleContract.PAYLOAD, payload).commit())
        } catch (e: Exception) {
            Log.d("BiliFilter", "XSharedPreferences mirror unavailable; provider rules saved", e)
        }
    }

    /** Absolute per-writer totals make a repeated report after a lost acknowledgement harmless. */
    fun report(writer: String, total: Long) {
        val db = writableDatabase
        db.beginTransaction()
        try {
            db.execSQL("INSERT OR IGNORE INTO counters(writer, total) VALUES(?, 0)", arrayOf(writer))
            db.execSQL("UPDATE counters SET total = MAX(total, ?) WHERE writer = ?", arrayOf<Any>(total, writer))
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
    }

    fun total(): Long = readableDatabase.rawQuery(
        "SELECT COALESCE(SUM(total), 0) FROM counters", null
    ).use { it.moveToFirst(); it.getLong(0) }

    companion object {
        @Volatile private var instance: RuleStore? = null
        fun get(context: Context): RuleStore = instance ?: synchronized(this) {
            instance ?: RuleStore(context.applicationContext).also { instance = it }
        }
    }
}
