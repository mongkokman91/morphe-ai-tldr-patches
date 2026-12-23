package app.template.patches.shared

import app.morphe.patcher.patch.ApkFileType
import app.morphe.patcher.patch.AppTarget
import app.morphe.patcher.patch.Compatibility

object Constants {
    val COMPATIBILITY_REDDIT = Compatibility(
        name = "Reddit",
        packageName = "com.reddit.frontpage",
        apkFileType = ApkFileType.APKM,
        appIconColor = 0xFF4500,
        signatures = setOf(
            "970b91143813b4c9d5f3634f672c9fcaa5621b4efaaedafd6c235cbbb869736f"
        ),
        targets = listOf(
            AppTarget(
                version = "2026.40.0",
                minSdk = 29
            ),
            AppTarget(
                version = null,
                minSdk = 29,
                isExperimental = true
            )
        )
    )
    val COMPATIBILITY_REDDIT_MORPHE = Compatibility(
        name = "Reddit (Morphe clone)",
        packageName = "com.reddit.frontpage.morphe",
        apkFileType = ApkFileType.APK,
        appIconColor = 0xFF4500,
        targets = listOf(
            AppTarget(
                version = "2026.40.0",
                minSdk = 29
            ),
            AppTarget(
                version = null,
                minSdk = 29,
                isExperimental = true
            )
        )
    )

    val COMPATIBILITY_YOUTUBE_STOCK = Compatibility(
        name = "YouTube",
        packageName = "com.google.android.youtube",
        apkFileType = ApkFileType.APK,
        appIconColor = 0xFF0000,
        targets = listOf(
            AppTarget(
                version = "21.35.448",
                minSdk = 26
            ),
            AppTarget(
                version = null,
                minSdk = 26,
                isExperimental = true
            )
        )
    )

    val COMPATIBILITY_YOUTUBE_MORPHE = Compatibility(
        name = "YouTube (Morphe)",
        packageName = "app.morphe.android.youtube",
        apkFileType = ApkFileType.APK,
        appIconColor = 0xFF0000,
        targets = listOf(
            AppTarget(
                version = "21.35.448",
                minSdk = 26
            ),
            AppTarget(
                version = null,
                minSdk = 26,
                isExperimental = true
            )
        )
    )
}
