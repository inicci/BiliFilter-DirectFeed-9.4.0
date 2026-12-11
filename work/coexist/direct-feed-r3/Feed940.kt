package dev.tongyu.bilifilter.hook

import android.content.Context
import android.os.Bundle
import android.util.Log
import android.view.View
import dev.tongyu.bilifilter.config.ConfigClient
import dev.tongyu.bilifilter.config.RuleContract
import dev.tongyu.bilifilter.config.RuntimeReport
import dev.tongyu.bilifilter.engine.Rules
import dev.tongyu.bilifilter.engine.Scene
import java.lang.reflect.Method

internal enum class FeedEvent { STORY_VIEW, DESTROY, PRELOADED, REQUEST, STORY_BATCH, SCROLL }

internal class Call(val receiver: Any?, val args: Array<Any?>, var result: Any?, val failed: Boolean)

internal class HostHooks(private val sites: Map<Method, FeedEvent>) {
    private val before = mutableMapOf<FeedEvent, (Call) -> Unit>()
    private val after = mutableMapOf<FeedEvent, (Call) -> Unit>()
    fun before(method: Method, callback: (Call) -> Unit) { check(before.put(sites.getValue(method), callback) == null) }
    fun after(method: Method, callback: (Call) -> Unit) { check(after.put(sites.getValue(method), callback) == null) }
    fun finish() { check(before.keys + after.keys == sites.values.toSet()) }
    fun deliver(event: FeedEvent, isAfter: Boolean, call: Call): Call? {
        return try {
            val callback = (if (isAfter) after else before)[event] ?: return null
            callback(call)
            call
        } catch (e: Exception) {
            Log.w("BiliFilter", "Story callback $event", e)
            null
        }
    }
}

/** Only these two pages in the main Bilibili application call this class. */
object Feed940 {
    @Volatile private var app: Context? = null
    @Volatile private var batch: HomeBatch? = null
    @Volatile private var story: HostHooks? = null
    private var report: RuntimeReport? = null
    @Volatile private var paging: RawHomePaging? = null
    private val creatingHome = ThreadLocal<Any>()

    @Synchronized private fun mounted(view: View?): Context? {
        app?.let { return it }
        val context = view?.context?.applicationContext ?: return null
        if (context.packageName != RuleContract.HOST) return null
        app = context
        ConfigClient.snapshot(context)
        report = RuntimeReport(context).also { receipt ->
            receipt.entered()
            java.util.concurrent.ForkJoinPool.commonPool().execute {
                try {
                    dev.tongyu.bilifilter.config.NativeExit.last(context)?.let {
                        receipt.previousExit(it)
                        Log.i("BiliFilter", "Previous main process: $it")
                    }
                } catch (e: Exception) { Log.d("BiliFilter", "Exit history unavailable") }
            }
        }
        return context
    }

    @JvmStatic fun homeEnter(owner: Any?, view: View?) {
        try {
            val ctx = mounted(view) ?: return
            if (owner == null) return
            if (paging == null) synchronized(this) {
                if (paging == null) paging = RawHomePaging(ctx, ctx.classLoader)
            }
            creatingHome.set(owner)
        } catch (e: Exception) { Log.w("BiliFilter", "Home page setup", e) }
        catch (e: LinkageError) { Log.w("BiliFilter", "Home pagination unavailable", e) }
    }

    @JvmStatic fun homeLeave() = creatingHome.remove()
    @JvmStatic fun homeListener(view: Any?, callback: Any?) {
        val owner = creatingHome.get() ?: return
        try {
            if (view is View && callback != null) paging?.bind(owner, view, callback)
        } catch (e: Exception) { Log.w("BiliFilter", "Home pagination binding", e) }
    }
    private fun action(owner: Any?, vm: Any?, append: Boolean) {
        try {
            if (owner != null && vm != null) paging?.action(owner, vm, append)
        } catch (e: Exception) { Log.w("BiliFilter", "Home request tracking", e) }
    }
    @JvmStatic fun homeAppend(owner: Any?, vm: Any?) = action(owner, vm, true)
    @JvmStatic fun homeRefresh(owner: Any?, vm: Any?) = action(owner, vm, false)

    @JvmStatic fun homeParams(params: MutableMap<String, String>?) {
        try {
            val ctx = app ?: return
            val rules = ConfigClient.snapshot(ctx).rules
            if (params != null && rules.active(Scene.HOME)) {
                val cursor = HomeCursor.from(params) ?: return
                val target = rules.homeFetchCount.coerceIn(1, Rules.MAX_HOME_FETCH)
                val size = paging?.requestSize(target, cursor) ?: target
                params["ps"] = size.toString()
                Log.i("BiliFilter", "Pegasus request ps=$size")
            }
        } catch (e: Exception) { Log.w("BiliFilter", "Home page-size parameter", e) }
    }

    @JvmStatic fun homeResult(value: Any?): Any? {
        if (value == null) return null
        try {
            val ctx = app ?: return value
            val config = ConfigClient.snapshot(ctx)
            if (!config.rules.active(Scene.HOME)) return value
            val reader = batch ?: synchronized(this) {
                batch ?: HomeBatch(value.javaClass).also {
                    batch = it
                    report?.scene(Scene.HOME, true)
                }
            }
            val result = reader.filter(value, config.engine) ?: return value
            if (result.removed > 0) ConfigClient.recordBlocked(ctx, result.removed)
            Log.i("BiliFilter", "Pegasus response raw=${result.raw} hidden=${result.removed}")
            try { paging?.response(value, result.raw) }
            catch (e: Exception) { Log.w("BiliFilter", "Home raw count", e) }
            return result.wrapper
        } catch (e: Exception) {
            Log.w("BiliFilter", "Keeping original home response", e)
            return value
        }
    }

    @Synchronized private fun installStory(ctx: Context) {
        if (story != null) return
        val loader = ctx.classLoader
        val m = KnownBili940.story.mapValues { feedMethod(it.value, loader) }
        val p = StoryPoints(m.getValue("batch"), m.getValue("request"), m.getValue("current"),
            m.getValue("item"), m.getValue("scroll"))
        val fragment = p.request.declaringClass
        val response = requireNotNull(p.batch.parameterTypes[1].enclosingClass)
        val events = mapOf(p.batch to FeedEvent.STORY_BATCH, p.request to FeedEvent.REQUEST,
            p.scrollState to FeedEvent.SCROLL, response.getMethod("getItems") to FeedEvent.PRELOADED,
            fragment.getDeclaredMethod("onViewCreated", View::class.java, Bundle::class.java) to FeedEvent.STORY_VIEW,
            fragment.getDeclaredMethod("onDestroyView") to FeedEvent.DESTROY)
        story = HostHooks(events).also { StoryHook(ctx, it, p).install(); it.finish() }
        report?.scene(Scene.STORY, true)
    }

    private fun before(event: FeedEvent, owner: Any?, vararg args: Any?) =
        story?.deliver(event, false, Call(owner, arrayOf(*args), null, false))
    private fun after(event: FeedEvent, owner: Any?, value: Any? = null, failed: Boolean = false, vararg args: Any?) =
        story?.deliver(event, true, Call(owner, arrayOf(*args), value, failed))

    @JvmStatic fun storyEnter(owner: Any?, view: View?) {
        try {
            if (story == null) mounted(view)?.let(::installStory)
            before(FeedEvent.STORY_VIEW, owner)
        } catch (e: Exception) { Log.w("BiliFilter", "Story initialization", e) }
        catch (e: LinkageError) { Log.w("BiliFilter", "Story model unavailable", e) }
    }
    @JvmStatic fun storyLeave(owner: Any?, failed: Boolean) { after(FeedEvent.STORY_VIEW, owner, null, failed) }
    @JvmStatic fun storyDestroy(owner: Any?) { before(FeedEvent.DESTROY, owner) }
    @JvmStatic fun storyPreloaded(value: List<*>?): List<*>? =
        after(FeedEvent.PRELOADED, null, value)?.result as? List<*> ?: value
    @JvmStatic fun storyRequest(owner: Any?, first: Boolean, second: Boolean, kind: Int, from: Long, to: Long,
        id: String?, extras: Map<*, *>?, token: Long, track: String?, options: Map<*, *>?, mask: Int) {
        before(FeedEvent.REQUEST, null, owner, first, second, kind, from, to, id, extras, token, track, options, mask)
    }
    @JvmStatic fun storyBatch(owner: Any?, value: List<*>?): List<*>? =
        before(FeedEvent.STORY_BATCH, owner, value)?.args?.get(0) as? List<*> ?: value
    @JvmStatic fun storyBatchDone(owner: Any?, value: List<*>?, failed: Boolean) {
        after(FeedEvent.STORY_BATCH, owner, null, failed, value)
    }
    @JvmStatic fun storyScroll(owner: Any?, state: Int) { before(FeedEvent.SCROLL, owner, state) }
}
