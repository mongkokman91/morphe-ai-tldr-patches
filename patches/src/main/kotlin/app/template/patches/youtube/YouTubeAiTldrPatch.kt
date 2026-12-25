package app.template.patches.youtube

import app.morphe.patcher.extensions.InstructionExtensions.addInstruction
import app.morphe.patcher.patch.mutableClassDefBy
import app.morphe.patcher.patch.patch
import app.template.patches.shared.Constants.COMPATIBILITY_YOUTUBE_MORPHE
import app.template.patches.shared.Constants.COMPATIBILITY_YOUTUBE_STOCK

private const val EXTENSION_CLASS = "Lapp/template/extension/YouTubeAiTldrExtension;"

@Suppress("unused")
val youtubeAiTldrPatch = patch(
    name = "YouTube AI TL;DR",
    description = "Adds a comment TL;DR pill on videos and automatic Home card recaps with comment totals, using Morphe feed card IDs and the free fallback chain.",
    default = true
) {
    compatibleWith(COMPATIBILITY_YOUTUBE_STOCK, COMPATIBILITY_YOUTUBE_MORPHE)

    extendWith("extensions/extension.mpe")

    execute {
        val videoInfo = mutableClassDefBy("Lapp/morphe/extension/youtube/patches/VideoInformation;")
        val setVideoId = videoInfo.methods.firstOrNull {
            it.name == "setVideoId" &&
                it.parameters.size == 1 &&
                it.parameters[0].type == "Ljava/lang/String;"
        } ?: error("YouTube AI TL;DR: VideoInformation.setVideoId(String) not found.")

        setVideoId.addInstruction(
            0,
            "invoke-static { p0 }, $EXTENSION_CLASS->onVideoId(Ljava/lang/String;)V"
        )
        // Reuse the supported Morphe feed-card binder; no playback, UI scraping, or
        // ambiguous title-to-ID guessing. Keep watch recaps working if an older
        // upstream bundle does not include the feed-card hook.
        runCatching {
            val feed = mutableClassDefBy("Lapp/morphe/extension/youtube/patches/FeedVideoActionsPatch;")
            val bound = feed.methods.firstOrNull {
                it.name == "onCardLaidOut" &&
                    it.parameters.map { p -> p.type } == listOf("Landroid/view/ViewGroup;", "Ljava/lang/String;", "Z")
            } ?: error("Morphe feed-card binder missing")
            bound.addInstruction(
                0,
                "invoke-static { p0, p1, p2 }, Lapp/template/extension/YouTubeHomeRecaps;->onCardLaidOut(Landroid/view/ViewGroup;Ljava/lang/String;Z)V"
            )
        }.onFailure {
            println("YouTube AI TL;DR: Home feed hook unavailable; watch recap preserved: " + it.message)
        }
    }
}
