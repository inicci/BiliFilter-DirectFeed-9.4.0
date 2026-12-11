package dev.tongyu.bilifilter.hook

import java.io.File
import java.security.MessageDigest

internal data class ApkIdentity(
    val packageName: String,
    val versionCode: Long,
    val size: Long,
    val sha256: String,
) {
    fun matches(installedPackage: String, installedVersion: Long, hasSplits: Boolean, apk: File): Boolean {
        if (installedPackage != packageName || installedVersion != versionCode || hasSplits || apk.length() != size) {
            return false
        }
        val digest = MessageDigest.getInstance("SHA-256")
        apk.inputStream().use { input ->
            val buffer = ByteArray(64 * 1024)
            var count = input.read(buffer)
            while (count != -1) {
                digest.update(buffer, 0, count)
                count = input.read(buffer)
            }
        }
        return digest.digest().joinToString("") { "%02x".format(it) } == sha256
    }
}

/** Descriptors verified against all 30 DEX files of this exact monolithic install. */
internal object KnownBili940 {
    val identity = ApkIdentity(
        "dev.tongyu.bilifilter.client", 9040200L, 213977802L,
        "987ddcdddd0c3a43e8e0378aae72cc925c5478cc70eadd389ada877ab3adbf0b",
    )

    val home = mapOf(
        "boundary" to "Lcom/bilibili/pegasus/vm/ActionsKt;->avoidEmptyWindow(Lcom/bilibili/pegasus/data/request/PegasusResponseWrapper;)Lcom/bilibili/pegasus/data/request/PegasusResponseWrapper;",
        "append" to "Lcom/bilibili/pegasus/vm/LoadMoreAction;->a(Lcom/bilibili/pegasus/Store;Lkotlin/coroutines/Continuation;)Ljava/lang/Object;",
        "refresh" to "Lcom/bilibili/pegasus/vm/RefreshAction;->a(Lcom/bilibili/pegasus/Store;Lkotlin/coroutines/Continuation;)Ljava/lang/Object;",
        "up" to "Lcom/bilibili/biligame/ui/pointmall/record/M;->invoke()Ljava/lang/Object;",
        "down" to "Lcom/bilibili/pegasus/h;->onRefresh()V",
        "dispatch" to "Lcom/bilibili/pegasus/vm/PegasusViewModel;->W0(Lcom/bilibili/pegasus/vm/PegasusViewModel;ZLcom/bilibili/pegasus/data/request/PegasusFlush;Ljava/lang/String;Ljava/lang/String;Ldr0/f;Ljava/lang/String;IILkotlin/jvm/functions/Function0;I)V",
        "created" to "Lcom/bilibili/pegasus/PegasusFragment;->onViewCreated(Landroid/view/View;Landroid/os/Bundle;)V",
        "vm" to "Lcom/bilibili/pegasus/page/BasePegasusFragment;->of()Lcom/bilibili/pegasus/vm/PegasusViewModel;",
        "loading" to "Lfr0/d;->c()Z",
    )
    val story = mapOf(
        "batch" to "Lcom/bilibili/video/story/o0;->b(Ljava/util/List;Lcom/bilibili/video/story/api/StoryFeedResponse\$Config;)V",
        "request" to "Lcom/bilibili/video/story/StoryVideoFragment;->tf(Lcom/bilibili/video/story/StoryVideoFragment;ZZIJJLjava/lang/String;Ljava/util/Map;JLjava/lang/String;Ljava/util/Map;I)V",
        "current" to "Lcom/bilibili/video/story/player/StoryPagerPlayer;->getCurrentItem()Lcom/bilibili/video/story/StoryDetail;",
        "item" to "Lcom/bilibili/video/story/U;->g0(I)Lcom/bilibili/video/story/StoryDetail;",
        "scroll" to "Lcom/bilibili/video/story/StoryVideoFragment\$f;->onScrollStateChanged(I)V",
    )
}
