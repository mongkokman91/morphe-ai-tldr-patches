package app.template.patches.reddit

import app.morphe.patcher.extensions.InstructionExtensions.addInstructions
import app.morphe.patcher.extensions.InstructionExtensions.getInstruction
import app.morphe.patcher.patch.patch
import app.morphe.patcher.util.registersUsed
import app.morphe.patcher.util.smali.ExternalLabel
import app.template.patches.shared.Constants.COMPATIBILITY_REDDIT
import app.template.patches.shared.Constants.COMPATIBILITY_REDDIT_MORPHE

private const val EXTENSION_CLASS = "Lapp/template/extension/RedditAiTldrExtension;"

@Suppress("unused")
val redditAiTldrPatch = patch(
    name = "Reddit AI TL;DR",
    description = "Adds an in-app AI TL;DR recap sheet when sharing a Reddit thread (supports Gemini Free Tier with fallback and local qwen-phone).",
    default = true
) {
    compatibleWith(COMPATIBILITY_REDDIT, COMPATIBILITY_REDDIT_MORPHE)

    extendWith("extensions/extension.mpe")

    execute {
        var hookedCount = 0

        SharePostSubjectFingerprint.matchAll().forEach { subject ->
            // Try modern launcher (2026.44.0+) first, then legacy Activity.startActivity (< 2026.44.0)
            SharePostAppTargetFingerprint.clearMatch()
            val modernMatch = runCatching {
                SharePostAppTargetFingerprint.matchOrNull(subject.classDef)
            }.getOrNull()

            SharePostAppTargetLegacyFingerprint.clearMatch()
            val legacyMatch = if (modernMatch == null) {
                runCatching {
                    SharePostAppTargetLegacyFingerprint.matchOrNull(subject.classDef)
                }.getOrNull()
            } else null

            val targetMatch = modernMatch ?: legacyMatch ?: return@forEach
            val isModern = modernMatch != null

            val launch = targetMatch.instructionMatches.last()
            val registers = launch.instruction.registersUsed
            val contextRegister = registers[if (isModern) 1 else 0]
            val intentRegister = registers[if (isModern) 2 else 1]
            val afterLaunch = targetMatch.method.getInstruction(launch.index + 1)

            targetMatch.method.addInstructions(
                launch.index,
                """
                    invoke-static { v$contextRegister, v$intentRegister }, $EXTENSION_CLASS->onShare(Landroid/content/Context;Landroid/content/Intent;)Z
                    move-result t0
                    if-nez t0, :tldr_handled
                """,
                ExternalLabel("tldr_handled", afterLaunch)
            )
            hookedCount++
        }

        check(hookedCount > 0) {
            "Reddit AI TL;DR: could not match any share target handler in this Reddit version."
        }
    }
}
