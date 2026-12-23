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
    description = "Adds a 1-tap / auto-load AI comment TL;DR pill on YouTube videos (fast 5-tier free Gemini/Gemma/qwen-phone fallback, zero Litho fragility).",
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
    }
}
