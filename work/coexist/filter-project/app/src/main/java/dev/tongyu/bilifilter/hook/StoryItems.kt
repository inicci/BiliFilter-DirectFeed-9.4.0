package dev.tongyu.bilifilter.hook

import android.content.Intent
import android.os.Bundle
import android.util.Log
import dev.tongyu.bilifilter.engine.FilterEngine
import dev.tongyu.bilifilter.engine.Scene

internal data class StoryVideoId(val aid: Long?, val bvid: String?) {
    val known get() = aid != null || bvid != null
    fun matches(other: StoryVideoId) =
        (aid != null && aid == other.aid) || (bvid != null && bvid == other.bvid)

    companion object {
        private val bv = Regex("BV[0-9A-Za-z]+")

        @Suppress("DEPRECATION")
        fun fromRoute(arguments: Bundle?, intent: Intent?): StoryVideoId {
            fun parse(aid: String?, bvid: String?, id: String?): StoryVideoId {
                val number = sequenceOf(aid, id).filterNotNull()
                    .mapNotNull { it.removePrefix("av").toLongOrNull() }.firstOrNull { it > 0 }
                val code = sequenceOf(bvid, id).filterNotNull().firstOrNull { bv.matches(it) }
                return StoryVideoId(number, code)
            }
            for (bundle in listOfNotNull(arguments, intent?.extras)) {
                val id = parse((bundle.get("avid") ?: bundle.get("aid"))?.toString(),
                    bundle.getString("bvid"), bundle.get("id")?.toString())
                if (id.known) return id
            }
            val uri = intent?.data?.takeIf { it.isHierarchical }
            return parse(uri?.getQueryParameter("avid") ?: uri?.getQueryParameter("aid"),
                uri?.getQueryParameter("bvid"), uri?.getQueryParameter("id") ?: uri?.lastPathSegment)
        }
    }
}

/** One host can return the same video as AV only, BV only, or both at different times. */
internal class SeenStoryVideos {
    private val aids = mutableSetOf<Long>()
    private val bvids = mutableSetOf<String>()

    fun remember(id: StoryVideoId) {
        id.aid?.let(aids::add)
        id.bvid?.let(bvids::add)
    }

    fun alreadySeen(id: StoryVideoId): Boolean {
        if (id.aid !in aids && id.bvid !in bvids) return false
        remember(id)
        return true
    }
}

/** The callback and its queue reader share the same concrete StoryDetail type. */
internal class StoryItems(private val detail: Class<*>) {
    private val aid = detail.getMethod("getAid")
    private val bvid = detail.getMethod("getBvid")
    private val title = detail.getMethod("getTitle")
    private val owner = detail.getMethod("getOwner")
    private val name = owner.returnType.getMethod("getName")
    private val live = detail.getMethod("isLive")
    private val image = detail.getMethod("isImage")
    private val adImage = detail.getMethod("isAdImage")
    private val adLive = detail.getMethod("isAdLive")
    private val playable = detail.getMethod("isPlayableVideo")

    fun id(item: Any): StoryVideoId {
        val av = (aid.invoke(item) as Number).toLong().takeIf { it > 0 }
        val bv = (bvid.invoke(item) as String?)?.takeIf { it.isNotBlank() }
        return StoryVideoId(av, bv)
    }

    fun isVideo(item: Any?): Boolean = detail.isInstance(item) && playable.invoke(item) == true &&
        live.invoke(item) == false && image.invoke(item) == false &&
        adImage.invoke(item) == false && adLive.invoke(item) == false &&
        id(requireNotNull(item)).known

    /** Make a new list so a host-owned collection cannot be partially modified on failure. */
    @JvmOverloads fun filter(batch: List<*>, engine: FilterEngine, entry: StoryVideoId?,
        categoriesOnly: Boolean = false): List<*> {
        val kept = ArrayList<Any?>(batch.size)
        var exempted = false
        for (item in batch) {
            val drop = try {
                if (item == null || !detail.isInstance(item)) false
                else if (engine.blocks(Scene.STORY, HostCardSignals.story(item))) true
                else if (categoriesOnly || !isVideo(item)) false
                else if (!exempted && entry != null && entry.matches(id(item))) {
                    exempted = true
                    false
                } else {
                    val videoTitle = title.invoke(item) as String?
                    val uploader = owner.invoke(item)?.let { name.invoke(it) as String? }
                    engine.match(videoTitle, uploader) != null
                }
            } catch (error: Throwable) {
                Log.d("BiliFilter", "Story 条目解析异常，放行")
                false
            }
            if (!drop) kept += item
        }
        return if (batch.size == kept.size) batch else kept
    }
}
