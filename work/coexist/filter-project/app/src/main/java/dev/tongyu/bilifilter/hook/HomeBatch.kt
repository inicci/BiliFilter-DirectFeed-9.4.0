package dev.tongyu.bilifilter.hook

import android.util.Log
import dev.tongyu.bilifilter.engine.FilterEngine
import dev.tongyu.bilifilter.engine.Scene
import java.lang.reflect.Field
import java.lang.reflect.Method
import java.lang.reflect.Modifier
import java.util.concurrent.ConcurrentHashMap

/** Reads the returned wrapper. The host's original response and list are never edited in place. */
internal class HomeBatch(wrapperType: Class<*>) {
    val request = wrapperType.getMethod("getRequestPram")
    private val success = wrapperType.getMethod("getSuccess")
    private val response = wrapperType.getMethod("getResponse")
    private val items = response.returnType.getMethod("getItems")
    private val copyResponse = copyMethod(response.returnType, List::class.java)
    private val copyWrapper = copyMethod(wrapperType, response.returnType)
    private val cards = ConcurrentHashMap<Class<*>, Card>()
    private val names = ConcurrentHashMap<Class<*>, Field>()

    data class Filtered(val wrapper: Any, val available: Int, val removed: Int, val raw: Int)

    private class Card(type: Class<*>) {
        // Sections, banners and other holders need not implement the video getters.
        val target = type.methods.firstOrNull { it.name == "getCardGoto" && it.parameterCount == 0 }
            ?.apply { isAccessible = true }
        val destination = type.methods.firstOrNull { it.name == "getGoTo" && it.parameterCount == 0 }
            ?.apply { isAccessible = true }
        val title by lazy { type.getMethod("getTitle").apply { isAccessible = true } }
        val args by lazy { type.getMethod("getArgs").apply { isAccessible = true } }
        val upArgs by lazy { type.getMethod("getUpArgs").apply { isAccessible = true } }
    }

    fun filter(wrapper: Any, engine: FilterEngine): Filtered? {
        if (success.invoke(wrapper) != true) return null
        val model = response.invoke(wrapper) ?: return null
        val original = items.invoke(model) as? List<*> ?: return null
        val kept = ArrayList<Any?>(original.size)
        var removed = 0
        var available = 0
        for (item in original) {
            var video = false
            var drop = false
            try {
                if (item != null) {
                    drop = engine.blocks(Scene.HOME, HostCardSignals.home(item))
                    val card = cards.computeIfAbsent(item.javaClass, ::Card)
                    val target = card.target?.invoke(item) as? String
                    video = target in videoTargets || card.destination?.invoke(item) in videoTargets
                    if (video && !drop) {
                        val title = card.title.invoke(item) as String?
                        val primary = uploader(card.args.invoke(item))
                        val secondary = uploader(card.upArgs.invoke(item))
                        val owner = primary ?: secondary
                        if (primary != null && secondary != null && primary != secondary) {
                            Log.d("BiliFilter", "首页两处作者不一致，放行")
                        } else {
                            drop = engine.match(title, owner) != null
                        }
                    }
                }
            } catch (error: Throwable) {
                Log.d("BiliFilter", "首页条目字段异常，放行")
            }
            if (drop) {
                removed++
            } else {
                kept.add(item)
                if (video) available++
            }
        }
        if (removed == 0) return Filtered(wrapper, available, 0, original.size)
        val newResponse = copyFirst(copyResponse, model, kept)
        val newWrapper = copyFirst(copyWrapper, wrapper, newResponse)
        check(items.invoke(response.invoke(newWrapper)) === kept)
        return Filtered(newWrapper, available, removed, original.size)
    }

    private fun uploader(value: Any?): String? {
        if (value == null) return null
        val field = names.computeIfAbsent(value.javaClass) { type ->
            type.declaredFields.single { field ->
                field.type == String::class.java && field.declaredAnnotations.any { annotation ->
                    val kind = annotation.annotationClass.java
                    kind.name == "com.google.gson.annotations.SerializedName" &&
                        kind.getMethod("value").invoke(annotation) == "up_name"
                }
            }.apply { isAccessible = true }
        }
        return (field.get(value) as String?)?.takeIf(String::isNotBlank)
    }

    private fun copyMethod(type: Class<*>, first: Class<*>): Method =
        type.declaredMethods.single { method ->
            val parameters = method.parameterTypes
            method.name == "copy\$default" && Modifier.isStatic(method.modifiers) &&
                method.returnType == type && parameters.size in 4..34 &&
                parameters[0] == type && parameters[1] == first &&
                parameters[parameters.lastIndex - 1] == Int::class.javaPrimitiveType &&
                parameters.last() == Any::class.java
        }.apply { isAccessible = true }

    private fun copyFirst(method: Method, original: Any, first: Any): Any {
        // Kotlin's default-argument mask keeps every data-class property except component1.
        // The newer host adds a wrapper property, so derive the mask position from the signature.
        val parameters = method.parameterTypes
        val arguments = arrayOfNulls<Any>(parameters.size)
        arguments[0] = original
        arguments[1] = first
        for (index in 2 until parameters.size - 2) {
            arguments[index] = when (parameters[index]) {
                Boolean::class.javaPrimitiveType -> false
                Int::class.javaPrimitiveType -> 0
                Long::class.javaPrimitiveType -> 0L
                Float::class.javaPrimitiveType -> 0f
                Double::class.javaPrimitiveType -> 0.0
                Byte::class.javaPrimitiveType -> 0.toByte()
                Short::class.javaPrimitiveType -> 0.toShort()
                Char::class.javaPrimitiveType -> 0.toChar()
                else -> null
            }
        }
        arguments[arguments.lastIndex - 1] = -2
        return checkNotNull(method.invoke(null, *arguments))
    }

    companion object {
        // Pegasus uses both the presentation's card_goto and the item's actual media destination.
        private val videoTargets = setOf("av", "vertical_av", "inline_av", "av_ad", "ad_inline_av",
            "pgc", "inline_pgc", "bangumi")
    }
}
