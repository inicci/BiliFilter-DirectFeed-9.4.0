package dev.tongyu.bilifilter.engine

import java.util.regex.PatternSyntaxException

enum class Scene(val minimumAvailable: Int) {
    HOME(4),
    STORY(2)
}

data class Rules @JvmOverloads constructor(
    val enabled: Boolean = true,
    val homeEnabled: Boolean = true,
    val storyEnabled: Boolean = true,
    val titleKeywords: List<String> = emptyList(),
    val titleRegexes: List<String> = emptyList(),
    val blockedUploaders: List<String> = emptyList(),
    val fuzzyUploader: Boolean = false,
    val maxAutoLoads: Int = 3,
    val homeFetchCount: Int = DEFAULT_HOME_FETCH,
    val homeCategories: Int = CardCategory.homeMask,
    val storyCategories: Int = CardCategory.storyMask
) {
    companion object {
        const val DEFAULT_HOME_FETCH = 12
        const val MAX_HOME_FETCH = 100
    }

    fun categories(scene: Scene) = if (scene == Scene.HOME) homeCategories else storyCategories
    fun active(scene: Scene): Boolean = enabled && when (scene) {
        Scene.HOME -> homeEnabled
        Scene.STORY -> storyEnabled
    }
}

/** Compile once per configuration snapshot. All matching is local to the process. */
class FilterEngine(private val rules: Rules) {
    fun blocks(scene: Scene, categories: Int): Boolean =
        rules.active(scene) && (rules.categories(scene) and categories) != 0

    private val keywords = rules.titleKeywords.filter(String::isNotBlank).distinct()
    private val uploaders = rules.blockedUploaders.filter(String::isNotBlank).distinct()
    private val patterns: List<Regex>
    val invalidRegexes: List<String>
    val hasMatchers: Boolean get() = keywords.isNotEmpty() || uploaders.isNotEmpty() || patterns.isNotEmpty()

    init {
        val valid = mutableListOf<Regex>()
        val invalid = mutableListOf<String>()
        for (pattern in rules.titleRegexes.filter(String::isNotBlank).distinct()) {
            try {
                valid.add(Regex(pattern, RegexOption.IGNORE_CASE))
            } catch (_: PatternSyntaxException) {
                invalid.add(pattern)
            }
        }
        patterns = valid
        invalidRegexes = invalid
    }

    /** A null match lets the item through. Uploader names preserve case and punctuation. */
    fun match(title: String?, uploader: String?): String? {
        if (!rules.enabled) return null
        if (!title.isNullOrBlank()) {
            keywords.firstOrNull { title.contains(it, ignoreCase = true) }?.let { return "keyword=$it" }
            patterns.firstOrNull { it.containsMatchIn(title) }?.let { return "regex=${it.pattern}" }
        }
        if (!uploader.isNullOrBlank()) {
            val blocked = uploaders.firstOrNull {
                if (rules.fuzzyUploader) uploader.contains(it) else uploader == it
            }
            if (blocked != null) return "uploader=$blocked"
        }
        return null
    }
}
