package app.template.patches.reddit

import app.morphe.patcher.extensions.InstructionExtensions.addInstruction
import app.morphe.patcher.extensions.InstructionExtensions.addInstructions
import app.morphe.patcher.extensions.InstructionExtensions.getInstruction
import app.morphe.patcher.patch.mutableClassDefBy
import app.morphe.patcher.patch.patch
import app.morphe.patcher.util.registersUsed
import app.morphe.patcher.util.smali.ExternalLabel
import app.template.patches.shared.Constants.COMPATIBILITY_REDDIT
import app.template.patches.shared.Constants.COMPATIBILITY_REDDIT_MORPHE
import com.android.tools.smali.dexlib2.Opcode
import com.android.tools.smali.dexlib2.iface.instruction.OneRegisterInstruction

private const val EXTENSION_CLASS = "Lapp/template/extension/RedditAiTldrExtension;"

@Suppress("unused")
val redditAiTldrPatch = patch(
    name = "Reddit AI TL;DR",
    description = "Adds an in-app AI TL;DR recap sheet when sharing a Reddit thread (uses Reddit's own in-memory OAuth session + tiered free Gemini/Gemma/qwen-phone fallback).",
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

        // Hook OkHttp Request$Builder.build() to capture Reddit's in-memory OAuth Bearer token & User-Agent
        // so oauth.reddit.com fetches work from anywhere (even the Home feed) without HTTP 403.
        val builderClass = runCatching { mutableClassDefBy("Lokhttp3/Request\$Builder;") }.getOrNull()
        if (builderClass != null) {
            val buildMethod = builderClass.methods.firstOrNull {
                it.name == "build" && it.parameters.isEmpty() && it.returnType == "Lokhttp3/Request;"
            }
            val impl = buildMethod?.implementation
            if (impl != null) {
                val returnIndices = impl.instructions.withIndex()
                    .filter { it.value.opcode == Opcode.RETURN_OBJECT }
                    .map { it.index }
                    .sortedDescending()
                for (idx in returnIndices) {
                    val reg = (impl.instructions.elementAt(idx) as OneRegisterInstruction).registerA
                    val invoke = if (reg >= 16) {
                        "invoke-static/range { v$reg .. v$reg }, $EXTENSION_CLASS->captureOkHttpRequest(Ljava/lang/Object;)V"
                    } else {
                        "invoke-static { v$reg }, $EXTENSION_CLASS->captureOkHttpRequest(Ljava/lang/Object;)V"
                    }
                    buildMethod.addInstruction(idx, invoke)
                }
            }
        }
        // Hook OkHttpClient.newCall(Request) so we can reuse Reddit's own OkHttpClient (TLS/HTTP2/auth)
        val clientClass = runCatching { mutableClassDefBy("Lokhttp3/OkHttpClient;") }.getOrNull()
        if (clientClass != null) {
            val newCallMethod = clientClass.methods.firstOrNull {
                it.name == "newCall" &&
                    it.parameters.size == 1 &&
                    it.parameters[0].type == "Lokhttp3/Request;" &&
                    it.returnType == "Lokhttp3/Call;"
            }
            newCallMethod?.addInstruction(
                0,
                "invoke-static { p0, p1 }, $EXTENSION_CLASS->captureOkHttpClient(Ljava/lang/Object;Ljava/lang/Object;)V"
            )
        }
        // Hook RealCall.getResponseWithInterceptorChain$okhttp() right before returning okhttp3.Response
        // to peek decompressed cf.gql-fed.reddit.com JSON in memory (zero java.lang.reflect.Proxy,
        // zero duplicate interceptors, and zero UndeclaredThrowableException crashes on canceled calls).
        val realCallClass = runCatching {
            mutableClassDefBy("Lokhttp3/internal/connection/RealCall;")
        }.getOrNull()
        val respMethod = realCallClass?.methods?.firstOrNull {
            it.parameters.isEmpty() &&
                it.returnType == "Lokhttp3/Response;" &&
                it.name.startsWith("getResponseWithInterceptorChain")
        }
        val respImpl = respMethod?.implementation
        if (respImpl != null) {
            val returnIndices = respImpl.instructions.withIndex()
                .filter { it.value.opcode == Opcode.RETURN_OBJECT }
                .map { it.index }
                .sortedDescending()
            for (idx in returnIndices) {
                val reg = (respImpl.instructions.elementAt(idx) as OneRegisterInstruction).registerA
                val invoke = if (reg >= 16) {
                    "invoke-static/range { v$reg .. v$reg }, $EXTENSION_CLASS->onOkHttpResponse(Ljava/lang/Object;)V"
                } else {
                    "invoke-static { v$reg }, $EXTENSION_CLASS->onOkHttpResponse(Ljava/lang/Object;)V"
                }
                respMethod.addInstruction(idx, invoke)
            }
        }
    }
}
