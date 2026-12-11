package dev.tongyu.bilifilter.hook

import java.lang.reflect.Method

internal data class HomePoints(
    val boundary: Method, val appendAction: Method, val refreshAction: Method,
    val pullUp: Method, val pullDown: Method, val dispatch: Method,
    val viewCreated: Method, val viewModelGetter: Method, val isLoading: Method,
)

internal data class StoryPoints(
    val batch: Method, val request: Method, val currentItem: Method,
    val queueItem: Method, val scrollState: Method,
)
