package dev.tongyu.bilifilter.config

import android.content.ContentProvider
import android.content.ContentValues
import android.database.Cursor
import android.net.Uri
import android.os.Binder
import android.os.Bundle
import android.os.Process
import java.util.UUID

class RuleProvider : ContentProvider() {
    override fun onCreate() = true

    override fun call(method: String, arg: String?, extras: Bundle?): Bundle {
        val app = requireNotNull(context)
        val uid = Binder.getCallingUid()
        val trusted = uid == Process.myUid() ||
            (app.packageManager.checkSignatures(uid, Process.myUid()) ==
                android.content.pm.PackageManager.SIGNATURE_MATCH &&
                app.packageManager.getPackagesForUid(uid)?.contains(RuleContract.HOST) == true)
        if (!trusted) throw SecurityException("Unexpected BiliFilter caller")
        val store = RuleStore.get(app)
        return when (method) {
            RuleContract.STARTUP -> {
                if (uid == Process.myUid()) throw SecurityException("Startup reports require the host UID")
                if (store.runtime.record(requireNotNull(extras), Binder.getCallingPid())) {
                    app.contentResolver.notifyChange(RuleContract.uri, null)
                }
                Bundle()
            }
            RuleContract.READ -> Bundle().apply {
                putString(RuleContract.PAYLOAD, store.snapshot(requestedByHost = uid != Process.myUid()))
            }
            RuleContract.COUNT -> {
                val report = requireNotNull(extras)
                val writer = UUID.fromString(report.getString(RuleContract.WRITER)).toString()
                val total = report.getLong(RuleContract.TOTAL, -1)
                require(total >= 0)
                store.report(writer, total)
                app.contentResolver.notifyChange(RuleContract.uri, null)
                Bundle().apply { putLong(RuleContract.TOTAL, total) }
            }
            else -> throw IllegalArgumentException("Unknown BiliFilter operation")
        }
    }

    override fun getType(uri: Uri): String? = null
    override fun query(uri: Uri, projection: Array<out String>?, selection: String?,
                       selectionArgs: Array<out String>?, sortOrder: String?): Cursor? = null
    override fun insert(uri: Uri, values: ContentValues?): Uri? = null
    override fun update(uri: Uri, values: ContentValues?, selection: String?,
                        selectionArgs: Array<out String>?) = 0
    override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?) = 0
}
