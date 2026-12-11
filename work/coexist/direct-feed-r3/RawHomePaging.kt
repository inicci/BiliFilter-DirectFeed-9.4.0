package dev.tongyu.bilifilter.hook

import android.content.Context
import android.graphics.Rect
import android.util.Log
import android.view.View
import dev.tongyu.bilifilter.config.ConfigClient
import dev.tongyu.bilifilter.engine.Rules
import dev.tongyu.bilifilter.engine.Scene
import java.lang.ref.WeakReference
import java.util.WeakHashMap

/** A refresh or manual append starts one budget. Only new, successful network pages count. */
internal class RawBudget(val target: Int) {
    var fetched = 0
        private set
    var stopped = false
        private set
    val remaining get() = if (stopped) 0 else (target - fetched).coerceAtLeast(0)
    fun receive(size: Int) {
        if (stopped) return
        if (size <= 0) stopped = true else {
            fetched += size
            stopped = fetched >= target
        }
    }
}

internal data class HomeCursor(val index: Long, val pull: Boolean) {
    companion object {
        fun from(parameters: Map<String, String>): HomeCursor? {
            if (parameters["flush"]?.toIntOrNull() == null) return null
            val index = parameters["idx"]?.toLongOrNull() ?: return null
            val pull = when (parameters["pull"]) {
                "true", "1" -> true
                "false", "0" -> false
                else -> return null
            }
            return HomeCursor(index, pull)
        }
    }
}

/** Reuse the visible Pegasus list's own append action and cursor, after its previous action completes. */
internal class RawHomePaging(private val app: Context, private val loader: ClassLoader) {
    private val keys = KnownBili940.home
    private fun api(key: String) = feedMethod(keys.getValue(key), loader)
    private val up = api("up")
    private val vmGetter = api("vm")
    private val loading = api("loading")
    private val append = api("append")
    private val refresh = api("refresh")
    private val wrapper = api("boundary").returnType
    private val request = wrapper.getMethod("getRequestPram")
    // In the pinned 9.4.0 model these fields supply the Retrofit idx and pull parameters.
    private val index = request.returnType.getDeclaredField("a").apply { isAccessible = true }
    private val pull = request.returnType.getDeclaredField("b").apply { isAccessible = true }
    private val fromCache = wrapper.getMethod("isFromCache")
    private val getState = append.parameterTypes.first().getMethod("getState")
    private val actionFields = listOf(append, refresh).associate {
        it.declaringClass to it.declaringClass.declaredFields.single { field -> field.type == request.returnType }
            .apply { isAccessible = true }
    }

    private class Binding(list: View, callback: Any) {
        val list = WeakReference(list)
        val callback = WeakReference(callback)
    }
    private class Page(vm: Any) {
        val vm = WeakReference(vm)
        var binding: Binding? = null
        var budget: RawBudget? = null
        var request: WeakReference<Any>? = null
        var cursor: HomeCursor? = null
        var appendIssued = false
        var version = 0L
        fun cancel() {
            version++
            request = null
            cursor = null
            budget = null
            appendIssued = false
        }
    }
    private val pages = WeakHashMap<Any, Page>()

    fun bind(fragment: Any, list: View, listener: Any) {
        val field = listener.javaClass.declaredFields.singleOrNull { it.type == up.declaringClass } ?: return
        field.isAccessible = true
        val callback = field.get(listener) ?: return
        if (!callback.javaClass.declaredFields.any {
                it.type.isAssignableFrom(fragment.javaClass) && it.apply { isAccessible = true }.get(callback) === fragment
            }) return
        val vm = vmGetter.invoke(fragment) ?: return
        synchronized(pages) {
            val page = pages.getOrPut(vm) { Page(vm) }
            val old = page.binding
            if (old?.list?.get() === list && old.callback.get() === callback) return
            if (old != null) page.cancel()
            val binding = Binding(list, callback)
            page.binding = binding
            list.addOnAttachStateChangeListener(object : View.OnAttachStateChangeListener {
                override fun onViewAttachedToWindow(view: View) = Unit
                override fun onViewDetachedFromWindow(view: View) {
                    synchronized(pages) { if (page.binding === binding) page.cancel() }
                }
            })
        }
    }

    fun action(owner: Any, vm: Any, isAppend: Boolean) {
        if (!vmGetter.returnType.isInstance(vm) || (isAppend && busy(vm))) return
        val id = actionFields[owner.javaClass]?.get(owner) ?: return
        val cursor = HomeCursor(index.getLong(id), pull.getBoolean(id))
        val rules = ConfigClient.snapshot(app).rules
        synchronized(pages) {
            val page = pages.getOrPut(vm) { Page(vm) }
            val continuing = isAppend && page.appendIssued && page.budget?.target == rules.homeFetchCount
            page.version++
            page.appendIssued = false
            page.request = WeakReference(id)
            page.cursor = cursor
            if (!rules.active(Scene.HOME)) page.budget = null
            else if (!continuing) page.budget = RawBudget(rules.homeFetchCount.coerceIn(1, Rules.MAX_HOME_FETCH))
        }
    }

    fun requestSize(default: Int, cursor: HomeCursor): Int = synchronized(pages) {
        val matching = pages.values.singleOrNull { it.cursor == cursor && it.request?.get() != null }
        val budget = matching?.budget
        if (budget != null && budget.target == default && budget.remaining > 0) budget.remaining else default
    }

    private fun busy(vm: Any) = loading.invoke(getState.invoke(vm)) == true

    fun response(value: Any, raw: Int) {
        if (fromCache.invoke(value) == true) return
        val id = request.invoke(value) ?: return
        synchronized(pages) {
            val page = pages.values.singleOrNull { it.request?.get() === id } ?: return
            val rules = ConfigClient.snapshot(app).rules
            if (!rules.active(Scene.HOME)) return
            // The settings provider can finish loading after a cold first request.
            val current = page.budget ?: RawBudget(rules.homeFetchCount).also { page.budget = it }
            page.request = null
            page.cursor = null
            current.receive(raw)
            Log.i("BiliFilter", "Pegasus raw batch fetched=${current.fetched} target=${current.target}")
            val binding = page.binding ?: return
            val list = binding.list.get() ?: return
            val version = page.version
            if (current.remaining > 0) list.post { advance(page, binding, current, version, 0) }
        }
    }

    private fun advance(page: Page, binding: Binding, budget: RawBudget, version: Long, waits: Int) {
        try {
            val list = binding.list.get() ?: return
            if (!list.isAttachedToWindow || !list.hasWindowFocus() || !list.isShown ||
                !list.getGlobalVisibleRect(Rect())) return
            val vm = page.vm.get() ?: return
            val callback = binding.callback.get() ?: return
            val config = ConfigClient.snapshot(app).rules
            if (!config.active(Scene.HOME) || config.homeFetchCount != budget.target) return
            val loadingPage = busy(vm)
            synchronized(pages) {
                if (page.version != version || page.binding !== binding || page.budget !== budget || page.appendIssued) return
                if (loadingPage) {
                    if (waits < 30) list.postDelayed({ advance(page, binding, budget, version, waits + 1) }, 75L)
                    return
                }
                page.appendIssued = true
            }
            Log.i("BiliFilter", "Pegasus append remaining=${budget.remaining}")
            try { up.invoke(callback) } finally {
                // A no-op or cancelled host callback must not claim the next real user action.
                list.postDelayed({ synchronized(pages) { if (page.version == version) page.appendIssued = false } }, 1000L)
            }
        } catch (e: Exception) { Log.w("BiliFilter", "Home pagination stopped", e) }
    }
}
