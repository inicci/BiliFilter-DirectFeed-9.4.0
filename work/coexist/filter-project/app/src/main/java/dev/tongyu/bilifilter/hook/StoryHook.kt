package dev.tongyu.bilifilter.hook

import android.app.Activity
import android.content.Context
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.util.Log
import android.view.View
import android.widget.Toast
import dev.tongyu.bilifilter.config.ConfigClient
import dev.tongyu.bilifilter.engine.CircuitBreaker
import dev.tongyu.bilifilter.engine.Rules
import dev.tongyu.bilifilter.engine.Scene
import java.lang.reflect.Modifier
import java.util.Collections
import java.util.IdentityHashMap
import java.util.WeakHashMap

internal class StoryHook(private val ctx: Context, private val hooks: HostHooks, private val points: StoryPoints) {
    private class Session(val entry: StoryVideoId?) {
        val breaker = CircuitBreaker()
        val seen = SeenStoryVideos()
        var firstBatch = true
        var dragging = false
        var revision = 0L
    }

    private val main = Handler(Looper.getMainLooper())
    private val sessions = Collections.synchronizedMap(WeakHashMap<Any, Session>())
    private val initializing = ThreadLocal<Any>()
    private val counts = Collections.synchronizedMap(IdentityHashMap<Any, Int>())
    private val fragment = points.request.declaringClass
    private val pager = points.currentItem.declaringClass
    private val adapter = points.queueItem.declaringClass
    private val items = StoryItems(points.queueItem.returnType)
    private val callbackOwner = points.batch.declaringClass.fieldOf(fragment)
    private val scrollOwner = points.scrollState.declaringClass.fieldOf(fragment)
    private val playerField = fragment.fieldOf(pager)
    private val adapterField = pager.fieldOf(adapter)
    private val index = pager.getMethod("getCurrentIndex")
    private val count = adapter.getMethod("getItemCount")
    private val getActivity = fragment.getMethod("getActivity")
    private val getArguments = fragment.getMethod("getArguments")
    private val getView = fragment.getMethod("getView")
    private val loader = fragment.declaredFields.single { field ->
        !Modifier.isStatic(field.modifiers) && runCatching {
            field.type.declaredMethods.any {
                val args = it.parameterTypes
                args.firstOrNull() == Context::class.java &&
                    args.lastOrNull() in points.batch.declaringClass.interfaces
            }
        }.getOrDefault(false)
    }.apply { isAccessible = true }
    private val busy = loader.type.declaredFields.single {
        !Modifier.isStatic(it.modifiers) && it.type == Boolean::class.javaPrimitiveType
    }.apply { isAccessible = true }
    private val appendArguments = appendTemplate()

    private fun Class<*>.fieldOf(type: Class<*>) = declaredFields.single {
        !Modifier.isStatic(it.modifiers) && type.isAssignableFrom(it.type)
    }.apply { isAccessible = true }

    private fun newSession(owner: Any): Session {
        val activity = getActivity.invoke(owner) as? Activity
        val selected = StoryVideoId.fromRoute(getArguments.invoke(owner) as? Bundle, activity?.intent)
        return Session(selected.takeIf { it.known })
    }

    private fun activeSession(owner: Any): Session? {
        sessions[owner]?.let { return it }
        // On the first install DexKit may finish after onViewCreated. Adopt an already
        // mounted fragment, but never resurrect a destroyed view for a delayed response.
        if (getView.invoke(owner) !is View) return null
        return synchronized(sessions) { sessions.getOrPut(owner) { newSession(owner) } }
    }

    fun install() {
        val create = fragment.getDeclaredMethod("onViewCreated", View::class.java, Bundle::class.java)
        val destroy = fragment.getDeclaredMethod("onDestroyView")
        val response = requireNotNull(points.batch.parameterTypes[1].enclosingClass)
        val launchItems = response.getMethod("getItems")
        require(List::class.java.isAssignableFrom(launchItems.returnType))

        hooks.before(create) { call ->
            val owner = requireNotNull(call.receiver)
            sessions[owner] = newSession(owner)
            initializing.set(owner)
        }
        // A pre-supplied feed is consumed directly during view creation. Network callbacks
        // read this same getter; leave those alone and filter at the callback boundary.
        hooks.after(launchItems) { call ->
            val owner = initializing.get() ?: return@after
            val session = sessions[owner] ?: return@after
            if (call.failed) return@after
            val original = call.result as? List<*> ?: return@after
            val config = ConfigClient.snapshot(ctx)
            if (!config.active(Scene.STORY)) return@after
            val entry = session.entry
            val kept = items.filter(original, config.engine, entry, categoriesOnly = entry == null)
            if (kept !== original) {
                call.result = kept
                ConfigClient.recordBlocked(ctx, original.size - kept.size)
            }
        }
        hooks.after(create) { call ->
            initializing.remove()
            val owner = call.receiver ?: return@after
            if (!call.failed) schedule(owner)
        }
        hooks.before(destroy) { call -> sessions.remove(call.receiver) }
        hooks.before(points.request) { call ->
            val owner = call.args.firstOrNull() ?: return@before
            val session = activeSession(owner) ?: return@before
            synchronized(session) {
                session.revision++
                // The ordinary swipe branch only appends. Even a repeated launch ID
                // in that response is a new recommendation and gets filtered normally.
                if ((1 until call.args.size).all { call.args[it] == appendArguments[it] })
                    session.firstBatch = false
            }
        }

        hooks.before(points.batch) { call ->
            val owner = callbackOwner.get(call.receiver) ?: return@before
            val session = activeSession(owner) ?: return@before
            val original = call.args[0] as? List<*> ?: return@before
            val config = ConfigClient.snapshot(ctx)
            val first = synchronized(session) { session.firstBatch.also { session.firstBatch = false } }
            if (!config.active(Scene.STORY)) return@before
            val player = if (first) playerField.get(owner) else null
            val protectsEntry = first && (player == null || (index.invoke(player) as Int) <= 0)
            val entry = if (protectsEntry) session.entry else null
            val kept = items.filter(original, config.engine, entry, categoriesOnly = protectsEntry && entry == null)
            if (kept !== original) {
                call.args[0] = kept
                counts[kept] = original.size - kept.size
            }
        }
        hooks.after(points.batch) { call ->
            val removed = counts.remove(call.args[0]) ?: 0
            if (call.failed) return@after
            if (removed > 0) ConfigClient.recordBlocked(ctx, removed)
            val owner = callbackOwner.get(call.receiver) ?: return@after
            schedule(owner)
        }
        hooks.before(points.scrollState) { call ->
            val owner = scrollOwner.get(call.receiver) ?: return@before
            val session = activeSession(owner) ?: return@before
            when (call.args[0]) {
                1 -> if (!session.dragging) { // Android pager SCROLL_STATE_DRAGGING
                    session.dragging = true
                    session.breaker.manualInteraction()
                    rememberCurrent(owner, session)
                }
                0 -> if (session.dragging) {
                    session.dragging = false
                    rememberCurrent(owner, session)
                    schedule(owner)
                }
            }
        }
    }

    private fun rememberCurrent(owner: Any, session: Session) {
        val player = playerField.get(owner) ?: return
        val item = points.currentItem.invoke(player) ?: return
        val id = items.id(item)
        session.seen.remember(id)
    }

    private fun schedule(owner: Any) {
        val session = sessions[owner] ?: return
        val revision = synchronized(session) { ++session.revision }
        // The native response handler clears its loading flag *after* the Story callback.
        main.post {
            try {
                if (sessions[owner] !== session || synchronized(session) { session.revision != revision })
                    return@post
                val view = getView.invoke(owner) as? View ?: return@post
                if (!view.isAttachedToWindow || !view.isShown) return@post
                val config = ConfigClient.snapshot(ctx)
                if (!config.active(Scene.STORY)) return@post
                val requestController = loader.get(owner) ?: return@post
                if (busy.getBoolean(requestController)) return@post
                val player = playerField.get(owner) ?: return@post
                val queue = adapterField.get(player) ?: return@post
                val position = index.invoke(player) as Int
                val size = count.invoke(queue) as Int
                if (size < 0 || (size > 0 && position !in 0 until size)) return@post
                rememberCurrent(owner, session)
                var remaining = 0
                for (i in (position.coerceAtLeast(-1) + 1) until size) {
                    val next = points.queueItem.invoke(queue, i) ?: continue
                    if (items.isVideo(next) && !session.seen.alreadySeen(items.id(next))) remaining++
                    if (remaining == Scene.STORY.minimumAvailable) break
                }
                refill(owner, session, remaining, config.rules)
            } catch (error: Throwable) {
                Log.d("BiliFilter", "Story 队列读取或补货异常，保留宿主状态", error)
            }
        }
    }

    private fun refill(owner: Any, session: Session, remaining: Int, rules: Rules) {
        when (session.breaker.afterBatch(Scene.STORY, remaining, rules.maxAutoLoads)) {
            CircuitBreaker.Decision.NONE -> Unit
            CircuitBreaker.Decision.TRIP -> {
                Log.d("BiliFilter", "Story 触发熔断，剩余未看视频 $remaining")
                Toast.makeText(ctx, "竖屏连续补货已达上限，上下滑动可重试", Toast.LENGTH_SHORT).show()
            }
            CircuitBreaker.Decision.LOAD_MORE -> {
                val args = appendArguments.copyOf()
                args[0] = owner
                Log.d("BiliFilter", "Story 触发自动补货，剩余未看视频 $remaining")
                points.request.invoke(null, *args)
            }
        }
    }

    private fun appendTemplate(): Array<Any?> {
        // The page-selected caller supplies zero/null values and mask 0xFFA in both APKs.
        // Match the two observed bridge prototypes before reusing that call convention.
        val signature = points.request.parameterTypes
        val tail = listOf("int", "long", "long", "java.lang.String", "java.util.Map", "long",
            "java.lang.String", "java.util.Map", "int")
        val rest = signature.drop(1).map { it.name }
        require(Modifier.isStatic(points.request.modifiers) && signature.first() == fragment &&
            (rest == listOf("boolean", "boolean") + tail || rest == listOf("boolean") + tail))
        return Array<Any?>(signature.size) { i -> when (signature[i].name) {
            "boolean" -> false
            "long" -> 0L
            "int" -> if (i == signature.lastIndex) 0xFFA else 0
            else -> null
        } }
    }
}
