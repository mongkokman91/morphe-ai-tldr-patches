package app.template.patches.reddit

import app.morphe.patcher.Fingerprint
import app.morphe.patcher.checkCast
import app.morphe.patcher.methodCall
import app.morphe.patcher.string

internal object SharePostSubjectFingerprint : Fingerprint(
    returnType = "Ljava/lang/Object;",
    parameters = listOf("L", "Lkotlin/coroutines/jvm/internal/ContinuationImpl;"),
    filters = listOf(
        checkCast("Lcom/reddit/domain/model/Link;"),
        methodCall(
            definingClass = "Lcom/reddit/domain/model/Link;",
            name = "getSubredditNamePrefixed"
        ),
        string("] ")
    )
)

internal object SharePostAppTargetFingerprint : Fingerprint(
    returnType = "Ljava/lang/Object;",
    parameters = listOf("L", "Lkotlin/coroutines/jvm/internal/ContinuationImpl;"),
    filters = listOf(
        methodCall(
            returnType = "Landroid/content/Intent;"
        ),
        methodCall(
            parameters = listOf(
                "Landroid/content/Context;",
                "Landroid/content/Intent;",
                "Ljava/lang/String;"
            ),
            returnType = "V"
        )
    )
)

internal object SharePostAppTargetLegacyFingerprint : Fingerprint(
    returnType = "Ljava/lang/Object;",
    parameters = listOf("L", "Lkotlin/coroutines/jvm/internal/ContinuationImpl;"),
    filters = listOf(
        methodCall(
            returnType = "Landroid/content/Intent;"
        ),
        methodCall(
            definingClass = "Landroid/app/Activity;",
            name = "startActivity",
            parameters = listOf("Landroid/content/Intent;")
        )
    )
)
