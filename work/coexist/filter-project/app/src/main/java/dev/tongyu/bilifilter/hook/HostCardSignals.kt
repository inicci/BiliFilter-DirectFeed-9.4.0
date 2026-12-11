package dev.tongyu.bilifilter.hook

import dev.tongyu.bilifilter.engine.CardCategory
import java.lang.reflect.Field
import java.lang.reflect.Method
import java.lang.reflect.Modifier
import java.util.concurrent.ConcurrentHashMap

/** Read type, destination, visual labels and explicit commercial flags from native card models. */
internal object HostCardSignals {
    private val wanted = setOf("getGoto", "getGoTo", "getCardGoto", "getCardType", "getUri", "getAdInfo",
        "isAd", "isAdLoc", "getGotoIsAd", "isNaturalAd", "isAdLive", "isAdImage", "isLive",
        "isChargePreviewVideo", "getUpowerInfo", "getShowPaywall", "getIntroductionBadge", "getSpaceArchiveBadge",
        "getRcmdReasonStyle", "getBadge", "getBadgeStyle", "getBadgeInfo", "getDescButton", "getText", "getLabelText")
    private val wireNames = mapOf("badge" to "getBadge", "badge_style" to "getBadgeStyle",
        "badge_info" to "getBadgeInfo", "rcmd_reason_style" to "getRcmdReasonStyle", "desc_button" to "getDescButton",
        "text" to "getText", "label_text" to "getLabelText", "uri" to "getUri")
    private val getters = ConcurrentHashMap<Class<*>, Map<String, Method>>()
    private val displayFields = ConcurrentHashMap<Class<*>, Map<String, Field>>()

    private fun fields(type: Class<*>): Map<String, Field> {
        val result = mutableMapOf<String, Field>()
        var base: Class<*>? = type
        while (base != null && base != Any::class.java && !base.name.startsWith("java.")) {
            for (field in base.declaredFields) {
                if (Modifier.isStatic(field.modifiers)) continue
                val serializedName = field.declaredAnnotations.firstOrNull {
                    it.annotationClass.java.name == "com.google.gson.annotations.SerializedName"
                }
                val key = if (serializedName == null) field.name
                    else serializedName.annotationClass.java.getMethod("value").invoke(serializedName) as String
                val accessor = wireNames[key] ?: continue
                if (accessor !in result) result[accessor] = field.apply { isAccessible = true }
            }
            base = base.superclass
        }
        return result
    }

    private fun read(item: Any?, name: String): Any? {
        if (item == null) return null
        val type = item.javaClass
        val methods = getters.computeIfAbsent(type) { cls ->
            cls.methods.filter { it.parameterCount == 0 && it.name in wanted }.associateBy { it.name }
        }
        val method = methods[name]
        return try {
            if (method != null) method.invoke(item)
            else if (name in wireNames.values) displayFields.computeIfAbsent(type, ::fields)[name]?.get(item)
            else null
        } catch (_: ReflectiveOperationException) { null }
    }

    private fun badge(value: Any?): Int = CardCategory.fromLabel(value as? String
        ?: read(value, "getText") as? String ?: read(value, "getLabelText") as? String)

    fun home(item: Any): Int {
        var bits = CardCategory.fromType(read(item, "getCardGoto") as? String) or
            CardCategory.fromType(read(item, "getGoTo") as? String) or
            CardCategory.fromType(read(item, "getCardType") as? String) or CardCategory.fromLink(read(item, "getUri") as? String)
        val info = read(item, "getAdInfo")
        if (read(info, "isAd") == true || read(info, "isAdLoc") == true) bits = bits or CardCategory.AD.bit
        for (field in listOf("getRcmdReasonStyle", "getBadge", "getBadgeStyle", "getBadgeInfo"))
            bits = bits or badge(read(item, field))
        // A description button may link to an ordinary uploader. Its caption alone is ambiguous.
        val button = read(item, "getDescButton")
        val link = read(button, "getUri") as? String
        return bits or if (link.isNullOrBlank()) badge(button) else CardCategory.fromLink(link)
    }

    fun story(item: Any): Int {
        var bits = CardCategory.fromType(read(item, "getGoto") as? String) or
            CardCategory.fromType(read(item, "getCardGoto") as? String)
        val liveAd = read(item, "isAdLive") == true
        if (liveAd || read(item, "isLive") == true) bits = bits or CardCategory.LIVE.bit
        if (liveAd || read(item, "isAdImage") == true || read(item, "getGotoIsAd") == true ||
            read(item, "isNaturalAd") == true || read(item, "isAd") == true) bits = bits or CardCategory.AD.bit
        val power = read(item, "getUpowerInfo")
        if (read(item, "isChargePreviewVideo") == true || read(power, "getShowPaywall") == true ||
            ((badge(read(power, "getIntroductionBadge")) or badge(read(power, "getSpaceArchiveBadge"))) and CardCategory.CHARGE.bit) != 0)
            bits = bits or CardCategory.CHARGE.bit
        return bits
    }
}
