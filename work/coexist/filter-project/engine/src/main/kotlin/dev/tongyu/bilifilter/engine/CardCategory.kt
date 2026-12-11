package dev.tongyu.bilifilter.engine

import java.net.URI
import java.util.Locale

enum class CardCategory(val bit: Int, val label: String) {
    LIVE(1, "直播"), AD(2, "广告"), COURSE(4, "课堂"), MALL(8, "会员购"), CHARGE(16, "充电专属");

    companion object {
        val home = listOf(LIVE, AD, COURSE, MALL)
        val story = listOf(LIVE, AD, CHARGE)
        val homeMask = home.fold(0) { mask, category -> mask or category.bit }
        val storyMask = story.fold(0) { mask, category -> mask or category.bit }

        fun fromType(value: String?): Int = when (value?.lowercase(Locale.ROOT)) {
            "live", "inline_live", "live_inline", "vertical_live" -> LIVE.bit
            "ad_inline_live", "vertical_ad_live" -> AD.bit or LIVE.bit
            "ad", "av_ad", "ad_av", "cm_v1", "cm_v2", "ad_inline", "ad_inline_av", "inline_ad",
            "vertical_ad_av", "vertical_ad_picture", "vertical_ad", "vertical_ad_video" -> AD.bit
            "cheese", "course", "pugv", "pugv_ep", "pugv_season", "vertical_course" -> COURSE.bit
            "mall", "mall_item", "mall_goods", "mall_detail" -> MALL.bit
            else -> 0
        }

        fun fromLabel(text: String?): Int = when (text?.trim()) {
            "直播", "直播中" -> LIVE.bit
            "广告", "商业推广" -> AD.bit
            "课堂", "哔哩哔哩课堂", "B站课堂" -> COURSE.bit
            "会员购" -> MALL.bit
            "充电专属", "充电专属视频", "高档充电专属" -> CHARGE.bit
            else -> 0
        }

        fun fromLink(value: String?): Int {
            if (value.isNullOrBlank()) return 0
            val uri = try { URI(value) } catch (_: java.net.URISyntaxException) { return 0 }
            val host = uri.host?.lowercase(Locale.ROOT) ?: return 0
            if (uri.userInfo != null) return 0
            val path = uri.path.orEmpty()
            return when (uri.scheme?.lowercase(Locale.ROOT)) {
                "bilibili" -> when (host) {
                    "live" -> LIVE.bit
                    "cheese", "pugv" -> COURSE.bit
                    "mall" -> MALL.bit
                    else -> 0
                }
                null, "https", "http" -> when {
                    host == "live.bilibili.com" -> LIVE.bit
                    host in setOf("mall.bilibili.com", "mall.bilibili.cn") -> MALL.bit
                    host == "show.bilibili.com" && path.startsWith("/platform/") -> MALL.bit
                    host in setOf("www.bilibili.com", "m.bilibili.com", "bilibili.com") &&
                        (path.startsWith("/cheese/") || path.startsWith("/pugv/")) -> COURSE.bit
                    else -> 0
                }
                else -> 0
            }
        }
    }
}
